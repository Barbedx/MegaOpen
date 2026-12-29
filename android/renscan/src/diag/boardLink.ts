/**
 * Diagnostic link through the MegaOpen car board. The board sits on the car's CAN (500 kbit/s,
 * 11-bit ids) and does ISO-TP itself, so this link sends whole requests and gets whole answers;
 * there is no ELM in between. K-line ECUs are out of its reach. The way to the board is a
 * BoardPort: inside MegaOpen Companion, the app's bridge (transport/companionBridge.ts).
 */
import type { CanTarget, Copy, DiagLink, IsoTarget, Op, WriteLink } from './link.ts';
import { ARMED_SERVICES, changes, NotKept, READ_SERVICES, Stopped, WriteGate } from './link.ts';
import { changeAllowed, WRITES_OFF } from './release.ts';

export { needsArm } from './link.ts';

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

/** The steering lock's signs (the app's LockSigns.kt). No `signs`: a reply of a length DDT does not know. */
export interface LockSigns {
  length: number;
  signs?: { name: string; on: boolean }[];
}

/** The way to the board. `request` throws BoardRefused for a refusal; null: no answer at all. */
export interface BoardPort {
  request(tx: string, req: string, timeoutMs: number): Promise<Outcome | null>;
  /** null: the block did not answer, or refused. */
  lockSigns(): Promise<LockSigns | null>;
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
  old_board: 'онови плату MegaOpen: стара записує цю відповідь разом із секретами ключа',
  write_off: 'у цій версії застосунок записів і таких скидань не надсилає',
};

/** The board refused a request; `code` is its word ("obd_arm"). */
export class BoardRefused extends Error {
  readonly code: string;
  /** The request may have reached the block all the same: the board or its link failed after it was given. */
  readonly maybeSent: boolean;
  constructor(code: string, detail = '', lost = false) {
    const text = BOARD_REFUSALS[code] ?? 'плата MegaOpen відмовила';
    super(`${text}${detail ? ` (${detail})` : ''} [${code}]`);
    this.name = 'BoardRefused';
    this.code = code;
    this.maybeSent = lost || ['obd_fault', 'obd_tx'].includes(code) || !(code in BOARD_REFUSALS || code === 'key_secret');
  }
}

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

/** One block opened on the link: whatever is asked of it goes to its own address, in its own session. */
class Block {
  readonly tx: string;
  session = '';
  last = 0;
  /** The block was reset (11 xx): its session is gone, it is asked for again before anything else. */
  reopen = false;
  nextDelay = 0;
  readonly cache = new Map<string, string>();
  readonly unsupported = new Map<string, string>();
  constructor(tx: string) {
    this.tx = tx;
  }
}
type Ask = { cache?: boolean; delayMs?: number; anyway?: boolean };

