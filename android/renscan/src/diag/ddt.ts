/**
 * DDT2000's blocks (tools/gen_ddt_screens.py): the file picked by the block's identification, its
 * values cut out of a reply and put into a request, as pyren3's mod_ddt_ecu does. Bytes are DDT's:
 * byte 1 is the first (the service); a big-endian item's bit 0 is its first byte's MSB, a
 * little-endian item's the LSB (the app's own DdtDecode.kt reads the same way).
 */
import { boardNever, needsArm } from './boardLink.ts';
import { READ_SERVICES } from './link.ts';

export interface DdtHead {
  f: string;
  name: string;
  fn: string;
  tx: string;
  rx: string;
  /** [diagversion, supplier, soft, version]; `?` stands for any character. */
  ids: string[][];
}
/** [data, first byte, bit, 1 little-endian] */
export type DdtItem = [string, number, number, number];
export interface DdtRequest {
  b: string;
  /** Sent by hand only. */
  m?: 1;
  s: DdtItem[];
  r: DdtItem[];
}
export interface DdtData {
  bits: number;
  /** n number, e list, a text, h hex, B binary */
  k: 'n' | 'e' | 'a' | 'h' | 'B';
  sg?: 1;
  st?: number;
  of?: number;
  dv?: number;
  dec?: number;
  u?: string;
  e?: Record<string, string>;
  c?: string;
}
export type DdtElement = ['t', string] | ['d', string, string] | ['i', string, string] | ['b', string, [string, number][], string];
export interface DdtScreen {
  n: string;
  c: string;
  pre: string[];
  l: DdtElement[];
}
export interface DdtFile {
  req: Record<string, DdtRequest>;
  data: Record<string, DdtData>;
  scr: DdtScreen[];
}

// --- which file ---------------------------------------------------------------------------------

export interface DdtIdent {
  diag: string;
  supplier: string;
  soft: string;
  version: string;
}

const ascii = (hex: string): string => (hex.match(/../g) ?? []).map((b) => String.fromCharCode(parseInt(b, 16))).join('').replace(/\0/g, '').trim();

/** From `21 80`, as pyren; null: too short for it. */
export function identOf2180(rsp: string): DdtIdent | null {
  if (!rsp.startsWith('6180') || rsp.length < 40) return null;
  return { diag: String(parseInt(rsp.slice(14, 16), 16)), supplier: ascii(rsp.slice(16, 22)), soft: rsp.slice(32, 36), version: rsp.slice(36, 40) };
}

/** From `22 F1 A0`, `F1 8A`, `F1 94`, `F1 95`: a block without `21 80`. */
export function identOf22(a0: string, supplier: string, soft: string, version: string): DdtIdent | null {
  const data = (r: string) => (r.startsWith('62') ? r.slice(6) : '');
  if (!data(a0)) return null;
  return { diag: String(parseInt(data(a0).slice(0, 2), 16)), supplier: ascii(data(supplier)), soft: ascii(data(soft)), version: ascii(data(version)) };
}

function apart(a: string, b: string): number {
  const n = Math.max(a.length, b.length);
  let d = 0;
  for (let i = 0; i < n; i++) if ((b[i] ?? ' ') !== '?' && (a[i] ?? ' ') !== (b[i] ?? ' ')) d++;
  return n ? d / n : 0;
}

/** The files of the block's address, the nearest first; `far` 0 = one of the file's own versions. */
export function pickDdt(heads: DdtHead[], tx: string, id: DdtIdent | null): { head: DdtHead; far: number }[] {
  const far = (h: DdtHead) =>
    id ? Math.min(1, ...h.ids.map((i) => apart(id.diag, i[0]) * 0.35 + apart(id.supplier, i[1]) * 0.35 + apart(id.soft, i[2]) * 0.15 + apart(id.version, i[3]) * 0.15)) : 1;
  return heads.filter((h) => h.tx === tx.toUpperCase()).map((head) => ({ head, far: far(head) })).sort((a, b) => a.far - b.far);
}

// --- values -------------------------------------------------------------------------------------

/** Texts and byte strings go in the order they are sent, whatever the file's endian. */
const inOrder = (d: DdtData, bit: number): boolean => d.k === 'a' || (d.k === 'h' && bit === 0 && d.bits % 8 === 0 && d.bits > 8);

