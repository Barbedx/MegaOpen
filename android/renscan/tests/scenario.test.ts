import { readFileSync } from 'node:fs';
import { beforeAll, describe, expect, it } from 'vitest';
import { loadEcuDef, type EcuDef } from '../src/db/ecuDef';
import { Pack } from '../src/db/pack';
import type { DbIndex } from '../src/db/types';
import { injectorCodes, injectorParam, obdTest, obdVerdict, parseScenario, partsOf, repairButtons, repairWrite, scenarioFile, scenarioKind, type Scenario } from '../src/diag/scenario';
import { BoardLink, type BoardPort } from '../src/diag/boardLink';
import { EcuSession } from '../src/diag/session';
import { fileSource, nodeXml } from '../tools/node-io';

let pack: Pack;
let index: DbIndex;
let texts: Record<string, string>;
beforeAll(async () => {
  pack = await Pack.open(fileSource('../app/src/main/assets/renscan/renscan.rsdb'));
  index = await pack.json<DbIndex>('index');
  texts = JSON.parse(readFileSync('../app/src/main/assets/renscan/lang/RU.json', 'utf8')) as Record<string, string>;
});

const load = async (ecu: string, kind: string): Promise<{ def: EcuDef; s: Scenario }> => {
  const def = await loadEcuDef(pack, index.ecus[ecu], texts, nodeXml);
  const c = Object.values(def.commands).find((x) => x.scenario && scenarioKind(x) === kind)!;
  return { def, s: parseScenario(nodeXml(await pack.text(scenarioFile(c)))) };
};

/** A block's answer to `req`: bytes that differ, so that a cell taken from a wrong place shows. */
const answer = (req: string, bytes: number) => `61${req.slice(2)}${Array.from({ length: bytes }, (_, i) => ((i * 7 + 1) & 0xff).toString(16).padStart(2, '0')).join('').toUpperCase()}`;

describe('the scenarios of the base', () => {
  it('every scenario with a data file is read, and the parts it names are the block\'s own', async () => {
    let n = 0;
    for (const id of Object.keys(index.ecus)) {
      const def = await loadEcuDef(pack, index.ecus[id], texts, nodeXml).catch(() => null);
      if (!def) continue;
      for (const c of Object.values(def.commands)) {
        const f = c.scenario ? scenarioFile(c) : '';
        if (!f || !pack.has(f)) continue;
        n++;
        const p = partsOf(def, parseScenario(nodeXml(await pack.text(f))), texts);
        for (const r of p.commands) expect(def.commands[r.name]).toBeTruthy();
        for (const r of p.values) expect(def.states[r.name] ?? def.parameters[r.name] ?? def.identifications[r.name]).toBeTruthy();
      }
    }
    expect(n).toBeGreaterThan(50);
  }, 60000);

  it('a scenario of CLIP\'s own engine has no file', () => {
    expect(scenarioFile({ scenario: 'scenEngine:x?scen=abc' })).toBe('');
  });

  it('the OBD test: whole on 10016; on 10088, whose base lacks AC022/AC023, by its DDT file', async () => {
    const a = await load('10016', 'sondeo21');
    const t = obdTest(a.def, a.s, texts)!;
    expect(t.command.serviceIds.length).toBeGreaterThan(0);
    expect(t.done).not.toBe('');
    expect(t.messages.length).toBeGreaterThan(0);
    // the conditions are the base's list, each with its state, the value wanted and the words when it is not met
    const etats = a.s.root.kids.filter((n) => n.name.toLowerCase() === 'etats').flatMap((n) => n.kids);
    expect(etats.length).toBeGreaterThan(0);
    expect(t.conditions).toHaveLength(etats.length);
    for (const c of t.conditions) expect([a.def.states[c.state.name] !== undefined, c.want !== '', c.text !== '']).toEqual([true, true, true]);
    for (const id of ['10016', '10088', '10104']) {
      const def = await loadEcuDef(pack, index.ecus[id], texts, nodeXml);
      const starts: Record<string, string[]> = {};
      for (const c of Object.values(def.commands).filter((x) => x.scenario && scenarioKind(x) === 'sondeo21')) {
        const o = obdTest(def, parseScenario(nodeXml(await pack.text(scenarioFile(c)))), texts)!;
        starts[c.codeMR] = o.command.serviceIds.map((i) => `${def.services[i].startReq} ${def.services[i].simpleRsp} ${def.services[i].delay}`);
      }
      expect(starts, id).toEqual({ SC006: ['31080002 710801 1000'], SC007: ['31080003 710801 1000'] });
    }
  });
});

