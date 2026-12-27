/**
 * Definition of one ECU, built from its two database files:
 *   fg/<ModelId>      what the ECU has (screens, parameters, states, faults, commands) and their texts
 *   sg/<OptimizerId>  how to get it (services, mnemonics, formulas)
 * Behaviour follows pyren3's mod_ecu*.py; the result is plain data.
 */
import { addDdtCommands } from './ddtCommands.ts';
import type { Pack } from './pack';
import type { EcuInfo, SgDict } from './types';
import { all, attr, first, type XmlEl, type XmlParse } from './xml.ts';

export interface MnemoLocation {
  startByte: string;
  startBit: string;
}

export interface ServiceResponse {
  val: string;
  status: string;
  locations: Record<string, MnemoLocation>;
}

export interface ServiceParam {
  rank: string;
  type: string;
  pos: string;
  size: string;
}

export interface Service {
  id: string;
  delay: string;
  mode: string;
  startReq: string;
  startNextDelay: string;
  repeatReq: string;
  repeatNextDelay: string;
  /** Positive response prefix of the start request ("6180"), empty if the service has none. */
  simpleRsp: string;
  params: ServiceParam[];
  responses: Record<string, ServiceResponse>;
  /** Response prefixes that mean "still running, send the repeat request". */
  startRepeat: string[];
  repeatRepeat: string[];
}

export interface Mnemonic {
  name: string;
  littleEndian: boolean;
  /** UNUM8, SNUM16, CSTRING, ... */
  type: string;
  bits: number;
  /** Services that deliver this mnemonic; the last one defines request and position. */
  serviceIds: string[];
  request: string;
  positive: string;
  startByte: number;
  startBit: number;
  delay: string;
}

export interface DataRef {
  name: string;
  /** Parameter | State | Identification | Default | Command | Text | ... */
  type: string;
}

interface Item {
  name: string;
  agcdRef: string;
  codeMR: string;
  mask: string;
  label: string;
  helps: string[];
}

interface Computed {
  /** Result type of the formula (UNUM32, FLOAT32, CSTRING, ...). */
  type: string;
  computation: string;
  mnemos: string[];
}

export interface Parameter extends Item, Computed {
  unit: string;
  min: string;
  max: string;
  domains: string[];
}

export interface State extends Item, Computed {
  /** Formula result -> text. */
  values: Record<string, string>;
}

export interface Identification extends Item, Computed {}

export interface Fault extends Item {
  /** DTC as 4 hex digits, or agcdRef when the database gives no code. */
  code: string;
  current: DataRef[];
  memorised: DataRef[];
  /** Failure type -> text. */
  values: Record<string, string>;
  computation: string;
  mnemos: string[];
  infoComp: string;
  infoCompMnemos: string[];
  infoPeriod: string;
  infoPeriodMnemos: string[];
}

export interface Command extends Item {
  type: string;
  prerequisite: string;
  scenario: string;
  datarefs: DataRef[];
  /** Input value -> text. */
  inputs: Record<string, string>;
  /** Status value -> text. */
  statuses: Record<string, string>;
  serviceIds: string[];
}

export interface DataId {
  id: string;
  bits: number;
  locations: Record<string, MnemoLocation>;
}

export interface SubFunction {
  name: string;
  text: string;
  datarefs: DataRef[];
}

export interface ScreenFunction extends SubFunction {
  subfunctions: SubFunction[];
}

export interface Screen extends SubFunction {
  functions: ScreenFunction[];
}

export interface EcuDef {
  info: EcuInfo;
  /** Name of the ECU from the model file ("UCH"). */
  title: string;
  screens: Screen[];
  services: Record<string, Service>;
  mnemonics: Record<string, Mnemonic>;
  parameters: Record<string, Parameter>;
  states: Record<string, State>;
  identifications: Record<string, Identification>;
  /** By fault code. */
  faults: Record<string, Fault>;
  /** Every fault of a code: some ECUs have several, told apart by the status (`faults` holds the last). */
  variants: Record<string, Fault[]>;
  commands: Record<string, Command>;
  dataIds: Record<string, DataId>;
  /** Mnemonic that carries the DTC code in a "read faults" response. */
  dtcMnemo: string;
  /** Command that erases faults. */
  eraseCommand: string;
  /** What could not be loaded; the rest of the definition is still usable. */
  warnings: string[];
}

export type Texts = Record<string, string>;

const baseName = (file: string) => file.trim().replace(/\.[^.]+$/, '').toUpperCase();

