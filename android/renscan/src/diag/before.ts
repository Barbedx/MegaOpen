/**
 * What a command is about to change, read before it goes and kept: the values the base ties to the
 * command (its data list), or, for the engine's reset of what it learned, the learned values.
 */
import type { DataRef, EcuDef } from '../db/ecuDef.ts';
import { readDataRef, requestsFor } from '../db/values.ts';
import type { EcuSession } from './session.ts';

export interface BeforeRow {
  code: string;
  label: string;
  /** As the screen shows it, '' not read. */
  text: string;
}

export interface Before {
  at: string;
  rows: BeforeRow[];
  /** Each request with the block's whole answer: what a value can be put back from. */
  raw: Record<string, string>;
}

/**
 * What the S3000 of this car (10088) has learned, by pyren's codes: the throttle's stops and whether they
 * are learned, the released pedal, the idle, the mixture, the flywheel's target. The base does not tie them
 * to its reset (RZ005, `11FF`; DDT S3000_A791: «Reinit des Apprentissages»), so the list is here.
 */
const LEARNED: Record<string, string[]> = { '10088': ['ET051', 'PR096', 'PR097', 'PR112', 'PR090', 'PR144', 'ET089'] };

/** The values to keep before `command`; none: the base names none (an actuator test, the faults). */
export function changedBy(def: EcuDef, command: string): DataRef[] {
  const c = def.commands[command];
  if (!c) return [];
  const own = c.datarefs.filter((r) => r.type === 'Parameter' || r.type === 'State' || r.type === 'Identification');
  if (own.length) return own;
  if (!c.serviceIds.some((id) => /^11/.test(def.services[id]?.startReq ?? ''))) return [];
  const codes = LEARNED[def.info.name] ?? [];
  const find = (type: string, items: { name: string; codeMR: string }[]): DataRef[] =>
    items.filter((x) => codes.includes(x.codeMR)).map((x) => ({ name: x.name, type }));
  return [...find('State', Object.values(def.states)), ...find('Parameter', Object.values(def.parameters))].sort(
    (a, b) => codes.indexOf(codeOf(def, a)) - codes.indexOf(codeOf(def, b)),
  );
}

const itemOf = (def: EcuDef, r: DataRef) =>
  r.type === 'State' ? def.states[r.name] : r.type === 'Parameter' ? def.parameters[r.name] : def.identifications[r.name];
const codeOf = (def: EcuDef, r: DataRef): string => itemOf(def, r)?.codeMR ?? r.name;

/** `refs` read from the block now. A value that did not come is a row with an empty text. */
export async function readBefore(session: EcuSession, refs: DataRef[], at: string): Promise<Before> {
  const { def } = session;
  const hex = await session.read(refs, { fresh: true });
  const raw: Record<string, string> = {};
  for (const req of requestsFor(def, refs)) {
    const rsp = await session.link.request(req); // from the link's cache: just read
    if (rsp && !rsp.startsWith('7F')) raw[req] = rsp;
  }
  const rows = refs.map((ref) => {
    const r = readDataRef(def, ref, { hex });
    return { code: codeOf(def, ref), label: r?.label || ref.name, text: r?.ok ? `${r.text} ${r.unit}`.trim() : '' };
  });
  return { at, rows, raw };
}
