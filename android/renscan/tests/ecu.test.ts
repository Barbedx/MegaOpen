import { describe, expect, it } from 'vitest';
import { calculate, CalcError } from '../src/db/calc';
import { buildEcuDef, type Mnemonic } from '../src/db/ecuDef';
import type { EcuInfo } from '../src/db/types';
import { mnemonicHex, readDataRef, readIdentification, readParameter, readState, requestsFor } from '../src/db/values';
import { nodeXml } from '../tools/node-io';

const calc = (e: string, vars = {}) => calculate(e, vars).value;

describe('calculate', () => {
  it('follows the database precedence: & binds looser than ==, # is a bit test', () => {
    expect(calc('(X&0x1F)==0x01', { X: 0xc1 })).toBe(1);
    expect(calc('X&0x0F==0x0F', { X: 0xff })).toBe(1); // X & (0x0F==0x0F)
    expect(calc('X#5==0x01', { X: 0x20 })).toBe(1);
    expect(calc('X#5', { X: 0x1f })).toBe(0);
    expect(calc('2+3*4-1')).toBe(13);
    expect(calc('-X+1', { X: 5 })).toBe(-4);
  });

  it('evaluates nested conditions right to left', () => {
    const e = '(A==0x00)?0:(A==0x01)?1:(A==0x02)?2:3';
    expect([0, 1, 2, 9].map((A) => calc(e, { A }))).toEqual([0, 1, 2, 3]);
    expect(calc('((A==0x01)&&(B==0x00))||(B==0x07)?4:5', { A: 1, B: 0 })).toBe(4);
  });

  it('marks results of a division or a float literal as float', () => {
    expect(calculate('(1.0*(100*X))/256', { X: 128 })).toEqual({ value: 50, float: true });
    expect(calculate('X/2', { X: 10 })).toEqual({ value: 5, float: true });
    expect(calculate('X*2', { X: 10 })).toEqual({ value: 20, float: false });
    expect(calculate('X<0x80?X/10:(X-256)/10', { X: 0xff })).toEqual({ value: -0.1, float: true });
  });

  it('prefers the longest mnemonic name', () => {
    expect(calc('_AB+_A*10', { _A: 1, _AB: 5 })).toBe(15);
  });

  it('handles identification bytes as text', () => {
    expect(calc('$HexaToAscii$(V)', { V: '564631' })).toBe('VF1');
    expect(calc('$HexaToString$(A)+$HexaToString$(B)', { A: '0322', B: '0460' })).toBe('03220460');
    expect(calc('(T==0x00?"N1":(T==0x02?"N3":"?"))+$HexaToAscii$(V)', { T: '02', V: '41' })).toBe('N3A');
    expect(calc('V', { V: '0012' })).toBe('0012');
    expect(calc('$HexaToUTF8$(V)', { V: 'D096' })).toBe('Ж');
  });

  it('supports the $(mnemonic,n,FORMAT) form', () => {
    expect(calc('$(A,2,ASCIIHEX)+$(B,1,STD)', { A: '0A1B2C', B: '41' })).toBe('0A1BA');
    expect(calc('$(A,2,ASCIIDEC)', { A: '0100' })).toBe('256');
  });

  it('treats unknown names as 0 and rejects broken formulas', () => {
    expect(calc('NOPE+1')).toBe(1);
    expect(() => calc('(1+2')).toThrow(CalcError);
    expect(() => calc('1/0')).toThrow(CalcError);
    expect(() => calc('X+1', { Y: 1 })).not.toThrow();
  });
});

const mn = (over: Partial<Mnemonic>): Mnemonic => ({
  name: 'M',
  littleEndian: false,
  type: 'UNUM8',
  bits: 8,
  serviceIds: [],
  request: '2180',
  positive: '6180',
  startByte: 3,
  startBit: 0,
  delay: '0',
  ...over,
});

