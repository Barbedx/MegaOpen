/**
 * Diagnostic link through the MegaOpen car board. The board sits on the car's CAN (500 kbit/s,
 * 11-bit ids) and does ISO-TP itself, so this link sends whole requests and gets whole answers;
 * there is no ELM in between. K-line ECUs are out of its reach. The way to the board is a
 * BoardPort: inside MegaOpen Companion, the app's bridge (transport/companionBridge.ts).
 */
import type { CanTarget, DiagLink, IsoTarget } from './link.ts';
import { READ_SERVICES } from './link.ts';

export interface BoardStatus {
  /** The app has the board on USB. */
  link: boolean;
  armed: boolean;
  armLeftS: number;
  /** null: the car has not said its speed. */
  standing: boolean | null;
  /** Another tester holds the bus ('elm': an app on the ELM port); '' nobody. */
  holder: string;
}

/** What the board (or the app in front of it) answered to one request. */
export interface Outcome {
  st: 'ok' | 'negative' | 'timeout' | 'bad';
  resp?: string;
  nrc?: string;
}

/** The way to the board. `request` throws BoardRefused for a refusal; null: no answer at all. */
export interface BoardPort {
  request(tx: string, req: string, timeoutMs: number): Promise<Outcome | null>;
  status(): Promise<BoardStatus>;
  /** Arm writes and clears for 10 minutes (refused with obd_moving unless standing). */
  arm(): Promise<void>;
}

export const BOARD_REFUSALS: Record<string, string> = {
  no_link: 'плату MegaOpen не підключено',
  held: 'шину тримає зовнішня програма (ELM-порт)',
  obd_param: 'плата MegaOpen не прийняла параметри запиту',
  obd_off: 'цей запит плата MegaOpen пропускає лише з увімкненим OBD-мостом',
  obd_addr: 'цієї адреси немає в таблиці плати MegaOpen',
  obd_never: 'плата MegaOpen ніколи не пропускає цей сервіс (програмування, 28, 85, 1140)',
  obd_arm: 'запис, стирання й тести на платі MegaOpen не дозволені: натисни «Дозволити» (10 хв, лише на стоянці)',
  obd_moving: 'плата MegaOpen не бачить, що авто стоїть: воно рухається або вимкнено запалювання',
  obd_busy: 'плата MegaOpen зайнята іншим запитом',
  obd_quiet: 'шина авто мовчить: увімкни запалювання',
  obd_key_off: 'запалювання вимкнено: увімкни його',
  obd_fault: 'на платі MegaOpen зафіксовано помилку шини CAN',
  obd_tx: 'CAN-контролер плати MegaOpen не готовий',
};

/** The board refused a request; `code` is its word ("obd_arm"). */
export class BoardRefused extends Error {
  readonly code: string;
  constructor(code: string, detail = '') {
    const text = BOARD_REFUSALS[code] ?? 'плата MegaOpen відмовила';
    super(`${text}${detail ? ` (${detail})` : ''} [${code}]`);
    this.name = 'BoardRefused';
    this.code = code;
  }
}

/** Services the board only lets through while writes are armed (its modify tier). */
export const ARMED_SERVICES = ['14', '04', '2E', '3B', '30', '2F', '31', '32', '33', '27', '11', '08', '23'];
export const needsArm = (req: string) => ARMED_SERVICES.includes(req.replace(/\s/g, '').slice(0, 2).toUpperCase());

/** The blocks the board reaches (src/diag/ObdGate.cpp, PAIRS): a request to any other address is refused. */
export const BOARD_TX = ['740', '742', '743', '744', '745', '74B', '74D', '751', '752', '755', '7E0', '7E1', '7E2'];

/** What the board never lets out, armed or not (ObdGate.cpp, tierOf: Never): only a new board image could. */
export function boardNever(req: string): boolean {
  const r = req.replace(/\s/g, '').toUpperCase();
  const s = r.slice(0, 2);
  if (s === '10') return !['C0', '81', '01', '03'].includes(r.slice(2, 4));
  if (s === '11') return r.length < 4 || r.slice(2, 4) === '40';
  return !ARMED_SERVICES.includes(s) && !['01', '02', '03', '05', '06', '07', '09', '0A', '12', '17', '18', '19', '1A', '21', '22', '3E'].includes(s);
}

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
const hexOnly = (s: string) => /^[0-9A-F]+$/.test(s);
const DEFAULT_TIMEOUT = 1000;
const SLOW_TIMEOUT = 5000;

export class BoardLink implements DiagLink {
  readonly demo = false;
  private readonly port: BoardPort;
  private target: { tx: string; rx: string } | null = null;
  private session = '';
  private last = 0;
  /** The block was reset (11 xx): its session is gone, it is asked for again before anything else. */
  private reopen = false;
  private nextDelay = 0;
  private timeoutMs = DEFAULT_TIMEOUT;
  private cache = new Map<string, string>();
  private unsupported = new Map<string, string>();
  /** Malformed ISO-TP replies the board reported ("bad"). */
  badReplies = 0;

