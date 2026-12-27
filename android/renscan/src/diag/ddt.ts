/**
 * DDT2000's blocks (tools/gen_ddt_screens.py): the file picked by the block's identification, its
 * values cut out of a reply and put into a request, as pyren3's mod_ddt_ecu does. Bytes are DDT's:
 * byte 1 is the first (the service); a big-endian item's bit 0 is its first byte's MSB, a
 * little-endian item's the LSB (the app's own DdtDecode.kt reads the same way).
 */
import { boardNever, needsArm } from './boardLink.ts';
import { READ_SERVICES } from './link.ts';
import type { Risk } from './risk.ts';
import { VIN_RULE, VIN_WRONG, vinWithCrc } from './session.ts';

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

// --- writes: nothing goes that was not read from the block just now or given by the person -------------

export const isWrite = (b: string): boolean => /^(3B|2E)/i.test(b);
const headOf = (b: string): number => (/^2E/i.test(b) ? 6 : 4);

/** The value of the file a list's text names: the text itself, or its beginning before a remark. */
function named(file: DdtFile, text: string): string | null {
  if (file.data[text]) return text;
  const l = Object.keys(file.data).filter((k) => k.length > 3 && text.startsWith(k) && /^\s*(\(|:)/.test(text.slice(k.length)));
  return l.sort((a, b) => b.length - a.length)[0] ?? null;
}

/** A write of «which one, then its value» (the UCH's «Ecriture d'un bit»): its two items; null: another one. */
export function listOf(file: DdtFile, q: Pick<DdtRequest, 'b' | 's'>): { which: string; value: string } | null {
  if (!isWrite(q.b) || q.s.length !== 2) return null;
  const [a, b] = [...q.s].sort((x, y) => x[1] * 8 + x[2] - y[1] * 8 - y[2]);
  if (file.data[a[0]].k !== 'e' || file.data[b[0]].k === 'e' || readerOf(file, a[0])) return null;
  return Object.values(file.data[a[0]].e!).some((t) => named(file, t) !== null) ? { which: a[0], value: b[0] } : null;
}

/** One value picked by such a list. */
export interface Picked {
  data: string;
  raw: bigint;
}
/** Which value of the file the list's key stands for; null: the file does not say. */
export function pickedName(file: DdtFile, q: Pick<DdtRequest, 'b' | 's'>, key: bigint): string | null {
  const l = listOf(file, q);
  const text = l ? file.data[l.which].e![String(key)] : undefined;
  return text === undefined ? null : named(file, text);
}

/** The write that sets the picked value; null: the list has it not, or the value does not fit. */
export function pickedWrite(file: DdtFile, tx: string, name: string, p: Picked): string | null {
  const q = file.req[name];
  const l = q ? listOf(file, q) : null;
  const key = l && Object.entries(file.data[l.which].e!).find(([, t]) => named(file, t) === p.data)?.[0];
  if (!l || key === undefined || key === null) return null;
  // «On» of the UCH's one-bit configurations is FF in the diagnostic base (3B A0 xx FF); pyren sends the bit, 01.
  const raw = tx.toUpperCase() === '745' && q.b.startsWith('3BA0') && file.data[p.data].bits === 1 && p.raw === 1n ? 0xffn : p.raw;
  if (raw >= 1n << BigInt(file.data[l.value].bits)) return null;
  return packRequest(file, q, { [l.which]: BigInt(key), [l.value]: raw });
}

/** The write of the VIN: 17 signs right after the identifier, and as a rule their check bytes at the end. */
const isVin = (b: string): boolean => /^(3B81|2EF190)/i.test(b);
const vinItem = (file: DdtFile, q: DdtRequest): DdtItem | undefined =>
  q.s.find((i) => file.data[i[0]].bits === 136 && i[1] === headOf(q.b) / 2 + 1 && i[2] === 0);

/** Bits of a write after its first named value that DDT gives no name to: what they are is not known. */
function loose(file: DdtFile, q: DdtRequest): number {
  if (!q.s.length) return 0;
  let bits = '0'.repeat(q.b.length);
  for (const i of q.s) bits = putRaw(bits, file.data[i[0]], i, (1n << BigInt(file.data[i[0]].bits)) - 1n);
  const from = Math.min(...q.s.map((i) => i[1])) - 1;
  return [...bits.slice(from * 2)].reduce((n, c) => n + 4 - parseInt(c, 16).toString(2).replace(/0/g, '').length, 0);
}
/** Do the write and the read of its record have every value in the same place? */
function alike(file: DdtFile, q: DdtRequest): boolean {
  const read = Object.values(file.req).filter((r) => r.b === recordOf(file, q.b));
  return read.length > 0 && q.s.every((i) => read.every((r) => r.r.every((x) => x[0] !== i[0] || (x[1] === i[1] && x[2] === i[2] && x[3] === i[3]))));
}
const looseText = (n: number): string => `Запис закрито: DDT не називає в ньому ${n} біт, а теперішні взяти з блока не можна. Пішли б байти з бази.`;

/** Why the file alone gives no way to know what a write replaces, in words; '' it does. */
export function blindWrite(file: DdtFile, q: DdtRequest): string {
  if (!isWrite(q.b)) return '';
  if (q.b.length <= headOf(q.b) && !recordOf(file, q.b)) return 'Запис закрито: це наказ без даних. DDT не каже, що він стирає або міняє, і не вміє цього прочитати: старих значень було б не зберегти й не повернути.';
  if (q.s.length === 0 && /^(3B81|2EF190)/i.test(q.b)) return 'Запис закрито: DDT не має тут поля для VIN, у блок пішли б нулі.';
  if (q.s.length === 0) return recordOf(file, q.b) ? '' : 'Запис закрито: DDT не називає, що саме він змінює, і не вміє прочитати теперішні дані.';
  if (isVin(q.b) && (q.b.length !== headOf(q.b) + 38 || !vinItem(file, q))) return 'Запис закрито: VIN у цьому запиті DDT стоїть не так, як його перевіряє блок, контрольну суму не порахувати.';
  if (listOf(file, q)) return '';
  if (loose(file, q) && !alike(file, q)) return looseText(loose(file, q));
  if (recordOf(file, q.b)) return '';
  const no = q.s.filter((i) => !readerOf(file, i[0])).map((i) => `«${i[0]}»`);
  return no.length ? `Запис закрито: DDT не вміє прочитати з блока теперішнє значення ${no.slice(0, 3).join(', ')}${no.length > 3 ? ` і ще ${no.length - 3}` : ''}.` : '';
}

/** What was read from the block for a write: the values by name (null: not given), the record it changes ('' none). */
export interface Now {
  values: Map<string, bigint | null>;
  record: string;
}
/** The value as the block has it: by its reader, else out of the record of the same identifier and length. */
export function valueNow(file: DdtFile, q: DdtRequest, name: string, now: Now): bigint | null {
  const read = now.values.get(name) ?? null;
  const it = q.s.find((i) => i[0] === name);
  const own = read === null && it && now.record ? writeBack(q.b, now.record) : null;
  return own && it ? rawOf(own, file.data[name], it) : read;
}
/** The values to read before the write `q` with `given`; a list's value is the one picked. */
export function wanted(file: DdtFile, q: DdtRequest, given: Record<string, bigint | undefined>): string[] {
  const l = listOf(file, q);
  if (!l) return q.s.map((i) => i[0]);
  const key = given[l.which];
  if (key === undefined) throw new Error(`«${l.which}»: виберіть, що змінити`);
  const data = pickedName(file, q, key);
  if (data === null || !readerOf(file, data)) throw new Error('Запис не зроблено: DDT не вміє прочитати теперішнє значення цього пункту.');
  return [data];
}

export interface FilledWrite {
  hex: string;
  items: { name: string; was: bigint; now: bigint }[];
  /** The request that puts back what the block has now; null: there is none. */
  undo: string | null;
  pick?: Picked;
  /** Bits before the first value (which one it is), as the base has them. */
  unnamed: number;
  /** Of a VIN: its check bytes, counted here. */
  crc?: string;
}

/**
 * The write with the block's own values in it, but those `given`. Throws in words when a value was not read.
 * `exact`: a request to go bit for bit as it is (the way back).
 */
export function fillWrite(file: DdtFile, tx: string, name: string, given: Record<string, bigint | undefined>, now: Now, exact = ''): FilledWrite {
  const q = file.req[name];
  const names = wanted(file, q, given);
  const no = names.filter((n) => valueNow(file, q, n, now) === null);
  if (no.length) throw new Error(`Запис не зроблено: блок не віддав теперішнього значення ${no.map((n) => `«${n}»`).join(', ')}.`);
  const was = (n: string) => valueNow(file, q, n, now)!;
  const l = listOf(file, q);
  if (l) {
    const v = given[l.value];
    if (v === undefined) throw new Error(`«${l.value}»: поле порожнє`);
    const data = names[0];
    const bit = file.data[data].bits === 1;
    if (bit ? v > 1n && v !== 0xffn : v >= 1n << BigInt(file.data[data].bits)) throw new Error(`«${data}»: ${bit ? 'тут 0 або 255' : 'завелике значення'}`);
    const raw = bit && v > 0n ? 1n : v;
    const hex = exact || pickedWrite(file, tx, name, { data, raw });
    if (hex === null) throw new Error(`«${data}»: цього значення не записати`);
    return { hex, items: [{ name: data, was: was(data), now: raw }], undo: pickedWrite(file, tx, name, { data, raw: was(data) }), pick: { data, raw }, unnamed: 0 };
  }
  if (q.s.length === 0) {
    if (!now.record) throw new Error('Запис не зроблено: блок не віддав теперішніх даних.');
    return { hex: exact || q.b, items: [], undo: now.record ? writeBack(q.b, now.record) : null, unnamed: 0 };
  }
  // The bits DDT does not name come from the block's record, when it is laid out as the write is.
  const own = alike(file, q) && now.record ? writeBack(q.b, now.record) : null;
  if (!own && loose(file, q)) throw new Error(`Запис не зроблено: блок віддає ці дані іншої довжини, а DDT не називає в запиті ${loose(file, q)} біт.`);
  const base = { ...q, b: own ?? q.b };
  const old = Object.fromEntries(q.s.map((i) => [i[0], was(i[0])]));
  // Two fields may share bits: what the person gave goes in last.
  let hex = exact || packRequest(file, { ...base, b: packRequest(file, base, old) }, given);
  let crc: string | undefined;
  if (isVin(q.b) && !exact) {
    const head = headOf(q.b);
    const vin = (hex.slice(head, head + 34).match(/../g) ?? []).map((b) => String.fromCharCode(parseInt(b, 16))).join('').toUpperCase();
    if (!VIN_RULE.test(vin)) throw new Error(VIN_WRONG);
    hex = hex.slice(0, head) + vinWithCrc(vin);
    crc = hex.slice(-4);
  }
  let bits = '0'.repeat(q.b.length);
  for (const i of q.s) bits = putRaw(bits, file.data[i[0]], i, (1n << BigInt(file.data[i[0]].bits)) - 1n);
  const covered = [...bits.slice(headOf(q.b))].reduce((n, c) => n + parseInt(c, 16).toString(2).replace(/0/g, '').length, 0);
  return {
    hex, undo: packRequest(file, base, old),
    items: q.s.map((i) => ({ name: i[0], was: was(i[0]), now: rawOf(hex, file.data[i[0]], i)! })),
    unnamed: own ? 0 : (q.b.length - headOf(q.b)) * 4 - covered,
    ...(crc ? { crc } : {}),
  };
}

/** What the writes put at stake, for the warnings; `752` is the airbag's block. */
export function ddtRisks(tx: string, file: DdtFile, sends: { name: string; hex: string }[]): Risk[] {
  const w = sends.filter((s) => isWrite(s.hex));
  const vin = w.some((s) => /^(3B81|2EF190)/i.test(s.hex) || file.req[s.name]?.s.some((i) => /\bV\.?I\.?N\b/i.test(i[0])));
  return [...(tx.toUpperCase() === '752' ? ['airbag' as const] : []), ...(vin ? ['vin' as const] : []), ...(w.length ? ['config' as const] : [])];
}
