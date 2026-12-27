/**
 * Work with one ECU: run database services, read values, faults and execute commands.
 * Ported from pyren3 (mod_ecu_service, mod_ecu_mnemonic, mod_ecu_default, mod_ecu_command).
 */
import type { Command, DataRef, EcuDef, Fault, Mnemonic, Service } from '../db/ecuDef.ts';
import { evalFormula, mnemonicHex, type ValueSource } from '../db/values.ts';
import { BoardRefused } from './boardLink.ts';
import { FLAGS_OF, UNIQUE } from './flags.ts';
import { isPositive, negativeText, NotKept, Stopped, type Copy, type DiagLink, type WriteLink } from './link.ts';
import { commandAllowed, WRITES_OFF } from './release.ts';
import { dtcRequest, faultRecords, type FaultRecord } from './scan.ts';

export interface FaultHit {
  /** Key of the entry: DTC + status (STD_A), DTC + type (STD_B/UDS) or the code (FAILFLAG). */
  key: string;
  fault: Fault;
  /** Failure type text ("open circuit"), may be empty. Read from the fault each time: it follows the language. */
  readonly interpretation: string;
  present: boolean;
  /** The ECU keeps it in memory. */
  stored: boolean;
  /** UDS status byte, when there is one; the ECU's own for a fault shown by its bare record. */
  statusByte: string;
  /** The fault's help lines; with [ownHelps], only those of this failure type. Follows the language too. */
  readonly helps: string[];
  ownHelps: boolean;
  /** The database has this code. */
  inBase: boolean;
  /** What the host knows of it ("this is not a fault: ..."), '' nothing. */
  note: string;
}

export interface FaultList {
  hits: FaultHit[];
  /** What was not read, '' everything was. */
  warning: string;
  /** The flags not asked for: their reply holds the key's secrets, which the host refuses to read. */
  withheld: string[];
  /** Codes of the list that repeat a flag's row ([repeats]), with their status: `9500 4E`. */
  same: string[];
}

/**
 * Whether the code [h] of the list `codes` tells a fault the flags already show. A code there now with
 * its flags only stored is another fault, and stays.
 */
function repeats(h: FaultHit, codes: string[], flags: FaultHit[]): boolean {
  const of = codes.every((c) => c === '9500') ? UNIQUE : (FLAGS_OF[h.fault.code] ?? []);
  return flags.some((f) => of.includes(f.fault.code) && (f.present || !h.present));
}

/** What the host says of one record of a "read faults" answer (`MODiag.codes`, in the answer's order). */
export interface CodeInfo {
  code: string;
  /** Its name, '' when the host has none either. */
  name: string;
  /** The status' failure type in words, '' none. */
  kind: string;
  note: string;
}

/** The host's refusal of a read whose reply holds the key's secrets (Companion's KeySecrets). */
const KEY_SECRET = 'key_secret';

/**
 * What a block's row in a list says of [l]: the different codes on its page, and how many of them are there
 * now and a fault as they stand. '?': nothing found, but not everything was read.
 */
export function faultCount(l: FaultList): { dtc: string; dtcNow: number } {
  const codes = (h: FaultHit[]) => new Set(h.map((x) => x.fault.code)).size;
  return { dtc: l.hits.length === 0 && l.warning ? '?' : String(codes(l.hits)), dtcNow: codes(l.hits.filter((x) => x.present && !x.note)) };
}

const CUT = 'Відповідь блока неповна: частини кодів тут немає.';

export type ParamType = 'HEX' | 'DEC' | 'ASCII' | 'VIN';

export interface CommandPlan {
  command: Command;
  scenario: string;
  services: { id: string; request: string; params: number }[];
  /** A value has to be typed in by the user. */
  needsTyped: boolean;
  /** Required size of the typed value in bytes, 0 = any. */
  size: number;
  /** For "write data by id": the data id and its current content. */
  dataId: string;
  data: string;
  /** Mnemonic the input value is packed into. */
  mnemo: string;
}

export interface CommandResult {
  ok: boolean;
  /** The ECU was still at it when the asking ended: neither done nor refused. */
  running: boolean;
  steps: Step[];
  /** Requests that did not leave: a write before them failed, or it was stopped. */
  left: string[];
  /** Back was pressed. */
  stopped: boolean;
}

