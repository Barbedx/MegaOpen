import { describe, expect, it } from 'vitest';
import { buildEcuDef, type Mnemonic } from '../src/db/ecuDef';
import type { EcuInfo } from '../src/db/types';
import { mnemonicHex } from '../src/db/values';
import { firstBit, scale, watchAsk, watchedAs } from '../src/diag/watch';
import { nodeXml } from '../tools/node-io';

/** The bits the host cuts (MegaOpen's WatchRow.cut): `len` bits from `bit` (MSB first) of `byte` (from 1). */
function hostCut(resp: string, byte: number, bit: number, len: number): bigint {
  const first = (byte - 1) * 8 + bit;
  const all = BigInt(`0x${resp}`);
  const total = resp.length * 4;
  return (all >> BigInt(total - first - len)) & ((1n << BigInt(len)) - 1n);
}

describe('where a value is in the answer', () => {
  it('is where pyren cuts it, for every start bit and width', () => {
    const resp = '61A0' + '9C3A5F0277E1B4D8';
    for (let startByte = 3; startByte <= 5; startByte++) {
      for (let startBit = 0; startBit < 8; startBit++) {
        for (const bits of [1, 2, 3, 7, 8, 9, 12, 16, 24, 32]) {
          const m = { startByte, startBit, bits, littleEndian: false } as Mnemonic;
          const hex = mnemonicHex(m, resp);
          if (hex === null) continue;
          const at = firstBit(m);
          expect(hostCut(resp, at.byte, at.bit, bits), `byte ${startByte} bit ${startBit} bits ${bits}`).toBe(BigInt(`0x${hex}`));
        }
      }
    }
  });
});

describe('a straight-line formula as whole numbers', () => {
  it('keeps every value exact at the fewest decimals', () => {
    expect(scale(1, 0)).toEqual({ mul: 1, div: 1, add: 0, dec: 0 });
    expect(scale(2, -40)).toEqual({ mul: 2, div: 1, add: -40, dec: 0 });
    expect(scale(0.5, -40)).toEqual({ mul: 5, div: 1, add: -400, dec: 1 });
    expect(scale(0.01, 0)).toEqual({ mul: 1, div: 1, add: 0, dec: 2 });
    expect(scale(0.125, 0)).toEqual({ mul: 125, div: 1, add: 0, dec: 3 });
  });
  it('cuts a finer step at two decimals, as the screen shows it', () => {
    expect(scale(0.0625, 0)).toEqual({ mul: 25, div: 4, add: 0, dec: 2 });
    expect(scale(100 / 65535, 0)).toEqual({ mul: 2000, div: 13107, add: 0, dec: 2 });
    expect(scale(1 / 3, 0)).toEqual({ mul: 100, div: 3, add: 0, dec: 2 });
    expect(scale(100 / 255, 0)).toEqual({ mul: 2000, div: 51, add: 0, dec: 2 });
  });
  it('refuses what is no line or does not fit', () => {
    expect(scale(0, 5)).toBeNull();
    expect(scale(1, 0.00012)).toBeNull();
    expect(scale(1e12, 0)).toBeNull();
  });
});

const info = { name: 'E1', stdType: 'STD_A', modelId: 'FG1.XML', optimizerId: 'SG1.XML', dst: '26', protocol: '', startDiagReq: '10C0', ids: [] } as unknown as EcuInfo;
const FG = `<Ecu codetext="1" defaultText="ECU"><Screens/><Datas><Parameters>
  <Parameter name="TEMP" codeMR="PR035"><Label codetext="2" defaultText="WATER TEMPERATURE"/><Unit codetext="90" defaultText="°C"/></Parameter>
  <Parameter name="VOLT" codeMR="PR071"><Label codetext="2" defaultText="BATTERY"/></Parameter>
  <Parameter name="SQ" codeMR="PR002"><Label codetext="2" defaultText="SQUARE"/></Parameter>
  <Parameter name="SUM" codeMR="PR003"><Label codetext="2" defaultText="SUM"/></Parameter>
  <Parameter name="FROZEN" codeMR="PR004"><Label codetext="2" defaultText="FROZEN"/></Parameter>
  <Parameter name="CLEAR" codeMR="PR005"><Label codetext="2" defaultText="FROM A CLEAR"/></Parameter>
  <Parameter name="LE" codeMR="PR006"><Label codetext="2" defaultText="LITTLE ENDIAN"/></Parameter>
  </Parameters><States><State name="PEDAL" codeMR="ET012"><Label codetext="3" defaultText="BRAKE PEDAL"/></State>
  <State name="DOOR" codeMR="ET013"><Label codetext="3" defaultText="DOOR"/><Interpretation><Correspondance value="2" codetext="91" defaultText="OPEN"/><Correspondance value="3" codetext="92" defaultText="CLOSED"/></Interpretation></State>
  <State name="MODE" codeMR="ET014"><Label codetext="3" defaultText="MODE"/></State></States>
  <Identifications><Identification name="VIN" codeMR="ID001"><Label codetext="4" defaultText="VIN"/></Identification></Identifications></Datas></Ecu>`;
const svc = (id: string, req: string, simple: string, locs: string, extra = '') =>
  `<Service serviceID="${id}"><Start><Request val="${req}">${extra}</Request><Response><Simple val="${simple}"><MnemoLocations>${locs}</MnemoLocations></Simple></Response></Start></Service>`;