function place(d: DdtData, [, byte, bit, little]: DdtItem): { at: number; len: number; le: boolean; shift: bigint; mask: bigint } {
  const len = Math.ceil((bit + d.bits) / 8);
  const le = little === 1 && !inOrder(d, bit);
  return { at: byte - 1, len, le, shift: BigInt(le ? bit : 8 * len - bit - d.bits), mask: (1n << BigInt(d.bits)) - 1n };
}
const swap = (hex: string): string => (hex.match(/../g) ?? []).reverse().join('');

/** The item's bits in `hex` (a reply, or a request); null: it is too short. */
export function rawOf(hex: string, d: DdtData, item: DdtItem): bigint | null {
  const p = place(d, item);
  const cut = hex.slice(p.at * 2, (p.at + p.len) * 2);
  if (p.at < 0 || p.len < 1 || cut.length !== p.len * 2) return null;
  return (BigInt(`0x${p.le ? swap(cut) : cut}`) >> p.shift) & p.mask;
}

/** `hex` with the item's bits set to `raw`; the other bits stay. */
export function putRaw(hex: string, d: DdtData, item: DdtItem, raw: bigint): string {
  const p = place(d, item);
  const cut = hex.slice(p.at * 2, (p.at + p.len) * 2);
  if (p.at < 0 || cut.length !== p.len * 2) throw new Error(`«${item[0]}» не вміщається в запит`);
  if (raw < 0n || raw > p.mask) throw new Error(`«${item[0]}»: завелике значення`);
  const v = (BigInt(`0x${p.le ? swap(cut) : cut}`) & ~(p.mask << p.shift)) | (raw << p.shift);
  const out = v.toString(16).toUpperCase().padStart(p.len * 2, '0');
  return hex.slice(0, p.at * 2) + (p.le ? swap(out) : out) + hex.slice((p.at + p.len) * 2);
}

const signed = (raw: bigint, d: DdtData): bigint => (d.sg && raw >> BigInt(d.bits - 1) === 1n ? raw - (1n << BigInt(d.bits)) : raw);
const unsigned = (v: bigint, d: DdtData): bigint => (v < 0n ? v + (1n << BigInt(d.bits)) : v);

/** The digits a number is shown with: the file's, or what its step needs. */
function decimals(d: DdtData): number {
  if (d.dec !== undefined) return d.dec;
  const q = Math.abs((d.st ?? 1) / (d.dv ?? 1));
  const whole = (x: number) => Math.abs(x - Math.round(x)) < 1e-9;
  if (whole(q) && whole((d.of ?? 0) / (d.dv ?? 1))) return 0;
  return q >= 1 || q === 0 ? 1 : Math.min(6, Math.max(1, Math.ceil(-Math.log10(q) - 1e-9)));
}

/** The value as shown and as typed (the unit is `d.u`). */
export function textOf(raw: bigint, d: DdtData): string {
  const hex = raw.toString(16).toUpperCase().padStart(Math.ceil(d.bits / 4), '0');
  switch (d.k) {
    case 'e': return d.e?.[String(signed(raw, d))] ?? `0x${hex}`;
    case 'n': return ((Number(signed(raw, d)) * (d.st ?? 1) + (d.of ?? 0)) / (d.dv ?? 1)).toFixed(decimals(d));
    case 'a': return (hex.match(/../g) ?? []).map((b) => { const c = parseInt(b, 16); return c > 31 && c < 127 ? String.fromCharCode(c) : '.'; }).join('').trim();
    case 'B': return raw.toString(2).padStart(d.bits, '0');
    default: return `0x${hex}`;
  }
}

/** What was typed, as the item's bits. A list takes its key. Throws in words. */
export function rawFrom(text: string, d: DdtData): bigint {
  const t = text.trim();
  const top = 1n << BigInt(d.bits);
  const fit = (v: bigint): bigint => {
    const lo = d.sg ? -(top >> 1n) : 0n;
    const hi = d.sg ? (top >> 1n) - 1n : top - 1n;
    if (v < lo || v > hi) throw new Error('значення не вміщається в це поле');
    return unsigned(v, d);
  };
  if (d.k === 'a') {
    const n = d.bits / 8;
    if (t.length > n || /[^\x20-\x7e]/.test(t)) throw new Error(`до ${n} латинських знаків`);
    return BigInt(`0x${[...t.padEnd(n, ' ')].map((c) => c.charCodeAt(0).toString(16).padStart(2, '0')).join('')}`);
  }
  if (/^0x[0-9a-f]+$/i.test(t)) {
    const v = BigInt(t);
    if (v >= top) throw new Error('значення не вміщається в це поле');
    return v;
  }
  if (d.k === 'e' && /^-?\d+$/.test(t)) return fit(BigInt(t));
  if (d.k === 'B' && /^[01]+$/.test(t)) return fit(BigInt(`0b${t}`));
  if (d.k === 'h' && /^[0-9a-f]+$/i.test(t)) return fit(BigInt(`0x${t}`));
  if (d.k === 'n' && /^-?\d+([.,]\d+)?$/.test(t)) {
    const v = (Number(t.replace(',', '.')) * (d.dv ?? 1) - (d.of ?? 0)) / (d.st ?? 1);
    return fit(BigInt(Math.round(v)));
  }
  throw new Error(d.k === 'n' ? 'потрібне число' : d.k === 'B' ? 'потрібні нулі й одиниці' : 'потрібне шістнадцяткове значення');
}