describe('what an OBD test ended with', () => {
  for (const lang of ['RU', 'GB', 'UK']) {
    it(`each state the block can give is said by the base's own words, and only the good one is green (${lang})`, async () => {
      const own = JSON.parse(readFileSync(`../app/src/main/assets/renscan/lang/${lang}.json`, 'utf8')) as Record<string, string>;
      let n = 0;
      for (const id of ['10016', '10104']) {
        const def = await loadEcuDef(pack, index.ecus[id], own, nodeXml);
        for (const c of Object.values(def.commands).filter((x) => x.scenario && scenarioKind(x) === 'sondeo21')) {
          const t = obdTest(def, parseScenario(nodeXml(await pack.text(scenarioFile(c)))), own)!;
          n++;
          // the four results of the state itself (its values 2..5), by the numbers of the base's texts
          const v = def.states[t.result.name].values;
          expect(['2', '3', '4', '5'].map((k) => obdVerdict(t, v[k]))).toEqual([
            { cls: 'warn', text: own['23638'] },  // not done
            { cls: 'warn', text: own['23639'] },  // in between
            { cls: 'ok', text: own['23640'] },
            { cls: 'error', text: own['23641'] },
          ]);
          // "inactive", "active", nothing read: no result, so nothing green
          for (const r of [v['0'], v['1'], '']) expect(obdVerdict(t, r).cls).toBe('warn');
        }
      }
      expect(n).toBeGreaterThan(2);
    });
  }
  it('a text that is a part of another one does not take its meaning', () => {
    const t = { messages: [{ value: 'STATE 10', text: 'good', id: '23640' }, { value: 'STATE 1', text: 'bad', id: '23641' }] };
    expect(obdVerdict(t, 'STATE 1')).toEqual({ cls: 'error', text: 'bad' });
    expect(obdVerdict(t, 'STATE')).toMatchObject({ cls: 'warn' });
    expect(obdVerdict(t, 'STATE').text).toContain('STATE');
  });
});

describe('a test longer than a hundred answers', () => {
  it('is not failed: the block still says it is at it', async () => {
    const { def } = await load('10016', 'sondeo21');
    const c = Object.values(def.commands).find((x) => !x.scenario && x.serviceIds.length === 1 && def.services[x.serviceIds[0]]?.repeatReq && def.services[x.serviceIds[0]].startRepeat.length && def.services[x.serviceIds[0]].repeatRepeat.length)!;
    const sv = def.services[c.serviceIds[0]];
    let polls = 0;
    const port: BoardPort = {
      async request(_tx, req) {
        if (req.startsWith('10')) return { st: 'ok', resp: '50C0' };
        if (req === sv.startReq.toUpperCase()) return { st: 'ok', resp: sv.startRepeat[0] };
        polls++;
        return { st: 'ok', resp: sv.repeatRepeat[0] };
      },
      lockSigns: async () => null,
      status: async () => ({ link: true, armed: true, armLeftS: 1, standing: true, holder: '' }),
      arm: async () => {},
    };
    const link = new BoardLink(port);
    await link.openCan({ dst: '7A', tx: '7E0', rx: '7E8', brp: '0' });
    const s = new EcuSession(def, link);
    for (const x of Object.values(def.services)) Object.assign(x, { delay: '0', startNextDelay: '', repeatNextDelay: '' });
    const res = await s.execCommand(await s.planCommand(c), '', { none: 'a test' });
    expect(polls).toBeGreaterThanOrEqual(100);
    expect(res).toMatchObject({ running: true });
  }, 60000);
});

describe('the injectors\' codes', () => {
  it('the length and the characters are the scenario\'s; a wrong one names its cylinder', async () => {
    const id = await first('calinj1');
    const { def, s } = await load(id, 'calinj1');
    const c = injectorCodes(def, s)!;
    const good = c.allowed[0].repeat(c.length);
    expect(injectorParam(c, [good, good, good, good])).toHaveLength(c.length * 4 * (c.hex ? 1 : 2));
    expect(() => injectorParam(c, [good, good.slice(1), good, good])).toThrow('циліндр 2');
    expect(() => injectorParam(c, [good, good, good, `${good.slice(1)}!`])).toThrow('циліндр 4');
  });
});

async function first(kind: string): Promise<string> {
  for (const id of Object.keys(index.ecus)) {
    const def = await loadEcuDef(pack, index.ecus[id], {}, nodeXml).catch(() => null);
    if (def && Object.values(def.commands).some((c) => c.scenario && scenarioKind(c) === kind)) return id;
  }
  throw new Error(kind);
}

describe('after a repair', () => {
  it('only the button\'s cells change, the rest go back as they were', async () => {
    const { def, s } = await load('10250', 'paraminj1');
    const w = repairWrite(def, s, 2, (req) => answer(req, 120));
    expect(w.request).toMatch(/^21/);
    const changed = w.cells.filter((c) => c.old !== c.now);
    expect(changed.length).toBeGreaterThan(0);
    expect(changed.length).toBeLessThan(w.cells.length);
    const sent = w.cells.map((c) => c.now).join('');
    expect(sent).toHaveLength(w.cells.map((c) => c.old).join('').length);
    expect(answer(w.request, 120).slice(4)).toContain(w.cells.map((c) => c.old).join('').slice(0, 20));
  });
  it('a short answer writes nothing', async () => {
    const { def, s } = await load('10250', 'paraminj1');
    expect(() => repairWrite(def, s, 2, (req) => answer(req, 3))).toThrow('не віддав усіх даних');
    expect(() => repairWrite(def, s, 2, () => undefined)).toThrow('не віддав усіх даних');
  });
  it('a record the base has with holes is not written (10580)', async () => {
    const { def, s } = await load('10580', 'paraminj1');
    expect(() => repairWrite(def, s, 4, (req) => answer(req, 200))).toThrow('не складаються');
  });
  it('an unknown version of the block has no buttons', async () => {
    const { s } = await load('10505', 'paraminj1');
    expect(repairButtons(s, 'ZZ', 'ZZ')).toEqual([]);
  });
});