export class BoardLink implements DiagLink {
  readonly demo = false;
  private readonly port: BoardPort;
  private target: Block | null = null;
  private timeoutMs = DEFAULT_TIMEOUT;
  private readonly gate = new WriteGate();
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
    this.target?.cache.clear();
  }

  // Another block is opened only when nothing is being written.
  async initCan(): Promise<void> {
    await this.gate.free();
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
    await this.gate.free();
    const tx = t.tx.toUpperCase();
    if (this.target?.tx !== tx) this.target = new Block(tx);
  }

  async initIso(): Promise<void> {
    throw new Error('блоки на K-line плата MegaOpen не підтримує');
  }

  async openIso(_t: IsoTarget, _forceSlowInit?: boolean): Promise<boolean> {
    throw new Error('блоки на K-line плата MegaOpen не підтримує');
  }

  async closeProtocol(): Promise<void> {
    await this.gate.free();
    this.target = null;
  }

  private opened(): Block {
    if (!this.target) throw new Error('блок не відкрито');
    return this.target;
  }

  async startSession(req: string): Promise<string> {
    return this.openSession(this.opened(), req, null);
  }

  private async openSession(b: Block, req: string, op: Op | null): Promise<string> {
    if (!op) await this.gate.free();
    b.session = req;
    return req ? this.enqueue(b, req, { cache: false }, op) : '';
  }

  pin(): DiagLink {
    const b = this.opened();
    return {
      demo: this.demo,
      request: (req, opts = {}) => this.ask(b, req, opts),
      clearCache: () => b.cache.clear(),
      startSession: (req) => this.openSession(b, req, null),
      modify: (copy, fn) => this.write(b, copy, fn),
      slow: (fn) => this.slow(fn),
      pin: () => this.pin(),
    };
  }

  private write<T>(b: Block, copy: Copy, fn: (to: WriteLink) => Promise<T>): Promise<T> {
    return this.gate.run(copy, (op) => fn({
      request: (req, opts = {}) => this.enqueue(b, req, opts, op),
      startSession: (req) => this.openSession(b, req, op),
    }));
  }

  /** One request through the board, without NRC retries. '' = no answer, as ElmLink. */
  private async exchange(t: Block, req: string): Promise<string> {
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

  async request(req: string, opts: Ask = {}): Promise<string> {
    return this.ask(this.opened(), req, opts);
  }

  /** A block that is not the one being written waits for the write's end; the written one's values may be read meanwhile. */
  private async ask(b: Block, req: string, opts: Ask): Promise<string> {
    if (b !== this.target) await this.gate.free();
    return this.enqueue(b, req, opts, null);
  }

  /** The steering lock's signs of the open block (the UCH), in the queue and the session of its other reads. */
  lockSigns(): Promise<LockSigns | null> {
    const b = this.opened();
    const run = async () => {
      await this.awake(b);
      try {
        return await this.port.lockSigns();
      } finally {
        b.last = performance.now();
      }
    };
    const p = this.queue.then(run, run);
    this.queue = p.catch(() => {});
    return p;
  }

  /** Keep the session alive after a silence (pyren: 4 s), and open it again after a reset. */
  private async awake(b: Block, req = ''): Promise<void> {
    if (b.session && req !== b.session && b.last && (b.reopen || performance.now() - b.last > 4000)) {
      if ((await this.exchange(b, b.session)).startsWith('50')) b.reopen = false;
    }
  }

  private enqueue(b: Block, req: string, opts: Ask, op: Op | null): Promise<string> {
    const run = () => this.requestNow(b, req, opts, op);
    const p = this.queue.then(run, run);
    this.queue = p.catch(() => {});
    return p;
  }

  private async requestNow(b: Block, req: string, opts: Ask, op: Op | null): Promise<string> {
    const stop = () => {
      if (op?.stopped && !opts.anyway) throw new Stopped();
    };
    req = req.replace(/\s/g, '').toUpperCase();
    if (!hexOnly(req) || req.length % 2) throw new Error(`невірний запит "${req}"`);
    if (req.startsWith('1140')) return '7F1111'; // configuration reset, blocked as in pyren
    if (changes(req) && !changeAllowed(b.tx, req)) throw new NotKept(WRITES_OFF);
    this.gate.check(req, op);
    const cacheable = opts.cache !== false && READ_SERVICES.includes(req.slice(0, 2));
    if (cacheable && b.cache.has(req)) return b.cache.get(req)!;
    if (b.unsupported.has(req)) return b.unsupported.get(req)!;

    const wait = b.last + b.nextDelay - performance.now();
    if (wait > 0) await sleep(wait);
    stop();
    await this.awake(b, req);
    stop();

    const isRead = READ_SERVICES.includes(req.slice(0, 2));
    let rsp = '';
    for (let attempt = 0; attempt < 3; attempt++) {
      rsp = await this.exchange(b, req);
      b.last = performance.now();
      const nr = rsp.startsWith('7F') ? rsp.slice(4, 6) : '';
      if (nr === '21' || nr === '23') {
        await sleep(500);
        if (op?.stopped && !opts.anyway) break; // the block refused it, and it is not asked again
        continue;
      }
      if (nr === '78' && isRead) {
        // Still pending when the board gave up: ask again with the longest timeout.
        const prev = this.timeoutMs;
        this.timeoutMs = SLOW_TIMEOUT;
        try {
          rsp = await this.exchange(b, req);
        } finally {
          this.timeoutMs = prev;
        }
        b.last = performance.now();
      }
      break;
    }
    if (req.startsWith('11') && !rsp.startsWith('7F')) b.reopen = true;
    b.nextDelay = opts.delayMs ?? 0;
    if (rsp.startsWith('7F') && ['11', '12'].includes(rsp.slice(4, 6)) && isRead) b.unsupported.set(req, rsp);
    if (cacheable && rsp && !rsp.startsWith('7F')) b.cache.set(req, rsp);
    return rsp;
  }

  modify<T>(copy: Copy, fn: (to: WriteLink) => Promise<T>): Promise<T> {
    return this.write(this.opened(), copy, fn);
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
