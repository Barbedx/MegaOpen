/**
 * What a diagnostic link to one ECU is (the MegaOpen board: boardLink.ts), and the link without a
 * car (demo). Requests and answers are whole messages in compact hex; the board does the ISO-TP.
 */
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

/** Services the board only lets through while writes are armed (its modify tier). */
export const ARMED_SERVICES = ['14', '04', '2E', '3B', '30', '2F', '31', '32', '33', '27', '11', '08', '23'];
export const needsArm = (req: string) => ARMED_SERVICES.includes(req.replace(/\s/g, '').slice(0, 2).toUpperCase());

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

/** What a write leaves behind to go back by: `keep` puts it on the disk, or throws; `none` says why there is nothing to keep. */
export type Copy = { keep: () => void } | { none: string };

/** The copy did not get to the disk: nothing was sent. */
export class NotKept extends Error {}

/** A write was stopped (Back) before this request: it did not leave. */
export class Stopped extends Error {
  constructor() {
    super('зупинено: далі не надсилали');
  }
}

/** Does it change the block (a write, an order, a test, a clear)? */
export const changes = (req: string): boolean => needsArm(req) && !READ_SERVICES.includes(req.replace(/\s/g, '').slice(0, 2));

/** One running write: its block, its session, from the first request to the last. */
export interface Op {
  stopped: boolean;
}
const running = new Set<Op>();
/** How many writes were begun since the page opened. */
export const begun = { n: 0 };
/** Whatever is being written starts no further request; the one on its way is waited for. */
export function stopWrites(): void {
  for (const op of running) op.stopped = true;
}

/** What the requests of a write go by: the block and the session the write began with, whatever is opened meanwhile. */
export interface WriteLink {
  /** `anyway`: also after a stop (the request that ends a test). */
  request(req: string, opts?: { cache?: boolean; delayMs?: number; anyway?: boolean }): Promise<string>;
  startSession(req: string): Promise<string>;
}

/** The one door by which a block is changed: the copy is on the disk first, then the requests go. A link holds one. */
export class WriteGate {
  private op: Op | null = null;
  private done: Promise<unknown> = Promise.resolve();

  /** Resolves when nothing is being written. */
  async free(): Promise<void> {
    while (this.op) await this.done;
  }

  async run<T>(copy: Copy, fn: (op: Op) => Promise<T>): Promise<T> {
    if (this.op) throw new NotKept('Запис не зроблено: попередній запис ще йде.');
    if ('keep' in copy) {
      try {
        copy.keep();
      } catch (e) {
        throw new NotKept(`Запис не зроблено, у блок нічого не надіслано: ${e instanceof Error ? e.message : String(e)}.`);
      }
    }
    const op: Op = { stopped: false };
    let end!: () => void;
    this.done = new Promise<void>((r) => (end = r));
    this.op = op;
    running.add(op);
    begun.n++;
    try {
      return await fn(op);
    } finally {
      this.op = null;
      running.delete(op);
      end();
    }
  }

  /** A request that changes something, sent past the door (not by the running write itself), does not leave. */
  check(req: string, op: Op | null): void {
    if ((!op || op !== this.op) && changes(req)) throw new NotKept(`Запис не зроблено: ${req} іде без копії старих значень.`);
  }
}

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
  /**
   * Send what changes the block: only inside `fn`, only by the link it is given, and only after `copy` is kept
   * ([WriteGate]). Meanwhile no other block is opened or asked, and the session stays.
   */
  modify<T>(copy: Copy, fn: (to: WriteLink) => Promise<T>): Promise<T>;
  /** The same link bound to the block open now: its requests never go to another one. */
  pin(): DiagLink;
  /** Run with the longest adapter timeout: for commands whose answer may take a while. */
  slow<T>(fn: () => Promise<T>): Promise<T>;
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
  private readonly gate = new WriteGate();

  constructor(dump: Record<string, string> = {}) {
    this.dump = new Map(Object.entries(dump).map(([k, v]) => [k.toUpperCase(), v.replace(/\s/g, '').toUpperCase()]));
  }

  clearCache(): void {}

  startSession(req: string): Promise<string> {
    return req ? this.request(req) : Promise.resolve('');
  }

  pin(): DiagLink {
    return this;
  }

  request(req: string): Promise<string> {
    return this.answer(req, null);
  }

  private async answer(req: string, op: Op | null, anyway = false): Promise<string> {
    req = req.replace(/\s/g, '').toUpperCase();
    this.gate.check(req, op);
    if (op?.stopped && !anyway) throw new Stopped();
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

  modify<T>(copy: Copy, fn: (to: WriteLink) => Promise<T>): Promise<T> {
    return this.gate.run(copy, (op) => fn({ request: (r, o) => this.answer(r, op, o?.anyway), startSession: (r) => (r ? this.answer(r, op) : Promise.resolve('')) }));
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
