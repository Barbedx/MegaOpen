"""latest_from_logs.py - the car's page (LATEST.md, its drives) from what is already in megaopen-logs.

    py -3 tools/latest_from_logs.py LOGS_CHECKOUT mo-4580 OUT [--days 3]

Owner, 2026-12-16: "we sent everything to GitHub anyway, build it from that". Companion writes
these files itself from 2.0.4 on (android/.../latest/, docs/design/latest-page.md); this is
the same page, in the same place and the same words, made on the PC from the board's rings:

  - its CAN ring (`boot-NNNNN/can-*.bin`, tools/can_dump.py) decoded with the board's own
    factory table (src/vehicle/decode_defaults.inc, Signals.cpp's units and decimals);
  - its log ring (`boot-NNNNN/log-*.txt`): the fault codes the app's poller read
    (`poll: blk_engine codes N: ...`);
  - the ECU's MIL from 0x551 byte 4 bits 6-5 (src/diag/EngStop.cpp): its blinking, the sign of
    a misfire bad enough for the catalyst.

Not here (the board and the app do not have them yet in 2.0.3): the GPS track (no map),
the misfire flags by cylinder (`21 A6`, feat/misfire-watch), the derived signals (gear,
consumption, range: the board's Derived, not a table row), the board's alerts.

Writes OUT/<device>/LATEST.md and OUT/<device>/trips/<yyyy-MM>/trip-<start>/README.md, charts.svg.
Pure Python, no packages; `selftest` checks the decoding and the drive logic on made-up frames.
"""
import argparse
import glob
import json
import math
import os
import re
import sys
import time
from collections import OrderedDict

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
import can_dump  # noqa: E402
import sig_pairs  # noqa: E402

SAMPLE_MS = 2000
RPM_ON, SPEED_ON = 400.0, 3.0
STILL_MS, GONE_MS = 5 * 60_000, 2 * 60_000
WARN = ["mil", "drive_handbrake", "drive_no_lights", "fuel_low", "ind_fault_l", "ind_fault_r", "roof_fault"]
DIP_V, DIP_END_V, REFUEL = 11.5, 12.0, 8.0
FUEL_WINDOW = 30            # samples (60 s): the tank sloshes +-5 L, its median does not
CHARTS = [("speed", "km/h"), ("rpm", "rpm"), ("throttle", "%"), ("boost", "bar"), ("batt_v", "V"), ("eng_temp", "°C")]
PAST_MAX = 20
MIL_NAMES = {0: "off", 1: "on", 2: "blinking", 3: "lamp test"}


# ---- the board's table -------------------------------------------------------------

def load_meta():
    """name -> (unit, decimals, boolean, group), and SIG_X -> name (Signals.h/.cpp, as the board)."""
    c = open(os.path.join(ROOT, "src", "vehicle", "Signals.cpp"), encoding="utf-8").read()
    t = c[c.index("kMeta[]"):]
    t = t[:t.index("};")]
    meta = {}
    for m in re.finditer(r'\{"([a-z0-9_]*)",\s*"([^"]*)",\s*(-?\d+),\s*(-?\d+),\s*(\d+),\s*(true|false),\s*(GRP_[A-Z]+)\}', t):
        meta[m.group(1)] = (m.group(2), int(m.group(5)), m.group(6) == "true", GROUPS.index(m.group(7)))
    return meta, dict(sig_pairs.pairs())


GROUPS = ["GRP_DRIVE", "GRP_BODY", "GRP_LIGHTS", "GRP_TRIP", "GRP_CLIMATE", "GRP_RADAR", "GRP_TPMS", "GRP_AUDIO",
          "GRP_SETTINGS", "GRP_ENGINE", "GRP_SAFETY", "GRP_DYNAMICS", "GRP_USER", "GRP_BOARD"]

FLAGS = {"DF_SIGNED": 1, "DF_LATCH": 2, "DF_KEY": 4, "DF_LE": 8, "DF_EXT": 16, "DF_HYPOTHESIS": 32, "DF_STATE2": 64, "DF_STATE2_INV": 128}


