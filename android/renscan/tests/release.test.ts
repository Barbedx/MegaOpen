// @vitest-environment happy-dom
/**
 * This release changes a block in three ways only (diag/release.ts): the faults cleared, the engine's learned values
 * reset, the actuators' tests with the engine's OBD ones. No command of the base, no screen and no button leads to anything else, and what is
 * sent past them does not leave. The app's own door: RenScanHostTest.
 */
import { readFileSync } from 'node:fs';
import { beforeAll, describe, expect, it } from 'vitest';
import { loadEcuDef, type EcuDef } from '../src/db/ecuDef';
import { Pack } from '../src/db/pack';
import type { DbIndex } from '../src/db/types';
import { DEFAULT_TX } from '../src/diag/addr';
import { BOARD_TX, BoardLink, BoardRefused, type BoardPort } from '../src/diag/boardLink';
import { isActuatorTest, onlyInScenario } from '../src/diag/offer';
import { changes, NotKept } from '../src/diag/link';
import { changeAllowed, commandAllowed, isClear, release, WRITES_OFF } from '../src/diag/release';
import { scenarioKind } from '../src/diag/scenario';
import { EcuSession } from '../src/diag/session';
import { KT_FILE, ktText, testsOfBase, TS_FILE, tsText } from '../tools/gen_tests';
import { fileSource, nodeXml } from '../tools/node-io';
import { ASSETS, OWN, walkScreens } from './walk';

const OFF = ['3B8156', '3BA014FF', '3B0D000000', '3B10FF', '3B92', '3BAD01', '2EF19056', '2E0101', '1101', '1181', '11FA', '2701', '080000', '04'];
/** `AC` of the engines that set the block up: the compressor's work, the electrical consumers. */
const SET_UP = ['316B0000', '316B0001', '310600', '320600'];
/** `30`, `31`, `32` that are no test: the cluster's language, the steering's angle, the injectors' lock, the engine's memory, DDT's roof. */
const ROUTINES: Record<string, string[]> = {
  '743': ['310200', '310201'], '7E0': [...SET_UP, '310100', '320100', '317F00', '322100', '310D00', '3025', '30'], '74B': ['300320', '300311', '300220', '30072000', '30041100'], '745': ['30250005', '310100'],
};
/** `14` that wipe what a block has learned, or are no clear at that address. */
const WIPES = ['14FF01', '14FF02', '14FF05', '14FF053BAC', '14FF07', '140002', '140003', '140004', '1400053BCA', '14', '14FF', '14FF0000', '140000'];
const requestsOf = (d: EcuDef, c: string): string[] => d.commands[c].serviceIds.flatMap((i) => [d.services[i]?.startReq ?? '', d.services[i]?.repeatReq ?? '']).filter((x) => x).map((x) => x.toUpperCase());

let pack: Pack;
let index: DbIndex;
beforeAll(async () => {
  pack = await Pack.open(fileSource(`${ASSETS}renscan.rsdb`));
  index = await pack.json<DbIndex>('index');
});