/**
 * How one request ended. `refused`: nothing was done by it (the block's `7F`, or the board kept it). `unknown`: it
 * went, and whether the block did it is not known (silence, `78`, the link lost): only reading back tells.
 */
export type StepEnd = 'ok' | 'running' | 'refused' | 'unknown';
export interface Step {
  request: string;
  response: string;
  status: string;
  ok: boolean;
  end: StepEnd;
  /** Why it ended so, when it was not the block's answer. */
  why: string;
}

/** Of an answer to `req` that is not the wanted one. */
export const endOf = (rsp: string): StepEnd => (/^7F..(?!78)/.test(rsp) ? 'refused' : 'unknown');
/** Of an error thrown instead of an answer. */
export const endOfError = (e: unknown): StepEnd => ((e instanceof BoardRefused && !e.maybeSent) || e instanceof Stopped ? 'refused' : 'unknown');

const UDS_STATUS_BITS = [
  'warningIndicatorRequested',
  'testNotCompletedThisOperationCycle',
  'testFailedSinceLastClear',
  'testNotCompletedSinceLastClear',
  'confirmedDTC',
  'pendingDTC',
  'testFailedThisOperationCycle',
  'testFailed',
];

/** Bits of the UDS DTC status byte that are set, most significant first. */
export function udsStatusBits(statusByte: string): string[] {
  const v = parseInt(statusByte, 16);
  return Number.isNaN(v) ? [] : UDS_STATUS_BITS.filter((_, i) => v & (0x80 >> i));
}

/** `service`'s request with `param` at the place the base gives it: not always the end (`3B0D` + value + `FFFF`). */
export function requestWith(service: Pick<Service, 'startReq' | 'params'>, param: string): string {
  if (service.params.length === 0) return service.startReq;
  const pos = ((parseInt(service.params[0].pos, 10) || 1) - 1) * 2;
  return service.startReq.slice(0, pos) + param + service.startReq.slice(pos);
}

/** VIN as hex followed by the Renault CRC (pyren's hex_VIN_plus_CRC). */
export function vinWithCrc(vin: string): string {
  let hex = '';
  let crc = 0xffff;
  for (const c of vin.toUpperCase()) {
    let b = c.charCodeAt(0);
    hex += b.toString(16).toUpperCase().padStart(2, '0');
    for (let i = 0; i < 8; i++) {
      crc = (crc ^ b) & 1 ? (crc >> 1) ^ 0x8408 : crc >> 1;
      b >>= 1;
    }
  }
  crc ^= 0xffff;
  const swapped = ((crc & 0xff) << 8) | ((crc >> 8) & 0xff);
  return hex + swapped.toString(16).toUpperCase().padStart(4, '0');
}

/** Convert what the user typed into the hex parameter of a service. Throws with a readable message. */
export const VIN_RULE = /^[A-HJ-NPR-Z0-9]{17}$/;
export const VIN_WRONG = 'VIN — це 17 знаків без I, O, Q';
export function encodeParam(text: string, type: ParamType, size: number): string {
  const v = text.trim().toUpperCase();
  let hex = '';
  if (type === 'HEX') {
    if (!/^([0-9A-F]{2})+$/.test(v)) throw new Error('потрібні шістнадцяткові байти, напр. 0A1B');
    if (size > 0 && v.length !== size * 2) throw new Error(`потрібно рівно ${size} байт(ів)`);
    return v;
  }
  if (type === 'VIN') {
    if (!VIN_RULE.test(v)) throw new Error(VIN_WRONG);
    if (size > 0 && size !== 19) throw new Error(`потрібно рівно ${size} байт(ів), а VIN з контрольною сумою має 19`);
    return vinWithCrc(v);
  }
  if (type === 'DEC') {
    if (!/^\d+$/.test(v)) throw new Error('потрібне ціле число');
    hex = BigInt(v).toString(16).toUpperCase();
    if (hex.length % 2) hex = `0${hex}`;
  } else {
    if (/[^\x20-\x7e]/.test(v)) throw new Error('лише латинські знаки');
    if (size > 0 && v.length !== size) throw new Error(`потрібно рівно ${size} знаків`);
    hex = [...v].map((c) => c.charCodeAt(0).toString(16).toUpperCase().padStart(2, '0')).join('');
  }
  if (size > 0 && hex.length > size * 2) throw new Error('значення задовге');
  return size > 0 ? hex.padStart(size * 2, '0') : hex;
}

