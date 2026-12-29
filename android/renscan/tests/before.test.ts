import { readFileSync } from 'node:fs';
import { beforeAll, describe, expect, it } from 'vitest';
import { loadEcuDef, type EcuDef } from '../src/db/ecuDef';
import { Pack } from '../src/db/pack';
import type { DbIndex, VehicleModel } from '../src/db/types';
import { currentInput, hollow, keepRest, pagesOf, readBefore, replaces, touched, unread, verify, type Before } from '../src/diag/before';
import { BOARD_TX, boardNever, BoardLink, BoardRefused, type BoardPort } from '../src/diag/boardLink';
import { outOfReach } from '../src/diag/reach';
import { RISK_TEXT, risksOf } from '../src/diag/risk';
import { encodeParam, EcuSession, requestWith } from '../src/diag/session';
import { fileSource, nodeXml } from '../tools/node-io';
import { release } from '../src/diag/release';

release.writes = true; // the code that waits, off in this release (tests/release.test.ts)

let pack: Pack;
let index: DbIndex;
let def: EcuDef;
beforeAll(async () => {
  pack = await Pack.open(fileSource('../app/src/main/assets/renscan/renscan.rsdb'));
  index = await pack.json<DbIndex>('index');
  def = await loadEcuDef(pack, index.ecus['10088'], {}, nodeXml);
});

/** A board whose engine forgets its session and what it learned on `11FF`. */
function engine() {
  const sent: string[] = [];
  let session = false;
  let low = 0x20;
  const port: BoardPort = {
    async request(_tx, req) {
      sent.push(req);
      if (req === '10C0') { session = true; return { st: 'ok', resp: '50C0' }; }
      if (!session) return { st: 'negative', resp: `7F${req.slice(0, 2)}80` };
      if (req === '11FF') { session = false; low = 0; return { st: 'ok', resp: '5100' }; }
      if (req === '21A2') { const b = Array<number>(40).fill(0); b[0] = 0x61; b[1] = 0xa2; b[5] = low; return { st: 'ok', resp: b.map((x) => x.toString(16).padStart(2, '0')).join('') }; }
      return null;
    },
    lockSigns: async () => null,
    status: async () => ({ link: true, armed: true, armLeftS: 1, standing: true, holder: '' }),
    arm: async () => {},
  };
  return { sent, link: new BoardLink(port) };
}

describe('what a command changes is kept', () => {
  it("the engine's learned values are read before the reset, the session opens again after it, and they are read again", async () => {
    const { sent, link } = engine();
    await link.openCan({ dst: '7A', tx: '7E0', rx: '7E8', brp: '0' });
    await link.startSession('10C0');
    const s = new EcuSession(def, link);
    const refs = touched(def, 'R005');
    const before = await readBefore(s, refs, 't');
    const low = before.rows.findIndex((r) => r.code === 'PR097');
    expect(before.rows[low].text).not.toBe('');
    expect(before.rows.find((r) => r.code === 'ET051')!.text).toBe(''); // 21A7 did not answer: said so, not invented
    expect(Object.keys(before.raw)).toEqual(['21A2']);
    const res = await s.execCommand(await s.planCommand(def.commands.R005), '', { none: 'a test' });
    expect(res).toMatchObject({ ok: true, steps: [{ request: '11FF', response: '5100' }] });
    const at = sent.length;
    const now = await readBefore(s, refs, 't');
    expect(sent[at]).toBe('10C0');
    expect(sent.slice(at).filter((r) => r === '10C0')).toHaveLength(1);
    expect(now.rows[low].text).not.toBe(before.rows[low].text);
  });
});

const defs = new Map<string, Promise<EcuDef>>();
const load = (name: string) => defs.get(name) ?? defs.set(name, loadEcuDef(pack, index.ecus[name], {}, nodeXml)).get(name)!;
const code = (d: EcuDef, c: string) => Object.values(d.commands).find((x) => x.codeMR === c)!;

/** A block that keeps what is written by `3B id` and gives it back by `21 id`. */
function memory(cells: Record<string, string>, on: (req: string) => string | undefined = () => undefined) {
  const sent: string[] = [];
  const port: BoardPort = {
    async request(_tx, req) {
      sent.push(req);
      if (req.startsWith('10')) return { st: 'ok', resp: '50C0' };
      const own = on(req);
      if (own !== undefined) return own ? { st: own.startsWith('7F') ? 'negative' : 'ok', resp: own } : null;
      const id = req.slice(2, 4);
      if (req.startsWith('3B')) { cells[id] = req.slice(4); return { st: 'ok', resp: `7B${id}` }; }
      return req.startsWith('21') && cells[id] !== undefined ? { st: 'ok', resp: `61${id}${cells[id]}` } : { st: 'negative', resp: `7F${req.slice(0, 2)}12` };
    },
    lockSigns: async () => null,
    status: async () => ({ link: true, armed: true, armLeftS: 1, standing: true, holder: '' }),
    arm: async () => {},
  };
  return { sent, cells, link: new BoardLink(port) };
}

