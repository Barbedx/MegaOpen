/**
 * Finding the ECUs of a car (pyren3's scanAllEcus): every candidate ECU of the model is
 * asked for its identification, one ECU per functional family is kept.
 */
import { ecuMatches } from '../db/identify.ts';
import type { EcuDef } from '../db/ecuDef.ts';
import type { DbIndex, EcuInfo, VehicleModel } from '../db/types.ts';
import { DEFAULT_RX, DEFAULT_TX } from './addr.ts';
import { BoardRefused } from './boardLink.ts';
import { flagData, type FlagData } from './flags.ts';
import type { CanTarget, DiagLink, IsoTarget } from './link.ts';

export interface CarEcu {
  /** ECU name in the database ("10058"). */
  name: string;
  doc: string;
  idf: string;
  bus: 'can' | 'iso';
  dst: string;
  tx: string;
  rx: string;
  brp: string;
  stdType: string;
  /** The different fault codes last read, "?" when they could not be read, "N/A": flags, not read yet. */
  dtc: string;
  /** Of them, those there now; the rest are only stored. */
  dtcNow?: number;
  /** The identification answers the scan matched this ECU by: request -> response. */
  ids?: Record<string, string>;
  /**
   * For a host that reads the faults in the background (MegaOpen Companion's poller): the
   * request (`''`: this ECU has no list of codes) and each code's name ("DF004 text") in `lang`.
   */
  poll?: PollData;
  /** The faults last read in a session with this ECU. */
  faults?: { at: string; list: { code: string; label: string; present: boolean }[] };
}

export interface Car {
  id: string;
  /** Model name and code, e.g. "MEGANE II (X84)". */
  title: string;
  /** Pack entry of the model. */
  file: string;
  can2: boolean;
  scanned: string;
  vin: string;
  /** User's own label. */
  note: string;
  ecus: CarEcu[];
}

/** The part of the ELM link the scanner drives. */
export interface ScanLink extends DiagLink {
  initCan(): Promise<void>;
  openCan(t: CanTarget): Promise<void>;
  initIso(): Promise<void>;
  openIso(t: IsoTarget, forceSlowInit?: boolean): Promise<boolean>;
  closeProtocol(): Promise<void>;
  /** False for ECUs this link cannot talk to at all (the MegaOpen board: K-line, 29-bit, 250k). */
  reaches?(bus: 'can' | 'iso', tx: string, brp?: string): boolean;
}

export interface ScanOptions {
  can2?: boolean;
  slowInit?: boolean;
  onProgress?: (done: number, total: number, found: CarEcu[], current: string) => void;
  cancelled?: () => boolean;
}

interface Candidate {
  info: EcuInfo;
  doc: string;
  idf: string;
  bus: 'can' | 'iso';
  tx: string;
  rx: string;
  brp: string;
}

export const canTarget = (e: CarEcu): CanTarget => ({ dst: e.dst, tx: e.tx, rx: e.rx, brp: e.brp });

export const isoTarget = (info: EcuInfo): IsoTarget => ({
  dst: info.dst,
  protocol: info.protocol,
  fastInit: info.fastInit,
  slowInit: info.slowInit,
});

function candidates(model: VehicleModel, index: DbIndex, can2: boolean): Candidate[] {
  const out: Candidate[] = [];
  const [canH, canL] = can2 ? ['13', '12'] : ['6', '14'];
  for (const net of model.can) {
    if (net.canH !== canH || net.canL !== canL) continue;
    for (const e of net.ecus) {
      const info = index.ecus[e.name];
      if (!info || info.ids.length === 0) continue;
      const tx = net.ids[info.dst]?.tx || DEFAULT_TX[info.dst.toUpperCase()] || '';
      const rx = net.ids[info.dst]?.rx || DEFAULT_RX[info.dst.toUpperCase()] || '';
      if (!tx || !rx) continue;
      out.push({ info, doc: e.doc, idf: e.idf, bus: 'can', tx, rx, brp: net.brp });
    }
  }
  if (!can2) {
    for (const net of model.iso) {
      if (net.pinK !== '7') continue;
      for (const e of net.ecus) {
        const info = index.ecus[e.name];
        if (!info || info.ids.length === 0 || info.dst.length !== 2) continue;
        out.push({ info, doc: e.doc, idf: e.idf, bus: 'iso', tx: '', rx: '', brp: '' });
      }
    }
  }
  const order = (c: Candidate) => (c.bus === 'can' ? 0 : 1);
  return out.sort(
    (a, b) =>
      order(a) - order(b) ||
      Number(a.idf) - Number(b.idf) ||
      a.info.protocol.localeCompare(b.info.protocol) ||
      b.info.ids.length - a.info.ids.length,
  );
}

