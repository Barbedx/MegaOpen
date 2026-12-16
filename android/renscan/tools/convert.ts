// Converts an unpacked pyrendata folder into one RenScan database pack.
//
//   node tools/convert.ts <unpacked pyrendata dir> <out.rsdb>
//
// What goes where (pack entry names):
//   index            DbIndex: vehicles, every ECU from Uces.xml, languages
//   veh/TCOM_087     VehicleModel: networks, CAN ids and candidate ECUs of one car model
//   fg/FG0110102     model/screens XML of an ECU, as text
//   sg/SG0110102     optimizer dictionary of an ECU (JSON object key -> XML fragment)
//   lang/RU          text dictionary (JSON object id -> text)
//   scn/<file name>  scenario XML, as text (lower-cased name)
//
// The reading of Uces.xml and TCOM_*.xml follows pyren3's mod_scan_ecus.py.

import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { DOMParser } from '@xmldom/xmldom';
import type { CanNet, DbIndex, EcuInfo, EcuRef, IdCheck, IsoNet, VehicleModel } from '../src/db/types.ts';
import { PACK_MAGIC } from '../src/db/pack.ts';
import { unpickle } from './pickle.mjs';

// Models pyren3 hides from its list.
const SKIPPED_TCOM = new Set(['005', '010', '026', '035', '054', '064', '066', '069', '088', '107', '110', '114']);

/** Decode a text file the way pyren does: BOM, then the XML declaration, then utf-8 or cp1252. */
export function decodeText(buf: Uint8Array): string {
  if (buf[0] === 0xef && buf[1] === 0xbb && buf[2] === 0xbf) return new TextDecoder('utf-8').decode(buf.subarray(3));
  if (buf[0] === 0xff && buf[1] === 0xfe) return new TextDecoder('utf-16le').decode(buf.subarray(2));
  if (buf[0] === 0xfe && buf[1] === 0xff) return new TextDecoder('utf-16be').decode(buf.subarray(2));
  const head = new TextDecoder('latin1').decode(buf.subarray(0, 200));
  const m = /^<\?xml[^>]*encoding\s*=\s*["']([A-Za-z0-9_.:-]+)["']/.exec(head);
  if (m) {
    try {
      return new TextDecoder(m[1]).decode(buf);
    } catch {
      /* unknown label: fall through */
    }
  }
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(buf);
  } catch {
    return new TextDecoder('windows-1252').decode(buf);
  }
}

type El = ReturnType<DOMParser['parseFromString']>['documentElement'] & {};

function parseXml(text: string): NonNullable<El> {
  const doc = new DOMParser({ onError: () => {} }).parseFromString(text, 'text/xml');
  if (!doc.documentElement) throw new Error('empty XML document');
  return doc.documentElement;
}

const els = (parent: { getElementsByTagName(n: string): ArrayLike<unknown> }, tag: string) =>
  Array.from(parent.getElementsByTagName(tag)) as NonNullable<El>[];
const attr = (e: NonNullable<El>, name: string) => (e.getAttribute(name) ?? '').trim();

function ecuRefs(net: NonNullable<El>): EcuRef[] {
  const out: EcuRef[] = [];
  const list = els(net, 'EcuList')[0];
  if (!list) return out;
  for (const kind of els(list, 'EcuKind')) {
    const idf = attr(kind, 'idFamily');
    for (const ref of els(kind, 'EcuRef')) out.push({ name: attr(ref, 'name'), doc: attr(ref, 'doc'), idf });
  }
  return out;
}

/** One TCOM_xxx.xml. Returns null for files without a model name (pyren skips them too). */
export function parseVehicle(text: string, file: string): VehicleModel | null {
  const vh = parseXml(text);
  if (!vh.hasAttribute('defaultText')) return null;
  const can: CanNet[] = [];
  const iso: IsoNet[] = [];
  const connector = els(vh, 'Connector')[0];
  if (connector) {
    for (const net of els(connector, 'CANNetwork')) {
      const ids: CanNet['ids'] = {};
      for (const c of els(net, 'CanId')) {
        // 4-digit ids carry a leading zero: "0745" -> "745".
        const fix = (s: string) => (s.length === 4 ? s.slice(1) : s);
        ids[attr(c, 'targetAddress')] = { tx: fix(attr(c, 'idTx')), rx: fix(attr(c, 'idRx')) };
      }
      const brp = els(net, 'CANNetworkParams')
        .map((p) => attr(p, 'brp'))
        .join('');
      can.push({ canH: attr(net, 'canH'), canL: attr(net, 'canL'), brp, ids, ecus: ecuRefs(net) });
    }
    for (const net of els(connector, 'ISONetwork')) {
      iso.push({ pinK: attr(net, 'pinK'), pinL: attr(net, 'pinL'), ecus: ecuRefs(net) });
    }
  }
  return {
    name: attr(vh, 'defaultText'),
    code: attr(vh, 'vehTypeCode'),
    tcom: Number(attr(vh, 'TCOM')),
    indexTopo: Number(attr(vh, 'indexTopo')),
    file,
    can,
    iso,
  };
}

