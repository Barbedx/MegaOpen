/**
 * Diagnostic link to one ECU through an ELM327. Follows pyren3's mod_elm.py: on CAN the
 * adapter is put in raw mode (ATCAF0) and ISO-TP framing is done here, which is what
 * works on clone adapters and also allows requests longer than 7 bytes.
 */
import { ElmClosed, ElmTimeout } from '../elm/elm.ts';

/** What a link needs from the ELM command layer. */
export interface ElmPort {
  send(cmd: string, timeoutMs?: number): Promise<string>;
}

export interface CanTarget {
  dst: string;
  /** Request / response CAN ids, 3 hex digits (11 bit) or 8 (29 bit). */
  tx: string;
  rx: string;
  /** "0" = 500 kbit/s, "1" = 250 kbit/s, "01" = try both. */
  brp: string;
}

export interface IsoTarget {
  dst: string;
  protocol: string;
  fastInit: string;
  slowInit: string;
}

/** Requests that only read; safe to repeat and to cache. */
export const READ_SERVICES = ['12', '17', '18', '19', '1A', '21', '22', '23'];

export const NEGATIVE: Record<string, string> = {
  '10': 'загальна відмова',
  '11': 'сервіс не підтримується',
  '12': 'підфункція не підтримується',
  '13': 'невірна довжина або формат',
  '21': 'блок зайнятий, повторити',
  '22': 'умови не виконані',
  '23': 'процедура не завершена',
  '24': 'невірна послідовність запитів',
  '31': 'запит поза діапазоном',
  '33': 'доступ заборонено (потрібен ключ)',
  '35': 'невірний ключ',
  '36': 'вичерпано спроби',
  '37': 'ще не минув час затримки',
  '78': 'запит прийнято, відповідь готується',
  '7E': 'підфункція не підтримується в цій сесії',
  '7F': 'сервіс не підтримується в цій сесії',
  '80': 'сервіс не підтримується в цій сесії',
};

/** "7F2112" -> human text, or '' if the response is not a negative one. */
export function negativeText(rsp: string): string {
  if (!rsp.startsWith('7F') || rsp.length < 6) return '';
  const code = rsp.slice(4, 6);
  return `відмова ${code}: ${NEGATIVE[code] ?? 'невідома причина'}`;
}

export const isPositive = (req: string, rsp: string): boolean =>
  /^[0-9A-F]{2}/.test(rsp) && parseInt(rsp.slice(0, 2), 16) === parseInt(req.slice(0, 2), 16) + 0x40;

/**
 * A link answers a request (compact hex) with the response payload as compact upper-case hex:
 * '' when the ECU did not answer, "7Fxxyy" for a negative response.
 */
export interface DiagLink {
  readonly demo: boolean;
  request(req: string, opts?: { cache?: boolean; delayMs?: number }): Promise<string>;
  clearCache(): void;
  /** (Re)open the diagnostic session; also remembered for keep-alive. */
  startSession(req: string): Promise<string>;
  /** Run with the longest adapter timeout: for commands whose answer may take a while. */
  slow<T>(fn: () => Promise<T>): Promise<T>;
}

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
const hexOnly = (s: string) => /^[0-9A-F]+$/.test(s);

function lines(text: string): string[] {
  return text
    .split(/[\r\n]+/)
    .map((l) => l.replace(/\s/g, '').toUpperCase())
    .filter((l) => l.length > 0);
}

/** Split a request into raw ISO-TP frames (hex strings with PCI). */
export function isoTpFrames(req: string): string[] {
  const len = req.length / 2;
  if (len < 8) return [len.toString(16).toUpperCase().padStart(2, '0') + req];
  const out = [`1${len.toString(16).toUpperCase().padStart(3, '0')}${req.slice(0, 12)}`];
  let rest = req.slice(12);
  for (let n = 1; rest.length; n++) {
    out.push(`2${(n % 16).toString(16).toUpperCase()}${rest.slice(0, 14)}`);
    rest = rest.slice(14);
  }
  return out;
}

/**
 * Reassemble raw frames received after a request into payloads. Several complete messages
 * may be present (e.g. "response pending" followed by the answer); all are returned in order.
 */
export function isoTpPayloads(frames: string[]): string[] {
  const out: string[] = [];
  let cur: { need: number; data: string; next: number } | null = null;
  for (const f of frames) {
    if (!hexOnly(f) || f.length < 4) continue;
    const type = f[0];
    if (type === '0') {
      const n = parseInt(f[1], 16);
      if (n > 0 && f.length >= 2 + n * 2) out.push(f.slice(2, 2 + n * 2));
      cur = null;
    } else if (type === '1') {
      cur = { need: parseInt(f.slice(1, 4), 16) * 2, data: f.slice(4, 16), next: 1 };
    } else if (type === '2' && cur) {
      if (parseInt(f[1], 16) !== cur.next % 16) {
        cur = null; // a frame was lost
        continue;
      }
      cur.next++;
      cur.data += f.slice(2, 16);
    }
    if (cur && cur.data.length >= cur.need) {
      out.push(cur.data.slice(0, cur.need));
      cur = null;
    }
  }
  return out;
}