describe('mnemonicHex', () => {
  const rsp = '6180 A5 12 34 56';
  it('cuts whole bytes', () => {
    expect(mnemonicHex(mn({}), rsp)).toBe('A5');
    expect(mnemonicHex(mn({ startByte: 4, bits: 16 }), rsp)).toBe('1234');
  });
  it('cuts bit fields counted from the most significant bit', () => {
    // A5 = 1010 0101
    expect(mnemonicHex(mn({ bits: 1, startBit: 0 }), rsp)).toBe('01');
    expect(mnemonicHex(mn({ bits: 1, startBit: 1 }), rsp)).toBe('00');
    expect(mnemonicHex(mn({ bits: 3, startBit: 5 }), rsp)).toBe('05');
    expect(mnemonicHex(mn({ bits: 8, startBit: 4 }), rsp)).toBe('0051'); // spans two bytes
  });
  it('reverses little-endian values', () => {
    expect(mnemonicHex(mn({ startByte: 4, bits: 16, littleEndian: true }), rsp)).toBe('3412');
  });
  it('returns null when the response is too short', () => {
    expect(mnemonicHex(mn({ startByte: 6, bits: 16 }), rsp)).toBeNull();
  });
});

const INFO = { name: '10058', stdType: 'STD_A', modelId: 'FG1.XML', optimizerId: 'SG1.XML' } as EcuInfo;

const FG = `<?xml version="1.0"?><Ecu codetext="1" defaultText="UCH">
<Screens>
  <Screen name="ID"><DataRef name="I1" type="Identification"/><DataRef name="E1" type="State"/></Screen>
  <Screen name="SP"><Function name="1" codetext="2" defaultText="ACCESS">
    <SubFunction name="5" codetext="77" defaultText="DOORS"><DataRef name="P1" type="Parameter"/></SubFunction>
  </Function></Screen>
  <Screen name="EMPTY"/>
</Screens>
<Datas>
  <Identifications><Identification name="I1" agcdRef="x" codeMR="ID001"><Label codetext="10" defaultText="VIN"/></Identification></Identifications>
  <States><State name="E1" codeMR="ET001"><Label codetext="11" defaultText="LEVEL"/>
    <Interpretation><Correspondance value="1" codetext="20" defaultText="LOW"/><Correspondance value="2" codetext="21" defaultText="HIGH"/></Interpretation>
    <Helps><Line><Label codetext="30" defaultText="help "/><Label codetext="31" defaultText="text"/></Line></Helps>
  </State></States>
  <Parameters><Parameter name="P1" codeMR="PR001"><Label codetext="12" defaultText="VOLTAGE"/><Unit codetext="13" defaultText="V"/><Limits min="0" max="16"/></Parameter></Parameters>
  <Defaults><Eraser><DataRef name="R1" type="Command"/></Eraser>
    <Default name="D1" agcdRef="DF001" codeMR="DF001"><Label codetext="14" defaultText="AIRBAG"/>
      <Caracterisation><Correspondance value="1" codetext="40" defaultText="OPEN CIRCUIT"/></Caracterisation>
      <CurrentInfo><DataRef name="E1" type="State"/></CurrentInfo></Default>
  </Defaults>
  <Commands><Command name="R1" type="x"><Label codetext="15" defaultText="ERASE"/><PrerequisiteMessage codetext="16" defaultText="IGNITION ON"/></Command></Commands>
</Datas></Ecu>`;

