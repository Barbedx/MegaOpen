/**
 * Turning ECU responses into values: mnemonic extraction and the parameter / state /
 * identification formulas. Pure functions; talking to the ECU is somebody else's job.
 */
import { calculate, type CalcValue } from './calc.ts';
import type { DataRef, EcuDef, Identification, Mnemonic, Parameter, State } from './ecuDef';

/** Response to a request as compact hex ("6180820030..."), or undefined if there is none. */
export type Responses = (request: string) => string | undefined;

export interface Reading {
  ok: boolean;
  /** Raw result of the formula. */
  value: number | string;
  /** What to show. */
  text: string;
}

const NO_DATA: Reading = { ok: false, value: '', text: '—' };

/**
 * Bits of a mnemonic cut out of a response, as hex (pyren's getHexVal).
 * startByte counts from 1 and includes the service byte. Returns null if the response is too short.
 */
export function mnemonicHex(m: Mnemonic, response: string): string | null {
  const resp = response.replace(/\s/g, '');
  const sb = m.startByte - 1;
  const bytes = Math.floor((m.bits + m.startBit - 1) / 8) + 1;
  const rshift = ((bytes + 1) * 8 - (m.bits + m.startBit)) % 8;
  if ((sb + bytes) * 2 > resp.length) return null;
  const raw = resp.slice(sb * 2, (sb + bytes) * 2);
  if (!/^[0-9a-fA-F]+$/.test(raw)) return null;
  const val = (BigInt(`0x${raw}`) >> BigInt(rshift)) & ((1n << BigInt(m.bits)) - 1n);
  let hex = val.toString(16).toUpperCase();
  if (hex.length % 2) hex = `0${hex}`;
  if (hex.length < bytes * 2) hex = hex.padStart(bytes * 2, '0');
  if (m.littleEndian) hex = hex.match(/../g)!.reverse().join('');
  return hex;
}

/** Where mnemonic values come from: hex of a mnemonic, or null when it could not be read. */
export type ValueSource = (name: string) => string | null;

type Source = Responses | { hex: ValueSource };

/** Value source that cuts mnemonics out of responses to their own requests. */
export function fromResponses(def: EcuDef, responses: Responses): ValueSource {
  return (name) => mnemonicValue(def, name, responses);
}

const hexSource = (def: EcuDef, src: Source): ValueSource => (typeof src === 'function' ? fromResponses(def, src) : src.hex);

function mnemonicValue(def: EcuDef, name: string, responses: Responses): string | null {
  const m = def.mnemonics[name];
  if (!m || !m.request) return null;
  const resp = responses(m.request)?.replace(/\s/g, '').toUpperCase();
  if (!resp) return null;
  if (m.positive && !resp.startsWith(m.positive.toUpperCase())) return null;
  return mnemonicHex(m, resp);
}

function signed(type: string, hex: string): number {
  const v = parseInt(hex, 16);
  if (type === 'SNUM8' && v > 0x7f) return v - 0x100;
  if (type === 'SNUM16' && v > 0x7fff) return v - 0x10000;
  if (type === 'SNUM32' && v > 0x7fffffff) return v - 0x100000000;
  return v;
}

function variables(
  def: EcuDef,
  mnemos: string[],
  source: ValueSource,
  rawHex: boolean,
): Record<string, CalcValue> | null {
  const vars: Record<string, CalcValue> = {};
  for (const name of mnemos) {
    const hex = source(name);
    if (hex === null) return null;
    vars[name] = rawHex ? hex : signed(def.mnemonics[name]?.type ?? '', hex);
  }
  return vars;
}

function evaluate(
  def: EcuDef,
  item: { computation: string; mnemos: string[] },
  src: Source,
  rawHex: boolean,
): { value: number | string; float: boolean } | null {
  if (!item.computation) return null;
  const vars = variables(def, item.mnemos, hexSource(def, src), rawHex);
  if (!vars) return null;
  try {
    return calculate(item.computation, vars);
  } catch {
    return null;
  }
}

/** Evaluate any database formula (fault status and the like); null when it cannot be computed. */
export function evalFormula(def: EcuDef, computation: string, mnemos: string[], source: ValueSource): number | string | null {
  return evaluate(def, { computation, mnemos }, { hex: source }, false)?.value ?? null;
}

export function readParameter(def: EcuDef, p: Parameter, responses: Source): Reading {
  // Formulas with $(mnemonic,n,FORMAT) work on raw bytes, the rest on numbers.
  const r = evaluate(def, p, responses, p.computation.includes('$('));
  if (!r) return NO_DATA;
  const text = typeof r.value === 'number' && r.float ? r.value.toFixed(2) : String(r.value);
  return { ok: true, value: r.value, text };
}

export function readState(def: EcuDef, s: State, responses: Source): Reading {
  const r = evaluate(def, s, responses, false);
  if (!r) return NO_DATA;
  const key = String(r.value);
  return { ok: true, value: r.value, text: s.values[key] ?? key };
}

export function readIdentification(def: EcuDef, id: Identification, responses: Source): Reading {
  const r = evaluate(def, id, responses, true);
  if (!r) return NO_DATA;
  return { ok: true, value: r.value, text: String(r.value).trim() };
}

/** Read whatever a screen entry points to; null for entries that are not readable values. */
export function readDataRef(def: EcuDef, ref: DataRef, responses: Source): (Reading & { label: string; unit: string }) | null {
  if (ref.type === 'Parameter' && def.parameters[ref.name]) {
    const p = def.parameters[ref.name];
    return { ...readParameter(def, p, responses), label: p.label, unit: p.unit };
  }
  if (ref.type === 'State' && def.states[ref.name]) {
    const s = def.states[ref.name];
    return { ...readState(def, s, responses), label: s.label, unit: '' };
  }
  if (ref.type === 'Identification' && def.identifications[ref.name]) {
    const i = def.identifications[ref.name];
    return { ...readIdentification(def, i, responses), label: i.label, unit: '' };
  }
  return null;
}

/** Requests that have to be sent to show these entries, without duplicates, in first-use order. */
export function requestsFor(def: EcuDef, refs: DataRef[]): string[] {
  const out = new Set<string>();
  for (const ref of refs) {
    const item =
      ref.type === 'Parameter'
        ? def.parameters[ref.name]
        : ref.type === 'State'
          ? def.states[ref.name]
          : ref.type === 'Identification'
            ? def.identifications[ref.name]
            : undefined;
    for (const name of item?.mnemos ?? []) {
      const req = def.mnemonics[name]?.request;
      if (req) out.add(req);
    }
  }
  return [...out];
}