/** The final answer among several payloads: the last one that is not "response pending". */
function finalPayload(payloads: string[]): string {
  const isPending = (p: string) => p.startsWith('7F') && p.slice(4, 6) === '78';
  return [...payloads].reverse().find((p) => !isPending(p)) ?? payloads[payloads.length - 1] ?? '';
}

export class ElmLink implements DiagLink {
  readonly demo = false;
  private readonly elm: ElmPort;
  private protocol: 'can' | 'iso' | '' = '';
  private address = '';
  private isoProtocol = '';
  private session = '';
  private last = 0;
  private nextDelay = 0;
  private cache = new Map<string, string>();
  /** Requests the ECU refused with "not supported": not asked again while the ECU is open. */
  private unsupported = new Map<string, string>();
  /** Number of AT commands the adapter answered with "?". */
  badCommands = 0;

  constructor(elm: ElmPort) {
    this.elm = elm;
  }

  private async at(cmd: string, timeoutMs = 6000): Promise<string> {
    let r: string;
    try {
      r = await this.elm.send(cmd, timeoutMs);
    } catch (e) {
      if (e instanceof ElmTimeout) return '';
      throw e;
    }
    if (r.includes('?')) this.badCommands++;
    return r;
  }

  clearCache(): void {
    this.cache.clear();
  }

  private reset(protocol: 'can' | 'iso', address: string): void {
    this.protocol = protocol;
    this.address = address;
    this.session = '';
    this.last = 0;
    this.nextDelay = 0;
    this.cache.clear();
    this.unsupported.clear();
  }

  /** Adapter setup for CAN; call once before a series of openCan(). */
  async initCan(): Promise<void> {
    this.protocol = '';
    this.address = '';
    for (const c of ['ATWS', 'ATE0', 'ATS0', 'ATH0', 'ATL0', 'ATAL', 'ATCAF0', 'ATCFC1']) {
      await this.at(c, c === 'ATWS' ? 8000 : 6000);
    }
  }

  async openCan(t: CanTarget): Promise<void> {
    if (this.protocol === 'can' && this.address === t.dst + t.tx) return;
    this.reset('can', t.dst + t.tx);
    const ext = t.tx.length === 8;
    if (ext) {
      await this.at(`ATCP ${t.tx.slice(0, 2)}`);
      await this.at(`ATSH ${t.tx.slice(2)}`);
    } else {
      await this.at(`ATSH ${t.tx}`);
    }
    await this.at(`ATFCSH ${t.tx}`);
    await this.at('ATFCSD 300000');
    await this.at('ATFCSM1');
    await this.at('ATST FF');
    await this.at('ATAT0');
    const set = (kbit250: boolean) => this.at(`ATSP ${ext ? (kbit250 ? 9 : 7) : kbit250 ? 8 : 6}`);
    if (t.brp.includes('0') && t.brp.includes('1')) {
      await set(true);
      const probe = await this.at('0210C0');
      if (probe.includes('CAN ERROR')) await set(false);
    } else {
      await set(t.brp.includes('1'));
    }
    await this.at('ATAT1');
    await this.at(`ATCRA ${t.rx}`);
  }

  /** Adapter setup for K-line; call once before a series of openIso(). */
  async initIso(): Promise<void> {
    this.protocol = '';
    this.address = '';
    for (const c of ['ATWS', 'ATE0', 'ATS0', 'ATL0', 'ATH0']) await this.at(c, c === 'ATWS' ? 8000 : 6000);
  }

  /** Returns false when the bus init failed (no such ECU on the K-line). */
  async openIso(t: IsoTarget, forceSlowInit = false): Promise<boolean> {
    if (this.protocol === 'iso' && this.address === t.dst && this.isoProtocol === t.protocol) return true;
    if (this.protocol === 'iso') await this.at('82'); // close the previous session
    this.reset('iso', t.dst);
    this.isoProtocol = t.protocol;
    await this.at(`ATSH 81 ${t.dst} F1`);
    await this.at('ATSW 96');
    await this.at(`ATWM 81 ${t.dst} F1 3E`);
    await this.at('ATIB10');
    await this.at('ATST FF');
    await this.at('ATAT0');
    let init = '';
    if (t.protocol.toUpperCase().includes('PRNA2000') || forceSlowInit) {
      await this.at('ATSP 4');
      if (t.slowInit) await this.at(`ATIIA ${t.slowInit}`);
      init = await this.at('ATSI', 12000);
    }
    if (!init.includes('OK')) {
      await this.at('ATSP 5');
      init = await this.at('ATFI', 8000);
    }
    await this.at('ATAT1');
    if (!init.includes('OK')) {
      this.protocol = '';
      return false;
    }
    await this.at('81');
    return true;
  }

  async closeProtocol(): Promise<void> {
    await this.at('ATPC');
    this.protocol = '';
    this.address = '';
  }

  async startSession(req: string): Promise<string> {
    this.session = req;
    return req ? this.request(req, { cache: false }) : '';
  }