export interface PollData {
  /** The block's name for a person ("INJECTION"), in `lang`. */
  title: string;
  dtcReq: string;
  lang: string;
  /** Fault code as the ECU gives it (4 hex digits) -> the dealer's number and text. */
  names: Record<string, string>;
  /** The faults of an ECU read by flags (FAILFLAG). */
  flags?: FlagData;
}

/** What a background reader of [def]'s faults needs, with the texts [def] was built with. */
export function pollData(
  def: Pick<EcuDef, 'mnemonics'> & { info: { stdType: string }; faults: EcuDef['faults'] },
  lang: string,
  title = '',
): PollData {
  const names: Record<string, string> = {};
  for (const f of Object.values(def.faults)) {
    if (/^[0-9A-F]{4}$/i.test(f.code)) names[f.code.toUpperCase()] = `${f.codeMR} ${f.label}`.trim();
  }
  const poll: PollData = { title, dtcReq: dtcRequest(def.info.stdType), lang, names };
  if (def.info.stdType === 'FAILFLAG') poll.flags = flagData(def);
  return poll;
}

/** One record of a "read faults" answer: the code (4 hex digits), the UDS failure type ('' for STD_A), the status byte. */
export interface FaultRecord {
  code: string;
  type: string;
  status: string;
}

/**
 * The records of a "read faults" answer: `57 N (code, status)*` (STD_A), `59 02 mask (code, type, status)*`.
 * null: not such an answer (no answer, a refusal, records promised and none there): never "no faults".
 * `whole`: every record the ECU promised is there.
 */
export function faultRecords(stdType: string, rsp: string): { records: FaultRecord[]; whole: boolean } | null {
  const uds = stdType !== 'STD_A';
  const head = uds ? 6 : 4;
  const step = uds ? 8 : 6;
  if (!rsp.startsWith(uds ? '59' : '57') || rsp.length < head) return null;
  const body = rsp.slice(head);
  const want = uds ? Math.ceil(body.length / step) : parseInt(rsp.slice(2, 4), 16);
  const records: FaultRecord[] = [];
  for (let i = 0; i < want && (i + 1) * step <= body.length; i++) {
    const r = body.slice(i * step, (i + 1) * step);
    records.push({ code: r.slice(0, 4), type: uds ? r.slice(4, 6) : '', status: r.slice(-2) });
  }
  if (want > 0 && records.length === 0) return null;
  return { records, whole: records.length === want };
}

/** The different codes in the answer to the standard "read faults" request; '?': not read. */
export function dtcCount(stdType: string, rsp: string): string {
  if (stdType === 'FAILFLAG') return 'N/A';
  const got = faultRecords(stdType, rsp);
  return got ? String(new Set(got.records.map((r) => r.code)).size) : '?';
}

export const dtcRequest = (stdType: string) => (stdType === 'STD_A' ? '17FF00' : stdType === 'FAILFLAG' ? '' : '1902AF');