/** Put a value into the bits of a mnemonic inside the current data of a data id (pyren's packData). */
export function packData(def: EcuDef, mnemo: string, dataId: string, data: string, value: string): string {
  const loc = def.dataIds[dataId]?.locations[mnemo];
  const m = def.mnemonics[mnemo];
  if (!loc || !m) return value;
  const sb = (parseInt(loc.startByte, 10) || 1) - 1;
  const sbit = parseInt(loc.startBit, 10) || 0;
  const bytes = Math.floor((m.bits + sbit - 1) / 8) + 1;
  const lshift = BigInt(((bytes + 1) * 8 - (m.bits + sbit)) % 8);
  if (!/^[0-9A-Fa-f]+$/.test(value)) throw new Error('невірне значення');
  let val = BigInt(`0x${value}`);
  if (m.littleEndian) {
    const hv = val.toString(16).padStart(bytes * 2, '0');
    if (hv.length !== bytes * 2) throw new Error('значення поза діапазоном');
    val = BigInt(`0x${hv.match(/../g)!.reverse().join('')}`);
  }
  const max = (1n << BigInt(m.bits)) - 1n;
  if (val > max) throw new Error('значення поза діапазоном');
  if (data.length < (sb + bytes) * 2) throw new Error('блок повернув закороткі дані');
  const base = BigInt(`0x${data.slice(sb * 2, (sb + bytes) * 2)}`);
  const mask = max << lshift;
  const merged = (base & ~mask) | (val << lshift);
  const out = merged.toString(16).toUpperCase().padStart(bytes * 2, '0').slice(-bytes * 2);
  return data.slice(0, sb * 2) + out + data.slice((sb + bytes) * 2);
}

/** Mnemonic value inside one entry of a "read faults" answer (pyren's get_mnemonicDTC). */
function dtcMnemonicHex(m: Mnemonic | undefined, synthetic: string): string {
  if (!m) return '00';
  const bytes = m.bits > 7 ? Math.floor(m.bits / 8) : 1;
  const sb = m.startByte - 1;
  if ((sb + bytes) * 2 > synthetic.length) return '00';
  const hex = synthetic.slice(sb * 2, (sb + bytes) * 2);
  if (m.bits >= 8) return hex;
  const v = ((parseInt(hex, 16) << m.startBit) >> (8 - m.bits)) & (2 ** m.bits - 1);
  return v.toString(16);
}

/** `30 xx 11 ..` after a `30 xx 20 ..` that may have started: the block is not left with its test running. */
export const endsTest = (req: string, steps: Step[]): boolean =>
  /^30..11/i.test(req) && steps.some((s) => s.end !== 'refused' && /^30..(?!11)/i.test(s.request) && s.request.slice(0, 4) === req.slice(0, 4) && (req.length === 6 || s.request.slice(6) === req.slice(6)));

export class EcuSession {
  readonly def: EcuDef;
  readonly link: DiagLink;
  /** DTC being looked at; used by services that take the DTC as a parameter. */
  curDtc = '000000';
  /** The host's word on the records of a "read faults" answer. */
  codeInfo: (rsp: string) => CodeInfo[] = () => [];
  /** The list of codes of an ECU the database reads by flags only (`17FF00`), '' none. */
  extraRequest = '';

  /** The block open on `link` now is this session's for good: opening another one never redirects it. */
  constructor(def: EcuDef, link: DiagLink) {
    this.def = def;
    this.link = link.pin();
  }

