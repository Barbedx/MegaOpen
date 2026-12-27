/**
 * What a command is about to change, read before it goes, kept, and read again after it. Which values
 * those are is the base's word: the data list of the command, the reading request with the same
 * identifier as the write (`3B 81` -> `21 81`, `2E xxxx` -> `22 xxxx`) when the base has one, and the
 * requests by which the base reads what the block's other commands of the same write change.
 */
import type { Command, DataRef, EcuDef } from '../db/ecuDef.ts';
import { readDataRef, requestsFor } from '../db/values.ts';
import { BoardRefused } from './boardLink.ts';
import type { EcuSession } from './session.ts';

export interface BeforeRow {
  code: string;
  label: string;
  /** As the screen shows it, '' not read. */
  text: string;
}

export interface Before {
  at: string;
  /** The first `own` are the command's own values, the rest is what else stands in the same answers. */
  rows: BeforeRow[];
  own: number;
  /** Each request with the block's whole answer. */
  raw: Record<string, string>;
  /** Requests the app does not make: their answers hold the key's secrets. */
  secret?: string[];
}

/** What to read before a command and after it. Nothing in it: the base does not say where to look. */
export interface Touched {
  refs: DataRef[];
  own: number;
  pages: string[];
}

/**
 * What the S3000 of this car (10088) has learned, by pyren's codes: the throttle's stops and whether they
 * are learned, the released pedal, the idle, the mixture, the flywheel's target. The base does not tie them
 * to its reset (RZ005, `11FF`; DDT S3000_A791: «Reinit des Apprentissages»), so the list is here.
 */
const LEARNED: Record<string, string[]> = { '10088': ['ET051', 'PR096', 'PR097', 'PR112', 'PR090', 'PR144', 'ET089'] };

const itemOf = (def: EcuDef, r: DataRef) =>
  r.type === 'State' ? def.states[r.name] : r.type === 'Parameter' ? def.parameters[r.name] : r.type === 'Identification' ? def.identifications[r.name] : undefined;
const codeOf = (def: EcuDef, r: DataRef): string => itemOf(def, r)?.codeMR ?? r.name;

const requestsOfCommand = (def: EcuDef, c: Command): string[] =>
  c.serviceIds.map((id) => def.services[id]?.startReq.toUpperCase() ?? '').filter((r) => r !== '');

/** `3B81`, `2E1234`: what a write names; '' not a write by identifier. */
export const writeId = (req: string): string => (/^3B/i.test(req) ? req.slice(0, 4) : /^2E/i.test(req) ? req.slice(0, 6) : '').toUpperCase();
const readOf = (id: string): string => (id.startsWith('3B') ? `21${id.slice(2)}` : `22${id.slice(2)}`);

/** The values the base ties to `command`; none: it names none (an actuator test, the faults). */
export function changedBy(def: EcuDef, command: string): DataRef[] {
  const c = def.commands[command];
  if (!c) return [];
  const own = c.datarefs.filter((r) => itemOf(def, r) !== undefined);
  if (own.length) return own;
  if (!requestsOfCommand(def, c).some((r) => r.startsWith('11'))) return [];
  const codes = LEARNED[def.info.name] ?? [];
  const find = (type: string, items: { name: string; codeMR: string }[]): DataRef[] =>
    items.filter((x) => codes.includes(x.codeMR)).map((x) => ({ name: x.name, type }));
  return [...find('State', Object.values(def.states)), ...find('Parameter', Object.values(def.parameters))].sort(
    (a, b) => codes.indexOf(codeOf(def, a)) - codes.indexOf(codeOf(def, b)),
  );
}

const writeIds = (def: EcuDef, c: Command): string[] => [...new Set(requestsOfCommand(def, c).map(writeId).filter((x) => x !== ''))];

/** The requests by which the base reads what a write of `id` (`3B0D`) changes; [] it reads none of it. */
export function readersOf(def: EcuDef, id: string): string[] {
  const read = readOf(id);
  const known = def.dataIds[id.startsWith('2E') ? id.slice(2) : ''] !== undefined || Object.values(def.services).some((s) => s.params.length === 0 && s.startReq.toUpperCase() === read);
  const out = new Set(known ? [read] : []);
  for (const o of Object.values(def.commands)) {
    const theirs = writeIds(def, o);
    if (theirs.length !== 1 || theirs[0] !== id) continue;
    for (const r of requestsFor(def, o.datarefs)) out.add(r.toUpperCase());
  }
  return [...out];
}

/** The requests that read what `command` writes; [] for a command that writes nothing by identifier. */
export function pagesOf(def: EcuDef, command: string): string[] {
  const c = def.commands[command];
  return c ? [...new Set(writeIds(def, c).flatMap((id) => readersOf(def, id)))] : [];
}

/** The records `c` writes and the base has no way to read: the copy would lack them. [] it reads them all. */
export const blind = (def: EcuDef, c: Command): string[] => writeIds(def, c).filter((id) => readersOf(def, id).length === 0);

