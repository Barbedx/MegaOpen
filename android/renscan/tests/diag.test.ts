import { describe, expect, it } from 'vitest';
import { buildEcuDef } from '../src/db/ecuDef';
import type { DbIndex, EcuInfo, VehicleModel } from '../src/db/types';
import { readDataRef } from '../src/db/values';
import { DemoLink, negativeText, type Copy, type WriteLink } from '../src/diag/link';
import { BoardLink, BoardRefused } from '../src/diag/boardLink';
import { scanCar, pollData, type ScanLink } from '../src/diag/scan';
import { demoShape, encodeParam, EcuSession, packData, parseDump, udsStatusBits, vinWithCrc } from '../src/diag/session';
import { nodeXml } from '../tools/node-io';
import { release } from '../src/diag/release';

release.writes = true; // the code that waits, off in this release (tests/release.test.ts)

/** A demo link that answers by a function. */
class Told extends DemoLink {
  told: (req: string) => Promise<string> = async () => '';
  override request(req: string): Promise<string> {
    return this.told(req);
  }
  override modify<T>(copy: Copy, fn: (to: WriteLink) => Promise<T>): Promise<T> {
    return super.modify(copy, () => fn({ request: (r) => this.told(r), startSession: (r) => this.told(r) }));
  }
}

describe('negative responses', () => {
  it('are explained', () => {
    expect(negativeText('7F2112')).toContain('12');
    expect(negativeText('6180')).toBe('');
  });
});

const UCH = '618082003096914C30303100003204020322046000002D321400';

const info = (over: Partial<EcuInfo>): EcuInfo =>
  ({ name: 'E1', stdType: 'STD_A', modelId: 'FG1.XML', optimizerId: 'SG1.XML', dst: '26', protocol: '', startDiagReq: '10C0', ids: [], ...over }) as EcuInfo;

const FG = `<Ecu codetext="1" defaultText="ECU"><Screens><Screen name="SY"><DataRef name="P1" type="Parameter"/></Screen></Screens><Datas>
<Parameters><Parameter name="P1" codeMR="PR001"><Label codetext="2" defaultText="SPEED"/></Parameter>
  <Parameter name="P2" codeMR="PR002"><Label codetext="2" defaultText="FROZEN SPEED"/></Parameter></Parameters>
<States><State name="E1" codeMR="ET001"><Label codetext="3" defaultText="LOCK"/></State></States>
<Defaults><Eraser><DataRef name="R1" type="Command"/></Eraser>
  <Default name="D1" agcdRef="DF001"><Label codetext="4" defaultText="SENSOR"/>
    <Caracterisation><Correspondance value="1" codetext="5" defaultText="OPEN"/><Correspondance value="2" codetext="6" defaultText="SHORT"/></Caracterisation>
    <MemorisedInfo><DataRef name="P2" type="Parameter"/></MemorisedInfo></Default>
  <Default name="D2" agcdRef="DF002"><Label codetext="7" defaultText="VALVE"/></Default></Defaults>
<Commands>
  <Command name="R1"><Label codetext="8" defaultText="ERASE"/></Command>
  <Command name="R2"><Label codetext="9" defaultText="SET LOCK"/><DataList><DataRef name="E1" type="State"/></DataList>
    <InputList><Correspondance value="00" codetext="10" defaultText="OFF"/><Correspondance value="01" codetext="11" defaultText="ON"/></InputList></Command>
  <Command name="R3"><Label codetext="12" defaultText="WRITE"/></Command>
  <Command name="R4"><Label codetext="13" defaultText="LEARN"/>
    <StatusInterpretation><Correspondance value="2" codetext="14" defaultText="DONE"/></StatusInterpretation></Command>
  <Command name="R5"><Label codetext="15" defaultText="SCN"/><Scenario>scm_x#y</Scenario></Command>
</Commands></Datas></Ecu>`;