/** The request `q` with these values in it; what is not given stays as the base has it. */
export function packRequest(file: DdtFile, q: DdtRequest, values: Record<string, bigint | undefined>): string {
  let b = q.b;
  for (const it of q.s) {
    const v = values[it[0]];
    if (v !== undefined) b = putRaw(b, file.data[it[0]], it, v);
  }
  return b;
}

// --- requests -----------------------------------------------------------------------------------

/** Only reads, needs no word from the person and no arm. */
export const isRead = (b: string): boolean => READ_SERVICES.includes(b.slice(0, 2)) && !needsArm(b);
/** Asked again and again while a screen is open: a read with nothing to fill in, not marked «by hand». */
export const isLive = (q: DdtRequest): boolean => isRead(q.b) && !q.m && q.s.length === 0;

/** The request that reads `name`, the live ones and those of a record first. */
export function readerOf(file: DdtFile, name: string): string | null {
  const rank = (q: DdtRequest) => (isLive(q) ? 0 : 2) + (/^2[12]/.test(q.b) ? 0 : 1);
  const l = Object.entries(file.req).filter(([, q]) => isRead(q.b) && q.s.length === 0 && q.r.some((i) => i[0] === name)).sort((a, b) => rank(a[1]) - rank(b[1]));
  return l[0]?.[0] ?? null;
}

/** `3B id..` -> the file's `21 id`, `2E id id..` -> `22 id id`: the record a write changes. */
export function recordOf(file: DdtFile, b: string): string | null {
  const want = b.startsWith('3B') ? `21${b.slice(2, 4)}` : b.startsWith('2E') ? `22${b.slice(2, 6)}` : '';
  return want && Object.values(file.req).some((q) => q.b === want) ? want : null;
}

/** The write that puts a block's answer to [recordOf]'s read back; null: the two are not of one length. */
export function writeBack(b: string, record: string): string | null {
  const head = b.startsWith('2E') ? 6 : 4;
  return record.slice(2, head) === b.slice(2, head) && record.length === b.length ? b.slice(0, head) + record.slice(head) : null;
}

/** The after-sales code of the UCH goes to the car's bus, so into the CAN log and the cloud: never sent (KeySecrets.kt). */
export const carriesKeyCode = (tx: string, q: DdtRequest): boolean => tx.toUpperCase() === '745' && q.s.some((i) => /code apv/i.test(i[0]));

/** Why this request cannot go at all, in words; '' it can. */
export function whyNot(tx: string, q: DdtRequest): string {
  if (carriesKeyCode(tx, q)) return 'Цей запит несе код ключа (APV). Він потрапив би в запис CAN і в хмару, тому застосунок його не надсилає.';
  if (!boardNever(q.b)) return '';
  return q.b.startsWith('10')
    ? `Заводську сесію ${q.b.slice(0, 2)} ${q.b.slice(2, 4)} плата MegaOpen 2.0.15 не пропускає.`
    : `Запит ${q.b.slice(0, 2)} ${q.b.slice(2, 4)} плата MegaOpen 2.0.15 не пропускає.`;
}

/** pyren's own screen of one request: what it answers, what goes into it, a button. */
export const requestScreen = (name: string, q: DdtRequest): DdtScreen => ({
  n: name, c: '', pre: [],
  l: [...q.r.map((i): DdtElement => ['d', i[0], name]), ...q.s.map((i): DdtElement => ['i', i[0], name]), ...(isLive(q) ? [] : [['b', isRead(q.b) ? 'Прочитати' : 'Надіслати', [[name, 0]], ''] as DdtElement])],
});