const SG = {
  'Service\\1':
    '<Service serviceID="1" mode="1"><Start><Request val="2180"/><Response><Simple val="6180"><MnemoLocations>' +
    '<MnemoLocation name="_VIN" startByte="3" startBit="0"/><MnemoLocation name="_LVL" startByte="6" startBit="6"/>' +
    '</MnemoLocations></Simple></Response></Start></Service>',
  'Service\\2':
    '<Service serviceID="2" delay="50"><Start><Request val="2101" nextDelay="100"/><Response><Simple val="6101"><MnemoLocations>' +
    '<MnemoLocation name="_U" startByte="3" startBit="0"/></MnemoLocations></Simple><RepeatInProgress val="7F2178"/></Response></Start>' +
    '<Repeat><Request val="2101"/><Response><RepeatInProgress val="7F2178"/></Response></Repeat></Service>',
  'Service\\3': '<Service serviceID="3"><Start><Request val="14FF00"/><Response><Simple val="54"/></Response></Start></Service>',
  'Mnemonic\\_VIN':
    '<Mnemonic name="_VIN"><MnemoDatas littleEndian="0" type="CSTRING" bitsLength="24"/><ReadingDatas><ServiceIDs><ServiceID name="1"/></ServiceIDs></ReadingDatas></Mnemonic>',
  'Mnemonic\\_LVL':
    '<Mnemonic name="_LVL"><MnemoDatas littleEndian="0" type="UNUM8" bitsLength="2"/><ReadingDatas><ServiceIDs><ServiceID name="1"/></ServiceIDs></ReadingDatas></Mnemonic>',
  'Mnemonic\\_U':
    '<Mnemonic name="_U"><MnemoDatas littleEndian="0" type="SNUM8" bitsLength="8"/><ReadingDatas><ServiceIDs><ServiceID name="2"/></ServiceIDs></ReadingDatas></Mnemonic>',
  'Identification\\I1':
    '<Identification id="I1"><Computation type="CSTRING"><Value>$HexaToAscii$(_VIN)</Value><MnemoList><Mnemo name="_VIN"/></MnemoList></Computation></Identification>',
  'State\\E1':
    '<State id="E1"><Computation type="UNUM32"><Value>(_LVL== 0x02)?2:((_LVL== 0x01)?1:0)</Value><MnemoList><Mnemo name="_LVL"/></MnemoList></Computation></State>',
  'Parameter\\P1':
    '<Parameter id="P1"><Computation type="FLOAT32"><Value>(1.0 * _U) /10</Value><MnemoList><Mnemo name="_U"/></MnemoList></Computation></Parameter>',
  'Command\\R1': '<Command id="R1"><ServiceIDs><ServiceID name="3"/></ServiceIDs></Command>',
  D1:
    '<DTCFault id="D1" codeDTC="1393"><Computation type="UNUM32"><Value>(_S#5== 0x01)?1:0</Value><MnemoList><Mnemo name="_S"/></MnemoList></Computation>' +
    '<Interpretations><Interpretation name="InfoPeriod" type="UNUM32"><Value>_S#6</Value><MnemoList><Mnemo name="_S"/></MnemoList></Interpretation></Interpretations></DTCFault>',
  ExtractCode: '<ExtractCode><Value>_FIRSTDTC</Value><MnemoList><Mnemo name="_FIRSTDTC"/></MnemoList></ExtractCode>',
  'DoCDB\\databaseId': '207',
};