const svc = (id: string, req: string, simple: string, locs = '', extra = '') =>
  `<Service serviceID="${id}"><Start><Request val="${req}">${extra}</Request><Response><Simple val="${simple}"><MnemoLocations>${locs}</MnemoLocations></Simple></Response></Start></Service>`;
const loc = (n: string, byte: number, bit = 0) => `<MnemoLocation name="${n}" startByte="${byte}" startBit="${bit}"/>`;
const mnemo = (n: string, bits: number, sid: string) =>
  `<Mnemonic name="${n}"><MnemoDatas littleEndian="0" type="UNUM8" bitsLength="${bits}"/>${sid ? `<ReadingDatas><ServiceIDs><ServiceID name="${sid}"/></ServiceIDs></ReadingDatas>` : ''}</Mnemonic>`;
const comp = (v: string, ...names: string[]) => `<Value>${v.split('&').join('&amp;')}</Value><MnemoList>${names.map((n) => `<Mnemo name="${n}"/>`).join('')}</MnemoList>`;

const SG_A: Record<string, string> = {
  'Service\\1': svc('1', '2101', '6101', loc('_SPD', 3)),
  'Service\\2': svc('2', '17FF00', '57', loc('_FIRSTDTC', 3) + loc('_ST', 5) + loc('_PRESENT', 5, 0) + loc('_TYPE', 5, 6)),
  'Service\\3': svc('3', '14FF00', '54'),
  'Service\\4': svc('4', '120001', '52', loc('_FSPD', 2), '<Params><Param rank="1" type="DTC" pos="2" size="2"/></Params>'),
  'Service\\5': svc('5', '3B10', '7B10', '', '<Params><Param rank="1" type="x" pos="3" size="2"/></Params>'),
  'Service\\6':
    '<Service serviceID="6"><Start><Request val="3101"/><Response><RepeatInProgress val="7101"/><Resp val="710102" status="2"/></Response></Start>' +
    '<Repeat><Request val="3103"/><Response><RepeatInProgress val="710301"/><Resp val="710302" status="2"/></Response></Repeat></Service>',
  'Service\\7': svc('7', '2E0101', '6E0101', '', '<Params><Param rank="1" type="x" pos="4"/></Params>'),
  'Mnemonic\\_SPD': mnemo('_SPD', 8, '1'),
  'Mnemonic\\_FSPD': mnemo('_FSPD', 8, '4'),
  'Mnemonic\\_FIRSTDTC': mnemo('_FIRSTDTC', 16, '2'),
  'Mnemonic\\_ST': mnemo('_ST', 8, '2'),
  'Mnemonic\\_PRESENT': mnemo('_PRESENT', 1, '2'),
  'Mnemonic\\_TYPE': mnemo('_TYPE', 2, '2'),
  'Mnemonic\\_LOCK': mnemo('_LOCK', 1, ''),
  'Parameter\\P1': `<Parameter><Computation type="U">${comp('_SPD*2', '_SPD')}</Computation></Parameter>`,
  'Parameter\\P2': `<Parameter><Computation type="U">${comp('_FSPD', '_FSPD')}</Computation></Parameter>`,
  'State\\E1': `<State><Computation type="U">${comp('_LOCK', '_LOCK')}</Computation></State>`,
  D1:
    `<DTCFault codeDTC="257"><Computation type="U">${comp('(_ST&0xC0)!=0x00?1:0', '_ST')}</Computation><Interpretations>` +
    `<Interpretation name="InfoPeriod">${comp('_PRESENT==0x01?1:2', '_PRESENT')}</Interpretation>` +
    `<Interpretation name="InfoComp">${comp('_TYPE', '_TYPE')}</Interpretation></Interpretations></DTCFault>`,
  D2: `<DTCFault codeDTC="258"><Computation type="U">${comp('(_ST&0xC0)!=0x00?1:0', '_ST')}</Computation></DTCFault>`,
  ExtractCode: `<ExtractCode>${comp('_FIRSTDTC', '_FIRSTDTC')}</ExtractCode>`,
  'Command\\R1': '<Command><ServiceIDs><ServiceID name="3"/></ServiceIDs></Command>',
  'Command\\R2': '<Command><ServiceIDs><ServiceID name="7"/></ServiceIDs></Command>',
  'Command\\R3': '<Command><ServiceIDs><ServiceID name="5"/></ServiceIDs></Command>',
  'Command\\R4': '<Command><ServiceIDs><ServiceID name="6"/></ServiceIDs></Command>',
  DataIds: `<DataIds><DataId id="0101" dataBitLength="16"><MnemoLocations>${loc('_LOCK', 2, 7)}</MnemoLocations></DataId></DataIds>`,
};