/** Pack entries of an ECU, or null when the database has no description for it. */
export function ecuEntries(pack: Pack, info: EcuInfo): { fg: string; sg: string } | null {
  const fg = `fg/${baseName(info.modelId)}`;
  const sg = `sg/${baseName(info.optimizerId)}`;
  return info.optimizerId && pack.has(fg) && pack.has(sg) ? { fg, sg } : null;
}

export async function loadEcuDef(pack: Pack, info: EcuInfo, texts: Texts, parse: XmlParse): Promise<EcuDef> {
  const entries = ecuEntries(pack, info);
  if (!entries) throw new Error(`у базі немає опису блока ${info.name}`);
  const [fg, sg] = await Promise.all([pack.text(entries.fg), pack.json<SgDict>(entries.sg)]);
  return addDdtCommands(buildEcuDef(info, fg, sg, texts, parse));
}

export function buildEcuDef(info: EcuInfo, fgXml: string, sg: SgDict, texts: Texts, parse: XmlParse): EcuDef {
  const doc = parse(fgXml);
  const warnings: string[] = [];

  /** Translated text of an element that carries codetext/defaultText. */
  const tr = (e: XmlEl | undefined): string => {
    if (!e) return '';
    const code = attr(e, 'codetext');
    if (!code) return '';
    return texts[code] ?? attr(e, 'defaultText');
  };

  const sgEl = (key: string): XmlEl | undefined => {
    const xml = sg[key];
    if (!xml) return undefined;
    try {
      return parse(xml);
    } catch {
      warnings.push(`не розібрано ${key}`);
      return undefined;
    }
  };

  const datarefs = (e: XmlEl): DataRef[] =>
    all(e, 'DataRef').map((d) => ({ name: attr(d, 'name'), type: attr(d, 'type') }));

  const helps = (e: XmlEl): string[] =>
    all(e, 'Helps').flatMap((h) =>
      all(h, 'Line').map((line) =>
        all(line, 'Label')
          .map((l) => tr(l))
          .join(''),
      ),
    );

  const correspondances = (e: XmlEl, container: string): Record<string, string> => {
    const out: Record<string, string> = {};
    for (const c of all(e, container)) {
      for (const co of all(c, 'Correspondance')) {
        if (attr(co, 'codetext')) out[attr(co, 'value')] = tr(co);
      }
    }
    return out;
  };

  const item = (e: XmlEl): Item => ({
    name: attr(e, 'name'),
    agcdRef: attr(e, 'agcdRef'),
    codeMR: attr(e, 'codeMR'),
    mask: attr(first(e, 'Mask') ?? e, 'value'),
    label: tr(first(e, 'Label')),
    helps: helps(e),
  });

  const formula = (e: XmlEl | undefined): { computation: string; mnemos: string[] } => ({
    computation: ((e && first(e, 'Value')?.textContent) || '').replace(/\s+/g, ''),
    mnemos: e ? all(e, 'Mnemo').map((m) => attr(m, 'name')) : [],
  });

  /** The (last) Computation of an optimizer entry. */
  const computed = (e: XmlEl | undefined): Computed => {
    const c = e ? all(e, 'Computation').pop() : undefined;
    if (!c) return { type: '', computation: '', mnemos: [] };
    return { type: attr(c, 'type'), ...formula(c) };
  };

  // --- optimizer side: services and mnemonics -------------------------------------------

  const response = (e: XmlEl): ServiceResponse => {
    const locations: Record<string, MnemoLocation> = {};
    for (const ml of all(e, 'MnemoLocation')) {
      locations[attr(ml, 'name')] = { startByte: attr(ml, 'startByte'), startBit: attr(ml, 'startBit') };
    }
    return { val: attr(e, 'val'), status: attr(e, 'status'), locations };
  };

  const services: Record<string, Service> = {};
  const serviceEls: Record<string, XmlEl> = {};
  const mnemonicEls: XmlEl[] = [];
  for (const key of Object.keys(sg)) {
    if (key.startsWith('Mnemonic\\')) {
      const e = sgEl(key);
      if (e) mnemonicEls.push(e);
    }
    if (!key.startsWith('Service\\')) continue;
    const e = sgEl(key);
    if (!e) continue;
    const s: Service = {
      id: attr(e, 'serviceID'),
      delay: attr(e, 'delay'),
      mode: attr(e, 'mode'),
      startReq: '',
      startNextDelay: '',
      repeatReq: '',
      repeatNextDelay: '',
      simpleRsp: '',
      params: [],
      responses: {},
      startRepeat: [],
      repeatRepeat: [],
    };
    for (const st of all(e, 'Start')) {
      const req = first(st, 'Request');
      if (req) {
        s.startReq = attr(req, 'val');
        s.startNextDelay = attr(req, 'nextDelay');
        const params = first(req, 'Params');
        for (const p of params ? all(params, 'Param') : []) {
          s.params.push({ rank: attr(p, 'rank'), type: attr(p, 'type'), pos: attr(p, 'pos'), size: attr(p, 'size') });
        }
      }
      s.simpleRsp = '';
      const simple = first(st, 'Simple');
      if (simple) {
        const r = response(simple);
        s.responses[r.val] = r;
        s.simpleRsp = r.val;
      }
      const rip = first(st, 'RepeatInProgress');
      if (rip) {
        const r = response(rip);
        s.responses[r.val] = r;
        s.startRepeat.push(r.val);
      }
      for (const x of all(st, 'Resp')) {
        const r = response(x);
        s.responses[r.val] = r;
      }
    }
    for (const rep of all(e, 'Repeat')) {
      const req = first(rep, 'Request');
      if (req) {
        s.repeatReq = attr(req, 'val');
        s.repeatNextDelay = attr(req, 'nextDelay');
      }
      const simple = first(rep, 'Simple');
      if (simple) {
        const r = response(simple);
        s.responses[r.val] = r;
      }
      const rip = first(rep, 'RepeatInProgress');
      if (rip) s.repeatRepeat.push(attr(rip, 'val'));
      // pyren keeps these apart and so never shows their status text; here they are looked up too.
      for (const x of all(rep, 'Resp')) {
        const r = response(x);
        s.responses[r.val] ??= r;
      }
    }
    services[s.id] = s;
    serviceEls[s.id] = e;
  }

  const mnemonics: Record<string, Mnemonic> = {};
  for (const e of mnemonicEls) {
    const md = first(e, 'MnemoDatas');
    const m: Mnemonic = {
      name: attr(e, 'name'),
      littleEndian: md ? attr(md, 'littleEndian') === '1' : false,
      type: md ? attr(md, 'type') : '',
      bits: md ? parseInt(attr(md, 'bitsLength'), 10) || 0 : 0,
      serviceIds: [],
      request: '',
      positive: '',
      startByte: 1,
      startBit: 0,
      delay: '0',
    };
    for (const sid of all(e, 'ServiceID')) {
      const id = attr(sid, 'name');
      m.serviceIds.push(id);
      const se = serviceEls[id];
      if (!se) {
        warnings.push(`мнемоніка ${m.name}: немає сервісу ${id}`);
        continue;
      }
      m.delay = attr(se, 'delay') || '0';
      if (first(se, 'Start')) {
        const req = first(se, 'Request');
        if (req) m.request = attr(req, 'val');
      }
      for (const ml of all(se, 'MnemoLocation')) {
        if (attr(ml, 'name') !== m.name) continue;
        m.startByte = parseInt(attr(ml, 'startByte'), 10) || 1;
        m.startBit = parseInt(attr(ml, 'startBit'), 10) || 0;
      }
      const pos = first(se, 'Simple') ?? first(se, 'RepeatInProgress');
      m.positive = pos ? attr(pos, 'val') : '';
    }
    mnemonics[m.name] = m;
  }

  // --- model side ---------------------------------------------------------------------

  const parameters: Record<string, Parameter> = {};
  for (const e of all(doc, 'Parameter')) {
    const it = item(e);
    const limits = first(e, 'Limits');
    parameters[it.name] = {
      ...it,
      unit: tr(first(e, 'Unit')),
      min: limits ? attr(limits, 'min') : '',
      max: limits ? attr(limits, 'max') : '',
      domains: all(e, 'Domains').flatMap((d) => {
        const dom = first(d, 'Domain');
        return dom?.textContent ? [dom.textContent] : [];
      }),
      ...computed(sgEl(`Parameter\\${it.name}`)),
    };
  }

  const states: Record<string, State> = {};
  for (const e of all(doc, 'State')) {
    const it = item(e);
    states[it.name] = {
      ...it,
      values: correspondances(e, 'Interpretation'),
      ...computed(sgEl(`State\\${it.name}`)),
    };
  }
  // States that exist only as mask bits (pyren adds them the same way).
  for (const ml of all(doc, 'MaskList')) {
    for (const d of datarefs(ml)) {
      if (d.type !== 'State' || states[d.name]) continue;
      const c = computed(sgEl(`State\\${d.name}`));
      if (!c.computation) continue;
      states[d.name] = {
        name: d.name,
        agcdRef: d.name,
        codeMR: d.name,
        mask: '',
        label: texts['51354'] ?? 'FAULT FINDING VERSION',
        helps: [],
        values: {},
        ...c,
      };
    }
  }

  const identifications: Record<string, Identification> = {};
  for (const e of all(doc, 'Identification')) {
    const it = item(e);
    identifications[it.name] = { ...it, ...computed(sgEl(`Identification\\${it.name}`)) };
  }

  const faults: Record<string, Fault> = {};
  const variants: Record<string, Fault[]> = {};
  for (const e of all(doc, 'Default')) {
    const it = item(e);
    const o = sgEl(it.name);
    const dtc = o ? attr(o, 'codeDTC') : '';
    const f: Fault = {
      ...it,
      code: dtc !== '' && /^\d+$/.test(dtc) ? parseInt(dtc, 10).toString(16).toUpperCase().padStart(4, '0') : it.agcdRef,
      current: all(e, 'CurrentInfo').flatMap(datarefs),
      memorised: all(e, 'MemorisedInfo').flatMap(datarefs),
      values: correspondances(e, 'Caracterisation'),
      computation: '',
      mnemos: [],
      infoComp: '',
      infoCompMnemos: [],
      infoPeriod: '',
      infoPeriodMnemos: [],
    };
    if (o) {
      const c = computed(o);
      f.computation = c.computation;
      f.mnemos = c.mnemos;
      for (const itp of all(o, 'Interpretation')) {
        const x = formula(itp);
        if (attr(itp, 'name') === 'InfoComp') {
          f.infoComp = x.computation;
          f.infoCompMnemos = x.mnemos;
        } else if (attr(itp, 'name') === 'InfoPeriod') {
          f.infoPeriod = x.computation;
          f.infoPeriodMnemos = x.mnemos;
        }
      }
    } else {
      warnings.push(`несправність ${it.name}: немає в оптимізаторі`);
    }
    faults[f.code] = f;
    (variants[f.code] ??= []).push(f);
  }

  const commands: Record<string, Command> = {};
  for (const e of all(doc, 'Command')) {
    const it = item(e);
    const o = sgEl(`Command\\${it.name}`);
    commands[it.name] = {
      ...it,
      codeMR: it.codeMR || it.name,
      type: attr(e, 'type'),
      prerequisite: tr(first(e, 'PrerequisiteMessage')).replace(/^.{0,7}$/, ''), // «WITHOUT», «БЕЗ»: no condition
      scenario: first(e, 'Scenario')?.textContent ?? '',
      datarefs: all(e, 'DataList').flatMap(datarefs),
      inputs: correspondances(e, 'InputList'),
      statuses: correspondances(e, 'StatusInterpretation'),
      serviceIds: o ? all(o, 'ServiceID').map((s) => attr(s, 'name')) : [],
    };
  }

  const screens: Screen[] = [];
  const screensEl = first(doc, 'Screens');
  for (const sc of screensEl ? all(screensEl, 'Screen') : []) {
    const functions: ScreenFunction[] = all(sc, 'Function').map((fu) => {
      const subfunctions: SubFunction[] = all(fu, 'SubFunction').map((sf) => ({
        name: attr(sf, 'name'),
        text: tr(sf),
        datarefs: datarefs(sf),
      }));
      return {
        name: attr(fu, 'name'),
        text: tr(fu),
        subfunctions,
        datarefs: subfunctions.length ? [] : datarefs(fu),
      };
    });
    const screen: Screen = {
      name: attr(sc, 'name'),
      text: tr(sc),
      functions,
      datarefs: functions.length ? [] : datarefs(sc),
    };
    if (screen.functions.length || screen.datarefs.length) screens.push(screen);
  }

  const dataIds: Record<string, DataId> = {};
  const dids = sgEl('DataIds');
  for (const d of dids ? all(dids, 'DataId') : []) {
    const r = response(d);
    dataIds[attr(d, 'id')] = { id: attr(d, 'id'), bits: parseInt(attr(d, 'dataBitLength'), 10) || 0, locations: r.locations };
  }

  const eraser = first(doc, 'Eraser');
  const eraseRef = eraser ? first(eraser, 'DataRef') : undefined;
  const extract = sgEl('ExtractDBDTCCode') ?? sgEl('ExtractCode');
  const extractMnemo = extract ? first(extract, 'Mnemo') : undefined;

  return {
    info,
    title: tr(doc) || attr(doc, 'defaultText'),
    screens,
    services,
    mnemonics,
    parameters,
    states,
    identifications,
    faults,
    variants,
    commands,
    dataIds,
    dtcMnemo: extractMnemo ? attr(extractMnemo, 'name') : '',
    eraseCommand: eraseRef ? attr(eraseRef, 'name') : '',
    warnings,
  };
}
