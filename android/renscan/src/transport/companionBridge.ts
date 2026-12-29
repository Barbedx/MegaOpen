/**
 * The bridge MegaOpen Companion gives the page it hosts (its «Діагностика» tab): `window.MODiag`,
 * strings and numbers only. A call that takes time carries an id and is answered through
 * `window.__moDiag(id, json)`. Contract version 7 (docs/design/renscan-in-companion.md in MegaOpen).
 */
import { BoardRefused, type BoardPort, type BoardStatus, type LockSigns, type Outcome } from '../diag/boardLink';

export const BRIDGE_VERSION = 7;

/** What Companion exposes. */
export interface MODiag {
  version(): number;
  /** One whole request to an ECU; answered {st: ok|negative|timeout|bad|refused|lost, resp?, code?}. */
  request(id: number, tx: string, hex: string, timeoutMs: number): void;
  /**
   * The steering lock's signs of the UCH; answered {st: ok, length, signs?: [{name, on}]} or as a request.
   * The reply they come in holds a key secret: the app cuts them out, the page never sees the rest.
   */
  lockSigns(id: number): void;
  /** Arm the board's modify tier; answered {st: ok} or {st: refused, code}. */
  arm(id: number): void;
  /** BoardStatus as JSON. */
  status(): string;
  /** A scan of the whole car starts / ends: the app's own polls wait meanwhile. */
  scan(on: boolean): void;
  /** Let go the app on the ELM port that holds the bus. */
  kick(): void;
  /** The saved car as JSON, '' none. */
  loadCar(): string;
  saveCar(json: string): void;
  /** What blocks had before the first write (diag/kept.ts), '' none. */
  loadKept(): string;
  /** True once it is on the disk. */
  saveKept(json: string): boolean;
  log(line: string): void;
  /** The host's look as CSS variables, JSON: {"bg": "#111418", ...} (style.css's names). */
  theme(): string;
  /** The block (request id, "7E0") the host wants opened now, '' none; asked once at start. */
  target(): string;
  /** Does the host want the commands offered (tests, resets, configuration, the VIN)? If not, the page only reads and clears faults. */
  commands(): boolean;
  /** How many screens deep the page is (1: its home): the host's own Back leads back inside it. */
  nav(depth: number): void;
  /**
   * «Читати постійно»: read this value in the background from now on (a WatchAsk as JSON, diag/watch.ts).
   * Answers JSON: {st: ok, name} or st = already | full | not_read | bad.
   */
  watch(json: string): string;
  /** Stop reading the value named `name`; false: there is none. */
  unwatch(name: string): boolean;
  /** What the app knows of each code of a "read faults" answer (hex) of block `tx`: CodeInfo[] as JSON, in the answer's order. */
  codes(tx: string, resp: string): string;
  /** The request that lists the codes of a block pyren reads by flags only ("17FF00"), '' none. */
  codesRequest(tx: string): string;
  /** The values read constantly, JSON: [{name, tx, req, byte, bit, len}]. */
  watched(): string;
}

interface Reply {
  st: Outcome['st'] | 'refused' | 'lost';
  resp?: string;
  code?: string;
  length?: number;
  signs?: LockSigns['signs'];
}

declare global {
  interface Window {
    MODiag?: MODiag;
    __moDiag?: (id: number, json: string) => void;
    /** The host's Back: one screen back inside the page. */
    __moBack?: () => void;
  }
}

export const companion = (): MODiag | null => (typeof window !== 'undefined' && window.MODiag) || null;

/** How long past the request's own timeout the app is waited for before it counts as no answer. */
const GIVE_UP_EXTRA = 9000;

/** The board behind `bridge`. `host` receives the replies (the window; a plain object in tests). */
export function companionPort(bridge: MODiag, host: { __moDiag?: (id: number, json: string) => void }): BoardPort {
  const waiting = new Map<number, (r: Reply | null) => void>();
  let nextId = 1;
  host.__moDiag = (id, json) => {
    const done = waiting.get(id);
    if (!done) return;
    waiting.delete(id);
    try {
      done(JSON.parse(json) as Reply);
    } catch {
      done(null);
    }
  };
  const call = (start: (id: number) => void, giveUpMs: number): Promise<Reply | null> =>
    new Promise((resolve) => {
      const id = nextId++;
      const timer = setTimeout(() => {
        waiting.delete(id);
        resolve(null);
      }, giveUpMs);
      waiting.set(id, (r) => {
        clearTimeout(timer);
        resolve(r);
      });
      start(id);
    });
  const refused = (r: Reply | null): void => {
    if (r?.st === 'refused') throw new BoardRefused(r.code ?? '');
    if (r?.st === 'lost') throw new BoardRefused('no_link', r.code, true);
  };
  return {
    async request(tx, req, timeoutMs) {
      const r = await call((id) => bridge.request(id, tx, req, timeoutMs), timeoutMs + GIVE_UP_EXTRA);
      refused(r);
      if (!r || r.st === 'timeout') return null;
      return { st: r.st as Outcome['st'], resp: r.resp };
    },
    async lockSigns() {
      const r = await call((id) => bridge.lockSigns(id), 1000 + GIVE_UP_EXTRA);
      refused(r);
      return r?.st === 'ok' ? { length: r.length ?? 0, signs: r.signs } : null;
    },
    async status() {
      return JSON.parse(bridge.status()) as BoardStatus;
    },
    async arm() {
      const r = await call((id) => bridge.arm(id), 8000);
      refused(r);
      if (r?.st !== 'ok') throw new Error('плата MegaOpen не відповіла на дозвіл запису');
    },
  };
}
