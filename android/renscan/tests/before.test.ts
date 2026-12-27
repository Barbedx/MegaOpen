import { readFileSync } from 'node:fs';
import { beforeAll, describe, expect, it } from 'vitest';
import { loadEcuDef, type EcuDef } from '../src/db/ecuDef';
import { Pack } from '../src/db/pack';
import type { DbIndex, VehicleModel } from '../src/db/types';
import { changedBy, readBefore } from '../src/diag/before';
import { BOARD_TX, boardNever, BoardLink, type BoardPort } from '../src/diag/boardLink';
import { outOfReach } from '../src/diag/reach';
import { EcuSession } from '../src/diag/session';
import { fileSource, nodeXml } from '../tools/node-io';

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
    const refs = changedBy(def, 'R005');
    const before = await readBefore(s, refs, 't');
    const low = before.rows.findIndex((r) => r.code === 'PR097');
    expect(before.rows[low].text).not.toBe('');
    expect(before.rows.find((r) => r.code === 'ET051')!.text).toBe(''); // 21A7 did not answer: said so, not invented
    expect(Object.keys(before.raw)).toEqual(['21A2']);
    const res = await s.execCommand(await s.planCommand(def.commands.R005), '');
    expect(res).toMatchObject({ ok: true, steps: [{ request: '11FF', response: '5100' }] });
    const at = sent.length;
    const now = await readBefore(s, refs, 't');
    expect(sent[at]).toBe('10C0');
    expect(sent.slice(at).filter((r) => r === '10C0')).toHaveLength(1);
    expect(now.rows[low].text).not.toBe(before.rows[low].text);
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