/** Why the command is closed whatever the block answers, in words; '' it is not. */
export function closed(def: EcuDef, c: Command): string {
  if (hollow(def, c)) return `Запис закрито: у базі він без значень, у блок пішли б нулі (${requestsOfCommand(def, c).join(', ')}).`;
  const no = blind(def, c);
  return no.length ? `Запис закрито: база не вміє прочитати, що зараз у ${no.map((id) => `${id.slice(0, 2)} ${id.slice(2)}`).join(', ')}. Старих значень було б не зберегти й не повернути.` : '';
}

export function touched(def: EcuDef, command: string): Touched {
  const own = changedBy(def, command);
  const pages = pagesOf(def, command);
  const names = new Set(own.map((r) => `${r.type} ${r.name}`));
  const refs = [...own];
  const add = (type: string, items: { name: string; label: string; agcdRef: string }[]) => {
    for (const x of items) {
      const ref = { name: x.name, type };
      const reqs = requestsFor(def, [ref]).map((r) => r.toUpperCase());
      if (x.label && !x.agcdRef.endsWith('FF') && reqs.length && reqs.every((r) => pages.includes(r)) && !names.has(`${type} ${x.name}`)) refs.push(ref);
    }
  };
  if (pages.length) {
    add('Identification', Object.values(def.identifications));
    add('State', Object.values(def.states));
    add('Parameter', Object.values(def.parameters));
  }
  return { refs, own: own.length, pages };
}

/** `t` read from the block now. A value that did not come is a row with an empty text. */
export async function readBefore(session: EcuSession, t: Touched, at: string): Promise<Before> {
  const { def } = session;
  const hex = await session.read(t.refs, { fresh: true });
  const raw: Record<string, string> = {};
  const secret: string[] = [];
  for (const req of new Set([...requestsFor(def, t.refs).map((r) => r.toUpperCase()), ...t.pages])) {
    try {
      const rsp = await session.link.request(req); // from the link's cache, when just read
      if (rsp && !rsp.startsWith('7F')) raw[req] = rsp;
    } catch (e) {
      // The app never lets the key's secrets out: that answer is not kept, the rest is.
      if (!(e instanceof BoardRefused && e.code === 'key_secret')) throw e;
      secret.push(req);
    }
  }
  const rows = t.refs.map((ref) => {
    const r = readDataRef(def, ref, { hex });
    return { code: codeOf(def, ref), label: r?.label || ref.name, text: r?.ok ? `${r.text} ${r.unit}`.trim() : '' };
  });
  return { at, rows, own: t.own, raw, ...(secret.length ? { secret } : {}) };
}

const plain = (s: string): string => s.toUpperCase().replace(/[^\p{L}\p{N}]/gu, '');

/** Which value of the command's list the block has now: the one named as its state is; '' cannot say. */
export function currentInput(c: Pick<Command, 'inputs'>, b: Before | null): string {
  const now = (b?.rows ?? []).slice(0, b?.own ?? 0).map((r) => plain(r.text)).filter((x) => x !== '');
  const hits = Object.entries(c.inputs).filter(([, label]) => now.includes(plain(label)));
  return hits.length === 1 ? hits[0][0] : '';
}

export interface Verdict {
  /** The block gives back what was written / something else / the base gives nothing to tell by. */
  st: 'same' | 'differs' | 'unknown';
  /** Values that are not what they were. */
  changed: number;
}

/** What was written against what the block says after it. `sent`: the requests that went. */
export function verify(c: Pick<Command, 'inputs'>, sent: string[], input: string, before: Before, now: Before): Verdict {
  const changed = now.rows.filter((r, i) => r.text !== before.rows[i]?.text).length;
  const say = (st: Verdict['st']): Verdict => ({ st, changed });
  if (Object.keys(now.raw).length === 0) return say('unknown');
  if (input) {
    const got = currentInput(c, now);
    if (got) return say(got === input ? 'same' : 'differs');
  }
  // A record written whole is read whole; only its own reading request says anything of it.
  const writes = sent.filter((r) => writeId(r) !== '');
  const each = writes.map((w): Verdict['st'] => {
    const id = writeId(w);
    const rsp = now.raw[readOf(id)];
    if (w.length === id.length || !rsp || writes.filter((x) => writeId(x) === id).length > 1) return 'unknown';
    if (rsp.slice(id.length).startsWith(w.slice(id.length))) return 'same';
    return id.startsWith('2E') || id === '3B81' || rsp.length === w.length ? 'differs' : 'unknown';
  });
  return say(each.includes('differs') ? 'differs' : each.length > 0 && each.every((x) => x === 'same') ? 'same' : 'unknown');
}

// --- a write never carries what was not read -----------------------------------------------------------