describe('EcuSession', () => {
  const def = buildEcuDef(info({}), FG, SG_A, {}, nodeXml);

  it('reads live values through services and refreshes them', async () => {
    let v = 0x10;
    const link = new Told();
    link.told = async (r) => (r === '2101' ? `6101${(v++).toString(16)}` : '');
    const s = new EcuSession(def, link);
    const refs = [{ name: 'P1', type: 'Parameter' }];
    expect(readDataRef(def, refs[0], { hex: await s.read(refs) })?.text).toBe('32');
    expect(readDataRef(def, refs[0], { hex: await s.read(refs) })?.text).toBe('34');
  });

  it('reads STD_A faults: every record is there, the unknown and the inactive too; tells present from memorised', async () => {
    // 4 entries: 0101 present/open, 0102 status 0 (neither present nor stored), 0999 unknown, 0102 memorised
    const link = new DemoLink({ '17FF00': '5704 0101C0 010200 0999FF 010240' });
    const { hits, warning } = await new EcuSession(def, link).readFaults();
    expect(warning).toBe('');
    expect(hits.map((h) => [h.key, h.fault.label, h.present, h.interpretation])).toEqual([
      ['0101C0', 'SENSOR', true, ''],
      ['010200', 'VALVE', false, ''],
      ['0999FF', '', true, ''],
      ['010240', 'VALVE', false, ''],
    ]);
    const link2 = new DemoLink({ '17FF00': '5701 010142' });
    const [h] = (await new EcuSession(def, link2).readFaults()).hits;
    expect([h.present, h.interpretation]).toEqual([false, 'SHORT']);
  });

  it('reads memorised values with the fault code in the request', async () => {
    const link = new DemoLink({ '120101C00001': '5255' });
    const s = new EcuSession(def, link);
    s.curDtc = '0101C0';
    const refs = def.faults['0101'].memorised;
    expect(readDataRef(def, refs[0], { hex: await s.read(refs, { memorised: true }) })?.text).toBe('85');
    expect(link.sent).toContain('120101C00001');
  });

  it('reads UDS faults with their status byte', async () => {
    const udsDef = buildEcuDef(
      info({ stdType: 'UDS' }),
      FG,
      { ...SG_A, 'Service\\2': svc('2', '1902FF', '5902', loc('_FIRSTDTC', 4) + loc('_ST', 7) + loc('_PRESENT', 7, 7) + loc('_TYPE', 6, 6)) },
      {},
      nodeXml,
    );
    const link = new DemoLink({ '1902FF': '5902FF 010102C9 01020008' });
    const { hits } = await new EcuSession(udsDef, link).readFaults();
    expect(hits.map((h) => [h.key, h.present, h.statusByte, h.interpretation])).toEqual([
      ['010102', true, 'C9', 'SHORT'],
      ['010200', false, '08', ''],
    ]);
    expect(udsStatusBits('09')).toEqual(['confirmedDTC', 'testFailed']);
  });

  it('runs a plain command and reports refusal', async () => {
    const s = new EcuSession(def, new DemoLink({ '14FF00': '54FF00' }));
    const plan = await s.planCommand(def.commands[def.eraseCommand]);
    expect(plan).toMatchObject({ needsTyped: false, services: [{ id: '3', request: '14FF00', params: 0 }] });
    expect(await s.execCommand(plan, '', { none: 'a test' })).toEqual({ ok: true, running: false, stopped: false, left: [], steps: [{ request: '14FF00', response: '54FF00', status: '', ok: true, end: 'ok', why: '' }] });
    const refused = new EcuSession(def, new DemoLink({ '14FF00': '7F1422' }));
    expect((await refused.execCommand(await refused.planCommand(def.commands.R1), '', { none: 'a test' })).ok).toBe(false);
  });

  it('asks for a typed parameter and inserts it at the right position', async () => {
    const link = new DemoLink();
    const s = new EcuSession(def, link);
    const plan = await s.planCommand(def.commands.R3);
    expect(plan).toMatchObject({ needsTyped: true, size: 2 });
    const param = encodeParam('300', 'DEC', plan.size);
    expect(param).toBe('012C');
    expect(s.preview(plan, param)).toEqual(['3B10012C']);
    await s.execCommand(plan, param, { none: 'a test' });
    expect(link.sent).toContain('3B10012C');
  });

  it('packs an input-list choice into the current data of a data id', async () => {
    const link = new DemoLink({ '220101': '620101A0F0' });
    const s = new EcuSession(def, link);
    const plan = await s.planCommand(def.commands.R2);
    expect(plan).toMatchObject({ needsTyped: false, dataId: '0101', data: 'A0F0', mnemo: '_LOCK' });
    expect(s.inputParam(plan, '01')).toBe('A0F1');
    expect(packData(def, '_LOCK', '0101', 'A0FF', '00')).toBe('A0FE');
    await s.execCommand(plan, s.inputParam(plan, '01'), { none: 'a test' });
    expect(link.sent).toContain('2E0101A0F1');
  });

  it('repeats a routine while it is in progress and reports its status text', async () => {
    const answers: Record<string, string[]> = { '3101': ['710101'], '3103': ['710301', '710301', '710302'] };
    const link = new Told();
    link.told = async (r) => answers[r]?.shift() ?? '';
    const s = new EcuSession(def, link);
    const res = await s.execCommand(await s.planCommand(def.commands.R4), '', { none: 'a test' });
    expect(res).toMatchObject({ ok: true, running: false, steps: [{ request: '3101', response: '710302', status: 'DONE', ok: true }] });
    expect(answers['3103']).toEqual([]);
  });

  it('a test that ends refused, unanswered or impossible is not done, and each answer is told', async () => {
    const run = async (last: string) => {
      const answers: Record<string, string[]> = { '3101': ['710101'], '3103': ['710301', last] };
      const link = new Told();
      (link as { demo: boolean }).demo = false;
      link.told = async (r) => answers[r]?.shift() ?? '';
      const s = new EcuSession(def, link);
      const seen: string[] = [];
      const res = await s.execCommand(await s.planCommand(def.commands.R4), '', { none: 'a test' }, (q, r) => seen.push(`${q} ${r}`));
      expect(seen).toEqual(['3101 710101', '3103 710301', `3103 ${last}`]);
      return res;
    };
    expect(await run('7F3122')).toMatchObject({ ok: false, steps: [{ response: '7F3122' }] });
    expect((await run('')).ok).toBe(false);
    expect((await run('710304')).ok).toBe(false);
    expect((await run('710302')).ok).toBe(true);
  });

  it('an ECU still at it after 100 questions is "still running", not refused', async () => {
    const link = new Told();
    (link as { demo: boolean }).demo = false;
    let asked = 0;
    link.told = async (r) => (r === '3101' ? '710101' : (asked++, '710301'));
    const s = new EcuSession(def, link);
    expect(await s.execCommand(await s.planCommand(def.commands.R4), '', { none: 'a test' })).toMatchObject({ ok: false, running: true });
    expect(asked).toBe(100);
  });

  it('refuses scenarios', async () => {
    const s = new EcuSession(def, new DemoLink());
    await expect(s.execCommand(await s.planCommand(def.commands.R5), '', { none: 'a test' })).rejects.toThrow(/сценарій/);
  });

  it('dumps read requests and replays them in demo mode', async () => {
    const s = new EcuSession(def, new DemoLink({ '2101': '610122', '17FF00': '5700' }));
    const text = await s.dump();
    expect(text.split('\n').sort()).toEqual(['17FF00:5700', '2101:610122']);
    expect(parseDump(text)).toEqual({ '2101': '610122', '17FF00': '5700' });
    const demo = new DemoLink();
    demo.shape = demoShape(def);
    expect(await demo.request('2101')).toBe('610100');
  });
});