  /** Run a database service, including its "repeat while in progress" loop. */
  async execService(
    service: Service,
    param = '',
    cache = false,
    statuses: Record<string, string> = {},
    onReply?: (req: string, rsp: string, status: string) => void,
    as = '',
    by: Pick<WriteLink, 'request'> = this.link,
    anyway = false,
  ): Promise<{ response: string; status: string; last: string; done: boolean; running: boolean }> {
    if (service.params[0]?.type === 'DTC') param = this.curDtc;
    const cmd = as || requestWith(service, param);
    const delay = (next: string) => (next.length > 1 ? parseInt(next, 10) || 0 : parseInt(service.delay, 10) || 0);
    let status = '';
    const note = (req: string, rsp: string) => {
      const r = service.responses[rsp];
      if (r && statuses[r.status]) status = statuses[r.status];
      onReply?.(req, rsp, status);
    };
    // How it ended: a service that is asked again while in progress says so by its last answer
    // (pyren's status 2, finished; 0, 3 and 7 are "impossible"); another by a positive one.
    const end = (last: string) => {
      const r = service.responses[last];
      const done = isPositive(service.startReq, last) && (r ? r.status === '' || r.status === '2' : service.startRepeat.length === 0);
      return { response: first, status, last, done, running: false };
    };

    const first = await by.request(cmd, { cache, delayMs: delay(service.startNextDelay), anyway });
    if (service.simpleRsp && first.startsWith(service.simpleRsp)) {
      onReply?.(cmd, first, status);
      return { response: first, status, last: first, done: true, running: false };
    }
    note(cmd, first);
    if (!first || !service.startRepeat.some((p) => first.startsWith(p)) || !service.repeatReq) {
      return end(first);
    }
    let rsp = first;
    for (let i = 0; i < 100; i++) {
      rsp = await by.request(service.repeatReq, { cache, delayMs: delay(service.repeatNextDelay) });
      note(service.repeatReq, rsp);
      if (!rsp || !service.repeatRepeat.some((p) => rsp.startsWith(p))) return end(rsp);
    }
    // pyren gives up after 100 repeats as well: the ECU still says "in progress"
    return { ...end(rsp), running: true };
  }

  /** A mnemonic without its own service is read by the "12 <DTC>" service of the current fault. */
  private resolve(m: Mnemonic): Mnemonic {
    if (m.serviceIds.length > 0 || this.curDtc === '000000') return m;
    for (const s of Object.values(this.def.services)) {
      if (!s.startReq.startsWith('12') || !s.startReq.endsWith(this.curDtc.slice(0, 4))) continue;
      const loc = Object.values(s.responses)[0]?.locations[m.name];
      if (!loc) continue;
      return {
        ...m,
        startByte: parseInt(loc.startByte, 10) || 1,
        startBit: parseInt(loc.startBit, 10) || 0,
        request: s.startReq,
        positive: s.simpleRsp,
      };
    }
    return m;
  }

  /** The requests the host refused for the key's secrets. */
  private readonly secret = new Set<string>();

  private async mnemonic(name: string): Promise<string | null> {
    try {
      return await this.readMnemonic(name);
    } catch (e) {
      // One read the host never lets out must not take the rest of the page with it.
      if (!(e instanceof BoardRefused && e.code === KEY_SECRET)) throw e;
      this.secret.add(name);
      return null;
    }
  }

  private async readMnemonic(name: string): Promise<string | null> {
    const base = this.def.mnemonics[name];
    if (!base) return null;
    const m = this.resolve(base);
    let rsp = '';
    if (m.serviceIds.length > 0) {
      for (const sid of m.serviceIds) {
        const s = this.def.services[sid];
        if (s) rsp = (await this.execService(s, '', true)).response;
      }
    } else if (m.request) {
      rsp = await this.link.request(m.request, { cache: true, delayMs: parseInt(m.delay, 10) || 0 });
    }
    if (!rsp || (m.positive && !rsp.startsWith(m.positive.toUpperCase()))) return null;
    return mnemonicHex(m, rsp);
  }