describe('what may leave', () => {
  it('is off as shipped', () => expect(release.writes).toBe(false));

  it('of every block of the base: clears, the engine\'s 11FF, tests; the rest is not offered', async () => {
    const kinds = { clear: 0, reset: 0, test: 0, obd: 0, wipe: 0, off: 0 };
    for (const [n, info] of Object.entries(index.ecus)) {
      const d = await loadEcuDef(pack, info, {}, nodeXml).catch(() => null);
      if (!d) continue;
      for (const c of Object.keys(d.commands)) {
        const reqs = requestsOf(d, c);
        const at = DEFAULT_TX[d.info.dst.toUpperCase()] ?? '';
        const wipes = reqs.some((r) => r.startsWith('14') && !isClear(at, r));
        if (wipes && BOARD_TX.includes(at)) kinds.wipe++;
        if (wipes || (d.info.dst === '7A' && reqs.some((r) => SET_UP.includes(r)))) expect(commandAllowed(d, c), `${n} ${c} ${reqs.join(' ')}`).toBe(false);
        if (!commandAllowed(d, c)) {
          kinds.off++;
          continue;
        }
        if (d.commands[c].scenario) {
          kinds.obd++;
          expect([scenarioKind(d.commands[c]), d.info.dst], `${n} ${c}`).toEqual(['sondeo21', '7A']);
          continue;
        }
        const starts = d.commands[c].serviceIds.map((i) => d.services[i].startReq.toUpperCase());
        const kind = starts.every((r) => r.startsWith('14')) ? 'clear' : starts.every((r) => r === '11FF') ? 'reset' : 'test';
        kinds[kind]++;
        if (kind === 'reset') expect(d.info.dst, n).toBe('7A');
        if (kind === 'test') {
          expect(d.info.dst, n).not.toBe('2C');
          expect(d.commands[c].type, `${n} ${c}`).toBe('AC');
        }
        const tx = DEFAULT_TX[d.info.dst.toUpperCase()] ?? '';
        if (BOARD_TX.includes(tx)) for (const r of reqs.filter(changes)) expect(changeAllowed(tx, r), `${n} ${c} ${r}`).toBe(true);
      }
      const erase = d.commands[d.eraseCommand];
      if (erase?.serviceIds.length && BOARD_TX.includes(DEFAULT_TX[d.info.dst.toUpperCase()] ?? '')) expect(commandAllowed(d, d.eraseCommand), `${n}: its faults are cleared`).toBe(true);
    }
    expect(kinds.obd, 'SC006 and SC007 of 10016, 10088, 10104').toBe(6);
    expect(kinds.wipe).toBeGreaterThan(4);
    expect(kinds.clear).toBeGreaterThan(90);
    expect(kinds.reset).toBeGreaterThan(30);
    expect(kinds.test).toBeGreaterThan(800);
    expect(kinds.off).toBeGreaterThan(1500);
  }, 60000);

  it('the page\'s own condition «the engine stopped» stands only where the base has none: the clusters\' lamps and buzzer', async () => {
    const bare = new Set<string>();
    let hidden = 0;
    for (const [n, info] of Object.entries(index.ecus)) {
      const d = await loadEcuDef(pack, info, {}, nodeXml).catch(() => null);
      if (!d || !BOARD_TX.includes(DEFAULT_TX[d.info.dst.toUpperCase()] ?? '')) continue;
      const named = JSON.stringify(d.screens);
      for (const c of Object.keys(d.commands).filter((x) => isActuatorTest(d, x) && commandAllowed(d, x))) {
        if (onlyInScenario(d, c)) hidden++;
        else if (!d.commands[c].prerequisite) bare.add(`${d.info.dst} ${named.includes(`"${c}"`) ? 'listed' : 'loose'} ${requestsOf(d, c).join(' ')}`);
        if (onlyInScenario(d, c)) expect(requestsOf(d, c), n).toEqual([expect.stringMatching(/^3108000[23]$/)]);
      }
    }
    expect(hidden, '10016, 10088, 10104, 10312, 10536, 10792').toBe(12);
    expect([...bare].sort()).toEqual(['51 listed 300320 300311', '51 listed 30092001 300911', '51 listed 300D2001 300D11', '51 listed 300E2001 300E11']);
  }, 60000);

  it('the lists of the tests, the page\'s and the app\'s, are the base\'s (`npm run tests:list`)', async () => {
    const t = await testsOfBase();
    const lf = (f: string) => readFileSync(f, 'utf8').replaceAll('\r\n', '\n');
    expect(lf(TS_FILE)).toBe(tsText(t));
    expect(lf(KT_FILE)).toBe(ktText(t));
    expect(t['752']).toBeUndefined();
    expect(t['74B'].filter((r) => /^300[23]/.test(r) && !/^3002(0001|0002|01)$/.test(r)), 'the roof does not move').toEqual([]);
    expect(t['7E0'].filter((r) => SET_UP.includes(r))).toEqual([]);
  }, 60000);

  it('the link sends none of the rest, also from inside a write; reads and the three go', async () => {
    const sent: string[] = [];
    const port: BoardPort = { request: async (_t, r) => (sent.push(r), { st: 'ok', resp: `${(parseInt(r.slice(0, 2), 16) + 0x40).toString(16)}${r.slice(2)}` }), lockSigns: async () => null, status: async () => ({ link: true, armed: true, armLeftS: 1, standing: true, holder: '' }), arm: async () => {} };
    for (const [, tx, dst] of OWN) {
      const link = new BoardLink(port);
      await link.openCan({ dst, tx, rx: '7E8', brp: '0' });
      for (const r of [...OFF, ...WIPES, ...(tx === '752' ? ['144000'] : ['14FFFFFF', '144000']), ...(tx === '7E0' ? [] : ['11FF']), ...(tx === '752' ? ['30010003', '310100'] : []), ...(ROUTINES[tx] ?? [])]) {
        await expect(link.modify({ keep: () => {} }, (to) => to.request(r)), `${tx} ${r}`).rejects.toThrow(WRITES_OFF);
      }
      expect(sent).toEqual([]);
      const go = ['14FF00', ...(tx === '7E0' ? ['11FF', '30250005'] : []), ...(tx === '74B' ? ['30042001'] : [])];
      for (const r of go) await link.modify({ none: '' }, (to) => to.request(r));
      await link.request('2180', { cache: false });
      expect(sent.splice(0)).toEqual([...go, '2180']);
    }
  });

  it('a command that is off does not start, whoever calls it', async () => {
    const sent: string[] = [];
    const port: BoardPort = { request: async (_t, r) => (sent.push(r), { st: 'ok', resp: '' }), lockSigns: async () => null, status: async () => ({ link: true, armed: true, armLeftS: 1, standing: true, holder: '' }), arm: async () => {} };
    for (const [n, tx, dst] of OWN) {
      const d = await loadEcuDef(pack, index.ecus[n], {}, nodeXml);
      const link = new BoardLink(port);
      await link.openCan({ dst, tx, rx: '7E8', brp: '0' });
      const s = new EcuSession(d, link);
      for (const c of Object.values(d.commands).filter((x) => !commandAllowed(d, x.name))) {
        const plan = { command: c, scenario: '', services: c.serviceIds.map((id) => ({ id, request: d.services[id].startReq, params: 0 })), needsTyped: false, size: 0, dataId: '', data: '', mnemo: '' };
        await expect(s.execCommand(plan, '', { none: '' }), `${n} ${c.codeMR}`).rejects.toThrow(NotKept);
      }
    }
    expect(sent).toEqual([]);
  });

  it('the app\'s own refusal is told in words', () => expect(new BoardRefused('write_off').message).toContain('не надсилає'));
});

walkScreens(OWN.filter(([, tx]) => tx !== '745'));
