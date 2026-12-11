#!/usr/bin/env python3
"""can_scan.py - look for an undecoded signal in the car's captures (candump text).

Input: candump text, as `tools/can_dump.py convert FILE... --to candump -o OUT`
writes it from the board's captures (`tools/cap_fetch.py` fetches them).
Python stdlib only. Ids and scalings are the X84 broadcast matrix's (DDT2000
v84.05: `bN.O/W` = byte N from 1, bit O from the MSB, width W).

    can_scan.py corr   FILE... [--step S]   every byte of the frames below,
                                            against rpm, torque, pedal, speed
    can_scan.py warmup FILE... [--step S]   the warm-up table: coolant, rpm,
                                            the electrical-load fields (PTC?)

corr: a byte that moves with the engine's load. Boost (absolute manifold
pressure) should follow torque at high rpm and sit near the atmosphere at idle
and on a lifted throttle. On the owner's car (2026-12-11) every byte of the
engine's frames is a field of the matrix; the MAP field of the matrix (0x061
b4.4/12, x*3.7+103 mbar) is in ECM_to_GCU, a frame the engine sends only with
an LPG controller, and 0x061 is in none of the captures.

warmup: the fields that change when the coolant warms (docs/BACKLOG.md
2026-12-11): 0x1F9 b2.3/5 ECM "max mechanical power allowed" (x100 W) and
b1.6/2 "freeze / cut electrical consumers", 0x35D b4.3/5 UCH "electrical power
commanded" (x100 W) and b1.2/1 "fast idle asked", 0x215 alternator DF (%) and
rotor current (A), 0x625 battery (V).
"""
import argparse
import math
import re
import sys

LINE = re.compile(r'\(([\d.]+)\) (\S+) ([0-9A-Fa-f]+)#([0-9A-Fa-f]*)')
CORR_IDS = {0x161, 0x181, 0x1F9, 0x551, 0x35D, 0x215, 0x625, 0x374, 0x2A0, 0x354, 0x645, 0x60D, 0x715, 0x5C5}


def frames(files, bus="can0"):
    for f in files:
        with open(f) as fh:
            for line in fh:
                m = LINE.match(line)
                if not m or m.group(2) != bus:
                    continue
                yield float(m.group(1)), int(m.group(3), 16), bytes.fromhex(m.group(4))


def resample(files, step, ids=None):
    """(t, {id: last data}) every `step` seconds of capture time."""
    last, nxt = {}, None
    for t, i, d in frames(files):
        if ids is not None and i not in ids:
            continue
        last[i] = d
        if nxt is None or t < nxt - 3600:     # first, or the clock jumped back
            nxt = t
        if t >= nxt:
            nxt = t + step
            yield t, dict(last)


def corr(a, b):
    n = len(a)
    if n < 10:
        return 0.0
    ma, mb = sum(a) / n, sum(b) / n
    va = sum((x - ma) ** 2 for x in a)
    vb = sum((y - mb) ** 2 for y in b)
    if not va or not vb:
        return 0.0
    return sum((x - ma) * (y - mb) for x, y in zip(a, b)) / math.sqrt(va * vb)


def refs(r):
    d, s = r.get(0x181), r.get(0x354)
    if not d or not s or len(d) < 5 or len(s) < 2:
        return None
    return {"rpm": ((d[0] << 8) | d[1]) / 8, "torque": d[2] * 0.5 - 25, "pedal": d[3],
            "speed": ((s[0] << 8) | s[1]) / 100}


def cmd_corr(a):
    R, cols = [], {}
    for _, r in resample(a.files, a.step, CORR_IDS):
        x = refs(r)
        if not x:
            continue
        n = len(R)
        R.append(x)
        for i, d in r.items():
            for j, b in enumerate(d):
                cols.setdefault((i, j), {})[n] = b
    print("samples", len(R))
    out = []
    for (i, j), v in cols.items():
        idx = sorted(v)
        vals = [v[k] for k in idx]
        if len(set(vals)) < 3:
            continue
        c = {k: corr(vals, [R[n][k] for n in idx]) for k in ("rpm", "torque", "pedal", "speed")}
        out.append(((i, j), len(set(vals)), min(vals), max(vals), c))
    out.sort(key=lambda o: -abs(o[4]["torque"]))
    for (i, j), nu, lo, hi, c in out:
        print("0x%03X b%d  distinct=%3d range=%3d..%3d  r(rpm)=%+.2f r(torque)=%+.2f r(pedal)=%+.2f r(speed)=%+.2f"
              % (i, j + 1, nu, lo, hi, c["rpm"], c["torque"], c["pedal"], c["speed"]))


def cmd_warmup(a):
    print("  t(s) cool  out   rpm  km/h | 1F9 cut maxP(W) | 35D P(W) fastIdle | DF%  Irot(A)  V")
    # Elapsed time as the sum of the steps: a capture's clock switches from
    # the boot's to the wall clock once the board learns the date.
    el, lastT, prev = 0.0, None, None
    for t, r in resample(a.files, a.step):
        g = lambda i, j: r[i][j] if i in r and len(r[i]) > j else None
        e, s = r.get(0x181), r.get(0x354)
        if lastT is not None and 0 < t - lastT < 60:
            el += t - lastT
        lastT = t
        cool, out = g(0x551, 0), g(0x60D, 4)
        f1, f2, p1, p4 = g(0x1F9, 0), g(0x1F9, 1), g(0x35D, 0), g(0x35D, 3)
        df, ir, v = g(0x215, 0), g(0x215, 2), g(0x625, 2)
        key = (None if f1 is None else f1 & 3, None if f2 is None else f2 & 0x1F,
               None if p4 is None else p4 & 0x1F, None if p1 is None else (p1 >> 5) & 1, df)
        if not a.all and key == prev:
            continue
        prev = key
        f = lambda x, w, d=0: "-".rjust(w) if x is None else ("%*.*f" % (w, d, x))
        print("%6.0f %4s %4s %5s %5s | %3s %7s | %7s %8s | %3s %6s %5s" % (
            el, f(None if cool is None else cool - 40, 4), f(None if out is None else out - 40, 4),
            f(((e[0] << 8) | e[1]) / 8 if e else None, 5), f(((s[0] << 8) | s[1]) / 100 if s else None, 5),
            "-" if key[0] is None else key[0], "-" if key[1] is None else key[1] * 100,
            "-" if key[2] is None else key[2] * 100, "-" if key[3] is None else key[3],
            f(None if df is None else df * 0.390625, 3), f(None if ir is None else ir * 0.0472, 6, 2),
            f(None if v is None else v * 0.0625, 5, 2)))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("corr")
    c.add_argument("files", nargs="+")
    c.add_argument("--step", type=float, default=0.1)
    w = sub.add_parser("warmup")
    w.add_argument("files", nargs="+")
    w.add_argument("--step", type=float, default=10.0)
    w.add_argument("--all", action="store_true", help="every step, not only changes")
    a = ap.parse_args()
    {"corr": cmd_corr, "warmup": cmd_warmup}[a.cmd](a)


if __name__ == "__main__":
    sys.exit(main())
