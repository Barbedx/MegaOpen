"""drive_chart.py - a PNG chart of one drive from the board's logs (megaopen-logs).

    py -3 tools/drive_chart.py list 2026-12-22                 the drives of a day (or a month: 2026-12)
    py -3 tools/drive_chart.py plot "2026-12-22 07:10"         the drive that runs at / starts next after that time
    py -3 tools/drive_chart.py plot boot-02190 -s cabin,out_temp,heater_w
    py -3 tools/drive_chart.py signals                         every signal name it can draw, with its source

How to use it and where each signal comes from: docs/diag/METHOD.md, section 9.

A signal is a row of src/vehicle/decode_defaults.inc (a broadcast frame, by its Signals.cpp
name) or one of DIAG below (a byte of a diagnostic reply the app polled). Nothing is
interpolated over a hole in the record: a line breaks where the signal was not heard.
Needs matplotlib. Reads only; writes the PNG (dist/charts/ by default, outside git).
"""
import argparse
import glob
import os
import re
import sys
import tempfile
import time
from concurrent.futures import ProcessPoolExecutor

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
import can_dump  # noqa: E402
import latest_from_logs as lfl  # noqa: E402

LOGS = os.environ.get("MEGAOPEN_LOGS", r"D:\mo-build\megaopen-logs")
CAR = "mo-4580"

# name: (reply id, reply prefix, DDT byte (1 = the service byte 0x61), step, offset, unit, source)
DIAG = {
    "cabin": (0x764, b"\x61\xC1", 9, 0.5, -40.0, "°C",
              "Clim_X84_SERIE, 21 C1 «Température intérieure»: байт 9 × 0,5 − 40; 0xFF = немає"),
    "intake": (0x7E8, b"\x61\xA0", 5, 0.625, -40.0, "°C",
               "S3000_A791_Can_1_X84, 21 A0 «Température air mesurée»: байт 5 × 0,625 − 40"),
    "ctp1": (0x765, b"\x61\x12", 6, 1, 0, "",
             "UCH_84_J84_05_00, 21 12 «Etats des sorties», «CTP 1»: байт 6, біт 0x20; вихід ЦКБС на реле, не контакт реле"),
    "ctp2": (0x765, b"\x61\x12", 6, 1, 0, "", "те саме, «CTP 2»: біт 0x40"),
    "ctp3": (0x765, b"\x61\x12", 6, 1, 0, "", "те саме, «CTP 3»: біт 0x80"),
}
BITS = {"ctp1": 0x20, "ctp2": 0x40, "ctp3": 0x80}   # an output of DIAG's byte: 1 on, 0 off; one panel of bars
UK = {
    "cabin": "Салон", "out_temp": "Надворі", "eng_temp": "Охолоджувальна рідина (не масло)",
    "heater_w": "ТЕН салону (команда UCH)", "intake": "Повітря на впуску", "ctp1": "CTP1", "ctp2": "CTP2", "ctp3": "CTP3", "clim_air_set": "Задане повітря з дефлекторів",
    "clim_evap": "Випарник", "speed": "Швидкість", "rpm": "Оберти", "batt_v": "Напруга", "throttle": "Педаль газу",
}
UNIT_UK = {"C": "°C", "km/h": "км/год", "V": "В", "W": "Вт", "rpm": "об/хв", "L": "л", "km": "км"}
COLOR = {"eng_temp": "#ec4647", "cabin": "#008a17", "out_temp": "#257de0", "heater_w": "#f47230",
         "ctp1": "#6a4ce2", "ctp2": "#00917a", "ctp3": "#c2388a"}
SPARE = ["#6a4ce2", "#f2a600", "#ee7fac", "#00b894"]
STEPS = {"heater_w"}                  # drawn as labelled steps, each switch a line through every panel
DEFAULT = "eng_temp,cabin,out_temp,heater_w,ctp1,ctp2,ctp3"   # the outputs only where the record has them
NO_OIL = "Температури масла в записах немає: ЕБУ мотора (S3000) її не віддає"
TEXT_PT = 16                          # the values and the stages' names
HOLE_S = 12.0                         # broadcast: a keyframe comes every 5 s
HOLE_DIAG_S = 60.0                    # polled: the climate about once a second when asked
HOLE_BITS_S = 8.0                     # asked once a second; an unchanged reply is recorded every 5 s at the latest
STOP_S = 300.0                        # engine off longer than this ends the drive