describe('parameter encoding', () => {
  it('converts typed values', () => {
    expect(encodeParam('0a1b', 'HEX', 2)).toBe('0A1B');
    expect(encodeParam('256', 'DEC', 0)).toBe('0100');
    expect(() => encodeParam('ab', 'ASCII', 3)).toThrow('рівно 3');
    expect(encodeParam('abc', 'ASCII', 3)).toBe('414243');
    expect(() => encodeParam('0A', 'HEX', 2)).toThrow();
    expect(() => encodeParam('70000', 'DEC', 2)).toThrow();
    expect(() => encodeParam('VF1', 'VIN', 0)).toThrow();
  });
  it('appends the CRC to a VIN', () => {
    const v = vinWithCrc('VF1LM1B0H11111111');
    expect(v).toHaveLength(38);
    expect(v.startsWith('5646314C4D314230483131313131313131')).toBe(true);
    // CRC-16/X-25 of the 17 characters, low byte first
    let crc = 0xffff;
    for (const c of 'VF1LM1B0H11111111') {
      crc ^= c.charCodeAt(0);
      for (let i = 0; i < 8; i++) crc = crc & 1 ? (crc >> 1) ^ 0x8408 : crc >> 1;
    }
    crc ^= 0xffff;
    expect(v.slice(34)).toBe(((crc & 0xff) << 8 | (crc >> 8)).toString(16).toUpperCase().padStart(4, '0'));
  });
});