const ownOf = (def: EcuDef, c: Command, read: string) =>
  c.datarefs.flatMap((r) => itemOf(def, r)?.mnemos ?? []).map((m) => def.mnemonics[m]).filter((m) => m !== undefined && m.request.toUpperCase() === read);

/** Does the command write a record (not a test, not a reset)? */
export const replaces = (def: EcuDef, c: Command): boolean => writeIds(def, c).length > 0;

/**
 * The base's write without its values: a record it can read, and zeros where they belong (10014 VP002, 10099 VP031:
 * the VIN and the injectors' codes of zeros). A reset (`RZ`) is meant so.
 */
export const hollow = (def: EcuDef, c: Command): boolean =>
  !c.codeMR.startsWith('RZ') && c.serviceIds.some((id) => {
    const s = def.services[id];
    const w = writeId(s?.startReq ?? '');
    return w !== '' && s.params.length === 0 && /(00){4,}$/.test(s.startReq.slice(w.length)) && Object.values(def.mnemonics).some((m) => m.request.toUpperCase() === readOf(w));
  });

/** The reads of what the command changes that the block did not answer: the copy is whole only when there is none. */
export const unread = (def: EcuDef, t: Touched, b: Before): string[] =>
  [...new Set([...requestsFor(def, t.refs.slice(0, t.own)).map((r) => r.toUpperCase()), ...t.pages])].filter((r) => !b.raw[r]);

/**
 * How many bytes the command's typed value has, when the base does not say: what is left of the block's record of the
 * same identifier, or the only value the command shows. 0: neither tells.
 */
export function typedSize(def: EcuDef, c: Command, b: Before | null): number {
  const s = c.serviceIds.map((id) => def.services[id]).find((x) => x?.params.length === 1);
  const w = writeId(s?.startReq ?? '');
  if (!s || !w) return 0;
  const fixed = s.startReq.length - w.length;
  const own = [...new Set(c.datarefs.flatMap((r) => itemOf(def, r)?.mnemos ?? []))].map((m) => def.mnemonics[m]).filter((m) => m !== undefined);
  const record = (b?.raw[readOf(w)] ?? '').length - w.length;
  if (fixed === 0 && record > 0) return record / 2;
  return own.length === 1 ? Math.ceil(own[0].bits / 8) : 0;
}

/**
 * The requests that put the block back as `first` had it, instead of `reqs`: a record as long as its write goes back
 * whole. null: the two are not of one length, or one record is written piece by piece.
 */
export function restore(reqs: string[], first: Before): string[] | null {
  const ids = reqs.map(writeId);
  const out = reqs.map((req, i) => {
    if (!ids[i]) return req;
    const rsp = first.raw[readOf(ids[i])] ?? '';
    return ids.filter((x) => x === ids[i]).length === 1 && rsp.length === req.length && req.length > ids[i].length ? ids[i] + rsp.slice(ids[i].length) : null;
  });
  return out.every((x) => x !== null) && ids.some((x) => x) ? out : null;
}

/**
 * The command's requests as they go: of a write as long as the block's record only the command's own bits change, the
 * rest is the block's. The base has its own bytes there (10037 CF001 `3B0D xx FF FF`: the two other settings of the roof).
 */
export function keepRest(def: EcuDef, c: Command, reqs: string[], b: Before | null): string[] {
  return reqs.map((req) => {
    const w = writeId(req);
    const own = w ? ownOf(def, c, readOf(w)).filter((m) => (m.startByte - 1) * 2 >= w.length) : [];
    const last = Math.max(0, ...own.map((m) => m.startByte - 1 + Math.ceil((m.startBit + m.bits) / 8)));
    // The value stands past the request: a selector and its value (`3B 11 0A xx`).
    if (!own.length || last * 2 > req.length) return req;
    const places = own.reduce((n, m) => n + m.bits, 0);
    if ((req.length - w.length) * 4 <= places) return req;
    const rsp = b?.raw[readOf(w)] ?? '';
    if (rsp.length !== req.length) {
      const extent = Math.max(...Object.values(def.mnemonics).filter((m) => m.request.toUpperCase() === readOf(w)).map((m) => m.startByte - 1 + Math.ceil((m.startBit + m.bits) / 8)));
      if (extent * 2 > req.length) return req; // the record is longer than the write: a selector and its value (`3B 11 01 xx`), not a record
      throw new Error('Запис не зроблено: блок не віддав теперішніх даних такої самої довжини, решту запису взяти нізвідки.');
    }
    let bits = BigInt(`0x${rsp.slice(w.length)}`);
    const all = BigInt(`0x${req.slice(w.length)}`);
    const size = (req.length - w.length) * 4;
    for (const m of own) {
      const at = BigInt(size - ((m.startByte - 1) * 8 - w.length * 4 + m.startBit + m.bits));
      const mask = ((1n << BigInt(m.bits)) - 1n) << at;
      bits = (bits & ~mask) | (all & mask);
    }
    return w + bits.toString(16).toUpperCase().padStart(req.length - w.length, '0');
  });
}
