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