describe('scanCar', () => {
  const ecu = (name: string, dst: string, value: string, over: Partial<EcuInfo> = {}) =>
    info({ name, dst, ids: [{ req: '2180', rsp: '6180', len: '26', rank: '6', mask: 'FF', value }], ...over });
  const index = {
    ecus: {
      A1: ecu('A1', '26', '44'),
      A2: ecu('A2', '26', '4C'),
      A3: ecu('A3', '26', '4C'),
      B1: ecu('B1', '2C', '10'),
      C1: ecu('C1', '7A', '77', { protocol: 'KWP2000 FastInit MonoPoint', fastInit: '7A' }),
      C2: ecu('C2', '11', '01', { protocol: 'KWP2000 FastInit MonoPoint', fastInit: '11' }),
    },
  } as unknown as DbIndex;
  const model = {
    can: [
      {
        canH: '6',
        canL: '14',
        brp: '0',
        ids: { '26': { tx: '745', rx: '765' }, '2C': { tx: '752', rx: '772' } },
        ecus: [
          { name: 'A1', doc: 'UCH old', idf: '4' },
          { name: 'A2', doc: 'UCH N3', idf: '4' },
          { name: 'A3', doc: 'UCH N3 bis', idf: '4' },
          { name: 'B1', doc: 'AIRBAG', idf: '3' },
        ],
      },
    ],
    iso: [{ pinK: '7', pinL: '15', ecus: [{ name: 'C1', doc: 'INJ', idf: '1' }, { name: 'C2', doc: 'ABS', idf: '2' }] }],
  } as unknown as VehicleModel;

  it('finds one ECU per family on CAN and K-line, asking each address once', async () => {
    const asked: string[] = [];
    let at = '';
    const answers: Record<string, (r: string) => string> = {
      '745': (r) => (r === '10C0' ? '50C0' : r === '2180' ? UCH : r === '17FF00' ? '5702AAAA01BBBB02' : ''),
      '7A': (r) => (r === '10C0' ? '50C0' : r === '2180' ? '6180000000000077' : r === '17FF00' ? '5700' : ''),
    };
    const link: ScanLink = {
      demo: false,
      async request(req) {
        asked.push(`${at}:${req}`);
        return answers[at]?.(req) ?? '';
      },
      clearCache() {},
      startSession(req) {
        return this.request(req);
      },
      modify(_copy, fn) {
        return fn(this);
      },
      pin() {
        return this;
      },
      slow: (fn) => fn(),
      async initCan() {},
      async openCan(t) {
        at = t.tx;
      },
      async initIso() {},
      async openIso(t) {
        at = t.dst;
        return t.dst === '7A';
      },
      async closeProtocol() {},
    };
    const progress: number[] = [];
    const found = await scanCar(model, index, link, { onProgress: (d) => progress.push(d) });
    expect(found.map((e) => [e.idf, e.name, e.bus, e.dtc])).toEqual([
      ['1', 'C1', 'iso', '0'],
      ['4', 'A2', 'can', '2'],
    ]);
    expect(found[1]).toMatchObject({ tx: '745', rx: '765', doc: 'UCH N3', stdType: 'STD_A' });
    expect(asked.filter((c) => c === '745:2180')).toHaveLength(1);
    expect(progress[progress.length - 1]).toBe(6);
  });

  it('through the MegaOpen board: skips K-line, treats an address the board does not know as absent', async () => {
    const asked: string[] = [];
    const link = new BoardLink({
      async request(tx, req) {
        asked.push(`${tx}:${req}`);
        if (tx === '752') throw new BoardRefused('obd_addr');
        const resp = req === '10C0' ? '50C0' : req === '2180' ? UCH : req === '17FF00' ? '5700' : '';
        return resp ? { st: 'ok', resp } : null;
      },
      lockSigns: async () => null,
      status: async () => ({ link: true, armed: false, armLeftS: 0, standing: true, holder: '' }),
      arm: async () => {},
    });
    const found = await scanCar(model, index, link);
    expect(found.map((e) => [e.idf, e.name, e.bus])).toEqual([['4', 'A2', 'can']]);
    expect(asked.filter((a) => a.startsWith('752'))).toEqual(['752:10C0']);
  });
});