# ---- reading ----------------------------------------------------------------------

def table():
    """({name: decode row}, meta, {names whose all-ones field means "no value"})."""
    meta, names = lfl.load_meta()
    rows = {r[8]: r for r in lfl.load_rows(names)}
    text = open(os.path.join(ROOT, "src", "vehicle", "decode_defaults.inc"), encoding="utf-8").read()
    none = {names[m.group(1)] for m in re.finditer(r"(SIG_[A-Z0-9_]+),[^,\n]*DF_NONE", text) if m.group(1) in names}
    return rows, meta, none


def units(car_dir):
    """Every recording: boot-NNNNN (2.0) and cap/NNNN (1.x), as (name, [[pieces of one file]])."""
    out = []
    for d in sorted(glob.glob(os.path.join(car_dir, "cap", "*"))) + sorted(glob.glob(os.path.join(car_dir, "boot-*"))):
        groups = {}
        for f in sorted(glob.glob(os.path.join(d, "*.bin"))):
            b = os.path.basename(f)
            # 1.x cut one capture into NNNN-00.bin, NNNN-01.bin ...: only -00 has a header
            key = re.sub(r"-\d+\.bin$", "", b) if not b.startswith("can-") else b
            groups.setdefault(key, []).append(f)
        if groups:
            name = os.path.basename(d)
            out.append((name if name.startswith("boot") else "cap/" + name, list(groups.values())))
    return out


def head(path):
    with open(path, "rb") as f:
        return can_dump.Header(f.read(can_dump.HEADER2_SIZE))


def span(groups):
    """(first, last) wall second of a recording from its headers alone; None without a clock."""
    ts = []
    for g in groups:
        try:
            h = head(g[0])
        except (ValueError, OSError):
            continue
        w = h.wall(h.t0) if h.version == 2 else (h.wall_sec or None)
        if w:
            ts.append(w)
    return (min(ts), max(ts)) if ts else None


def read_group(g):
    if len(g) == 1:
        return can_dump.read_file(g[0])
    fd, tmp = tempfile.mkstemp(suffix=".bin")
    try:
        with os.fdopen(fd, "wb") as o:
            for p in g:
                with open(p, "rb") as f:
                    o.write(f.read())
        return can_dump.read_file(tmp)
    finally:
        os.remove(tmp)


def load(groups, wanted, tab):
    """{name: [(unix s, value or None)]} in time order, for the wanted names and `_eng` (0x551 engine state)."""
    rows, meta, none = tab
    by_id, diag = {}, {}
    for n in wanted:
        if n in DIAG:
            diag.setdefault(DIAG[n][0], []).append(n)
        else:
            by_id.setdefault(rows[n][0], []).append(n)
    frames = []
    for g in groups:
        try:
            h, recs = read_group(g)
        except (ValueError, OSError) as e:
            print("skipped %s: %s" % (os.path.basename(g[0]), e), file=sys.stderr)
            continue
        for r in can_dump.frames(recs, 0):
            if r.id == 0x551 or r.id in by_id or r.id in diag:
                w = (r.header or h).wall(r.t)
                if w:
                    frames.append((w, r.id, r.payload()))
    frames.sort(key=lambda f: f[0])
    out = {n: [] for n in wanted}
    out["_eng"] = []
    part = {}                          # ISO-TP: id -> [length, bytes, next sequence number]
    for w, cid, d in frames:
        if cid == 0x551 and len(d) >= 6:
            out["_eng"].append((w, d[5] & 3))
        for n in by_id.get(cid, ()):
            row = rows[n]
            v = lfl.extract(row, d)
            if v is None:
                continue
            if n in none:
                raw = int.from_bytes(d[row[1]:row[1] + row[2]], "big")
                if (raw >> row[3]) & row[4] == row[4]:
                    v = None
            out[n].append((w, None if v is None else v / 10.0 ** meta[n][1]))
        if cid in diag and d:
            msg = isotp(part, cid, d)
            for n in diag[cid] if msg else ():
                _, pre, byte, step, off, _, _ = DIAG[n]
                if msg.startswith(pre) and len(msg) >= byte:
                    b = msg[byte - 1]
                    v = float(b & BITS[n] != 0) if n in BITS else None if b == 0xFF else b * step + off
                    out[n].append((w, v))
    return out