/** Uces.xml: every ECU with its addressing, session frames and identification checks. */
export function parseUces(text: string): Record<string, EcuInfo> {
  const out: Record<string, EcuInfo> = {};
  const childText = (e: NonNullable<El>, tag: string) => (els(e, tag)[0]?.textContent ?? '').trim();
  for (const ed of els(parseXml(text), 'EcuData')) {
    const name = attr(ed, 'name');
    const info = els(ed, 'ECUInformations')[0];
    const val = (tag: string) => (info ? attr(els(info, tag)[0] ?? ed, 'value') : '');
    const one = (tag: string) => (info ? els(info, tag)[0] : undefined);
    const address = one('Address');
    const frames = one('Frames');
    const frame = (tag: string) => (frames ? els(frames, tag)[0] : undefined);
    const start = frame('StartDiagSession');
    const stop = frame('StopDiagSession');
    const keep = frame('KeepAlive');
    const fastInit = info && one('FastInitAddress') ? val('FastInitAddress') : '';
    const candst = address ? attr(address, 'targetAddress') : '';

    const ids: IdCheck[] = [];
    if (info) {
      for (const idsEl of els(info, 'Ids')) {
        const f = els(idsEl, 'IdFrame')[0];
        const req = f ? attr(f, 'request') : '';
        const rsp = f ? attr(f, 'response') : '';
        const len = f ? attr(f, 'length') : '';
        for (const b of els(idsEl, 'IdByte')) {
          ids.push({ req, rsp, len, rank: attr(b, 'rank'), mask: attr(b, 'mask'), value: attr(b, 'value') });
        }
      }
    }
    const opt = (tag: string) => (info && one(tag) ? val(tag) : '');
    out[name] = {
      name,
      stdType: attr(ed, 'stdType'),
      modelId: childText(ed, 'ModelId') || name,
      optimizerId: childText(ed, 'OptimizerId'),
      dst: candst || fastInit,
      src: address ? attr(address, 'toolAddress') : 'F1',
      fastInit,
      slowInit: opt('SlowInitAddress'),
      errorDelay: opt('ErrorDelay'),
      replyToRequestDelay: opt('ReplyToRequestDelay'),
      commRetry: opt('CommRetry'),
      programmable: opt('Programmable'),
      baudRate: opt('BaudRate'),
      kw1: opt('KW1'),
      kw2: opt('KW2'),
      timings: opt('Timings'),
      protocol: opt('Protocol'),
      canConfig: opt('CANConfig'),
      startDiagReq: start ? attr(start, 'request') : '',
      startDiagRsp: start ? attr(start, 'response') : '',
      stopDiagReq: stop ? attr(stop, 'request') : '',
      stopDiagRsp: stop ? attr(stop, 'response') : '',
      keepAliveReq: keep ? attr(keep, 'request') : '',
      keepAlivePeriod: keep ? attr(keep, 'period') : '',
      ids,
    };
  }
  return out;
}

export class PackWriter {
  private readonly dir: Record<string, [number, number]> = {};
  private offset = 0;
  private readonly tmp: string;
  private readonly fd: number;
  private readonly outPath: string;

  constructor(outPath: string) {
    this.outPath = outPath;
    this.tmp = outPath + '.blobs';
    this.fd = fs.openSync(this.tmp, 'w');
  }

  add(name: string, data: string | Uint8Array): void {
    if (name in this.dir) throw new Error(`duplicate pack entry ${name}`);
    const gz = zlib.gzipSync(typeof data === 'string' ? Buffer.from(data, 'utf8') : data, { level: 9 });
    fs.writeSync(this.fd, gz);
    this.dir[name] = [this.offset, gz.length];
    this.offset += gz.length;
  }

  finish(): { entries: number; bytes: number } {
    fs.closeSync(this.fd);
    const dir = zlib.gzipSync(Buffer.from(JSON.stringify(this.dir), 'utf8'), { level: 9 });
    const head = Buffer.alloc(12);
    head.write(PACK_MAGIC, 0, 'latin1');
    head.writeUInt32LE(dir.length, 8);
    const out = fs.openSync(this.outPath, 'w');
    fs.writeSync(out, head);
    fs.writeSync(out, dir);
    const src = fs.openSync(this.tmp, 'r');
    const buf = Buffer.alloc(4 << 20);
    for (let n; (n = fs.readSync(src, buf, 0, buf.length, null)) > 0; ) fs.writeSync(out, buf, 0, n);
    fs.closeSync(src);
    fs.closeSync(out);
    fs.rmSync(this.tmp);
    return { entries: Object.keys(this.dir).length, bytes: 12 + dir.length + this.offset };
  }
}

