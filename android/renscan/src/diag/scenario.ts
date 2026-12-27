/**
 * pyren's scenarios: the data file of a scenario (EcuRenault/Scenarios/*.xml) and what pyren's own scripts
 * do with it. Written after pyren3's scen_lect_sondeO21, scen_ecri_calinj1 and scen_ecri_paraminj1; for
 * the rest pyren has no script and only shows the file (`SHOW`), and the base holds no order of steps.
 */
import type { Command, DataRef, EcuDef, Identification } from '../db/ecuDef.ts';
import { mnemonicHex } from '../db/values.ts';
import { attr, type XmlEl } from '../db/xml.ts';

export interface ScmNode {
  tag: string;
  name: string;
  value: string | null;
  kids: ScmNode[];
}

export interface Scenario {
  root: ScmNode;
  /** Every ScmParam of the file by its name; of two with one name the last, as in pyren. */
  params: Record<string, string>;
}

/** Key of the scenario's data in the base; '' it has none (CLIP's own engine: `scenEngine:...`). */
export const scenarioFile = (c: Pick<Command, 'scenario'>): string =>
  /^scm:/i.test(c.scenario) ? `scn/${c.scenario.split('#')[1]?.trim().toLowerCase() ?? ''}` : '';

/** `codevin`, `calinj1`, `sondeo21`...: the scenario by its script's name. */
export const scenarioKind = (c: Pick<Command, 'scenario'>): string =>
  c.scenario.split('#')[0].toLowerCase().replace(/^scm:/, '').replace(/^scen_(ecri|lect|appr|regl)_/, '');

export function parseScenario(root: XmlEl): Scenario {
  const params: Record<string, string> = {};
  const node = (e: XmlEl): ScmNode => {
    const kids = Array.from(e.childNodes).filter((k) => k.nodeType === 1).map((k) => node(k as unknown as XmlEl));
    const n = { tag: e.tagName, name: attr(e, 'name'), value: e.hasAttribute('value') ? attr(e, 'value') : null, kids };
    if (n.tag === 'ScmParam' && n.value !== null) params[n.name] = n.value;
    return n;
  };
  return { root: node(root), params };
}

const byRef = <T extends { codeMR: string; agcdRef: string }>(items: Record<string, T>, code: string): T | undefined =>
  Object.values(items).find((x) => x.codeMR === code) ?? Object.values(items).find((x) => x.agcdRef === code);
export const commandOf = (def: EcuDef, code: string): Command | undefined => byRef(def.commands, code);
export const identOf = (def: EcuDef, code: string): Identification | undefined => byRef(def.identifications, code);
export const stateOf = (def: EcuDef, code: string) => byRef(def.states, code);

const all = (n: ScmNode): ScmNode[] => [n, ...n.kids.flatMap(all)];

export interface ScenarioParts {
  /** The base's texts of the scenario, in the file's order, each once. */
  texts: string[];
  values: DataRef[];
  commands: DataRef[];
  /** Codes the scenario names and this block has not. */
  missing: string[];
}

/** Numbers that are counts and times, not texts, though a text of that number exists. */
const NOT_TEXT = /Temp|Timer|nb[A-Z]|Length|P(Min|Max)$|Begin$|End$|^Gerer|^Procedure$|^Format|^Val/;

export function partsOf(def: EcuDef, s: Scenario, texts: Record<string, string>): ScenarioParts {
  const out: ScenarioParts = { texts: [], values: [], commands: [], missing: [] };
  const push = (l: DataRef[], name: string, type: string) => void (l.some((r) => r.name === name && r.type === type) || l.push({ name, type }));
  for (const n of all(s.root)) {
    const v = n.value ?? '';
    if (/^\d+$/.test(v)) {
      const t = NOT_TEXT.test(n.name) ? '' : (texts[v] ?? '').trim();
      if (t.length > 3 && !out.texts.includes(t)) out.texts.push(t);
      continue;
    }
    const kind = /^(AC|CF|VP|RZ|SC|SCS|ET|LC|PR|ID)\d{3}$/.exec(v)?.[1];
    if (!kind) continue;
    if (kind === 'PR') {
      const p = byRef(def.parameters, v);
      p ? push(out.values, p.name, 'Parameter') : out.missing.push(v);
    } else if (kind === 'ID') {
      const i = identOf(def, v);
      i ? push(out.values, i.name, 'Identification') : out.missing.push(v);
    } else if (kind === 'ET' || kind === 'LC') {
      const st = stateOf(def, v);
      st ? push(out.values, st.name, 'State') : out.missing.push(v);
    } else {
      const c = commandOf(def, v);
      c ? push(out.commands, c.name, 'Command') : out.missing.push(v);
    }
  }
  out.missing = [...new Set(out.missing)];
  return out;
}

// --- the OBD tests of the oxygen sensors and the catalyst (sondeO21) -----------------------------