async function run(d: EcuDef, c: string, m: ReturnType<typeof memory>, tx: string, param: string, input = '') {
  await m.link.openCan({ dst: d.info.dst, tx, rx: '7FF', brp: '0' });
  const s = new EcuSession(d, m.link);
  const cmd = code(d, c);
  const t = touched(d, cmd.name);
  const before = await readBefore(s, t, 't');
  const plan = await s.planCommand(cmd);
  const reqs = s.preview(plan, param);
  const res = await s.execCommand(plan, param, { none: 'a test' });
  const now = await readBefore(s, t, 't');
  return { before, now, reqs, res, verdict: verify(cmd, reqs, input, before, now) };
}

describe('a write is kept, read back and compared', () => {
  it("the roof's bars: the value goes where the base puts it, not at the end, and is what is shown to be sent", async () => {
    const d = await load('10037');
    const m = memory({ '0D': 'FFFFFF' });
    const c = code(d, 'CF001');
    const r = await run(d, 'CF001', m, '74B', 'AA', 'AA');
    expect(r.reqs).toEqual(['3B0DAAFFFF']);
    expect(m.sent).toContain('3B0DAAFFFF');
    expect([currentInput(c, r.before), currentInput(c, r.now)]).toEqual(['FF', 'AA']);
    expect(r.before.raw['210D']).toBe('610DFFFFFF');
    expect(r.verdict).toMatchObject({ st: 'same' });
    expect(r.verdict.changed).toBeGreaterThan(0);
  });

  it('a block that says yes and keeps the old value is told apart', async () => {
    const d = await load('10037');
    const m = memory({ '0D': 'FFFFFF' }, (r) => (r.startsWith('3B') ? '7B0D' : undefined));
    expect((await run(d, 'CF001', m, '74B', 'AA', 'AA')).verdict.st).toBe('differs');
  });

  it('the VIN: with its check sum, read back by 21 81', async () => {
    const d = await load('10037');
    const vin = encodeParam('VF1EM1G0H12345678', 'VIN', 0);
    const m = memory({ '81': '00'.repeat(19) });
    const r = await run(d, 'VP001', m, '74B', vin);
    expect(m.cells['81']).toBe(vin);
    expect(r.verdict.st).toBe('same');
    expect(r.before.raw['2181']).toBe(`6181${'00'.repeat(19)}`);
  });

  it("the UCH's private configuration names no value: what the base reads the same record by is kept", async () => {
    const d = await load('10019');
    expect(code(d, 'CF055').datarefs).toEqual([]);
    expect(pagesOf(d, code(d, 'CF055').name).sort()).toEqual(['2110', '2113']);
    const t = touched(d, code(d, 'CF055').name);
    expect(t.own).toBe(0);
    expect(t.refs.length).toBeGreaterThan(20);
    expect(pagesOf(d, code(d, 'RZ001').name)).toEqual([]);
  });

  it('a write as long as the record keeps the rest of it: the base has its own bytes there (10037 CF001, CF003)', async () => {
    const d = await load('10037');
    const m = memory({ '0D': 'FFAA01' });
    await m.link.openCan({ dst: '1C', tx: '74B', rx: '7FF', brp: '0' });
    const s = new EcuSession(d, m.link);
    const c = code(d, 'CF001');
    const b = await readBefore(s, touched(d, c.name), 't');
    const plan = await s.planCommand(c);
    expect(s.preview(plan, 'AA')).toEqual(['3B0DAAFFFF']);
    const reqs = keepRest(d, c, s.preview(plan, 'AA'), b);
    expect(reqs).toEqual(['3B0DAAAA01']);
    const res = await s.execCommand(plan, 'AA', { none: 'a test' }, undefined, reqs);
    expect(res.steps[0].request).toBe('3B0DAAAA01');
    expect(m.cells['0D']).toBe('AAAA01');
    expect(() => keepRest(d, c, ['3B0DAAFFFF'], null)).toThrow('не віддав');
    expect(() => keepRest(d, c, ['3B0DAAFFFF'], { ...b, raw: { '210D': '610DFF' } })).toThrow('довжини');
  });
  it('a selector and its value go as the base has them (the cluster, 3B 11 01 xx)', async () => {
    const d = await load('10007');
    const c = code(d, 'CF002');
    const b: Before = { at: 't', rows: [], own: 0, raw: { '2111': `6111${'22'.repeat(21)}` } };
    expect(keepRest(d, c, ['3B110105'], b)).toEqual(['3B110105']);
  });
  it('a write whose values the block does not give is named, and stays unsent', async () => {
    const d = await load('10037');
    const m = memory({});
    await m.link.openCan({ dst: '1C', tx: '74B', rx: '7FF', brp: '0' });
    const t = touched(d, code(d, 'CF001').name);
    const b = await readBefore(new EcuSession(d, m.link), t, 't');
    expect(replaces(d, code(d, 'CF001'))).toBe(true);
    expect(unread(d, t, b)).toEqual(['210D']);
    expect(replaces(def, code(def, 'AC027'))).toBe(false);
    expect(replaces(def, code(def, 'RZ005'))).toBe(false);
  });
  it('writes of the base without their values are closed: zeros for the VIN and the injectors', async () => {
    const closed: string[] = [];
    for (const id of Object.keys(index.ecus)) {
      const d = await loadEcuDef(pack, index.ecus[id], {}, nodeXml).catch(() => null);
      if (d) for (const c of Object.values(d.commands)) if (hollow(d, c)) closed.push(c.codeMR);
    }
    expect([...new Set(closed)].sort()).toEqual(['CF009', 'VP002', 'VP031', 'VP032', 'VP033', 'VP034', 'VP036', 'VP049', 'VP059']);
    expect(hollow(await load('10014'), code(await load('10014'), 'VP002'))).toBe(true);
  }, 60000);

  it("the key's secret stays unread: the app's refusal is told, and the write is not made", async () => {
    const d = await load('10019');
    const m = memory({}, (r) => { if (r === '2108') throw new BoardRefused('key_secret'); return undefined; });
    await m.link.openCan({ dst: '26', tx: '745', rx: '7FF', brp: '0' });
    const t = touched(d, code(d, 'CF004').name);
    const b = await readBefore(new EcuSession(d, m.link), t, 't');
    expect(b.raw).toEqual({});
    expect(unread(d, t, b)).toContain('2108');
  });

  it('nothing to compare by is said so, and nothing is claimed', () => {
    const b: Before = { at: 't', rows: [{ code: 'a', label: 'a', text: '1' }], own: 1, raw: { '2110': '6110' } };
    expect(verify({ inputs: {} }, ['3BA000FF'], '', b, b)).toEqual({ st: 'unknown', changed: 0 });
    expect(verify({ inputs: { '00': 'A', '01': 'B' } }, ['3BA00000'], '00', b, b).st).toBe('unknown');
  });

  it("a refusal for want of the block's key ends there: no key is asked for or tried", async () => {
    const d = await load('10005');
    const m = memory({}, (r) => (r.startsWith('3B') ? '7F3B33' : undefined));
    const r = await run(d, 'CF283', m, '752', 'FF', 'FF');
    expect(r.res).toMatchObject({ ok: false, steps: [{ request: '3B029001FF', response: '7F3B33', ok: false }] });
    expect(m.sent.some((x) => x.startsWith('27'))).toBe(false);
  });

  it('requestWith puts the value where the base says', () => {
    expect(requestWith({ startReq: '3BA0FF', params: [{ rank: '1', type: 'n', pos: '3', size: '' }] }, '29')).toBe('3BA029FF');
    expect(requestWith({ startReq: '14FF00', params: [] }, '29')).toBe('14FF00');
  });
});

