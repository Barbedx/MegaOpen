import { describe, expect, it } from 'vitest';
import { loadEcuDef, type DataRef, type EcuDef, type Screen } from '../src/db/ecuDef';
import { changedBy } from '../src/diag/before';
import { Pack } from '../src/db/pack';
import type { DbIndex } from '../src/db/types';
import { functionOffered, hasNoStop, isActuatorTest, isEngineReset, offeredRefs, offerOf, screenOffered } from '../src/diag/offer';
import { fileSource, nodeXml } from '../tools/node-io';

const ref = (name: string, type: string): DataRef => ({ name, type });
const screen = (name: string, datarefs: DataRef[], functions: Screen['functions'] = []): Screen => ({ name, text: name, datarefs, functions });

// An ECU's menu as pyren's base gives it: reading screens, and screens made of commands.
const SP = screen('SP', [], [
  { name: 'F1', text: 'ENGINE', datarefs: [ref('PR001', 'Parameter'), ref('ET002', 'State')], subfunctions: [] },
  { name: 'F2', text: 'ADAPTATION', datarefs: [], subfunctions: [
    { name: 'S1', text: 'VALUES', datarefs: [ref('PR010', 'Parameter'), ref('RZ001', 'Command')] },
    { name: 'S2', text: 'RESET', datarefs: [ref('note', 'Text'), ref('RZ002', 'Command')] },
  ] },
]);
const ID = screen('ID', [ref('ID001', 'Identification')]);
const AC = screen('AC', [ref('AC010', 'Command'), ref('AC011', 'Command'), ref('AC012', 'Command'), ref('AC013', 'Command')]);
const VP = screen('VP', [], [{ name: 'F', text: 'VIN', datarefs: [ref('VP010', 'Command')], subfunctions: [] }]);
const RZ = screen('RZ', [ref('head', 'Text'), ref('RZ005', 'Command')]);
const ALL = [ID, SP, AC, VP, RZ];

const cmd = (type: string, req: string, scenario = '') => ({ type, scenario, serviceIds: req ? [req] : [] });
const def = {
  info: { dst: '26' },
  commands: {
    RZ001: cmd('RZ', '14FF00'), RZ002: cmd('RZ', '3101'), RZ005: cmd('RZ', '11FF'), VP010: cmd('VP', '3B81'),
    AC010: cmd('AC', '30250005'), AC011: cmd('AC', '3B6F'), AC012: cmd('AC', '1184'), AC013: cmd('AC', '', 'scm:x#y'),
  },
  services: Object.fromEntries(['14FF00', '3101', '11FF', '3B81', '30250005', '3B6F', '1184'].map((r) => [r, { startReq: r }])),
} as unknown as EcuDef;

const none = offerOf(def, false, false);
const tests = offerOf(def, false, true);
const all = offerOf(def, true, false);
const shown = (o: typeof none) => ALL.filter((s) => screenOffered(s, o)).map((s) => s.name);

describe('what is offered inside MegaOpen Companion', () => {
  it('with nothing asked for: screens made of commands are not listed, a reading screen keeps its values', () => {
    expect(shown(none)).toEqual(['ID', 'SP']);
    expect(SP.functions[1].subfunctions.filter((s) => functionOffered(s, none)).map((s) => s.name)).toEqual(['S1']);
    expect(offeredRefs(SP.functions[1].subfunctions[0].datarefs, none)).toEqual([ref('PR010', 'Parameter')]);
  });

  it('with the actuator tests: only they are added, no reset, write, scenario or VIN', () => {
    expect(shown(tests)).toEqual(['ID', 'SP', 'AC']);
    expect(offeredRefs(AC.datarefs, tests).map((r) => r.name)).toEqual(['AC010']);
    expect(SP.functions[1].subfunctions.filter((s) => functionOffered(s, tests)).map((s) => s.name)).toEqual(['S1']);
    expect(Object.keys(def.commands).filter(tests)).toEqual(['AC010']);
  });

  it("the engine's block also has its resets; no other command of it", () => {
    const engine = { ...def, info: { dst: '7A' } } as unknown as EcuDef;
    expect(Object.keys(def.commands).filter(offerOf(engine, false, true)).sort()).toEqual(['AC010', 'RZ001', 'RZ002', 'RZ005']);
    expect(shown(offerOf(engine, false, true))).toEqual(['ID', 'SP', 'AC', 'RZ']);
  });

  it('says there is no stop only when the base has no other request to that output', () => {
    expect(hasNoStop(def, 'AC010')).toBe(true);
    const services = { ...def.services, x: { startReq: '302500FF' } };
    expect(hasNoStop({ ...def, services } as unknown as EcuDef, 'AC010')).toBe(false);
  });

  it('with every command asked for, everything is offered', () => {
    expect(shown(all)).toEqual(['ID', 'SP', 'AC', 'VP', 'RZ']);
    expect(offeredRefs(AC.datarefs, all)).toHaveLength(4);
  });

  it("the owner's engine block (10088) in the shipped base: the throttle's test, as pyren sends it", async () => {
    const pack = await Pack.open(fileSource('../app/src/main/assets/renscan/renscan.rsdb'));
    const index = await pack.json<DbIndex>('index');
    const d = await loadEcuDef(pack, index.ecus['10088'], {}, nodeXml);
    const o = offerOf(d, false, true);
    expect(Object.keys(d.commands).filter(o).sort()).toEqual(['A004', 'A015', 'A017', 'A018', 'A019', 'A027', 'A038', 'A039', 'A255', 'A256', 'R001', 'R005']);
    expect(d.services[d.commands.R005.serviceIds[0]].startReq).toBe('11FF');
    expect(isEngineReset(d, 'R005')).toBe(true);
    expect(changedBy(d, 'R005').map((r) => r.name)).toEqual(['E013', 'P022', 'P023', 'P021', 'P010', 'P014', 'E006']);
    expect(changedBy(d, 'R001')).toEqual([]);
    expect(changedBy(d, 'A027')).toEqual([]);
    expect([hasNoStop(d, 'A027'), hasNoStop(d, 'R005')]).toEqual([true, false]);
    expect(d.screens.filter((s) => screenOffered(s, o)).map((s) => s.name)).not.toEqual(expect.arrayContaining(['VP']));
    expect(isActuatorTest(d, 'A027')).toBe(true);
    const s = d.services[d.commands.A027.serviceIds[0]];
    expect(s).toMatchObject({ startReq: '30250005', startNextDelay: '250', repeatReq: '30250100', repeatNextDelay: '250', startRepeat: ['702501'], repeatRepeat: ['702501'] });
    expect(s.responses['702502'].status).toBe('2');
  });
});