  /** Mnemonic value from the freeze frame of the current fault (pyren's get_SnapShotMnemonic). */
  private async snapshotMnemonic(m: Mnemonic): Promise<string | null> {
    const ids = this.def.dataIds;
    const svc = Object.values(this.def.services).find(
      (s) => (s.params.length > 1 && s.params[1].type === 'Snapshot') || (s.params.length <= 1 && s.startReq.startsWith('1904')),
    );
    if (!svc) return null;
    const rsp = (await this.execService(svc, '', true)).response;
    if (!rsp || !rsp.startsWith(svc.simpleRsp) || rsp.length / 2 <= 8) return null;
    const count = parseInt(rsp.slice(14, 16), 16);
    const body = rsp.slice(16);
    const found: Record<string, string> = {};
    let pos = 0;
    for (let i = 0; i < count && pos + 4 <= body.length; i++) {
      const id = body.slice(pos, pos + 4);
      pos += 4;
      if (!ids[id]) {
        // Unknown data id: its length is unknown, so look for the next known id.
        let next = -1;
        for (let p = pos + 2; p + 4 <= body.length; p += 2) {
          if (body[p] === '2' && ids[body.slice(p, p + 4)]) {
            next = p;
            break;
          }
        }
        if (next < 0) break;
        pos = next;
        continue;
      }
      const len = Math.floor(ids[id].bits / 8) * 2;
      found[id] = body.slice(pos, pos + len);
      pos += len;
    }
    let dataId = '';
    for (const d of Object.values(ids)) if (d.locations[m.name]) dataId = d.id;
    if (!dataId || found[dataId] === undefined) return null;
    const loc = ids[dataId].locations[m.name];
    return mnemonicHex(
      { ...m, startByte: parseInt(loc.startByte, 10) || 1, startBit: parseInt(loc.startBit, 10) || 0 },
      found[dataId],
    );
  }

  private mnemosOf(refs: DataRef[]): string[] {
    const out = new Set<string>();
    for (const r of refs) {
      const item =
        r.type === 'Parameter'
          ? this.def.parameters[r.name]
          : r.type === 'State'
            ? this.def.states[r.name]
            : r.type === 'Identification'
              ? this.def.identifications[r.name]
              : undefined;
      for (const n of item?.mnemos ?? []) out.add(n);
    }
    return [...out];
  }

  /**
   * Ask the ECU for everything these entries need and return the values.
   * `memorised` reads UDS values from the freeze frame of the current fault instead of live data.
   */
  async read(refs: DataRef[], opts: { memorised?: boolean; fresh?: boolean } = {}): Promise<ValueSource> {
    if (opts.fresh !== false) this.link.clearCache();
    const values = new Map<string, string | null>();
    const snapshot = opts.memorised && Object.keys(this.def.dataIds).length > 0;
    for (const name of this.mnemosOf(refs)) {
      const m = this.def.mnemonics[name];
      const v = snapshot && m?.request.startsWith('22') ? await this.snapshotMnemonic(m) : await this.mnemonic(name);
      values.set(name, v);
    }
    return (name) => values.get(name) ?? null;
  }

  /** Names of the mask states that are active; entries with another mask are not for this car. */
  async activeMasks(): Promise<Set<string> | null> {
    const masks = Object.values(this.def.states).filter((s) => s.name.startsWith('MAS'));
    if (masks.length === 0) return null;
    const src = await this.read(
      masks.map((s) => ({ name: s.name, type: 'State' })),
      { fresh: false },
    );
    const on = new Set<string>();
    for (const s of masks) {
      const v = evalFormula(this.def, s.computation, s.mnemos, src);
      if (typeof v === 'number' && v !== 0) on.add(s.name);
    }
    return on;
  }

  // --- faults ---------------------------------------------------------------------------

  private hit(fault: Fault, key: string, statusByte: string, src: ValueSource, strict: boolean): FaultHit | null {
    const f = (c: string, mn: string[]) => (c ? evalFormula(this.def, c, mn, src) : null);
    if (f(fault.computation, fault.mnemos) === 0) return null;
    let status: number | string | null = 2;
    if (fault.infoPeriod) status = f(fault.infoPeriod, fault.infoPeriodMnemos);
    else if (strict) return null;
    if (status === 0) return null;
    const comp = f(fault.infoComp, fault.infoCompMnemos);
    return {
      key,
      fault,
      present: status === 1,
      stored: status !== 1,
      inBase: true,
      note: '',
      statusByte,
      ownHelps: false,
      get interpretation() {
        return comp === null ? '' : (fault.values[String(comp)] ?? '');
      },
      get helps() {
        return this.ownHelps ? fault.helps.filter((l) => l.split(':')[0] === this.interpretation) : fault.helps;
      },
    };
  }

