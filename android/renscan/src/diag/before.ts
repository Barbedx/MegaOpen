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

/** The requests that read what `command` writes; [] for a command that writes nothing by identifier. */
export function pagesOf(def: EcuDef, command: string): string[] {
  const c = def.commands[command];
  if (!c) return [];
  const ids = new Set(requestsOfCommand(def, c).map(writeId).filter((x) => x !== ''));
  if (ids.size === 0) return [];
  const known = new Set(Object.values(def.services).filter((s) => s.params.length === 0).map((s) => s.startReq.toUpperCase()));
  const out = new Set([...ids].map(readOf).filter((r) => known.has(r)));
  for (const o of Object.values(def.commands)) {
    const theirs = new Set(requestsOfCommand(def, o).map(writeId).filter((x) => x !== ''));
    if (theirs.size !== 1 || !ids.has([...theirs][0])) continue;
    for (const r of requestsFor(def, o.datarefs)) out.add(r.toUpperCase());
  }
  return [...out];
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
  for (const req of new Set([...requestsFor(def, t.refs).map((r) => r.toUpperCase()), ...t.pages])) {
    try {
      const rsp = await session.link.request(req); // from the link's cache, when just read
      if (rsp && !rsp.startsWith('7F')) raw[req] = rsp;
    } catch (e) {
      // The app never lets the key's secrets out: that answer is not kept, the rest is.
      if (!(e instanceof BoardRefused && e.code === 'key_secret')) throw e;
    }
  }
  const rows = t.refs.map((ref) => {
    const r = readDataRef(def, ref, { hex });
    return { code: codeOf(def, ref), label: r?.label || ref.name, text: r?.ok ? `${r.text} ${r.unit}`.trim() : '' };
  });
  return { at, rows, own: t.own, raw };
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
  if (input) {
    const got = currentInput(c, now);
    if (got) return say(got === input ? 'same' : 'differs');
  }
  // A record written whole is read whole; only its own reading request says anything of it.
  const writes = sent.filter((r) => writeId(r) !== '');
  if (writes.length === 1) {
    const id = writeId(writes[0]);
    const data = writes[0].slice(id.length);
    const rsp = now.raw[readOf(id)];
    if (data && rsp) {
      if (rsp.slice(id.length).startsWith(data)) return say('same');
      if (id.startsWith('2E') || id === '3B81') return say('differs');
    }
  }
  return say('unknown');
}

// --- a write never carries what was not read -----------------------------------------------------------

const ownOf = (def: EcuDef, c: Command, read: string) =>
  c.datarefs.flatMap((r) => itemOf(def, r)?.mnemos ?? []).map((m) => def.mnemonics[m]).filter((m) => m !== undefined && m.request.toUpperCase() === read);

/** Does the command put data into a record (not an order without data, not a test)? */
export const replaces = (def: EcuDef, c: Command): boolean =>
  c.serviceIds.some((id) => {
    const s = def.services[id];
    const w = writeId(s?.startReq ?? '');
    return w !== '' && (s.params.length > 0 || s.startReq.length > w.length);
  });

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

/** The reads of what the command changes that the block did not answer; [] all is read, or the base has no read. */
export function unread(def: EcuDef, t: Touched, b: Before): string[] {
  const own = [...new Set(requestsFor(def, t.refs.slice(0, t.own)).map((r) => r.toUpperCase()))].filter((r) => !b.raw[r]);
  if (own.length || t.own) return own;
  return Object.keys(b.raw).length ? [] : t.pages;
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
