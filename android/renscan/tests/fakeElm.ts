import type { ElmPort } from '../src/diag/link';

/** Answer of a simulated ECU: payload hex, several payloads (e.g. pending + final), or '' for silence. */
export type EcuHandler = (req: string) => string | string[];

const frames = (payload: string): string[] => {
  const len = payload.length / 2;
  if (len <= 7) return [`0${len}${payload}`];
  const out = [`1${len.toString(16).toUpperCase().padStart(3, '0')}${payload.slice(0, 12)}`];
  let rest = payload.slice(12);
  // Pad the last frame with leftovers, as real adapters show.
  for (let n = 1; rest.length; n++) {
    out.push(`2${(n % 16).toString(16).toUpperCase()}${rest.slice(0, 14).padEnd(14, 'A')}`);
    rest = rest.slice(14);
  }
  return out;
};

/** ELM327 in raw CAN mode (ATCAF0) with ECUs keyed by request CAN id, plus K-line ECUs keyed by address. */
export class FakeElm implements ElmPort {
  readonly log: string[] = [];
  private header = '';
  private iso = false;
  private pending: { need: number; data: string } | null = null;
  readonly can: Record<string, EcuHandler>;
  readonly kline: Record<string, EcuHandler>;

  constructor(can: Record<string, EcuHandler>, kline: Record<string, EcuHandler> = {}) {
    this.can = can;
    this.kline = kline;
  }

  async send(cmd: string): Promise<string> {
    this.log.push(cmd);
    const c = cmd.replace(/\s/g, '').toUpperCase();
    if (c.startsWith('AT')) {
      if (c.startsWith('ATSH81')) {
        this.header = c.slice(6, 8);
        this.iso = true;
      } else if (c.startsWith('ATSH')) {
        this.header = c.slice(4);
        this.iso = false;
      }
      if (c === 'ATFI' || c === 'ATSI') return this.kline[this.header] ? 'BUS INIT: OK' : 'BUS INIT: ...ERROR';
      return 'OK';
    }
    if (this.iso) {
      const h = this.kline[this.header];
      const a = h ? h(c) : '';
      return ([] as string[]).concat(a).filter(Boolean).join('\n') || 'NO DATA';
    }
    const ecu = this.can[this.header];
    if (!ecu) return 'NO DATA';
    let req = '';
    if (c[0] === '0') req = c.slice(2, 2 + parseInt(c[1], 16) * 2);
    else if (c[0] === '1') {
      this.pending = { need: parseInt(c.slice(1, 4), 16) * 2, data: c.slice(4) };
      return '300000';
    } else if (c[0] === '2' && this.pending) {
      this.pending.data += c.slice(2);
      if (this.pending.data.length < this.pending.need) return 'NO DATA';
      req = this.pending.data.slice(0, this.pending.need);
      this.pending = null;
    }
    const answers = ([] as string[]).concat(ecu(req)).filter(Boolean);
    return answers.flatMap(frames).join('\n') || 'NO DATA';
  }
}