const base = (file: string) => file.replace(/\.[^.]+$/, '');

function convert(root: string, outPath: string): void {
  const read = (rel: string) => fs.readFileSync(path.join(root, rel));
  const list = (rel: string) => (fs.existsSync(path.join(root, rel)) ? fs.readdirSync(path.join(root, rel)) : []);
  const pack = new PackWriter(outPath);
  const warn: string[] = [];

  // Vehicles
  const vehicles: DbIndex['vehicles'] = [];
  for (const f of list('Vehicles').sort()) {
    const m = /^TCOM_(\d{3})\.xml$/i.exec(f);
    if (!m || SKIPPED_TCOM.has(m[1])) continue;
    try {
      const v = parseVehicle(decodeText(read(`Vehicles/${f}`)), base(f));
      if (!v) continue;
      pack.add(`veh/${v.file}`, JSON.stringify(v));
      vehicles.push({ name: v.name, code: v.code, tcom: v.tcom, indexTopo: v.indexTopo, file: v.file });
    } catch (e) {
      warn.push(`Vehicles/${f}: ${(e as Error).message}`);
    }
  }
  vehicles.sort((a, b) => a.name.localeCompare(b.name));

  // ECUs
  const ecus = parseUces(decodeText(read('EcuRenault/Uces.xml')));

  // Sessions: FG*.xml as text, SG*.p as JSON
  let fg = 0, sg = 0;
  for (const f of list('EcuRenault/Sessions')) {
    const rel = `EcuRenault/Sessions/${f}`;
    try {
      if (/\.xml$/i.test(f)) {
        pack.add(`fg/${base(f).toUpperCase()}`, decodeText(read(rel)));
        fg++;
      } else if (/\.p$/i.test(f)) {
        const d = unpickle(read(rel)) as Map<string, string>;
        pack.add(`sg/${base(f).toUpperCase()}`, JSON.stringify(Object.fromEntries(d)));
        sg++;
      }
    } catch (e) {
      warn.push(`${rel}: ${(e as Error).message}`);
    }
  }

  // Languages
  const langs: string[] = [];
  for (const f of list('Location')) {
    const m = /^DiagOnCAN_(\w+)\.p$/i.exec(f);
    if (!m) continue;
    try {
      const d = unpickle(read(`Location/${f}`)) as Map<string, string>;
      pack.add(`lang/${m[1].toUpperCase()}`, JSON.stringify(Object.fromEntries(d)));
      langs.push(m[1].toUpperCase());
    } catch (e) {
      warn.push(`Location/${f}: ${(e as Error).message}`);
    }
  }
  langs.sort();

  // Scenarios (including sub-folders such as ecudata/)
  let scn = 0;
  const walk = (rel: string) => {
    for (const e of fs.readdirSync(path.join(root, rel), { withFileTypes: true })) {
      const r = `${rel}/${e.name}`;
      if (e.isDirectory()) walk(r);
      else if (/\.xml$/i.test(e.name)) {
        try {
          pack.add(`scn/${r.slice('EcuRenault/Scenarios/'.length).toLowerCase()}`, decodeText(read(r)));
          scn++;
        } catch (err) {
          warn.push(`${r}: ${(err as Error).message}`);
        }
      }
    }
  };
  if (fs.existsSync(path.join(root, 'EcuRenault/Scenarios'))) walk('EcuRenault/Scenarios');

  // ECUs whose files are missing from the pack are worth knowing about.
  let missing = 0;
  for (const e of Object.values(ecus)) {
    const hasFg = fs.existsSync(path.join(root, 'EcuRenault/Sessions', base(e.modelId) + '.xml'));
    if (!hasFg) missing++;
  }

  const index: DbIndex = { version: 1, source: path.basename(root), vehicles, ecus, langs };
  pack.add('index', JSON.stringify(index));
  const { entries, bytes } = pack.finish();

  console.log({
    vehicles: vehicles.length,
    ecus: Object.keys(ecus).length,
    ecusWithoutModelFile: missing,
    fg, sg, scn,
    langs: langs.length,
    entries,
    sizeMB: +(bytes / 2 ** 20).toFixed(1),
    warnings: warn.length,
  });
  warn.slice(0, 20).forEach((w) => console.log('  ! ' + w));
}

if (process.argv[1] && path.resolve(process.argv[1]) === path.resolve(import.meta.filename)) {
  const [root, out] = process.argv.slice(2);
  if (!root || !out) {
    console.error('usage: node tools/convert.ts <unpacked pyrendata dir> <out.rsdb>');
    process.exit(2);
  }
  convert(root, out);
}
