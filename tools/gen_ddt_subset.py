#!/usr/bin/env python3
"""Cut the X84 part of the DDT2000 database down to Companion's «Діагностика» asset.

docs/design/can-architecture.md §2.5 "Diagnostics by the database": the database
lives in Companion only. This reads DDT4all's JSON files of the Mégane II, the
ones `tools/ddt_files.txt` names, straight from the whole base
(`../ddt-db/ecu.zip`, data, never code) and writes
`android/app/src/main/assets/ddt/x84.json.gzip`, one object (`.gzip`, not
`.gz`: the Android build unpacks a `.gz` asset and drops the extension, so the
app's `Ddt.ASSET` would not be in the APK; DdtPackagedTest checks it):

    {"v": 1, "src": "ddt2000 x84", "ecus": [ECU, ...]}

    ECU  = {"f": file stem, "name": DDT's ecuname, "fn": DDT's funcname,
            "tx": "7E0", "rx": "7E8",
            "ids": [[diagversion, supplier, soft, version], ...],   # DDT's autoidents
            "req": [REQ, ...], "data": {name: DATA, ...}}
    REQ  = {"n": name, "b": "21A0" (the request bytes, hex),
            "ses": 1 when DDT denies it outside a diagnostic session (deny_sds has "nosds"),
            "it": [[data name, firstbyte, bitoffset, 1 if little-endian else 0], ...]}
    DATA = {"bits": n, "k": "n" number | "e" enum | "a" ascii | "h" hex | "B" binary,
            "sg": 1 signed, "st": step, "of": offset, "dv": divideby (only when not the default),
            "dec": decimals (from DDT's format), "u": unit, "e": {"raw": "text", ...}}

Read requests only: services 21, 22, 17, 18, 1A, 12 whose bytes are fixed (no
send-side data items). Writes, routines, IO control, clears and sessions are
dropped. CAN files only (the K-line ones have no ids). A data item that no kept
request uses is dropped. Same request bytes twice in a file: the first wins (as
tools/gen_s3000.py does).

    py -3 tools/gen_ddt_subset.py [../ddt-db/ecu.zip] [--out PATH]

Stdlib only. Run again only when the database or the list changes; the asset is
checked in.
"""
import argparse
import gzip
import json
import os
import re
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, 'android', 'app', 'src', 'main', 'assets', 'ddt', 'x84.json.gzip')
LIST = os.path.join(ROOT, 'tools', 'ddt_files.txt')
READ_SIDS = {'21', '22', '17', '18', '1A', '12'}
HEX = re.compile(r'^[0-9A-F]+$')


def num(x):
    """A float as the shortest JSON number (1.0 -> 1)."""
    f = float(x)
    return int(f) if f.is_integer() and abs(f) < 1e15 else f


def decimals(fmt):
    if not fmt or fmt == 'bin':
        return None
    fmt = fmt.replace(',', '.')
    if '.' in fmt:
        return len(fmt.split('.', 1)[1].rstrip())
    return 0


def data_def(dd):
    out = {}
    if 'bitscount' in dd:
        bits = int(dd['bitscount'])
    elif 'bytescount' in dd:
        bits = int(dd['bytescount']) * 8
    else:
        bits = 8
    out['bits'] = bits
    lists = dd.get('lists') or {}
    if dd.get('bytesascii'):
        k = 'a'
    elif lists:
        k = 'e'
    elif dd.get('scaled'):
        k = 'n'
    elif dd.get('format') == 'bin':
        k = 'B'
    else:
        k = 'h'
    out['k'] = k
    if k == 'e':
        out['e'] = {str(int(key)): str(v) for key, v in lists.items() if re.match(r'^-?\d+$', str(key))}
    if dd.get('signed'):
        out['sg'] = 1
    if k == 'n':
        st, of, dv = float(dd.get('step', 1.0)), float(dd.get('offset', 0.0)), float(dd.get('divideby', 1.0))
        if st != 1.0:
            out['st'] = num(st)
        if of != 0.0:
            out['of'] = num(of)
        if dv != 1.0 and dv != 0.0:
            out['dv'] = num(dv)
        d = decimals(dd.get('format'))
        if d:
            out['dec'] = min(d, 6)
    unit = (dd.get('unit') or '').strip()
    if unit:
        out['u'] = unit
    return out


