"""gen_webdiag_ddt.py - the car's DDT reads as web/diag/data/ddt.json.

    py -3 tools/gen_webdiag_ddt.py            write the file
    py -3 tools/gen_webdiag_ddt.py --check    exit 1 when the file is stale

The diagnostic page (web/diag) decodes the ECUs' replies in the CAN ring by DDT
(docs/web-diag/LOG-AUDIT.md W8, #458): the requests Companion asks and the
replies are on the bus, so they are in the ring at the rate they are asked; the
page cuts them as Companion's DdtDecode does. This takes, from Companion's own
DDT asset (android/app/src/main/assets/ddt/x84.json.gzip, made by
tools/gen_ddt_subset.py), the file of each ECU of the car (DdtIdent.CAR in
Companion) and keeps its `21 xx` reads with their data items:

    {"v": 1, "ecus": [{"id": "engine", "tx": "7E0", "rx": "7E8", "files": [...],
                        "req": [{"b": "21A0", "n": name, "file": file, "it": [[item, byte, bit, little], ...]}],
                        "data": {item: DATA}}]}

DATA as in the asset, plus optional Ukrainian display text (uk). webdiag_labels/<ecu>.json
maps exact DDT names to RenScan text IDs or local labels where the two vocabularies differ.
states.json translates repeated enum texts, preserving the raw values and DDT spellings.
The original keys are also the graph, link and CSV identifiers. Missing reads come from
[MORE] (the climate's 2190 and 21A0 from «Clim X84 SERIE»). The
UCH's key-secret reads (Companion's KeySecrets) are left out: the board blanks
their replies in the ring. Stdlib only; web/diag/test checks the file is fresh.
"""
import gzip
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSET = os.path.join(ROOT, "android", "app", "src", "main", "assets", "ddt", "x84.json.gzip")
IDENT = os.path.join(ROOT, "android", "app", "src", "main", "java", "ua", "megaopen", "companion", "ddt", "DdtIdent.kt")
SECRETS = os.path.join(ROOT, "android", "app", "src", "main", "java", "ua", "megaopen", "companion", "diag", "KeySecrets.kt")
OUT = os.path.join(ROOT, "web", "diag", "data", "ddt.json")
MORE = {"climate": ["Clim_X84_SERIE"]}
LABELS = os.path.join(ROOT, "tools", "webdiag_labels")
UK = os.path.join(ROOT, "android", "app", "src", "main", "assets", "renscan", "lang", "UK.json")


def unique_labels(pairs):
    labels = dict(pairs)
    if len(labels) != len(pairs):
        raise ValueError("Duplicate key in webdiag labels")
    return labels


def read_labels(sid):
    with open(os.path.join(LABELS, sid + ".json"), encoding="utf-8") as f:
        return json.load(f, object_pairs_hook=unique_labels)


def localize(sid, data, texts):
    for item, label in read_labels(sid).items():
        if isinstance(label, int):
            label = texts[str(label)].capitalize()
        if not isinstance(label, str) or not label.strip() or item not in data:
            raise ValueError(f"Bad {sid} label: {item!r} -> {label!r}")
        data[item]["uk"] = label


def slots():
    src = open(IDENT, encoding="utf-8").read()
    return re.findall(r'Slot\("(\w+)", "([0-9A-F]+)", "([0-9A-F]+)", "([^"]+)"\)', src)


def secret_reads():
    src = open(SECRETS, encoding="utf-8").read()
    m = re.search(r"val READS = setOf\(([^)]*)\)", src)
    return set(re.findall(r'"([0-9A-F]{4})"', m.group(1)))


def build():
    asset = json.load(gzip.open(ASSET, "rt", encoding="utf-8"))
    with open(UK, encoding="utf-8") as f:
        texts = json.load(f)
    files = {e["f"]: e for e in asset["ecus"]}
    secret = secret_reads()
    out = []
    for sid, tx, rx, f in slots():
        req, data, seen, used = [], {}, set(), []
        for name in [f] + MORE.get(sid, []):
            e = files[name]
            used.append(name)
            for r in e["req"]:
                b = r["b"].upper()
                if len(b) != 4 or not b.startswith("21") or b in seen:
                    continue
                if sid == "uch" and b in secret:
                    continue
                seen.add(b)
                req.append({"b": b, "n": r["n"], "file": name, "it": r["it"]})
                for it in r["it"]:
                    if it[0] in e["data"]:
                        data.setdefault(it[0], e["data"][it[0]])
        localize(sid, data, texts)
        out.append({"id": sid, "tx": tx, "rx": rx, "files": used, "req": req, "data": data})
    states = read_labels("states")
    existing = {v for e in out for d in e["data"].values() for v in d.get("e", {}).values()}
    if states.keys() - existing:
        raise ValueError(f"Unknown enum texts: {states.keys() - existing}")
    return {"v": 1, "src": "Companion's DDT asset (ddt2000 x84)", "ecus": out, "states": states}


def text():
    return json.dumps(build(), ensure_ascii=False, separators=(",", ":"), sort_keys=True) + "\n"


def main():
    t = text()
    if "--check" in sys.argv:
        cur = open(OUT, encoding="utf-8").read() if os.path.exists(OUT) else ""
        if cur != t:
            print("web/diag/data/ddt.json is stale: py -3 tools/gen_webdiag_ddt.py")
            return 1
        return 0
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        f.write(t)
    print(f"{OUT}: {len(t)} bytes")
    return 0


if __name__ == "__main__":
    sys.exit(main())