describe('a fault read before a language change', () => {
  it('says its failure type in the language the definition has now', async () => {
    const def = buildEcuDef(info({}), FG, SG_A, {}, nodeXml);
    const [h] = (await new EcuSession(def, new DemoLink({ '17FF00': '5701 010142' })).readFaults()).hits;
    const values = def.faults['0101'].values;
    const key = Object.keys(values).find((k) => values[k] === 'SHORT')!;
    values[key] = 'КОРОТКЕ ЗАМИКАННЯ';
    try {
      expect(h.interpretation).toBe('КОРОТКЕ ЗАМИКАННЯ');
    } finally {
      values[key] = 'SHORT';
    }
  });
});

describe('what a background reader of the faults gets (CarEcu.poll)', () => {
  it('the request of the ECU\'s kind and each code\'s number and text', () => {
    const def = buildEcuDef(info({}), FG, SG_A, {}, nodeXml);
    const p = pollData(def, 'GB');
    expect(p.dtcReq).toBe('17FF00');
    expect(p.lang).toBe('GB');
    expect(Object.keys(p.names).sort()).toEqual(Object.keys(def.faults).filter((c) => /^[0-9A-F]{4}$/.test(c)).sort());
    const f = def.faults['0101'];
    expect(p.names['0101']).toBe(`${f.codeMR} ${f.label}`.trim());
    expect(pollData({ info: { stdType: 'UDS' }, faults: {}, mnemonics: {} }, 'UK').dtcReq).toBe('1902AF');
  });
});
