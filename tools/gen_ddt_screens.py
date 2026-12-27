#!/usr/bin/env python3
"""DDT2000's screens of the X84 blocks for «Діагностика» (#661, docs/design/pyren-parity.md).

Reads the files `tools/ddt_files.txt` names from the whole base (`../ddt-db/ecu.zip`: the block's
JSON and its `.layout`) and writes `android/app/src/main/assets/renscan/ddt.rsdb`, a pack as
renscan.rsdb (android/renscan/src/db/pack.ts): an entry `index` and one per file. CAN files only.

    index = [{"f": file, "name", "fn", "tx", "rx", "ids": [[diagversion, supplier, soft, version], ...]}]
    file  = {"req": {name: {"b": hex, "m": 1 sent by hand only, "s": [ITEM], "r": [ITEM]}},
             "data": {name: DATA as gen_ddt_subset.py, and "c": comment},
             "scr": [{"n": name, "c": category, "pre": [request], "l": [ELEMENT]}]}
    ITEM  = [data name, firstbyte, bitoffset, 1 little-endian]
    ELEMENT = ["t", text] | ["d", data, request] | ["i", data, request]
              | ["b", text, [[request, delay ms], ...], message]

The elements are in reading order: DDT places them on a sheet, the page lists them. Nothing is
left out: writes, routines and sessions are the page's to warn of and the board's to refuse.
Stdlib only; the same base gives the same bytes. Run again only when the base or the list changes.

    py -3 tools/gen_ddt_screens.py [../ddt-db/ecu.zip] [--out PATH]
"""
import argparse
import gzip
import json
import os
import re
import struct
import sys
import zipfile

from gen_ddt_subset import ROOT, data_def, listed

OUT = os.path.join(ROOT, 'android', 'app', 'src', 'main', 'assets', 'renscan', 'ddt.rsdb')
HEX = re.compile(r'^([0-9A-F]{2})+$')
ROW = 150   # twips: elements this near in height are one row


def pack_json(x):
    raw = json.dumps(x, ensure_ascii=False, separators=(',', ':'), sort_keys=True).encode('utf-8')
    return gzip.compress(raw, 9, mtime=0)


def items(src, file_le, data):
    out = []
    for name, it in (src or {}).items():
        if name in data and 'firstbyte' in it:
            le = it.get('endian', 'Little' if file_le else 'Big') == 'Little'
            out.append([name, int(it['firstbyte']), int(it.get('bitoffset', 0)), 1 if le else 0])
    return sorted(out, key=lambda i: (i[1], i[2], i[0]))


def elements(s, req):
    out = []
    for x in s.get('labels') or []:
        if (x.get('text') or '').strip():
            out.append((x['bbox'], ['t', x['text'].strip()]))
    for k, src in (('d', 'displays'), ('i', 'inputs')):
        for x in s.get(src) or []:
            if x.get('request') in req:
                out.append((x['rect'], [k, x.get('text') or '', x['request']]))
    for x in s.get('buttons') or []:
        send = [[p['RequestName'], int(p.get('Delay') or 0)] for p in x.get('send') or [] if p['RequestName'] in req]
        if send:
            msg = '\n'.join(m.strip() for m in x.get('messages') or [] if m.strip())
            out.append((x['rect'], ['b', (x.get('text') or '').strip(), send, msg]))
    out.sort(key=lambda e: (int(e[0]['top']) // ROW, int(e[0]['left'])))
    return [e for _, e in out]


def file_of(d, layout):
    file_le = d.get('endian', 'Big') == 'Little'
    data = {n: x for n, x in (d.get('data') or {}).items()}
    req, used = {}, set()
    for r in d.get('requests') or []:
        b = (r.get('sentbytes') or '').upper()
        if not HEX.match(b):
            continue
        q = {'b': b, 's': items(r.get('sendbyte_dataitems'), file_le, data), 'r': items(r.get('receivebyte_dataitems'), file_le, data)}
        if r.get('manualsend'):
            q['m'] = 1
        req[r['name']] = q
        used |= {i[0] for i in q['s'] + q['r']}
    defs = {}
    for n in used:
        defs[n] = data_def(data[n])
        c = (data[n].get('comment') or '').strip()
        if c and c != n:
            defs[n]['c'] = c
    cat = {n: c for c, names in (layout.get('categories') or {}).items() for n in names}
    scr = [{'n': n, 'c': cat.get(n, ''), 'pre': [p['RequestName'] for p in s.get('presend') or [] if p['RequestName'] in req],
            'l': elements(s, req)} for n, s in (layout.get('screens') or {}).items()]
    return {'req': req, 'data': defs, 'scr': sorted(scr, key=lambda s: (s['c'], s['n']))}


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('ddt', nargs='?', default=os.path.join(ROOT, '..', 'ddt-db', 'ecu.zip'), help='the DDT base, ecu.zip')
    ap.add_argument('--out', default=OUT)
    a = ap.parse_args()
    index, blobs, skipped, screens = [], {}, [], 0
    with zipfile.ZipFile(a.ddt) as z:
        for n in listed():
            d = json.loads(z.read(n))
            obd = d.get('obd') or {}
            if obd.get('protocol') != 'CAN' or not obd.get('send_id') or not obd.get('recv_id'):
                skipped.append(n)
                continue
            f = os.path.splitext(n)[0]
            index.append({'f': f, 'name': d.get('ecuname') or '', 'fn': obd.get('funcname') or '', 'tx': obd['send_id'].upper(),
                          'rx': obd['recv_id'].upper(),
                          'ids': [[str(i.get(k, '')).upper() for k in ('diagversion', 'supplier', 'soft', 'version')] for i in d.get('autoidents') or []]})
            x = file_of(d, json.loads(z.read(n + '.layout')))
            screens += len(x['scr'])
            blobs[f] = pack_json(x)
    blobs['index'] = pack_json(sorted(index, key=lambda e: (e['tx'], e['f'])))
    at, where = 0, {}
    for n in sorted(blobs):
        where[n] = [at, len(blobs[n])]
        at += len(blobs[n])
    head = pack_json(where)
    with open(a.out, 'wb') as f:
        f.write(b'RSDB0001' + struct.pack('<I', len(head)) + head)
        for n in sorted(blobs):
            f.write(blobs[n])
    print('%s: %d files, %d screens, %d kB' % (os.path.relpath(a.out, ROOT), len(index), screens, os.path.getsize(a.out) // 1024))
    print('  not CAN: %s' % ', '.join(skipped))


if __name__ == '__main__':
    sys.exit(main())