  constructor(port: BoardPort) {
    this.port = port;
  }

  /** Can this link reach an ECU at all: CAN, 11-bit ids, 500 kbit/s. */
  reaches(bus: 'can' | 'iso', tx: string, brp = '0'): boolean {
    return bus === 'can' && tx.length === 3 && brp.includes('0');
  }

  status(): Promise<BoardStatus> {
    return this.port.status();
  }

  arm(): Promise<void> {
    return this.port.arm();
  }

  clearCache(): void {
    this.cache.clear();
  }

  async initCan(): Promise<void> {
    this.target = null;
  }

  async openCan(t: CanTarget): Promise<void> {
    if (!this.reaches('can', t.tx, t.brp)) {
      throw new Error(
        t.tx.length !== 3
          ? `29-бітні адреси (${t.tx}) плата MegaOpen не підтримує`
          : 'плата MegaOpen працює лише на шині 500 кбіт/с',
      );
    }
    const tx = t.tx.toUpperCase();
    if (this.target?.tx === tx) return;
    this.target = { tx, rx: t.rx.toUpperCase() };
    this.session = '';
    this.reopen = false;
    this.last = 0;
    this.nextDelay = 0;
    this.cache.clear();
    this.unsupported.clear();
  }

  async initIso(): Promise<void> {
    throw new Error('блоки на K-line плата MegaOpen не підтримує');
  }

  async openIso(_t: IsoTarget, _forceSlowInit?: boolean): Promise<boolean> {
    throw new Error('блоки на K-line плата MegaOpen не підтримує');
  }

  async closeProtocol(): Promise<void> {
    this.target = null;
  }

  async startSession(req: string): Promise<string> {
    this.session = req;
    return req ? this.request(req, { cache: false }) : '';
  }

  /** One request through the board, without NRC retries. '' = no answer, as ElmLink. */
  private async exchange(req: string): Promise<string> {
    const t = this.target!;
    for (let attempt = 0; ; attempt++) {
      try {
        const o = await this.port.request(t.tx, req, this.timeoutMs);
        if (!o) return '';
        if (o.st === 'ok') return (o.resp ?? '').toUpperCase();
        if (o.st === 'negative') return (o.resp || `7F${req.slice(0, 2)}${o.nrc ?? '10'}`).toUpperCase();
        if (o.st === 'bad') this.badReplies++;
        return '';
      } catch (e) {
        // The board's own diagnostics may hold the bus for a moment.
        if (e instanceof BoardRefused && e.code === 'obd_busy' && attempt < 3) {
          await sleep(300);
          continue;
        }
        if (e instanceof BoardRefused && e.code === 'obd_addr') {
          throw new BoardRefused(e.code, t.tx);
        }
        throw e;
      }
    }
  }

  /** Requests are strictly one at a time, like on the ELM. */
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
    if (!this.target) throw new Error('блок не відкрито');
    if (req.startsWith('1140')) return '7F1111'; // configuration reset, blocked as in pyren
    const cacheable = opts.cache !== false && READ_SERVICES.includes(req.slice(0, 2));
    if (cacheable && this.cache.has(req)) return this.cache.get(req)!;
    if (this.unsupported.has(req)) return this.unsupported.get(req)!;

    const wait = this.last + this.nextDelay - performance.now();
    if (wait > 0) await sleep(wait);
    // Keep the session alive after a silence (pyren: 4 s), and open it again after a reset.
    if (this.session && req !== this.session && this.last && (this.reopen || performance.now() - this.last > 4000)) {
      if ((await this.exchange(this.session)).startsWith('50')) this.reopen = false;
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
        // Still pending when the board gave up: ask again with the longest timeout.
        const prev = this.timeoutMs;
        this.timeoutMs = SLOW_TIMEOUT;
        try {
          rsp = await this.exchange(req);
        } finally {
          this.timeoutMs = prev;
        }
        this.last = performance.now();
      }
      break;
    }
    if (req.startsWith('11') && !rsp.startsWith('7F')) this.reopen = true;
    this.nextDelay = opts.delayMs ?? 0;
    if (rsp.startsWith('7F') && ['11', '12'].includes(rsp.slice(4, 6)) && isRead) this.unsupported.set(req, rsp);
    if (cacheable && rsp && !rsp.startsWith('7F')) this.cache.set(req, rsp);
    return rsp;
  }

  /** Longest board timeout: for commands whose answer may take a while. */
  async slow<T>(fn: () => Promise<T>): Promise<T> {
    const prev = this.timeoutMs;
    this.timeoutMs = SLOW_TIMEOUT;
    try {
      return await fn();
    } finally {
      this.timeoutMs = prev;
    }
  }
}