export interface ObdTest {
  command: Command;
  phase: DataRef;
  result: DataRef;
  /** The phase's text when the test is over. */
  done: string;
  conditions: { state: DataRef; want: string; text: string; also: DataRef | null }[];
  /** The result's text -> what it means; `id`: the base's number of that meaning. */
  messages: { value: string; text: string; id: string }[];
}

/**
 * The base's four meanings of a result: 23638 «not done», 23639 «in an intermediate state», 23640 «the part is good»,
 * 23641 «the part is not good». Only the good one is green; what the base does not explain never is.
 */
const OBD_CLASS: Record<string, 'ok' | 'error'> = { '23640': 'ok', '23641': 'error' };

/** What to say of the result the block gave (its state's text, '' not read), and how. */
export function obdVerdict(t: Pick<ObdTest, 'messages'>, result: string): { cls: 'ok' | 'warn' | 'error'; text: string } {
  if (!result) return { cls: 'warn', text: 'Тест закінчено, але результату блок не віддав.' };
  const m = t.messages.find((x) => x.value === result);
  if (!m?.text) return { cls: 'warn', text: `${result}. Що це означає, база не каже.` };
  return { cls: OBD_CLASS[m.id] ?? 'warn', text: m.text };
}

/** null: this block lacks what the scenario names. The two commands of 10088 come from its DDT file (db/ddtCommands.ts). */
export function obdTest(def: EcuDef, s: Scenario, texts: Record<string, string>): ObdTest | null {
  const st = (code: string | undefined): DataRef | null => {
    const x = stateOf(def, code ?? '');
    return x ? { name: x.name, type: 'State' } : null;
  };
  const command = commandOf(def, s.params.CommandeTestSonde ?? '');
  const phase = st(s.params.EtatComTer);
  const result = st(s.params.EtatResultatTest);
  if (!command || !phase || !result) return null;
  const list = (name: string) =>
    s.root.kids.filter((n) => n.tag === 'ScmList' && n.name.toLowerCase() === name).flatMap((n) => n.kids).map((u) => Object.fromEntries(u.kids.map((p) => [p.name, p.value ?? ''])));
  return {
    command, phase, result,
    done: texts['19532'] ?? '',
    conditions: list('etats').flatMap((e) => {
      const state = st(e.Index);
      return state ? [{ state, want: texts[e.RefOK] ?? '', text: texts[e.TexteSortie] ?? '', also: st(e.Donne1) }] : [];
    }),
    messages: list('messages').map((m) => ({ value: texts[m.Valeur] ?? '', text: texts[m.Texte] ?? '', id: m.Texte ?? '' })),
  };
}

// --- the injectors' codes (calinj1) -------------------------------------------------------------

export interface InjectorCodes {
  command: Command;
  idents: Identification[];
  length: number;
  hex: boolean;
  allowed: string;
}

export function injectorCodes(def: EcuDef, s: Scenario): InjectorCodes | null {
  const command = commandOf(def, s.params.EcritureCodeInjecteur ?? '');
  const idents = [1, 2, 3, 4].map((i) => identOf(def, s.params[`Injecteur${i}`] ?? '')).filter((x) => x !== undefined);
  const length = Number(s.params.nbCaractereCode);
  const allowed = s.params.PermittedCharacters ?? '';
  if (!command || idents.length !== 4 || ![6, 7, 16].includes(length) || !['0', '1'].includes(s.params.FormatHexadecimal) || !allowed) return null;
  return { command, idents, length, hex: s.params.FormatHexadecimal === '1', allowed };
}

/** The four codes as the write's parameter; throws, naming the cylinder that is wrong. */
export function injectorParam(c: InjectorCodes, codes: string[]): string {
  const up = codes.map((x) => x.trim().toUpperCase());
  up.forEach((x, i) => {
    if (x.length !== c.length) throw new Error(`циліндр ${i + 1}: потрібно ${c.length} знаків`);
    const bad = [...x].find((ch) => !c.allowed.includes(ch));
    if (bad) throw new Error(`циліндр ${i + 1}: знак «${bad}» у цих кодах не буває`);
  });
  const s = up.join('');
  return c.hex ? s : [...s].map((ch) => ch.charCodeAt(0).toString(16).toUpperCase().padStart(2, '0')).join('');
}

// --- after a repair: the learned values of a part set to their start (paraminj1) ---------------------

/** Which buttons of the scenario this block's version has, by pyren's numbers: 1 injectors ... 8 the heater plugs. */
export function repairButtons(s: Scenario, vdiag: string, ncalib: string): number[] {
  const num = (name: string): number =>
    name === 'InjectorsButton' ? 1 : name === 'EGRValveButton' ? 2 : name === 'InletFlapButton' ? 3 : Number(/^Button(\d)Button$/.exec(name)?.[1] ?? 0);
  const on = (ps: { name: string; value: string | null }[]) => ps.filter((p) => p.value === 'true').map((p) => num(p.name)).filter((n) => n > 0);
  const same = (a: string, b: string) => a.toUpperCase() === b.toUpperCase();
  // Nested: VDiag > its value > (Ncalib > its value >) Buttons.
  const nest = s.root.kids.find((n) => n.name === 'VDiag' && n.kids.length > 0);
  if (nest) {
    const v = nest.kids.find((n) => same(n.name, vdiag));
    const cal = v?.kids.find((n) => n.name === 'Ncalib');
    const inside = cal ? (cal.kids.find((n) => same(n.name, ncalib)) ?? cal.kids.find((n) => n.name === 'Other')) : v;
    return on(inside?.kids.find((n) => n.name === 'Buttons')?.kids ?? []);
  }
  const flat = s.root.kids.filter((n) => n.tag === 'ScmParam');
  if (!('VDiag' in s.params)) return on(flat);
  return on(flat.filter((n) => same(n.name.slice(-2), vdiag)).map((n) => ({ name: n.name.slice(0, -2), value: n.value })));
}