  /** A record the database has no fault for, or none its formulas take: shown as the ECU gave it. */
  private bare(r: FaultRecord, info: CodeInfo | undefined, known: Fault | undefined, uds: boolean): FaultHit {
    const st = parseInt(r.status, 16);
    return {
      key: r.code + (uds ? r.type : r.status),
      fault: known ?? {
        name: r.code, agcdRef: '', codeMR: '', mask: '', label: info?.name ?? '', helps: [], code: r.code,
        current: [], memorised: [], values: {}, computation: '', mnemos: [],
        infoComp: '', infoCompMnemos: [], infoPeriod: '', infoPeriodMnemos: [],
      },
      interpretation: info?.kind ?? '',
      present: (st & (uds ? 0x01 : 0x20)) !== 0,
      stored: (st & (uds ? 0x08 : 0x40)) !== 0,
      statusByte: r.status,
      helps: known?.helps ?? [],
      ownHelps: false,
      inBase: known !== undefined,
      note: info?.note ?? '',
    };
  }

  /** Every record of a "read faults" answer, in the ECU's order; throws when the answer is not a list of codes. */
  private listed(type: string, rsp: string): { hits: FaultHit[]; whole: boolean } {
    const got = faultRecords(type, rsp);
    if (!got) {
      throw new Error(!rsp ? 'блок не відповів на запит кодів' : rsp.startsWith('7F') ? `блок не віддав коди: ${negativeText(rsp)}` : `відповідь блока не розібрано: ${rsp}`);
    }
    const uds = type !== 'STD_A';
    const infos = this.codeInfo(rsp);
    const hits = got.records.map((r, i) => {
      const synthetic = uds ? `5902FF${r.code}${r.type}${r.status}` : `5701${r.code}${r.status}`;
      const src: ValueSource = (n) => dtcMnemonicHex(this.def.mnemonics[n], synthetic);
      // Several faults of one code: the one whose formula takes this status; the last wins, as in pyren.
      for (const fault of [...(this.def.variants[r.code] ?? [])].reverse()) {
        const h = this.hit(fault, r.code + (uds ? r.type : r.status), uds ? r.status : '', src, false);
        if (!h) continue;
        if (uds && h.interpretation) h.ownHelps = true;
        h.note = infos[i]?.note ?? '';
        return h;
      }
      return this.bare(r, infos[i], this.def.faults[r.code], uds);
    });
    return { hits, whole: got.whole };
  }

  /**
   * Every fault the ECU gives. Throws when it gave no list: an empty list means the ECU said there is
   * nothing. `warning`: a part was not read.
   */
  async readFaults(): Promise<FaultList> {
    const type = this.def.info.stdType;
    this.link.clearCache();
    const out: FaultHit[] = [];

    if (type === 'FAILFLAG') {
      const faults = Object.values(this.def.faults).sort((a, b) => a.code.localeCompare(b.code));
      const values = new Map<string, string | null>();
      for (const fault of faults) {
        for (const n of new Set([...fault.mnemos, ...fault.infoPeriodMnemos, ...fault.infoCompMnemos])) {
          if (!values.has(n)) values.set(n, await this.mnemonic(n));
        }
        // A flag that cannot be read is not a fault, as in pyren; it is told in the warning.
        const h = this.hit(fault, fault.code, '', (n) => values.get(n) ?? '00', true);
        if (h) out.push(h);
      }
      const unread = [...values].filter(([n, v]) => v === null && !this.secret.has(n)).length;
      const withheld = faults.filter((f) => [...f.mnemos, ...f.infoPeriodMnemos].some((n) => this.secret.has(n))).map((f) => f.code);
      const warnings = unread ? [`Не прочитано ознак несправностей: ${unread} із ${values.size}.`] : [];
      const same: string[] = [];
      let listed = false;
      if (this.extraRequest) {
        const rsp = await this.link.slow(() => this.link.request(this.extraRequest, { cache: false }));
        try {
          const l = this.listed('STD_A', rsp);
          const codes = l.hits.map((h) => h.fault.code);
          const flags = [...out];
          for (const h of l.hits) {
            if (repeats(h, codes, flags)) same.push(`${h.fault.code} ${h.statusByte}`);
            else out.push(h);
          }
          listed = true;
          if (!l.whole) warnings.push(CUT);
        } catch (e) {
          warnings.push(`Список кодів не прочитано: ${(e as Error).message}.`);
        }
      }
      if (!listed && [...values.values()].every((v) => v === null)) throw new Error('блок не віддав жодної ознаки несправностей');
      return { hits: out, warning: warnings.join(' '), withheld, same };
    }

    const m = this.def.mnemonics[this.def.dtcMnemo];
    let rsp = '';
    await this.link.slow(async () => {
      const services = (m?.serviceIds ?? []).map((sid) => this.def.services[sid]).filter((s) => s !== undefined);
      for (const s of services) rsp = (await this.execService(s, '', false)).response;
      if (services.length === 0) rsp = await this.link.request(dtcRequest(type), { cache: false });
    });
    const l = this.listed(type, rsp);
    return { hits: l.hits, warning: l.whole ? '' : CUT, withheld: [], same: [] };
  }