def isotp(part, cid, d):
    t = d[0] >> 4
    if t == 0:
        return bytes(d[1:1 + (d[0] & 15)])
    if t == 1 and len(d) == 8:
        part[cid] = [(d[0] & 15) << 8 | d[1], bytearray(d[2:]), 1]
    elif t == 2 and cid in part:
        p = part[cid]
        if d[0] & 15 != p[2]:
            del part[cid]              # a frame was lost: no value rather than a wrong one
            return None
        p[1] += d[1:]
        p[2] = (p[2] + 1) & 15
        if len(p[1]) >= p[0]:
            del part[cid]
            return bytes(p[1][:p[0]])
    return None


def drives(eng):
    """[(start, end)]: the engine running, stops under STOP_S and holes joined."""
    out = []
    for w, st in eng:
        if st != 2:
            continue
        if out and w - out[-1][1] <= STOP_S:
            out[-1][1] = w
        else:
            out.append([w, w])
    return [(a, b) for a, b in out if b - a >= 60]


def runs(points, hole):
    """The points split where the signal was silent for `hole` seconds or said "no value"."""
    out, cur = [], []
    for w, v in points:
        if cur and (v is None or w - cur[-1][0] > hole):
            out.append(cur)
            cur = []
        if v is not None:
            cur.append((w, v))
    if cur:
        out.append(cur)
    return out


def hole_of(n):
    return HOLE_BITS_S if n in BITS else HOLE_DIAG_S if n in DIAG else HOLE_S


def levels(points, hole=HOLE_S):
    """A stepped signal as [(from, to, value)], holes left out."""
    out = []
    for run in runs(points, hole):
        a, v = run[0]
        for w, x in run[1:]:
            if x != v:
                out.append((a, w, v))
                a, v = w, x
        out.append((a, run[-1][0], v))
    return out


def cut(points, a, b):
    return [p for p in points if a <= p[0] <= b]


# ---- commands ---------------------------------------------------------------------

def hm(t, sec=False):
    return time.strftime("%H:%M:%S" if sec else "%H:%M", time.localtime(t))


def list_one(name, groups):
    """The lines of one recording for `list` (its own process: a month is ~50 recordings)."""
    d = load(groups, ["eng_temp", "out_temp", "cabin", "heater_w"], table())
    out = []
    for t0, t1 in drives(d["_eng"]):
        def ends(n):
            v = [x for _, x in cut(d[n], t0, t1) if x is not None]
            return "%.0f..%.0f" % (v[0], v[-1]) if v else "-"
        heat = {}
        for x, y, v in levels(cut(d["heater_w"], t0, t1)):
            heat[v] = heat.get(v, 0) + y - x
        out.append("%-13s %s %4.0f  %-11s  %-10s  %-11s  %s" % (
            name, time.strftime("%Y-%m-%d %H:%M", time.localtime(t0)), (t1 - t0) / 60,
            ends("eng_temp"), ends("out_temp"), ends("cabin"),
            "  ".join("%.0f: %.1f" % (k, v / 60) for k, v in sorted(heat.items()) if k)))
    return out