def load_rows(sig_names):
    """The factory decode rows: (id, start, n, shift, mask, mul, div, add, name, flags)."""
    t = open(os.path.join(ROOT, "src", "vehicle", "decode_defaults.inc"), encoding="utf-8").read()
    rows = []
    for m in re.finditer(r"^\{\s*(0x[0-9A-Fa-f]+),\s*(\d+),\s*(\d+),\s*(\d+),\s*(0x[0-9A-Fa-f]+)u?,\s*(-?\d+),\s*(-?\d+),\s*(-?\d+),\s*(SIG_[A-Z0-9_]+),\s*([A-Z0-9_| ]+),", t, re.M):
        name = sig_names.get(m.group(9))
        if not name:
            continue
        flags = 0
        for f in m.group(10).split("|"):
            flags |= FLAGS.get(f.strip(), 0)
        rows.append((int(m.group(1), 16), int(m.group(2)), int(m.group(3)), int(m.group(4)), int(m.group(5), 16),
                     int(m.group(6)), int(m.group(7)), int(m.group(8)), name, flags))
    return rows


def extract(row, data):
    """CanDecode::extract and apply's STATE2 rule: the stored integer, or None."""
    cid, start, n, shift, mask, mul, div, add, name, flags = row
    if n < 1 or n > 4 or start + n > len(data):
        return None
    raw = 0
    idx = range(n - 1, -1, -1) if flags & FLAGS["DF_LE"] else range(n)
    for i in idx:
        raw = (raw << 8) | data[start + i]
    field = (raw >> shift) & mask
    v = field
    if flags & FLAGS["DF_SIGNED"]:
        top = mask
        for s in (1, 2, 4, 8, 16):
            top |= top >> s
        top = (top >> 1) + 1
        if field & top:
            v -= mask + 1
    num, d = v * mul, div or 1
    q = abs(num) // abs(d)                       # C's integer division: toward zero
    v = (-q if (num < 0) != (d < 0) else q) + add
    if flags & FLAGS["DF_STATE2"]:
        if v < 0 or v > 1:
            return None
        if flags & FLAGS["DF_STATE2_INV"]:
            v = 0 if v else 1
    return v


# ---- one boot's ring --------------------------------------------------------------

class Boot:
    """A board boot read back: its frames decoded into states every SAMPLE_MS, its wall clock."""

    def __init__(self, path, rows, meta):
        self.path = path
        self.no = int(os.path.basename(path).split("-")[1])
        files = sorted(glob.glob(os.path.join(path, "can-*.bin")))
        self.clock = []           # (uptime ms, unix s) pairs from the segments' headers
        recs = []
        for f in files:
            try:
                h, r = can_dump.read_file(f)
            except Exception:
                continue
            recs.extend(r)
            if h.wall_sec:
                self.clock.append((h.wall_at_ms, h.wall_sec))
        self.frames = [r for r in can_dump.frames(recs) if r.bus == 0 and not r.ext]
        self.frames.sort(key=lambda r: r.t)
        by_id = {}
        for row in rows:
            by_id.setdefault(row[0], []).append(row)
        self.by_id, self.meta = by_id, meta

    def wall(self, t_ms):
        """Unix seconds for an uptime, from the nearest clock the segments carry; None with none."""
        if not self.clock:
            return None
        at, sec = min(self.clock, key=lambda c: abs(c[0] - t_ms))
        return sec + (t_ms - at) / 1000.0

    def scan(self):
        """(states every SAMPLE_MS [(wall ms, {name: value})], last {name: (value, wall ms, id)}, MIL changes [(wall ms, from, to)])."""
        state, seen, last = {}, {}, {}
        samples, mils = [], []
        next_at = None
        mil = None
        for r in self.frames:
            d = r.payload()
            for row in self.by_id.get(r.id, ()):
                v = extract(row, d)
                if v is None:
                    continue
                name = row[8]
                unit, dec, boolean, _ = self.meta.get(name, ("", 0, False, 0))
                val = (1.0 if v else 0.0) if boolean else v / (10 ** dec)
                state[name] = val
                seen[name] = (r.t, r.id)
            if r.id == 0x551 and len(d) >= 6:
                m = (d[3] >> 5) & 3
                if mil is not None and m != mil:
                    w = self.wall(r.t)
                    if w:
                        mils.append((int(w * 1000), MIL_NAMES[mil], MIL_NAMES[m]))
                mil = m
            if next_at is None:
                next_at = r.t
            if r.t >= next_at:
                w = self.wall(r.t)
                if w:
                    samples.append((int(w * 1000), dict(state)))
                next_at = r.t + SAMPLE_MS
        for name, (t, cid) in seen.items():
            w = self.wall(t)
            if w:
                last[name] = (state[name], int(w * 1000), cid)
        return samples, last, mils