describe('buildEcuDef', () => {
  const texts = { '1': 'ЦЕНТР. БЛОК', '11': 'РІВЕНЬ', '21': 'ВИСОКИЙ', '77': 'ДВЕРІ' };
  const def = buildEcuDef(INFO, FG, SG, texts, nodeXml);
  // 61 80 | 56 46 31 | 02 | ...   and   61 01 | F6 (-10)
  const responses = (req: string) => ({ '2180': '6180 56 46 31 02', '2101': '6101F6' })[req];

  it('loads services and resolves mnemonics through them', () => {
    expect(def.warnings).toEqual([]);
    expect(def.title).toBe('ЦЕНТР. БЛОК');
    expect(Object.keys(def.services)).toEqual(['1', '2', '3']);
    expect(def.services['2']).toMatchObject({
      startReq: '2101',
      startNextDelay: '100',
      delay: '50',
      simpleRsp: '6101',
      repeatReq: '2101',
      startRepeat: ['7F2178'],
      repeatRepeat: ['7F2178'],
    });
    expect(def.mnemonics._LVL).toMatchObject({ request: '2180', positive: '6180', startByte: 6, startBit: 6, bits: 2 });
    expect(def.mnemonics._U).toMatchObject({ request: '2101', type: 'SNUM8', delay: '50' });
  });

  it('uses translations and falls back to the default text', () => {
    expect(def.states.E1.label).toBe('РІВЕНЬ');
    expect(def.states.E1.values).toEqual({ '1': 'LOW', '2': 'ВИСОКИЙ' });
    expect(def.states.E1.helps).toEqual(['help text']);
    expect(def.parameters.P1).toMatchObject({ label: 'VOLTAGE', unit: 'V', min: '0', max: '16', codeMR: 'PR001' });
  });

  it('builds the screen tree and drops empty screens', () => {
    expect(def.screens.map((s) => s.name)).toEqual(['ID', 'SP']);
    expect(def.screens[1].functions[0]).toMatchObject({ text: 'ACCESS', datarefs: [] });
    expect(def.screens[1].functions[0].subfunctions[0]).toEqual({
      name: '5',
      text: 'ДВЕРІ',
      datarefs: [{ name: 'P1', type: 'Parameter' }],
    });
  });

  it('loads faults by DTC code, commands and the DTC helpers', () => {
    expect(def.faults['0571']).toMatchObject({
      name: 'D1',
      label: 'AIRBAG',
      values: { '1': 'OPEN CIRCUIT' },
      computation: '(_S#5==0x01)?1:0',
      infoPeriod: '_S#6',
      current: [{ name: 'E1', type: 'State' }],
    });
    expect(def.commands.R1).toMatchObject({ label: 'ERASE', prerequisite: 'IGNITION ON', serviceIds: ['3'], codeMR: 'R1' });
    expect(def.eraseCommand).toBe('R1');
    expect(def.dtcMnemo).toBe('_FIRSTDTC');
  });

  it('decodes values from responses', () => {
    expect(readIdentification(def, def.identifications.I1, responses)).toMatchObject({ ok: true, text: 'VF1' });
    expect(readState(def, def.states.E1, responses)).toEqual({ ok: true, value: 2, text: 'ВИСОКИЙ' });
    expect(readParameter(def, def.parameters.P1, responses)).toEqual({ ok: true, value: -1, text: '-1.00' });
    expect(readDataRef(def, { name: 'P1', type: 'Parameter' }, responses)).toMatchObject({ label: 'VOLTAGE', unit: 'V' });
    expect(readDataRef(def, { name: 'R1', type: 'Command' }, responses)).toBeNull();
  });

  it('reports no data for a missing, negative or short response', () => {
    expect(readParameter(def, def.parameters.P1, () => undefined).ok).toBe(false);
    expect(readParameter(def, def.parameters.P1, () => '7F2112').ok).toBe(false);
    expect(readState(def, def.states.E1, () => '618056').ok).toBe(false);
  });

  it('lists the requests a screen needs', () => {
    expect(requestsFor(def, [...def.screens[0].datarefs, { name: 'P1', type: 'Parameter' }])).toEqual(['2180', '2101']);
  });
});

describe('graft (a language change in place)', () => {
  it('gives every held part the new content and keeps the objects', async () => {
    const { graft } = await import('../src/db/graft');
    const screen = { name: 'SP', text: 'SYSTEM PARAMETERS', functions: [{ name: 'F1', text: 'ENGINE', datarefs: [{ name: 'PR001', type: 'Parameter' }] }] };
    const fault = { code: '0235', label: 'BOOST PRESSURE SENSOR', helps: ['1.DEF: open circuit', '2.DEF: short'], values: { '1': 'open circuit' } as Record<string, string> };
    const def = { title: 'INJECTION', screens: [screen], faults: { '0235': fault }, gone: 1 as number | undefined };
    const heldFunction = screen.functions[0];
    const heldHelps = fault.helps;
    graft(def, {
      title: 'ВПОРСКУВАННЯ',
      screens: [{ name: 'SP', text: 'ПАРАМЕТРИ СИСТЕМИ', functions: [{ name: 'F1', text: 'ДВИГУН', datarefs: [{ name: 'PR001', type: 'Parameter' }] }] }],
      faults: { '0235': { code: '0235', label: 'ДАТЧИК ТИСКУ НАДДУВУ', helps: ['1.DEF: обрив кола'], values: { '1': 'обрив кола' } } },
    });
    expect(def.title).toBe('ВПОРСКУВАННЯ');
    expect(def.screens[0]).toBe(screen);
    expect(heldFunction.text).toBe('ДВИГУН');
    expect(def.faults['0235']).toBe(fault);
    expect(fault.label).toBe('ДАТЧИК ТИСКУ НАДДУВУ');
    expect(fault.helps).toBe(heldHelps);
    expect(heldHelps).toEqual(['1.DEF: обрив кола']);
    expect(fault.values['1']).toBe('обрив кола');
    expect('gone' in def).toBe(false);
  });
});