export async function scanCar(
  model: VehicleModel,
  index: DbIndex,
  link: ScanLink,
  opts: ScanOptions = {},
): Promise<CarEcu[]> {
  const list = candidates(model, index, !!opts.can2);
  const found: CarEcu[] = [];
  /** Answers already obtained from an address in a given session, so each is asked once. */
  const answers = new Map<string, { responses: Map<string, string>; dtc: string }>();
  const deadIso = new Set<string>();
  let bus = '';
  let done = 0;

  for (const c of list) {
    if (opts.cancelled?.()) break;
    opts.onProgress?.(done++, list.length, found, `${c.doc || c.info.name}`);
    if (found.some((f) => f.idf === c.idf)) continue;
    if (link.reaches && !link.reaches(c.bus, c.tx, c.brp)) continue;
    const { info } = c;

    if (c.bus !== bus) {
      if (bus === 'can') await link.closeProtocol();
      if (c.bus === 'can') await link.initCan();
      else await link.initIso();
      bus = c.bus;
    }

    const key = [c.bus, info.dst, c.tx, info.startDiagReq, info.stdType, info.protocol].join('|');
    let got = answers.get(key);
    if (!got) {
      got = { responses: new Map(), dtc: '?' };
      answers.set(key, got);
      let alive = true;
      if (c.bus === 'can') {
        await link.openCan({ dst: info.dst, tx: c.tx, rx: c.rx, brp: c.brp });
      } else {
        const isoKey = `${info.dst}|${info.protocol}`;
        alive = !deadIso.has(isoKey) && (await link.openIso(isoTarget(info), opts.slowInit));
        if (!alive) deadIso.add(isoKey);
      }
      if (alive) {
        let session: string;
        try {
          session = await link.startSession(info.startDiagReq);
        } catch (e) {
          // The MegaOpen board does not know this address: nobody to ask there.
          if (e instanceof BoardRefused && e.code === 'obd_addr') continue;
          throw e;
        }
        // No answer to the session request on CAN: nobody at this address.
        if (c.bus === 'iso' || session || !info.startDiagReq) {
          const first = await link.request(info.ids[0].req, { cache: false });
          if (first && !first.startsWith('7F')) {
            got.responses.set(info.ids[0].req.toUpperCase(), first);
            const dr = dtcRequest(info.stdType);
            got.dtc = dtcCount(info.stdType, dr ? await link.slow(() => link.request(dr, { cache: false })) : '');
          }
        }
      }
    }
    if (got.responses.size === 0) continue;
    // Identification may need more requests than the first one.
    for (const id of info.ids) {
      const req = id.req.toUpperCase();
      if (!got.responses.has(req)) got.responses.set(req, await link.request(req, { cache: false }));
    }
    if (!ecuMatches(info, (req) => got!.responses.get(req.toUpperCase()) || undefined)) continue;
    found.push({
      name: info.name,
      doc: c.doc,
      idf: c.idf,
      bus: c.bus,
      dst: info.dst,
      tx: c.tx,
      rx: c.rx,
      brp: c.brp,
      stdType: info.stdType,
      dtc: info.stdType === 'FAILFLAG' ? 'N/A' : got.dtc,
      ids: Object.fromEntries(got.responses),
    });
  }
  if (bus === 'can') await link.closeProtocol();
  opts.onProgress?.(list.length, list.length, found, '');
  return found.sort((a, b) => Number(a.idf) - Number(b.idf));
}

/** Demo mode: a car made of the first described ECU of every family of the model. */
export function demoCar(model: VehicleModel, index: DbIndex, hasDescription: (info: EcuInfo) => boolean): CarEcu[] {
  const found: CarEcu[] = [];
  for (const c of candidates(model, index, false)) {
    if (found.some((f) => f.idf === c.idf) || !hasDescription(c.info)) continue;
    found.push({
      name: c.info.name,
      doc: c.doc,
      idf: c.idf,
      bus: c.bus,
      dst: c.info.dst,
      tx: c.tx,
      rx: c.rx,
      brp: c.brp,
      stdType: c.info.stdType,
      dtc: c.info.stdType === 'FAILFLAG' ? 'N/A' : '0',
    });
  }
  return found.sort((a, b) => Number(a.idf) - Number(b.idf));
}

// --- saved cars -----------------------------------------------------------------------------

const K_CARS = 'cars';

/** Where the saved cars live: the browser's storage, or the host app's file (app/core.ts). */
export const carStore = {
  read: (): string => localStorage.getItem(K_CARS) ?? '[]',
  write: (json: string): void => localStorage.setItem(K_CARS, json),
};

export function loadCars(): Car[] {
  try {
    const v = JSON.parse(carStore.read() || '[]');
    return Array.isArray(v) ? (v as Car[]) : [];
  } catch {
    return [];
  }
}

export function saveCar(car: Car): void {
  const cars = loadCars().filter((c) => c.id !== car.id);
  cars.unshift(car);
  carStore.write(JSON.stringify(cars));
}

export function deleteCar(id: string): void {
  carStore.write(JSON.stringify(loadCars().filter((c) => c.id !== id)));
}