def listed():
    """The files of tools/ddt_files.txt: one a line, `#` a comment."""
    with open(LIST, encoding='utf-8') as f:
        names = [x.split('#', 1)[0].strip() for x in f]
    return sorted(x for x in names if x)


def ecu_of(file, d):
    obd = d.get('obd') or {}
    if obd.get('protocol') != 'CAN' or not obd.get('send_id') or not obd.get('recv_id'):
        return None, 'not CAN'
    file_le = d.get('endian', 'Big') == 'Little'
    data = d.get('data') or {}
    reqs, seen, used = [], set(), {}
    for r in d.get('requests') or []:
        sb = (r.get('sentbytes') or '').upper()
        if len(sb) < 4 or len(sb) % 2 or not HEX.match(sb) or sb[:2] not in READ_SIDS:
            continue
        if r.get('sendbyte_dataitems') and sb != '17FF00':
            continue                      # parameterised: the bytes are not the request
        # ReadDTC 17FF00 carries a send item (MoreDTC) but its bytes are the request: kept, its
        # FirstDTC list names the codes (2502 «Alternateur», #469; Ddt.Ecu.dtcRequest)
        if sb in seen:
            continue
        seen.add(sb)
        items = []
        for name, it in sorted((r.get('receivebyte_dataitems') or {}).items(),
                               key=lambda kv: (kv[1].get('firstbyte', 0), kv[1].get('bitoffset', 0), kv[0])):
            if name not in data or 'firstbyte' not in it:
                continue
            le = it.get('endian', 'Little' if file_le else 'Big') == 'Little'
            items.append([name, int(it['firstbyte']), int(it.get('bitoffset', 0)), 1 if le else 0])
            used[name] = data_def(data[name])
        q = {'n': r.get('name') or sb, 'b': sb, 'it': items}
        if 'nosds' in (r.get('deny_sds') or []):
            q['ses'] = 1
        reqs.append(q)
    if not reqs:
        return None, 'no read requests'
    ids = []
    for a in d.get('autoidents') or []:
        ids.append([str(a.get('diagversion', '')), str(a.get('supplier', '')), str(a.get('soft', '')).upper(),
                    str(a.get('version', '')).upper()])
    return {
        'f': os.path.splitext(file)[0],
        'name': d.get('ecuname') or '',
        'fn': obd.get('funcname') or '',
        'tx': obd['send_id'].upper(),
        'rx': obd['recv_id'].upper(),
        'ids': ids,
        'req': reqs,
        'data': used,
    }, None


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('ddt', nargs='?', default=os.path.join(ROOT, '..', 'ddt-db', 'ecu.zip'),
                    help='the DDT base, ecu.zip')
    ap.add_argument('--out', default=OUT)
    a = ap.parse_args()
    ecus, skipped = [], []
    with zipfile.ZipFile(a.ddt) as z:
        gone = sorted(set(listed()) - set(z.namelist()))
        if gone:
            sys.exit('not in %s: %s' % (a.ddt, ', '.join(gone)))
        for n in listed():
            e, why = ecu_of(n, json.loads(z.read(n)))
            if e:
                ecus.append(e)
            else:
                skipped.append('%s (%s)' % (n, why))
    ecus.sort(key=lambda e: (e['tx'], e['f']))
    doc = {'v': 1, 'src': 'ddt2000 x84', 'ecus': ecus}
    raw = json.dumps(doc, ensure_ascii=False, separators=(',', ':'), sort_keys=True).encode('utf-8')
    os.makedirs(os.path.dirname(a.out), exist_ok=True)
    # mtime 0: the same input gives the same bytes
    with open(a.out, 'wb') as f:
        with gzip.GzipFile(filename='x84.json', mode='wb', fileobj=f, compresslevel=9, mtime=0) as g:
            g.write(raw)
    nreq = sum(len(e['req']) for e in ecus)
    print('%s: %d ECU files, %d read requests, %d kB json, %d kB gz' % (
        os.path.relpath(a.out, ROOT), len(ecus), nreq, len(raw) // 1024, os.path.getsize(a.out) // 1024))
    for s in skipped:
        print('  skipped', s)


if __name__ == '__main__':
    main()