  /** One exchange on the bus, without retries. */
  private async exchange(req: string): Promise<string> {
    if (this.protocol === 'can') {
      const got: string[] = [];
      for (const frame of isoTpFrames(req)) {
        const text = await this.at(frame, 8000);
        for (const l of lines(text)) {
          if (l === frame || !hexOnly(l) || l[0] === '3') continue; // echo, text, flow control
          got.push(l);
        }
      }
      return finalPayload(isoTpPayloads(got));
    }
    const text = await this.at(req, 8000);
    return finalPayload(lines(text).filter((l) => hexOnly(l) && l.length % 2 === 0 && l !== req));
  }

  /** Requests are strictly one at a time: frames of two requests must never interleave. */
  private queue: Promise<unknown> = Promise.resolve();

  request(req: string, opts: { cache?: boolean; delayMs?: number } = {}): Promise<string> {
    const run = () => this.requestNow(req, opts);
    const p = this.queue.then(run, run);
    this.queue = p.catch(() => {});
    return p;
  }

  private async requestNow(req: string, opts: { cache?: boolean; delayMs?: number }): Promise<string> {
    req = req.replace(/\s/g, '').toUpperCase();
    if (!hexOnly(req) || req.length % 2) throw new Error(`невірний запит "${req}"`);
    if (!this.protocol) throw new ElmClosed();
    // Configuration reset: erases the ECU configuration. Blocked, as in pyren.
    if (req.startsWith('1140')) return '7F1111';
    const cacheable = opts.cache !== false && READ_SERVICES.includes(req.slice(0, 2));
    if (cacheable && this.cache.has(req)) return this.cache.get(req)!;
    if (this.unsupported.has(req)) return this.unsupported.get(req)!;

    const wait = this.last + this.nextDelay - performance.now();
    if (wait > 0) await sleep(wait);
    // Keep the session alive after a silence (pyren: 4 s).
    if (this.session && req !== this.session && this.last && performance.now() - this.last > 4000) {
      await this.exchange(this.session);
    }

    const isRead = READ_SERVICES.includes(req.slice(0, 2));
    let rsp = '';
    for (let attempt = 0; attempt < 3; attempt++) {
      rsp = await this.exchange(req);
      this.last = performance.now();
      const nr = rsp.startsWith('7F') ? rsp.slice(4, 6) : '';
      if (nr === '21' || nr === '23') {
        await sleep(500);
        continue;
      }
      if (nr === '78' && isRead) {
        // Still pending when the adapter gave up: ask again with the longest timeout.
        await this.at('ATAT0');
        await this.at('ATST FF');
        rsp = await this.exchange(req);
        await this.at('ATAT1');
        this.last = performance.now();
      }
      break;
    }
    this.nextDelay = opts.delayMs ?? 0;
    if (rsp.startsWith('7F') && ['11', '12'].includes(rsp.slice(4, 6)) && isRead) this.unsupported.set(req, rsp);
    if (cacheable && rsp && !rsp.startsWith('7F')) this.cache.set(req, rsp);
    return rsp;
  }

  /** Long timeout and no adaptive timing: for commands whose answer may take a while. */
  async slow<T>(fn: () => Promise<T>): Promise<T> {
    await this.at('ATST FA');
    await this.at('ATAT0');
    try {
      return await fn();
    } finally {
      await this.at('ATAT1');
    }
  }
}

/**
 * Link without a car: answers from recorded responses, otherwise invents a positive answer
 * of zeros. `shape` tells how long the answer to a request should be.
 */
export class DemoLink implements DiagLink {
  readonly demo = true;
  private readonly dump: Map<string, string>;
  shape: (req: string) => { positive: string; bytes: number } | null = () => null;
  readonly sent: string[] = [];

  constructor(dump: Record<string, string> = {}) {
    this.dump = new Map(Object.entries(dump).map(([k, v]) => [k.toUpperCase(), v.replace(/\s/g, '').toUpperCase()]));
  }

  clearCache(): void {}

  startSession(req: string): Promise<string> {
    return req ? this.request(req) : Promise.resolve('');
  }

  async request(req: string): Promise<string> {
    req = req.replace(/\s/g, '').toUpperCase();
    this.sent.push(req);
    const rec = this.dump.get(req);
    if (rec !== undefined) return rec;
    const s = this.shape(req);
    if (s) return s.positive.padEnd(Math.max(s.bytes * 2, s.positive.length), '0');
    // Unknown reads are refused, like a real ECU does; anything else is accepted.
    if (READ_SERVICES.includes(req.slice(0, 2))) return `7F${req.slice(0, 2)}12`;
    const sid = (parseInt(req.slice(0, 2), 16) + 0x40).toString(16).toUpperCase();
    return sid + req.slice(2);
  }

  slow<T>(fn: () => Promise<T>): Promise<T> {
    return fn();
  }

  async initCan(): Promise<void> {}
  async openCan(): Promise<void> {}
  async initIso(): Promise<void> {}
  async openIso(): Promise<boolean> {
    return true;
  }
  async closeProtocol(): Promise<void> {}
}