describe('the warnings', () => {
  it('the airbag, the VIN and the configuration each have their own; a test and the faults have none', async () => {
    const air = await load('10005');
    const roof = await load('10037');
    const risk = (d: EcuDef, c: string) => risksOf(d, code(d, c));
    expect(risk(air, 'CF283')).toEqual(['airbag', 'config']);
    expect(risk(air, 'VP010')).toEqual(['airbag', 'vin']);
    expect(risk(air, 'RZ001')).toEqual(['airbag']);
    expect(risk(roof, 'VP002')).toEqual(['vin']);
    expect(risk(roof, 'VP001')).toEqual(['vin']);
    expect(risk(roof, 'CF001')).toEqual(['config']);
    expect(risk(roof, 'RZ001')).toEqual([]);
    expect(risk(def, 'AC027')).toEqual([]);
    expect(new Set(Object.values(RISK_TEXT)).size).toBe(3);
  });
});

describe('what the board cannot do', () => {
  it("knows the board's own table of addresses", () => {
    const gate = readFileSync('../../src/diag/ObdGate.cpp', 'utf8');
    const pairs = gate.slice(gate.indexOf('PAIRS[] = {'), gate.indexOf('};', gate.indexOf('PAIRS[] = {')));
    expect([...pairs.matchAll(/\{0x([0-9A-F]{3}),/g)].map((m) => m[1])).toEqual(BOARD_TX);
  });

  it('names what it never lets out, and lets the rest be', () => {
    for (const r of ['1140', '1080', '1085', '3400', '2800', '8501', '3D00']) expect(boardNever(r)).toBe(true);
    for (const r of ['11FF', '10C0', '30250005', '310100', '320100', '3B81', '2E0101', '14FF00', '2701', '21A2']) expect(boardNever(r)).toBe(false);
  });

  it('the blocks out of reach on a Megane II', async () => {
    const model = await pack.json<VehicleModel>(`veh/${index.vehicles[0].file}`);
    const { address, kline } = outOfReach(model, index);
    const nav = model.can.flatMap((n) => n.ecus).find((e) => e.name === '10380')!;
    expect(address).toEqual([nav.idf]);
    expect(kline.length).toBeGreaterThan(0);
  });
});