/** The set of values each button writes and the command pyren keeps for it. */
export const REPAIR_SETS: Record<number, string> = { 2: 'EGR_VALVE', 3: 'INLET_FLAP', 4: 'PARTICLE_FILTER', 5: 'Button5ChangeData', 6: 'Button6ChangeData', 8: 'Button8DisplayData' };

export interface RepairWrite {
  command: Command;
  /** The read of the record the command writes. */
  request: string;
  /** The record's cells in order. */
  cells: { code: string; label: string; old: string; now: string }[];
}

/**
 * The record a button writes: every cell as the block has it, but those of the button's set. `rsp` gives the
 * block's answer to a read. Throws in words when the base or the block does not give a whole record.
 */
export function repairWrite(def: EcuDef, s: Scenario, button: number, rsp: (req: string) => string | undefined, given: { mileage?: number; plugs?: string } = {}): RepairWrite {
  const set = s.root.kids.find((n) => n.name === REPAIR_SETS[button] && n.kids.length > 0);
  const want: Record<string, string> = {};
  for (const p of set?.kids ?? []) want[p.name.replace(/^D0/, 'D')] = p.value ?? '';
  if (button === 8) {
    const k = (want.IdentToBeDisplayed ?? '').replace('Ident', 'D');
    delete want.IdentToBeDisplayed;
    if (k) want[k] = given.plugs ?? '';
  }
  const first = Number(/^D(\d+)$/.exec(Object.keys(want)[0] ?? '')?.[1] ?? 0);
  if (!first) throw new Error('у сценарії немає значень для цієї дії');
  const commands = (s.root.kids.find((n) => n.name === 'Commands')?.kids ?? []).map((p) => commandOf(def, p.value ?? ''));

  for (const key of Object.keys(s.params).map((k) => /^Idents(\w+)Begin$/.exec(k)?.[1]).filter((k) => k !== undefined)) {
    const begin = Number(s.params[`Idents${key}Begin`]);
    const end = Number(s.params[`Idents${key}End`]);
    if (first < begin || first > end) continue;
    // Of an identification made of several pieces pyren takes the longest.
    const cell = (n: number) => {
      const i = identOf(def, s.params[`Ident${n}`] ?? '');
      const m = i?.mnemos.map((x) => def.mnemonics[x]).filter((x) => x !== undefined).sort((a, b) => b.bits - a.bits)[0];
      return i && m ? { i, m } : null;
    };
    const request = cell(begin)?.m.request.toUpperCase() ?? '';
    const command = commands.find((c) => c?.serviceIds.some((id) => def.services[id]?.params.length === 1 && def.services[id].startReq.toUpperCase() === `3B${request.slice(-2)}`));
    if (!request || !command) continue;
    const answer = rsp(request) ?? '';
    const read = (n: number): string => {
      const c = cell(n);
      const hex = c && c.m.request.toUpperCase() === request ? mnemonicHex({ ...c.m, littleEndian: false }, answer) : null;
      if (hex === null) throw new Error(`блок не віддав усіх даних запису (${s.params[`Ident${n}`]}): змінювати його не можна`);
      return hex;
    };
    const cells: RepairWrite['cells'] = [];
    let at = 3;
    for (let n = begin; n <= end; n++) {
      const old = read(n);
      const { i, m } = cell(n)!;
      if (m.startByte !== at || m.startBit !== 0 || m.bits !== old.length * 4) throw new Error('дані бази не складаються в цілий запис: змінювати його не можна');
      at += old.length / 2;
      let now = want[`D${n}`] ?? old;
      if (now === 'Mileage') {
        now = Math.trunc(given.mileage ?? NaN).toString(16).toUpperCase().padStart(old.length, '0');
        if (m.littleEndian) now = now.match(/../g)!.reverse().join('');
      } else if (/^D\d+$/.test(now) && now.length !== old.length) now = read(Number(now.slice(1)));
      if (now.length !== old.length || !/^[0-9A-F]+$/i.test(now)) throw new Error(`значення «${now}» не підходить до ${i.codeMR}`);
      cells.push({ code: i.codeMR, label: i.label, old, now: now.toUpperCase() });
    }
    return { command, request, cells };
  }
  throw new Error('у блоці немає команди, яка пише ці дані');
}
