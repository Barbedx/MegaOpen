import { describe, expect, it } from 'vitest';
import type { DataRef, Screen } from '../src/db/ecuDef';
import { commandsOffered, functionOffered, offeredRefs, screenOffered } from '../src/diag/offer';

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
const AC = screen('AC', [ref('AC010', 'Command'), ref('AC011', 'Command')]);
const VP = screen('VP', [], [{ name: 'F', text: 'VIN', datarefs: [ref('VP010', 'Command')], subfunctions: [] }]);
const RZ = screen('RZ', [ref('head', 'Text'), ref('RZ005', 'Command')]);
const ALL = [ID, SP, AC, VP, RZ];

describe('what is offered inside a host app (MegaOpen Companion)', () => {
  it('commands are offered there only when the host asks for them, and always outside a host', () => {
    expect(commandsOffered(true, false)).toBe(false);
    expect(commandsOffered(true, true)).toBe(true);
    expect(commandsOffered(false, false)).toBe(true);
  });

  it('the screens made of commands are not listed: actuator tests, the VIN write, resets', () => {
    const c = commandsOffered(true, false);
    expect(ALL.filter((s) => screenOffered(s, c)).map((s) => s.name)).toEqual(['ID', 'SP']);
  });

  it('a reading screen keeps its values and loses its command rows and command-only parts', () => {
    const c = commandsOffered(true, false);
    expect(SP.functions.filter((f) => functionOffered(f, c)).map((f) => f.name)).toEqual(['F1', 'F2']);
    expect(SP.functions[1].subfunctions.filter((s) => functionOffered(s, c)).map((s) => s.name)).toEqual(['S1']);
    expect(offeredRefs(SP.functions[1].subfunctions[0].datarefs, c)).toEqual([ref('PR010', 'Parameter')]);
    const everyRef = ALL.filter((s) => screenOffered(s, c)).flatMap((s) => [
      ...offeredRefs(s.datarefs, c),
      ...s.functions.filter((f) => functionOffered(f, c)).flatMap((f) => [
        ...offeredRefs(f.datarefs, c),
        ...f.subfunctions.filter((x) => functionOffered(x, c)).flatMap((x) => offeredRefs(x.datarefs, c)),
      ]),
    ]);
    expect(everyRef.some((r) => r.type === 'Command')).toBe(false);
    expect(everyRef.map((r) => r.name)).toEqual(['ID001', 'PR001', 'ET002', 'PR010']);
  });

  it('outside a host, and inside one that asks for commands, everything is offered as before', () => {
    for (const c of [commandsOffered(false, false), commandsOffered(true, true)]) {
      expect(ALL.filter((s) => screenOffered(s, c)).map((s) => s.name)).toEqual(['ID', 'SP', 'AC', 'VP', 'RZ']);
      expect(offeredRefs(AC.datarefs, c)).toHaveLength(2);
      expect(SP.functions[1].subfunctions.filter((s) => functionOffered(s, c))).toHaveLength(2);
    }
  });
});