const loc = (n: string, byte: number, bit = 0) => `<MnemoLocation name="${n}" startByte="${byte}" startBit="${bit}"/>`;
const mnemo = (n: string, bits: number, sid: string, type = 'UNUM8', le = 0) =>
  `<Mnemonic name="${n}"><MnemoDatas littleEndian="${le}" type="${type}" bitsLength="${bits}"/><ReadingDatas><ServiceIDs><ServiceID name="${sid}"/></ServiceIDs></ReadingDatas></Mnemonic>`;
const comp = (v: string, ...names: string[]) => `<Computation type="U"><Value>${v}</Value><MnemoList>${names.map((n) => `<Mnemo name="${n}"/>`).join('')}</MnemoList></Computation>`;
const SG: Record<string, string> = {
  'Service\\1': svc('1', '21A0', '61A0', loc('_T', 5) + loc('_V', 6) + loc('_B', 8, 3) + loc('_LE', 9)),
  'Service\\2': svc('2', '120001', '52', loc('_F', 2), '<Params><Param rank="1" type="DTC" pos="2" size="2"/></Params>'),
  'Service\\3': svc('3', '14FF00', '54', loc('_C', 2)),
  'Mnemonic\\_T': mnemo('_T', 8, '1'),
  'Mnemonic\\_V': mnemo('_V', 16, '1', 'SNUM16'),
  'Mnemonic\\_B': mnemo('_B', 1, '1'),
  'Mnemonic\\_F': mnemo('_F', 8, '2'),
  'Mnemonic\\_C': mnemo('_C', 8, '3'),
  'Mnemonic\\_LE': mnemo('_LE', 16, '1', 'UNUM16', 1),
  'Parameter\\TEMP': `<Parameter>${comp('_T*0.5-40', '_T')}</Parameter>`,
  'Parameter\\VOLT': `<Parameter>${comp('_V/100', '_V')}</Parameter>`,
  'Parameter\\SQ': `<Parameter>${comp('_T*_T', '_T')}</Parameter>`,
  'Parameter\\SUM': `<Parameter>${comp('_T+_V', '_T', '_V')}</Parameter>`,
  'Parameter\\FROZEN': `<Parameter>${comp('_F', '_F')}</Parameter>`,
  'Parameter\\CLEAR': `<Parameter>${comp('_C', '_C')}</Parameter>`,
  'Parameter\\LE': `<Parameter>${comp('_LE', '_LE')}</Parameter>`,
  'State\\PEDAL': `<State>${comp('_B', '_B')}</State>`,
  'State\\DOOR': `<State>${comp('((_B==0x00)||(_B==0x01))?((_B==0x00)?3:((_B==0x01)?2:1)):0', '_B')}</State>`,
  'State\\MODE': `<State>${comp('(_T==0x00)?5:((_T==0x01)?2:((_T==0x02)?3:1))', '_T')}</State>`,
  'Identification\\VIN': `<Identification>${comp('_T', '_T')}</Identification>`,
};

describe('a value the host can read constantly', () => {
  const def = buildEcuDef(info, FG, SG, {}, nodeXml);
  const ecu = { tx: '7e0', bus: 'can' };
  const ask = (name: string, type = 'Parameter') => watchAsk(def, { name, type }, ecu);

  it('a parameter: its request, its bits, its scale, the dealer\'s number', () => {
    expect(ask('TEMP')).toEqual({
      tx: '7E0', req: '21A0', byte: 5, bit: 0, len: 8, signed: false, mul: 5, div: 1, add: -400, dec: 1,
      code: 'PR035', label: 'WATER TEMPERATURE', unit: '°C',
    });
    expect(ask('VOLT')).toMatchObject({ byte: 6, len: 16, signed: true, mul: 1, div: 1, add: 0, dec: 2, code: 'PR071' });
  });
  it('a state: one bit, as it is', () => {
    expect(ask('PEDAL', 'State')).toMatchObject({ byte: 8, bit: 3, len: 1, mul: 1, div: 1, add: 0, dec: 0, code: 'ET012', unit: '' });
  });
  it('a state whose formula turns its flag into a text\'s number: the line through its two values, and the texts', () => {
    expect(ask('DOOR', 'State')).toMatchObject({ byte: 8, bit: 3, len: 1, mul: -1, div: 1, add: 3, dec: 0, texts: { '2': 'OPEN', '3': 'CLOSED' } });
    expect(ask('MODE', 'State')).toBe('formula'); // four values that are no line
  });
  it('says why not: an identification, several values, a curve, a request that is not a plain read, another bus', () => {
    expect(ask('VIN', 'Identification')).toBe('kind');
    expect(ask('SUM')).toBe('several');
    expect(ask('SQ')).toBe('formula');
    expect(ask('FROZEN')).toBe('request'); // read with the fault's code in the request
    expect(ask('CLEAR')).toBe('request'); // 14: never a background request
    expect(ask('LE')).toBe('bits');
    expect(watchAsk(def, { name: 'TEMP', type: 'Parameter' }, { tx: '', bus: 'iso' })).toBe('request');
    expect(watchAsk(def, { name: 'TEMP', type: 'Parameter' }, { tx: '18DA10F1', bus: 'can' })).toBe('request');
  });
  it('is found again among the host\'s rows by its bits', () => {
    const a = ask('TEMP');
    if (typeof a === 'string') throw new Error(a);
    const rows = [{ name: 'rs_7e0_pr071', tx: '7E0', req: '21A0', byte: 6, bit: 0, len: 16 }, { name: 'rs_7e0_pr035', tx: '7e0', req: '21a0', byte: 5, bit: 0, len: 8 }];
    expect(watchedAs(rows, a)?.name).toBe('rs_7e0_pr035');
    expect(watchedAs(rows.slice(0, 1), a)).toBeUndefined();
  });
});
