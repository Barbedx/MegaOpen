import { readFileSync } from 'node:fs';
import { beforeAll, describe, expect, it } from 'vitest';
import { loadEcuDef, type EcuDef } from '../src/db/ecuDef';
import { Pack } from '../src/db/pack';
import type { DbIndex } from '../src/db/types';
import { injectorCodes, injectorParam, obdTest, parseScenario, partsOf, repairButtons, repairWrite, scenarioFile, scenarioKind, type Scenario } from '../src/diag/scenario';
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

  it('the OBD test: whole on 10016, not offered on 10088 (it names AC022/AC023 the block has not)', async () => {
    const a = await load('10016', 'sondeo21');
    const t = obdTest(a.def, a.s, texts)!;
    expect(t.command.serviceIds.length).toBeGreaterThan(0);
    expect(t.done).not.toBe('');
    expect(t.messages.length).toBeGreaterThan(0);
    const b = await load('10088', 'sondeo21');
    expect(obdTest(b.def, b.s, texts)).toBeNull();
    expect(partsOf(b.def, b.s, texts).missing.some((x) => /^AC02[23]$/.test(x))).toBe(true);
  });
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