  // --- commands -------------------------------------------------------------------------

  /** What executing a command involves; reads the current data when it is a "write by id". */
  async planCommand(command: Command): Promise<CommandPlan> {
    const plan: CommandPlan = {
      command,
      scenario: command.scenario,
      services: [],
      needsTyped: false,
      size: 0,
      dataId: '',
      data: '',
      mnemo: '',
    };
    let params = 0;
    for (const sid of command.serviceIds) {
      const s = this.def.services[sid];
      if (!s) continue;
      plan.services.push({ id: sid, request: s.startReq, params: s.params.length });
      if (s.params.length === 0) continue;
      params += s.params.length;
      if (s.params.length === 1) plan.size = parseInt(s.params[0].size, 10) || 0;
      const id = s.startReq.toUpperCase().startsWith('2E') ? s.startReq.slice(2).toUpperCase() : '';
      if (id && this.def.dataIds[id] && !plan.scenario) {
        const rsp = await this.link.request(`22${id}`, { cache: false });
        const len = Math.floor(this.def.dataIds[id].bits / 4);
        if (rsp.startsWith(`62${id}`) && rsp.length - 6 >= len) {
          plan.dataId = id;
          plan.data = rsp.slice(6, 6 + len);
        }
      }
    }
    const hasInputs = Object.keys(command.inputs).length > 0;
    plan.needsTyped = params - (hasInputs ? 1 : 0) !== 0 && !hasInputs;
    for (const r of command.datarefs) {
      const item =
        r.type === 'State'
          ? this.def.states[r.name]
          : r.type === 'Parameter'
            ? this.def.parameters[r.name]
            : r.type === 'Identification'
              ? this.def.identifications[r.name]
              : undefined;
      if (item?.mnemos[0]) plan.mnemo = item.mnemos[0];
    }
    return plan;
  }

  /** Final hex parameter for a chosen input-list value: packed into the current data when needed. */
  inputParam(plan: CommandPlan, input: string): string {
    if (!plan.dataId && plan.mnemo && input && plan.services.some((s) => s.params === 1 && this.def.dataIds[/^2E(.{4})$/i.exec(s.request)?.[1].toUpperCase() ?? ''])) {
      throw new Error('Запис не зроблено: блок не віддав теперішніх даних, у які кладеться значення.');
    }
    if (plan.dataId && plan.mnemo && this.def.mnemonics[plan.mnemo] && input) {
      return packData(this.def, plan.mnemo, plan.dataId, plan.data, input);
    }
    return input;
  }

  /** Requests that will be sent, for the confirmation dialog. */
  preview(plan: CommandPlan, param: string): string[] {
    return plan.services.map((s) => (s.params === 1 ? requestWith(this.def.services[s.id], param) : s.request));
  }

