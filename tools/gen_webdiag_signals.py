"""gen_webdiag_signals.py - the board's signal table as web/diag/data/signals.json.

    py -3 tools/gen_webdiag_signals.py            write the file
    py -3 tools/gen_webdiag_signals.py --check    exit 1 when the file is stale

The diagnostic page (web/diag, docs/web-diag/PLAN.md) decodes the CAN ring in the
browser with the board's own factory table: src/vehicle/decode_defaults.inc (rows),
Signals.cpp (units, decimals, groups), the app's Ukrainian words (labels). Run it
again after a signal or a row changes; web/diag/test checks the file is fresh.
"""
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
import sig_pairs  # noqa: E402

OUT = os.path.join(ROOT, "web", "diag", "data", "signals.json")
GROUPS = ["GRP_DRIVE", "GRP_BODY", "GRP_LIGHTS", "GRP_TRIP", "GRP_CLIMATE", "GRP_RADAR", "GRP_TPMS", "GRP_AUDIO",
          "GRP_SETTINGS", "GRP_ENGINE", "GRP_SAFETY", "GRP_DYNAMICS", "GRP_USER", "GRP_BOARD"]
FLAGS = {"DF_SIGNED": 1, "DF_LATCH": 2, "DF_KEY": 4, "DF_LE": 8, "DF_EXT": 16, "DF_HYPOTHESIS": 32,
         "DF_STATE2": 64, "DF_STATE2_INV": 128, "DF_NONE": 256}


def build():
    c = open(os.path.join(ROOT, "src", "vehicle", "Signals.cpp"), encoding="utf-8").read()
    t = c[c.index("kMeta[]"):]
    t = t[:t.index("};")]
    words = json.load(open(os.path.join(ROOT, "android", "app", "src", "main", "res", "raw-uk", "board_words.json"),
                           encoding="utf-8"))
    signals = {}
    for m in re.finditer(r'\{"([a-z0-9_]*)",\s*"([^"]*)",\s*(-?\d+),\s*(-?\d+),\s*(\d+),\s*(true|false),\s*(GRP_[A-Z]+)\}', t):
        if not m.group(1):
            continue
        signals[m.group(1)] = {"unit": m.group(2), "dec": int(m.group(5)), "bool": m.group(6) == "true",
                               "group": GROUPS.index(m.group(7)), "label": words.get("k.sig." + m.group(1), "")}
    names = dict(sig_pairs.pairs())
    d = open(os.path.join(ROOT, "src", "vehicle", "decode_defaults.inc"), encoding="utf-8").read()
    rows = []
    for m in re.finditer(r"^\{\s*(0x[0-9A-Fa-f]+),\s*(\d+),\s*(\d+),\s*(\d+),\s*(0x[0-9A-Fa-f]+)u?,\s*(-?\d+),\s*(-?\d+),"
                         r"\s*(-?\d+),\s*(SIG_[A-Z0-9_]+),\s*([A-Z0-9_| ]+),[^}]*\},?\s*(?://\s*(.*))?$", d, re.M):
        name = names.get(m.group(9))
        if not name:
            continue
        flags = 0
        for f in m.group(10).split("|"):
            flags |= FLAGS.get(f.strip(), 0)
        rows.append({"id": int(m.group(1), 16), "start": int(m.group(2)), "n": int(m.group(3)), "shift": int(m.group(4)),
                     "mask": int(m.group(5), 16), "mul": int(m.group(6)), "div": int(m.group(7)), "add": int(m.group(8)),
                     "name": name, "flags": flags, "note": (m.group(11) or "").strip()})
    used = {r["name"] for r in rows}
    return {"flags": FLAGS, "groups": [g[4:].lower() for g in GROUPS],
            "signals": {k: v for k, v in signals.items() if k in used}, "rows": rows}


def text():
    return json.dumps(build(), ensure_ascii=False, indent=1) + "\n"


if __name__ == "__main__":
    s = text()
    if "--check" in sys.argv:
        old = open(OUT, encoding="utf-8").read() if os.path.exists(OUT) else ""
        if old != s:
            print("web/diag/data/signals.json is stale: run tools/gen_webdiag_signals.py")
            sys.exit(1)
        print("signals.json is fresh")
    else:
        os.makedirs(os.path.dirname(OUT), exist_ok=True)
        open(OUT, "w", encoding="utf-8", newline="\n").write(s)
        b = build()
        print(len(b["rows"]), "rows,", len(b["signals"]), "signals ->", OUT)