def cmd_list(a):
    print("recording     start             min  coolant      outside     cabin        heater W: minutes")
    todo = []
    for name, groups in units(os.path.join(a.logs, a.car)):
        s = span(groups)
        if s and any(time.strftime("%Y-%m-%d", time.localtime(t)).startswith(a.date) for t in s):
            todo.append((name, groups))
    with ProcessPoolExecutor(max(1, min(6, (os.cpu_count() or 2) // 2))) as pool:
        for f in [pool.submit(list_one, *t) for t in todo]:
            for line in f.result():
                print(line, flush=True)


def cmd_signals(a):
    rows, meta, _ = table()
    for n, r in sorted(rows.items()):
        print("%-18s %-5s 0x%03X bytes %d+%d (from 0) >>%d &0x%X *%d/%d %+d, /10^%d" % (
            n, meta[n][0], r[0], r[1], r[2], r[3], r[4], r[5], r[6], r[7], meta[n][1]))
    for n, r in DIAG.items():
        print("%-18s %-5s reply 0x%03X: %s" % (n, r[5], r[0], r[6]))


def find(a):
    """(name, groups, wall time asked or None) of the recording the argument names."""
    us = units(os.path.join(a.logs, a.car))
    for n, g in us:
        if a.drive in (n, n.replace("boot-0", ""), n.replace("cap/", "")):
            return [(n, g)], None
    m = re.match(r"(\d{4}-\d\d-\d\d)(?:[ T](\d\d:\d\d))?$", a.drive)
    if not m:
        sys.exit("no recording %r: give boot-NNNNN, cap/NNNN or \"YYYY-MM-DD HH:MM\"" % a.drive)
    t = time.mktime(time.strptime(m.group(1) + " " + (m.group(2) or "00:00"), "%Y-%m-%d %H:%M"))
    near = []
    for n, g in us:
        s = span(g)
        if s and s[1] + 120 >= t and s[0] < t + 86400:
            near.append((s[0], n, g))
    return [(n, g) for _, n, g in sorted(near, key=lambda x: x[0])], t


def cmd_plot(a):
    tab = table()
    names = [s.strip() for s in a.signals.split(",") if s.strip()]
    bad = [n for n in names if n not in DIAG and n not in tab[0]]
    if bad:
        sys.exit("no such signal: %s (see `signals`)" % ", ".join(bad))
    cands, t = find(a)
    for rec, groups in cands:
        d = load(groups, names, tab)
        ds = [x for x in drives(d["_eng"]) if t is None or x[1] >= t]
        if ds:
            break
    else:
        sys.exit("no drive there; try: list %s" % a.drive[:10])
    if t is None and len(ds) > 1:
        print("%s has %d drives, the first is drawn; the others: %s" % (
            rec, len(ds), ", ".join(time.strftime("%Y-%m-%d %H:%M", time.localtime(x[0])) for x in ds[1:])))
    t0, t1 = ds[0]
    # t0 is the engine's start only when it was seen not running just before it
    seen_start = any(st != 2 for w, st in cut(d["_eng"], t0 - 30, t0))
    x0, x1 = t0 - (30 if seen_start else 0), t1
    if a.minutes:
        x1 = min(x1, t0 + a.minutes * 60)
    d = {n: cut(p, x0, x1) for n, p in d.items()}
    if a.signals == DEFAULT:
        names = [n for n in names if n not in BITS or d[n]]
    out = a.out or os.path.join(ROOT, "dist", "charts", time.strftime("%Y-%m-%d_%H%M_", time.localtime(t0)) + "-".join(names)[:60] + ".png")
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    draw(d, names, tab, rec, t0, x0, x1, seen_start, out, a.title)
    report(d, names, t0)
    print(os.path.abspath(out))


def report(d, names, t0):
    for n in names:
        v = [x for x in d[n] if x[1] is not None]
        if not v:
            print("%s: NOT in this record" % n)
        elif n in STEPS or n in BITS:
            for x, y, w in levels(d[n], hole_of(n)):
                print("%s: %s-%s (+%.1f min) %.0f" % (n, hm(x, 1), hm(y, 1), (x - t0) / 60, w))
        else:
            r = runs(d[n], hole_of(n))
            print("%s: %d values %s-%s, %.1f -> %.1f, min %.1f max %.1f, %d hole(s)" % (
                n, len(v), hm(v[0][0], 1), hm(v[-1][0], 1), v[0][1], v[-1][1],
                min(x[1] for x in v), max(x[1] for x in v), len(r) - 1))


# ---- drawing ----------------------------------------------------------------------

def draw(d, names, tab, rec, t0, x0, x1, seen_start, out, title):
    import matplotlib
    matplotlib.use("Agg")
    import matplotlib.pyplot as plt
    ink, soft, grid = "#191919", "#666666", "#e4e4e4"
    plt.rcParams.update({"font.family": "DejaVu Sans", "font.size": 17, "text.color": ink, "axes.labelcolor": soft,
                         "xtick.color": soft, "ytick.color": soft, "axes.edgecolor": grid})

    def unit(n):
        u = DIAG[n][5] if n in DIAG else tab[1][n][0]
        return UNIT_UK.get(u, u)
    spare = iter(SPARE)
    color = {n: COLOR.get(n) or next(spare, soft) for n in names}
    panels = []                                    # one per unit (never two scales in one), steps last
    for n in names:
        key = (n in STEPS or n in BITS, n if n in STEPS else "bits" if n in BITS else unit(n))
        if key not in [p[0] for p in panels]:
            panels.append((key, []))
        next(p for p in panels if p[0] == key)[1].append(n)
    panels.sort(key=lambda p: p[0][0])
    ratio = [1.3 if p[0][1] == "bits" else 3.0 if len(p[1]) > 1 else 1.5 for p in panels]
    fig, axes = plt.subplots(len(panels), 1, sharex=True, figsize=(12, 2.6 + 2.6 * sum(ratio)), dpi=120, squeeze=False,
                             gridspec_kw={"height_ratios": ratio, "hspace": 0.22 if any(n in BITS for n in names) else 0.16})
    axes = [r[0] for r in axes]
    mins = lambda w: (w - t0) / 60                 # noqa: E731
    width = mins(x1) - mins(x0)
    switches = []
    for n in names:
        if n in STEPS:
            lv = levels(d[n])
            switches += [b[0] for a, b in zip(lv, lv[1:]) if b[0] == a[1]]
    for ax, ((stepped, _), group) in zip(axes, panels):
        ax.grid(axis="y", color=grid, lw=1)
        ax.set_axisbelow(True)
        for s in ("top", "right", "left"):
            ax.spines[s].set_visible(False)
        ax.tick_params(length=0)
        for x in switches:
            ax.axvline(mins(x), color="#9c9c9c", lw=1, ls=(0, (4, 3)), zorder=1)
        if group[0] in BITS:
            draw_bits(ax, d, group, color, mins, width, ink)
            continue
        ax.set_ylabel(unit(group[0]))
        if stepped:
            draw_steps(ax, d[group[0]], group[0], color[group[0]], mins, width, unit(group[0]), ink, mins(x0) - width * 0.05, mins(x1) + width * 0.05)
            continue
        starts, ends = [], []
        for n in group:
            r = runs(d[n], hole_of(n))
            for run in r:
                ax.plot([mins(w) for w, _ in run], [v for _, v in run], color=color[n], lw=3, solid_capstyle="round",
                        solid_joinstyle="round", drawstyle="default" if n in DIAG else "steps-post", zorder=3)
            if n in DIAG and sum(map(len, r)) < 150:   # few answers: each one shown, a lone one is seen too
                ax.plot([mins(w) for q in r for w, _ in q], [v for q in r for _, v in q], "o", ms=7, color=color[n], zorder=4)
            if r:
                starts.append(r[0][0])
                ends.append((n, r[-1][-1]))
            if n == "eng_temp" and switches:      # how warm the engine was at the first and the last switch
                for x in {switches[0], switches[-1]}:
                    v = next((q[1] for q in reversed(d[n]) if q[0] <= x and q[1] is not None), None)
                    if v is not None:
                        ax.plot(mins(x), v, "o", ms=11, color=color[n], mec="white", mew=2, zorder=5)
                        ax.annotate(num(v) + "°", (mins(x), v), xytext=(-9, 9), textcoords="offset points", ha="right",
                                    fontsize=TEXT_PT, fontweight="bold")
        lo, hi = ax.get_ylim()
        for pts, dx, ha in ((starts, -9, "right"), ([e[1] for e in ends], 9, "left")):
            for (w, v), y in zip(pts, spread([v for _, v in pts], (hi - lo) * 0.05)):
                ax.annotate(num(v), (mins(w), y), xytext=(dx, 0), textcoords="offset points", ha=ha, va="center",
                            fontsize=TEXT_PT, fontweight="bold", annotation_clip=False)
        h = [plt.Line2D([], [], color=color[n], lw=5) for n in group]
        lab = [UK.get(n, n) + ("" if any(e[0] == n for e in ends) else ": немає в записі") for n in group]
        ax.legend(h, lab, loc="lower left", bbox_to_anchor=(-0.01, 1.0), ncol=3, frameon=False, fontsize=17,
                  handlelength=1.2, columnspacing=1.4, borderaxespad=0.1)
    ax = axes[-1]
    pad = width * 0.055
    ax.set_xlim(mins(x0) - pad, mins(x1) + pad)
    step = next(s for s in (1, 2, 5, 10, 15, 20, 30, 60, 120) if width / s <= 9)
    k = int(x0 // (step * 60) + 1) * step * 60     # whole clock minutes
    ticks = []
    while k <= x1:
        ticks.append(k)
        k += step * 60
    ax.set_xticks([mins(k) for k in ticks])
    ax.set_xticklabels([hm(k) for k in ticks])
    head_ = title or ("Прогрів і ТЕН салону" if "heater_w" in names else "Поїздка")
    H = fig.get_figheight()
    fig.subplots_adjust(left=0.085, right=0.965, top=1 - 2.1 / H, bottom=1.35 / H)
    fig.text(0.02, 1 - 0.5 / H, head_, fontsize=27, fontweight="bold", va="center")
    fig.text(0.02, 1 - 0.95 / H, time.strftime("%d.%m.%Y, %H:%M", time.localtime(t0)) + "–" + hm(x1) + " · Megane II CC · запис " + rec,
             fontsize=17, color=soft, va="center")
    fig.text(0.02, 1 - 1.32 / H, "Запуск мотора: " + hm(t0, 1) if seen_start else "Запис почався, коли мотор уже працював",
             fontsize=17, color=soft, va="center")
    notes = [NO_OIL + "."] if "eng_temp" in names else []
    if any(n in BITS for n in names):
        notes.append("CTP: вихід ЦКБС на реле (21 12), а не контакт реле. Порожньо: не питали або не відповіла.")
    if any(len(runs(d[n], HOLE_DIAG_S)) > 1 for n in names if n in DIAG and n not in BITS):
        notes.append("Розриви лінії: блок у цей час не відповідав або його не питали.")
    for i, x in enumerate(reversed(notes)):
        fig.text(0.02, (0.25 + 0.32 * i) / H, x, fontsize=15, color=soft, va="center")
    fig.savefig(out, facecolor="white")
    plt.close(fig)


def draw_bits(ax, d, group, c, mins, width, ink):
    """A row an output: a thick bar while on, a thin line while off, nothing where it was not answered."""
    for i, n in enumerate(group):
        y = len(group) - 1 - i
        for a, b, v in levels(d[n], hole_of(n)):
            w = max(mins(b) - mins(a), width * 0.003)      # a lone answer is seen too
            ax.broken_barh([(mins(a), w)], (y - 0.32, 0.64) if v else (y - 0.05, 0.1), color=c[n] if v else "#9c9c9c", lw=0, zorder=3)
    ax.grid(False)
    ax.set_ylim(-0.6, len(group) - 0.4)
    ax.set_yticks(range(len(group)))
    ax.set_yticklabels([UK[n] for n in reversed(group)])
    ax.set_title("Виходи ЦКБС на реле ТЕНа" + ("" if any(d[n] for n in group) else ": немає в записі"), loc="left", fontsize=17, color=ink, pad=8)


def draw_steps(ax, points, n, c, mins, width, u, ink, lo, hi):
    lv = levels(points)
    for a, b, v in lv:
        ax.fill_between([mins(a), mins(b)], 0, v, color=c, alpha=0.25, lw=0, zorder=2)
    for run in runs(points, HOLE_S):
        ax.plot([mins(w) for w, _ in run], [v for _, v in run], color=c, lw=3, drawstyle="steps-post", zorder=3)
    vals = sorted({v for _, _, v in lv})
    ax.set_yticks(vals or [0])
    ax.set_yticklabels(["%.0f" % v for v in vals] or ["0"])
    top = max(vals + [1])
    ax.set_ylim(0, top * 1.28)
    taken = []                                     # (x from, x to, y): labels never over one another
    gap = width * 0.008

    def name(i, x, y, texts, ha):
        """The first of `texts` that covers no other label, no stage and stays inside; else the bare watts."""
        for t in texts:
            if put(ax, taken, x, y, t, ha, width, lo, hi, [(mins(q[0]), mins(q[1])) for q in lv if q[2] >= y - top * 0.05 and q is not lv[i]]):
                return
        a, b, v = lv[i]
        put(ax, taken, (mins(a) + mins(b)) / 2, v + top * 0.07, "%.0f" % v, "center", width, lo, hi, [])

    for i, (a, b, v) in enumerate(lv):
        up = i and lv[i - 1][2] < v
        w = "%.0f %s" % (v, u)
        if v and mins(b) - mins(a) > width * 0.1:  # wide: the name over the stage itself
            put(ax, taken, (mins(a) + mins(b)) / 2, v + top * 0.07, w, "center", width, lo, hi, [])
            if up:
                put(ax, taken, mins(a) - gap, v, hm(a, 1), "right", width, lo, hi,
                    [(mins(q[0]), mins(q[1])) for q in lv if q[2] >= v and q[0] != a])
        elif v and up:                             # going up: free space is on the left
            name(i, mins(a) - gap, v, [hm(a, 1) + " · " + w, w], "right")
        elif v:                                    # going down: on the right
            name(i, mins(b) + gap, v, [w + " · " + hm(a, 1), w], "left")
        elif i:
            put(ax, taken, mins(a) + gap, top * 0.07, "вимкнено · " + hm(a, 1), "left", width, lo, hi,
                [(mins(q[0]), mins(q[1])) for q in lv if q[2]])
    ax.set_title(UK.get(n, n) + ", " + u + ("" if lv else ": немає в записі"), loc="left", fontsize=17, color=ink, pad=8)


def put(ax, taken, x, y, text, ha, width, lo, hi, stages):
    """Writes text unless it would leave lo..hi, cover another label or a stage (x from, x to); True when written."""
    w = len(text) * width * 0.0131                 # a little over what TEXT_PT takes on this figure
    a = x - w * {"right": 1, "center": 0.5, "left": 0}[ha]
    if a < lo or a + w > hi or any(a < q[1] and q[0] < a + w for q in stages):
        return False
    if any(a < q[1] and q[0] < a + w and abs(y - q[2]) < ax.get_ylim()[1] * 0.07 for q in taken):
        return False
    taken.append((a, a + w, y))
    ax.text(x, y, text, ha=ha, va="center", fontsize=TEXT_PT, fontweight="bold", color="#191919", zorder=6,
            bbox={"facecolor": "white", "edgecolor": "none", "pad": 1.5} if ha != "center" else None)
    return True


def num(v):
    return ("%.1f" % v).rstrip("0").rstrip(".").replace(".", ",").replace("-", "−")


def spread(ys, gap):
    """The label heights pushed apart to at least `gap`, order kept."""
    order = sorted(range(len(ys)), key=lambda i: ys[i])
    out = list(ys)
    for a, b in zip(order, order[1:]):
        out[b] = max(out[b], out[a] + gap)
    return out


def main():
    for s in (sys.stdout, sys.stderr):
        s.reconfigure(encoding="utf-8")
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--logs", default=LOGS, help="the megaopen-logs checkout (default %(default)s, or MEGAOPEN_LOGS)")
    p.add_argument("--car", default=CAR)
    sub = p.add_subparsers(dest="cmd", required=True)
    q = sub.add_parser("list")
    q.add_argument("date", help="2026-12-22 or 2026-12")
    q.set_defaults(f=cmd_list)
    q = sub.add_parser("signals")
    q.set_defaults(f=cmd_signals)
    q = sub.add_parser("plot")
    q.add_argument("drive", help='"2026-12-22 07:10", 2026-12-22, boot-02190 or cap/1311')
    q.add_argument("-s", "--signals", default=DEFAULT, help="comma separated (default %(default)s)")
    q.add_argument("-m", "--minutes", type=float, help="only the first N minutes")
    q.add_argument("-o", "--out")
    q.add_argument("--title")
    q.set_defaults(f=cmd_plot)
    a = p.parse_args()
    a.f(a)


if __name__ == "__main__":
    main()