  /**
   * `copy`: what is kept before it goes. `reqs`: the requests as [preview] gave them, or with the block's own bytes in
   * them (keepRest). A write not taken ends the command; what was done is always told, whatever broke it off.
   */
  async execCommand(plan: CommandPlan, param: string, copy: Copy, onReply?: (req: string, rsp: string, status: string) => void, reqs = this.preview(plan, param)): Promise<CommandResult> {
    if (!commandAllowed(this.def, plan.command.name)) throw new NotKept(WRITES_OFF);
    if (plan.scenario) throw new Error('це сценарій, він ще не підтримується');
    if (plan.services.length === 0) throw new Error('у команди немає запитів');
    if (plan.services.some((s) => s.params > 1)) throw new Error('команда з кількома параметрами в одному запиті не підтримується: нічого не надіслано');
    const steps: Step[] = [];
    const left: string[] = [];
    let stopped = false;
    /** Nothing more goes but what ends a test already started. */
    let halted = false;
    await this.link.modify(copy, (to) => this.link.slow(async () => {
      for (const [i, ps] of plan.services.entries()) {
        const s = this.def.services[ps.id];
        const request = reqs[i];
        const ends = endsTest(request, steps);
        if (halted && !ends) {
          left.push(request);
          continue;
        }
        let answered = '';
        try {
          const r = await this.execService(s, ps.params === 1 ? param : '', false, plan.command.statuses, (q, a, st) => {
            answered = a;
            onReply?.(q, a, st);
          }, request, to, ends);
          const ok = r.done || (this.link.demo && !r.response);
          steps.push({ request, response: r.last, status: r.status, ok, end: ok ? 'ok' : r.running ? 'running' : endOf(r.last), why: '' });
          if (!ok && /^(3B|2E)/i.test(request)) halted = true;
        } catch (e) {
          if (e instanceof NotKept) throw e;
          halted = true;
          if (e instanceof Stopped) {
            stopped = true;
            if (answered) steps.push({ request, response: answered, status: '', ok: false, end: 'running', why: 'зупинено: результату не чекали' });
            else left.push(request);
          } else steps.push({ request, response: answered, status: '', ok: false, end: answered ? 'unknown' : endOfError(e), why: e instanceof Error ? e.message : String(e) });
        }
      }
    }));
    this.link.clearCache();
    return { ok: left.length === 0 && steps.every((s) => s.ok), running: steps.some((s) => s.end === 'running'), steps, left, stopped };
  }

  /** Every read request of the ECU with its answer, as pyren's dump: "request:response" lines. */
  async dump(onProgress?: (done: number, total: number) => void): Promise<string> {
    const reqs = new Set<string>();
    for (const s of Object.values(this.def.services)) {
      const r = s.startReq.toUpperCase();
      if (s.params.length === 0 && (/^2[12]/.test(r) || r.startsWith('17') || r.startsWith('1902'))) reqs.add(r);
    }
    const lines: string[] = [];
    let i = 0;
    for (const r of reqs) {
      const rsp = await this.link.request(r, { cache: false });
      if (rsp && !rsp.startsWith('7F')) lines.push(`${r}:${rsp}`);
      onProgress?.(++i, reqs.size);
    }
    return lines.join('\n');
  }
}

/** Parse "request:response" lines of a dump. */
export function parseDump(text: string): Record<string, string> {
  const out: Record<string, string> = {};
  for (const line of text.split(/\r?\n/)) {
    const i = line.indexOf(':');
    if (i > 0) out[line.slice(0, i).trim().toUpperCase()] = line.slice(i + 1).replace(/\s/g, '').toUpperCase();
  }
  return out;
}

/** Tell a DemoLink how long answers should be, from the ECU definition. */
export function demoShape(def: EcuDef): (req: string) => { positive: string; bytes: number } | null {
  const byReq = new Map<string, { positive: string; bytes: number }>();
  for (const m of Object.values(def.mnemonics)) {
    if (!m.request) continue;
    const need = m.startByte - 1 + Math.floor((m.bits + m.startBit - 1) / 8) + 1;
    const cur = byReq.get(m.request.toUpperCase());
    byReq.set(m.request.toUpperCase(), { positive: m.positive.toUpperCase(), bytes: Math.max(need, cur?.bytes ?? 0) });
  }
  return (req) => byReq.get(req) ?? null;
}