# ---- the drive and its journal (latest/Trip.kt's TripWatch, EventWatch) ------------------

class TripWatch:
    def __init__(self):
        self.on, self.quiet = False, 0

    def step(self, t, v):
        busy = v.get("rpm", 0) >= RPM_ON or v.get("speed", 0) >= SPEED_ON
        if not self.on:
            if not busy:
                return None
            self.on, self.quiet = True, 0
            return "start"
        if busy:
            self.quiet = 0
            return None
        if not self.quiet:
            self.quiet = t
        if t - self.quiet >= STILL_MS:
            self.on, self.quiet = False, 0
            return "end"
        return None


class Trip:
    def __init__(self, start, boot):
        self.start, self.boot, self.end = start, boot, 0
        self.samples, self.events = [], []
        self.mil_blinks, self.mil_blink_ms = 0, 0
        self.codes = []           # (wall ms, block, text) the app read in it

    @property
    def id(self):
        return "trip-" + time.strftime("%Y%m%d-%H%M%S", time.localtime(self.start / 1000))

    @property
    def dir(self):
        return "trips/" + time.strftime("%Y-%m", time.localtime(self.start / 1000)) + "/" + self.id

    def last(self):
        return self.end or (self.samples[-1][0] if self.samples else self.start)

    def maxof(self, name):
        vs = [v[name] for _, v in self.samples if name in v]
        return max(vs) if vs else None


