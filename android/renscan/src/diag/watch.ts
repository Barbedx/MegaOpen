/**
 * «Читати постійно»: a parameter or a state of an ECU as the host (MegaOpen Companion) can read
 * it by itself in the background. The host reads one request and cuts one run of bits out of the
 * answer, scaled as value · 10^dec = raw · mul / div + add in whole numbers; so only a value made
 * of one mnemonic by a straight-line formula fits, read by a plain `21 xx` / `22 xx xx` request.
 * Where the bits are and how they scale comes from the database (pyren's getHexVal, the formula).
 * Pure: tests/watch.test.ts.
 */
import { calculate } from '../db/calc.ts';
import type { DataRef, EcuDef, Mnemonic } from '../db/ecuDef.ts';

/** What the host is asked to read (`MODiag.watch`; MegaOpen's ddt/WatchRow.from takes it). */
export interface WatchAsk {
  /** The ECU's request id, 3 hex digits. */
  tx: string;
  req: string;
  /** The first bit of the value: `byte` from 1 (the answer's service byte), `bit` from the byte's MSB. */
  byte: number;
  bit: number;
  len: number;
  signed: boolean;
  mul: number;
  div: number;
  add: number;
  /** Decimals of the scaled value. */
  dec: number;
  /** The dealer's number of the value ("PR035"): the host names its row by it. */
  code: string;
  label: string;
  unit: string;
  /** A state: the scaled value -> its text, in the language on show. */
  texts?: Record<string, string>;
}

/** Why a value cannot be read constantly. */
export type WatchNo = 'kind' | 'several' | 'request' | 'bits' | 'formula';

export const WATCH_NO: Record<WatchNo, string> = {
  kind: 'це не параметр і не стан',
  several: 'значення рахується з кількох величин',
  request: 'його запит не просте читання (21 / 22) або блок не на шині CAN',
  bits: 'воно ширше за 32 біти або записане молодшим байтом уперед',
  formula: 'його формула не лінійна або дає текст',
};

const INT32 = 2 ** 31;
const whole = (x: number) => Math.abs(x - Math.round(x)) < 1e-6;
const gcd = (a: number, b: number): number => (b === 0 ? Math.abs(a) : gcd(b, a % b));

/** `x` as a fraction (continued fractions, a denominator up to a million); null when it is not one. */
function fraction(x: number): [number, number] | null {
  let [p0, q0, p1, q1] = [0, 1, 1, 0];
  let r = x;
  for (let i = 0; i < 40; i++) {
    const a = Math.floor(r);
    [p0, q0, p1, q1] = [p1, q1, a * p1 + p0, a * q1 + q0];
    if (q1 > 1e6) return null;
    if (Math.abs(x - p1 / q1) <= 1e-9 * Math.max(1, Math.abs(x))) return [p1, q1];
    if (r === a) return null;
    r = 1 / (r - a);
  }
  return null;
}

/** Where a mnemonic's first bit is in the answer, as pyren's getHexVal cuts it (db/values.ts mnemonicHex). */
export function firstBit(m: Pick<Mnemonic, 'startByte' | 'startBit' | 'bits'>): { byte: number; bit: number } {
  const bytes = Math.floor((m.bits + m.startBit - 1) / 8) + 1;
  const rshift = ((bytes + 1) * 8 - (m.bits + m.startBit)) % 8;
  const first = bytes * 8 - rshift - m.bits;
  return { byte: m.startByte + Math.floor(first / 8), bit: first % 8 };
}

/** value = k · raw + a as whole numbers at `dec` decimals; null when it does not fit. */
export function scale(k: number, a: number): { mul: number; div: number; add: number; dec: number } | null {
  const fit = (dec: number, exact: boolean) => {
    const A = a * 10 ** dec;
    const K = k * 10 ** dec;
    if (!whole(A) || (exact && !whole(K))) return null;
    const f = fraction(K);
    if (!f || f[0] === 0) return null;
    const g = gcd(f[0], f[1]) || 1;
    const [mul, div, add] = [f[0] / g, f[1] / g, Math.round(A)];
    return Math.abs(mul) < INT32 && div < INT32 && Math.abs(add) < INT32 ? { mul, div, add, dec } : null;
  };
  // Every value exact at the fewest decimals; else two or three decimals, cut as the screen rounds.
  for (let dec = 0; dec <= 3; dec++) {
    const s = fit(dec, true);
    if (s) return s;
  }
  return fit(2, false) ?? fit(3, false);
}

/** `ref` of the ECU at `tx` on `bus` as the host can read it constantly, or why not. */
export function watchAsk(def: EcuDef, ref: DataRef, ecu: { tx: string; bus: string }): WatchAsk | WatchNo {
  const item = ref.type === 'Parameter' ? def.parameters[ref.name] : ref.type === 'State' ? def.states[ref.name] : undefined;
  if (!item) return 'kind';
  if (item.mnemos.length !== 1) return 'several';
  const m = def.mnemonics[item.mnemos[0]];
  const service = m ? def.services[m.serviceIds[m.serviceIds.length - 1] ?? ''] : undefined;
  const req = (m?.request ?? '').replace(/\s/g, '').toUpperCase();
  if (!m || !service || service.params.length > 0 || ecu.bus !== 'can' || !/^[0-9A-F]{3}$/i.test(ecu.tx)) return 'request';
  if (!/^(21|22)([0-9A-F]{2}){1,6}$/.test(req)) return 'request';
  if (m.bits < 1 || m.bits > 32 || (m.littleEndian && m.bits > 8)) return 'bits';
  if (item.computation.includes('$(')) return 'formula';

  // The mnemonic as a number, the way values.ts reads it: signed only for a whole SNUM8/16/32.
  const signed = /^SNUM(8|16|32)$/.test(m.type) && m.bits === Number(m.type.slice(4));
  const lo = signed ? -(2 ** (m.bits - 1)) : 0;
  const hi = signed ? 2 ** (m.bits - 1) - 1 : 2 ** m.bits - 1;
  const f = (raw: number): number | null => {
    try {
      const v = calculate(item.computation, { [m.name]: raw }).value;
      return typeof v === 'number' && Number.isFinite(v) ? v : null;
    } catch {
      return null;
    }
  };
  const a = f(0);
  const one = f(1);
  if (a === null || one === null) return 'formula';
  const k = one - a;
  // every value of a narrow one (a flag's two values are always a line), samples of a wide one
  const probe = m.bits <= 8 ? Array.from({ length: hi - lo + 1 }, (_, i) => lo + i) : [lo, hi, 2, 3, Math.floor(hi / 2), Math.floor(hi / 3)];
  for (const raw of probe) {
    const v = f(raw);
    if (v === null || Math.abs(v - (a + k * raw)) > 1e-6 * Math.max(1, Math.abs(v))) return 'formula';
  }
  const s = scale(k, a);
  if (!s) return 'formula';
  return {
    tx: ecu.tx.toUpperCase(), req, ...firstBit(m), len: m.bits, signed, ...s,
    code: item.codeMR || item.name, label: item.label || item.name, unit: 'unit' in item ? item.unit : '',
    ...('values' in item && Object.keys(item.values).length ? { texts: item.values } : {}),
  };
}

/** The row among the host's (`MODiag.watched()`) that reads the same bits as `ask`. */
export const watchedAs = <T extends { tx: string; req: string; byte: number; bit: number; len: number }>(rows: T[], ask: WatchAsk): T | undefined =>
  rows.find((r) => r.tx.toUpperCase() === ask.tx && r.req.toUpperCase() === ask.req && r.byte === ask.byte && r.bit === ask.bit && r.len === ask.len);