class EventWatch:
    def __init__(self, label):
        self.label, self.prev, self.dip, self.dip_at = label, {}, None, 0
        self.fuel, self.fuel_low = [], None

    def values(self, at, v):
        if v.get("oil_level", 0) > 8:      # 15: not available (car/OilLevel.kt)
            v = {k: x for k, x in v.items() if k != "oil_level"}
        out = []
        for w in WARN:
            if w not in v:
                continue
            now, was = v[w] != 0, self.prev.get(w, 0) != 0
            if now and not was:
                out.append((at, "Warning", self.label(w)))
            if not now and was and w in self.prev:
                out.append((at, "WarningOff", "Зникло: " + self.label(w)))
        if "oil_level" in v and "oil_level" in self.prev and v["oil_level"] != self.prev["oil_level"]:
            out.append((at, "Level", "%s: %.0f → %.0f" % (self.label("oil_level"), self.prev["oil_level"], v["oil_level"])))
        if "fuel_level" in v:
            self.fuel = (self.fuel + [v["fuel_level"]])[-FUEL_WINDOW:]
            if len(self.fuel) == FUEL_WINDOW:
                med = sorted(self.fuel)[FUEL_WINDOW // 2]
                if self.fuel_low is None or med < self.fuel_low:
                    self.fuel_low = med
                elif med - self.fuel_low >= REFUEL and v.get("speed", 0) < SPEED_ON:
                    out.append((at, "Refuel", "Заправка: %s %.0f → %.0f L" % (self.label("fuel_level"), self.fuel_low, med)))
                    self.fuel_low = med
        u = v.get("batt_v")
        if u is not None:
            if u < DIP_V:
                if self.dip is None:
                    self.dip_at = at
                if self.dip is None or u < self.dip:
                    self.dip = u
            elif self.dip is not None and u >= DIP_END_V:
                out.append((self.dip_at, "VoltageDip", "Провал напруги до %.2f V, %d с" % (self.dip, (at - self.dip_at) // 1000)))
                self.dip = None
        self.prev.update(v)
        return out


LOUD = {"DtcOn", "Warning", "VoltageDip", "Alert", "Misfire"}
MIL_UK = {"off": "вимкнена", "on": "горить", "blinking": "блимає", "lamp test": "перевірка лампи"}


def loud(kind, text):
    return kind in LOUD or (kind == "Mil" and ("блимає" in text.split("→")[-1] or "горить" in text.split("→")[-1]))


def drives(boots, label):
    """Every drive in the boots' rings, oldest first, with its journal."""
    out = []
    for b in boots:
        samples, last, mils = b.scan()
        tw, ew, tr = TripWatch(), EventWatch(label), None
        for t, v in samples:
            s = tw.step(t, v)
            if s == "start":
                tr = Trip(t, b.no)
                tr.events.append((t, "Start", "Початок поїздки"))
                ew = EventWatch(label)
            if tr is not None and not tr.end:
                tr.samples.append((t, v))
                tr.events.extend(ew.values(t, v))
            if s == "end" and tr is not None:
                tr.end = tr.last()
                out.append(tr)
                tr = None
        if tr is not None:                       # the ring ended with the car still on
            tr.end = tr.last()
            out.append(tr)
        for tr in [x for x in out if x.boot == b.no]:
            blinking_at = None
            for t, f, to in mils:
                if not (tr.start <= t <= tr.end):
                    continue
                if to == "blinking":
                    tr.mil_blinks += 1
                    blinking_at = t
                if f == "blinking" and blinking_at:
                    tr.mil_blink_ms += t - blinking_at
                    blinking_at = None
                if "lamp test" in (f, to):
                    continue                         # every start's 2 s lamp test: not news
                txt = "Check Injection: %s → %s" % (MIL_UK.get(f, f), MIL_UK.get(to, to))
                if f == "blinking" and tr.mil_blinks:
                    txt += " (блимала %d×, %d с за поїздку)" % (tr.mil_blinks, tr.mil_blink_ms // 1000)
                tr.events.append((t, "Mil", txt))
            tr.events.sort(key=lambda e: e[0])
            if tr.events and tr.events[-1][1] != "End":
                mins = (tr.end - tr.start) // 60000
                tr.events.append((tr.end, "End", "Кінець поїздки: %d хв" % mins))
        b.last = last
    return out


# ---- the app's reads in the board's log ----------------------------------------------

CODES = re.compile(r"\[app\] (\d\d)-(\d\d) (\d\d):(\d\d):(\d\d) poll: (\S+) codes (\d+): (.*)$")


def log_codes(boot_dir, year):
    """(wall ms, block, text) for each `poll: <block> codes N: ...` line the app said."""
    out = []
    for f in sorted(glob.glob(os.path.join(boot_dir, "log-*.txt"))):
        for line in open(f, encoding="utf-8", errors="replace"):
            m = CODES.search(line.rstrip("\n"))
            if m:
                t = time.mktime((year, int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4)), int(m.group(5)), 0, 0, -1))
                out.append((int(t * 1000), m.group(6), m.group(8).strip()))
    return out


# ---- the files (latest/Render.kt, Ukrainian) -----------------------------------------

def stamp(ms):
    return time.strftime("%Y-%m-%d %H:%M", time.localtime(ms / 1000))


def clock(ms):
    return time.strftime("%H:%M:%S", time.localtime(ms / 1000))


def unit(u):
    if u == "C":
        return "°C"
    if u == "raw" or re.fullmatch(r"-?\d+(-|\.\.)\d+", u or ""):
        return ""
    return u


def cell(s):
    return s.replace("|", "\\|").replace("\n", " ")


def group_of(name, u, g):
    if name.startswith("batt") or "volt" in name or u == "V":
        return 0, "Акумулятор і бортмережа"
    if name in WARN or "fault" in name or name == "oil_press_sw":
        return 4, "Лампи й несправності"
    if u == "C" and g != 4:
        return 2, "Температури"
    if name.endswith("_level") or name.startswith("fuel") or name == "range" or g == 3:
        return 3, "Рівні та пальне"
    if g == 9:
        return 1, "Мотор"
    if name.startswith("wheel") or g == 6:
        return 8, "Колеса"
    if g in (0, 11):
        return 5, "Рух"
    if g in (1, 2, 10):
        return 6, "Кузов, двері, світло"
    if g == 4:
        return 7, "Клімат"
    return 11, "Інше"


def svg(tr, label):
    charts = [(n, u) for n, u in CHARTS if sum(1 for _, v in tr.samples if n in v) >= 2]
    if not charts:
        return None
    w, ph, l, r, top, bot = 640.0, 120.0, 52.0, 8.0, 20.0, 16.0
    t0, t1 = float(tr.start), max(float(tr.last()), tr.start + 1.0)
    x = lambda t: l + (t - t0) / (t1 - t0) * (w - l - r)
    total = int(ph * len(charts) + 18)
    o = ['<svg xmlns="http://www.w3.org/2000/svg" width="640" height="%d" viewBox="0 0 640 %d" font-family="sans-serif" font-size="11">' % (total, total),
         '<rect width="640" height="%d" fill="#ffffff"/>' % total]
    for i, (n, u) in enumerate(charts):
        oy = i * ph
        pts = [(t, v[n]) for t, v in tr.samples if n in v]
        lo0, hi0 = min(p[1] for p in pts), max(p[1] for p in pts)
        lo, hi = (lo0 - 1, hi0 + 1) if hi0 - lo0 < 1e-9 else (lo0, hi0)
        y = lambda v: oy + top + (hi - v) / (hi - lo) * (ph - top - bot)
        name = label(n).replace("&", "&amp;").replace("<", "&lt;") + ", " + u
        o.append('<text x="%.0f" y="%.1f" font-size="12" font-weight="bold" fill="#24292f">%s</text>' % (l, oy + 14, name))
        for v, txt in ((hi, hi0), (lo, lo0)):
            o.append('<line x1="%.0f" y1="%.1f" x2="%.0f" y2="%.1f" stroke="#d0d7de"/>' % (l, y(v), w - r, y(v)))
            o.append('<text x="%.0f" y="%.1f" text-anchor="end" fill="#57606a">%.1f</text>' % (l - 4, y(v) + 4, txt))
        for t, k, txt in tr.events:
            if loud(k, txt):
                o.append('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="#cf222e" stroke-dasharray="3,3"/>' % (x(t), oy + top, x(t), oy + ph - bot))
        o.append('<polyline fill="none" stroke="#0969da" stroke-width="1.5" points="%s"/>' % " ".join("%.1f,%.1f" % (x(t), y(v)) for t, v in pts))
    o.append('<text x="%.0f" y="%d" fill="#57606a">%s</text>' % (l, total - 4, clock(tr.start)))
    o.append('<text x="%.0f" y="%d" text-anchor="end" fill="#57606a">%s</text>' % (w - r, total - 4, clock(tr.last())))
    o.append("</svg>")
    return "\n".join(o) + "\n"


NOTE = ("_Зібрано на ПК з логів у цьому репо (`tools/latest_from_logs.py`): кільце CAN і лог плати. "
        "Карти немає: GPS тоді ще не писався. Пропусків по циліндрах немає: `21 A6` апка ще не читала. "
        "З наступної збірки цю сторінку пише сама апка._")


def page(device, at, tr, past, codes, last, meta, label, full):
    o = []
    root = "" if full else "../../../"
    here = tr.dir + "/" if (tr and full) else ""
    o.append("# %s · %s\n" % ("Останні дані машини" if full else "Поїздка " + stamp(tr.start), device))
    o.append("Оновлено: %s · %s\n" % (stamp(at), "поїздка завершена" if tr else "поїздок ще не було"))
    o.append(NOTE + "\n")
    if tr:
        o.append("## %s\n" % ("Остання поїздка" if full else "Поїздка"))
        links = []
        if full:
            links.append("[сторінка поїздки](%sREADME.md)" % here)
        links.append("[лог плати](%sboot-%05d/)" % (root, tr.boot))
        links.append("карти немає (без GPS)")
        o.append(" · ".join(links) + "\n")
        mins = (tr.last() - tr.start) // 60000
        sp, rpm = tr.maxof("speed"), tr.maxof("rpm")
        o.append("| Початок | Кінець | Тривалість | Відстань (GPS) | Найбільша швидкість | Найбільші оберти |\n| --- | --- | --- | --- | --- | --- |")
        o.append("| %s | %s | %d хв | — | %s | %s |\n" % (stamp(tr.start), clock(tr.end), mins, "%.0f km/h" % sp if sp is not None else "—",
                                                       "%.0f" % rpm if rpm is not None else "—"))
        o.append("**Пропуски 1/2/3/4:** не читалось · **Check Injection блимала:** %d× (%d с)\n" % (tr.mil_blinks, tr.mil_blink_ms // 1000))
        o.append("### Графіки поїздки\n\n![Графіки поїздки](%scharts.svg)\n" % here)
    o.append("## Коди помилок\n")
    if codes:
        t, block, text = codes[-1]
        o.append("Остання читанка апки (`%s`, %s):\n" % (block, stamp(t)))
        o.append("| Код | Що це |\n| --- | --- |")
        for part in list(OrderedDict.fromkeys(p.strip() for p in text.split(",") if p.strip())):
            m = re.match(r"([0-9A-F]{4})\s+(DF\d+)?\s*(.*)", part)
            if m:
                o.append("| **%s** | %s |" % ((m.group(2) or "") + " " + m.group(1), cell(m.group(3) or "")))
            else:
                o.append("| **%s** | |" % cell(part))
        o.append("")
    else:
        o.append("_Апка в ці дні кодів не читала_\n")
    o.append("## Журнал\n")
    if tr:
        o.append("### Поїздка %s\n" % stamp(tr.start))
        for t, k, txt in reversed(tr.events):
            o.append("- `%s` %s · [лог](%sboot-%05d/)" % (clock(t), "**%s**" % cell(txt) if loud(k, txt) else cell(txt), root, tr.boot))
        o.append("")
    if full and past:
        o.append("### Попередні поїздки\n")
        for p in past[:PAST_MAX]:
            line = "- [%s](%s/README.md) · %d хв" % (stamp(p.start), p.dir, (p.last() - p.start) // 60000)
            n = sum(1 for _, k, _ in p.events if k not in ("Start", "End"))
            if p.mil_blinks:
                line += " · Check Injection блимала %d×" % p.mil_blinks
            if n:
                line += " · %d ⚑" % n
            o.append(line)
        o.append("")
    if full and last:
        o.append("## Показники\n\n_Лише показники машини з рядків таблиці плати, що мали значення в останньому кільці. «Коли» — коли плата востаннє отримала значення._\n")
        groups = {}
        for name, (v, t, cid) in last.items():
            u, dec, boolean, g = meta.get(name, ("", 0, False, 0))
            groups.setdefault(group_of(name, u, g), []).append((name, v, t, cid, u, dec, boolean))
        for (_, title), rows in sorted(groups.items()):
            o.append("### %s\n\n| Показник | Значення | Коли | Звідки |\n| --- | --- | --- | --- |" % title)
            for name, v, t, cid, u, dec, boolean in sorted(rows, key=lambda r: label(r[0]).lower()):
                val = "—" if name == "oil_level" and v > 8 else ("✔" if v else "✘") if boolean else ("%.*f" % (dec, v)) + ((" " + unit(u)) if unit(u) else "")
                age = (at - t) // 1000
                ago = "%d с тому" % age if age < 60 else "%d хв тому" % (age // 60)
                o.append("| %s <sub>`%s`</sub> | **%s** | %s (%s) | кадр CAN · `A 0x%03X` |" % (cell(label(name)), name, val, clock(t), ago, cid))
            o.append("")
    return "\n".join(o)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("logs", nargs="?")
    ap.add_argument("device", nargs="?")
    ap.add_argument("out", nargs="?")
    ap.add_argument("--boots", type=int, default=6, help="the newest N boot folders with a CAN ring")
    ap.add_argument("--selftest", action="store_true")
    a = ap.parse_args(argv)
    if a.selftest:
        return selftest()
    meta, sig_names = load_meta()
    rows = load_rows(sig_names)
    words = json.load(open(os.path.join(ROOT, "android", "app", "src", "main", "res", "raw-uk", "board_words.json"), encoding="utf-8"))
    label = lambda n: words.get("k.sig." + n, n)
    dev_dir = os.path.join(a.logs, a.device)
    boot_dirs = sorted(d for d in glob.glob(os.path.join(dev_dir, "boot-*")) if glob.glob(os.path.join(d, "can-*.bin")))[-a.boots:]
    boots = [Boot(d, rows, meta) for d in boot_dirs]
    trips = drives(boots, label)
    codes = []
    for d in boot_dirs:
        y = time.localtime().tm_year
        codes += log_codes(d, y)
    codes.sort()
    for tr in trips:
        tr.codes = [c for c in codes if tr.start <= c[0] <= tr.end]
    if not trips:
        print("no drive in the rings", file=sys.stderr)
    newest = trips[-1] if trips else None
    at = max([b.wall(b.frames[-1].t) or 0 for b in boots if b.frames] + [0]) * 1000
    last = boots[-1].last if boots else {}
    out_dev = os.path.join(a.out, a.device)
    for i, tr in enumerate(trips):
        d = os.path.join(out_dev, *tr.dir.split("/"))
        os.makedirs(d, exist_ok=True)
        open(os.path.join(d, "README.md"), "w", encoding="utf-8", newline="\n").write(
            page(a.device, int(at), tr, [], [c for c in codes if c[0] <= tr.end], {}, meta, label, False))
        s = svg(tr, label)
        if s:
            open(os.path.join(d, "charts.svg"), "w", encoding="utf-8", newline="\n").write(s)
    past = list(reversed(trips[:-1]))
    open(os.path.join(out_dev, "LATEST.md"), "w", encoding="utf-8", newline="\n").write(
        page(a.device, int(at), newest, past, codes, last, meta, label, True))
    for tr in trips:
        print("%s boot %d %s .. %s  %d min  MIL blinked %d (%d s)  events %d" % (
            tr.id, tr.boot, stamp(tr.start), clock(tr.end), (tr.end - tr.start) // 60000, tr.mil_blinks, tr.mil_blink_ms // 1000, len(tr.events)))
    return 0


def selftest():
    meta, sig_names = load_meta()
    rows = load_rows(sig_names)
    assert len(rows) > 40, len(rows)
    rpm = next(r for r in rows if r[0] == 0x181 and r[8] == "rpm")
    assert extract(rpm, bytes([0x1A, 0x40, 0, 0, 0, 0, 0, 0])) == 0x1A40 // 8
    batt = [r for r in rows if r[8] == "batt_v"]
    assert batt, "batt_v has a row"
    st = [r for r in rows if r[9] & FLAGS["DF_STATE2"]][0]
    raw = bytearray(8)
    raw[st[1]] = (3 << st[3])
    assert extract(st, bytes(raw)) is None                       # 11: invalid, left as it was
    tw = TripWatch()
    assert tw.step(0, {"rpm": 0}) is None and tw.step(2000, {"rpm": 800}) == "start"
    assert tw.step(4000, {"rpm": 0}) is None and tw.step(4000 + STILL_MS, {"rpm": 0}) == "end"
    ew = EventWatch(lambda n: n)
    ew.values(0, {"batt_v": 12.6, "mil": 0})
    assert [k for _, k, _ in ew.values(2000, {"batt_v": 11.0, "mil": 1})] == ["Warning"]
    assert [k for _, k, _ in ew.values(6000, {"batt_v": 12.4, "mil": 0})] == ["WarningOff", "VoltageDip"]
    assert unit("C") == "°C" and unit("0-15") == "" and unit("km/h") == "km/h"
    assert loud("Mil", "Check Injection: вимкнена → блимає") and not loud("Mil", "Check Injection: блимає → вимкнена")
    print("latest_from_logs selftest: ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
