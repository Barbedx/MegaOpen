import fs from 'node:fs';
import path from 'node:path';
import { beforeAll, describe, expect, it } from 'vitest';
import { loadEcuDef, type EcuDef } from '../src/db/ecuDef';
import { Pack } from '../src/db/pack';
import type { DbIndex } from '../src/db/types';
import { calculate, postfix } from '../src/db/calc';
import { BoardRefused } from '../src/diag/boardLink';
import { flagData } from '../src/diag/flags';
import { DemoLink } from '../src/diag/link';
import { dtcCount, faultRecords } from '../src/diag/scan';
import { EcuSession, faultCount, type CodeInfo } from '../src/diag/session';
import uchFlags from '../../app/src/test/resources/uch-flags.json';
import { fileSource, nodeXml } from '../tools/node-io';

/** The owner's car (mo-4580) by the base the app ships: what its blocks answered, 16-22.12.2026. */
const defs: Record<string, EcuDef> = {};
beforeAll(async () => {
  const pack = await Pack.open(fileSource(path.join(import.meta.dirname, '../../app/src/main/assets/renscan/renscan.rsdb')));
  const index = await pack.json<DbIndex>('index');
  for (const n of ['10088', '10014', '10058', '10032']) defs[n] = await loadEcuDef(pack, index.ecus[n], {}, nodeXml);
});

const info = (code: string, name = '', note = '', kind = ''): CodeInfo => ({ code, name, kind, note });
async function read(ecu: string, rsp: string, infos: CodeInfo[] = []) {
  const s = new EcuSession(defs[ecu], new DemoLink({ '17FF00': rsp }));
  s.codeInfo = () => infos;
  return s.readFaults();
}
const seen = async (ecu: string, rsp: string, infos: CodeInfo[] = []) =>
  (await read(ecu, rsp, infos)).hits.map((h) => [h.fault.code, h.fault.label, h.statusByte, h.present, h.stored, h.inBase]);

describe('every code the block gives is shown', () => {
  it('2502, which pyren\'s base of this engine lacks: stored, then present, named by the host', async () => {
    expect(defs['10088'].faults['2502']).toBeUndefined();
    expect(await seen('10088', '5701 2502 4E', [info('2502', 'Генератор')])).toEqual([['2502', 'Генератор', '4E', false, true, false]]);
    const { hits } = await read('10088', '5701 2502 6E', [info('2502', 'Генератор', 'Мотор заглушено: так і має бути.', 'збій мережі')]);
    expect(hits.map((h) => [h.present, h.stored, h.note, h.interpretation])).toEqual([[true, true, 'Мотор заглушено: так і має бути.', 'збій мережі']]);
  });

  it('a code with no name anywhere is there by its number', async () => {
    expect(await seen('10088', '5701 F00D 4E')).toEqual([['F00D', '', '4E', false, true, false]]);
  });

  it('three records of 0638 and 2502: four rows, two codes', async () => {
    const rsp = '570406 38DE 0638C1 0638CA 25026E'.replace(/ /g, '');
    const rows = await seen('10088', rsp, [info('0638'), info('0638'), info('0638'), info('2502', 'Генератор')]);
    expect(rows.map((r) => r[0])).toEqual(['0638', '0638', '0638', '2502']);
    expect(rows[0][1]).toContain('PAPILLON');
    expect(dtcCount('STD_A', rsp)).toBe('2');
  });

  it('a code the base has, with a status none of its formulas takes, is shown as well', async () => {
    // 0115 (coolant sensor) with failure type 0E is not in the base's formula
    const { hits } = await read('10088', '5701 0115 5F');
    expect(hits.map((h) => [h.fault.code, h.fault.label !== '', h.present, h.stored])).toEqual([['0115', true, false, true]]);
  });

  it('the fuse box: 920F with the host\'s word that it is no fault', async () => {
    const { hits } = await read('10014', '5701 920F 47', [info('920F', 'Не несправність', 'Це не несправність')]);
    expect(hits.map((h) => [h.fault.code, h.fault.label, h.present, h.note])).toEqual([['920F', 'Не несправність', false, 'Це не несправність']]);
  });

  it('the airbag\'s 9031, two faults of one code in the base', async () => {
    expect(defs['10032'].variants['9031'].length).toBe(2);
    expect((await seen('10032', '5701 9031 53')).map((r) => r[0])).toEqual(['9031']);
  });
});

describe('no faults is said only when the block said so', () => {
  it('an empty list', async () => {
    expect(await read('10088', '5700')).toEqual({ hits: [], warning: '', withheld: [], same: [] });
    expect(dtcCount('STD_A', '5700')).toBe('0');
  });

  it('a refusal, a silence and a broken answer are errors', async () => {
    await expect(read('10088', '7F1712')).rejects.toThrow('не віддав коди');
    await expect(read('10088', '')).rejects.toThrow('не відповів');
    await expect(read('10088', '5701 25')).rejects.toThrow('не розібрано');
    for (const r of ['7F1712', '', '570125', '6180']) expect(dtcCount('STD_A', r)).toBe('?');
    expect(dtcCount('UDS', '5902FF')).toBe('0');
    expect(dtcCount('UDS', '')).toBe('?');
  });

  it('a cut answer: what came, and that it is not all', async () => {
    const { hits, warning } = await read('10088', '5702 25024E 06');
    expect(hits.map((h) => h.fault.code)).toEqual(['2502']);
    expect(warning).toContain('неповна');
    expect(faultRecords('STD_A', '570225024E')).toEqual({ records: [{ code: '2502', type: '', status: '4E' }], whole: false });
  });
});

describe('a block read by flags (the UCH)', () => {
  const session = (dump: Record<string, string>) => {
    const s = new EcuSession(defs['10058'], new DemoLink(dump));
    s.extraRequest = '17FF00';
    return s;
  };
  it('has its list of codes shown too', async () => {
    const { hits, warning } = await session({ '17FF00': '5701 9500 4E' }).readFaults();
    expect(hits.map((h) => h.fault.code)).toEqual(['9500']);
    expect(warning).toContain('Не прочитано ознак');
  });

  // The car's UCH gave an empty list in every read of 22.12 (hu-851907, `poll: blk_uch codes 0`); no log holds
  // another, so the lists below are made by its DDT files.
  const flags = (at: Record<number, number>) => ({
    '2110': '6110'.padEnd(80, '0'), '2113': '6113'.padEnd(80, '0'), '2161': '6161'.padEnd(80, '0'), '2162': '6162'.padEnd(80, '0'), '21AA': '61AA'.padEnd(80, '0'),
    '2114': '6114' + Array.from({ length: 38 }, (_, i) => (at[i + 3] ?? 0).toString(16).padStart(2, '0')).join(''),
  });
  const rows = async (dump: Record<string, string>) => {
    const { hits, same } = await session(dump).readFaults();
    return [hits.map((h) => `${h.fault.code}${h.present ? '!' : ''}`), same];
  };
  const none = flags({});
  const brake = flags({ 8: 0x20 }); // PPBrakeFault
  const brakeStored = flags({ 24: 0x20 }); // MPBrakeFault
  const brakeAndRight = flags({ 8: 0x20, 6: 0x40 }); // and PP_CO ou CC clignos droits

  it('the car\'s own reply: no flags, an empty list, no faults', async () => {
    expect(await rows({ ...none, '17FF00': '5700' })).toEqual([[], []]);
  });
  it('9500, the one code for all the flags (05_00, 84P2), is no second row of the same fault', async () => {
    expect(await rows({ ...brake, '17FF00': '570195006E' })).toEqual([['DF004!'], ['9500 6E']]);
    expect(await rows({ ...brakeAndRight, '17FF00': '570195006E' })).toEqual([['DF004!', 'DF012!'], ['9500 6E']]);
    expect(await rows({ ...brakeStored, '17FF00': '570195004E' })).toEqual([['DF004'], ['9500 4E']]);
  });
  it('9500 with no flag that explains it stays', async () => {
    expect(await rows({ ...none, '17FF00': '570195006E' })).toEqual([['9500!'], []]);
    expect(await rows({ ...brakeStored, '17FF00': '570195006E' })).toEqual([['DF004', '9500!'], []]);
    // a card's battery (PPLowBattLevelID0) is not among its flags
    expect(await rows({ ...flags({ 10: 0x20 }), '17FF00': '570195006E' })).toEqual([['DF005!', '9500!'], []]);
  });
  it('a code per fault (03_60): each goes with its own flag, another one stays', async () => {
    expect(await rows({ ...brakeAndRight, '17FF00': '570295086E95056E' })).toEqual([['DF004!', 'DF012!'], ['9508 6E', '9505 6E']]);
    expect(await rows({ ...brake, '17FF00': '570295086E95016E' })).toEqual([['DF004!', '9501!'], ['9508 6E']]);
  });
  it('with nothing read it is an error, not "no faults"', async () => {
    await expect(session({}).readFaults()).rejects.toThrow('жодної ознаки');
  });
});

const vectors = uchFlags as { name: string; replies: Record<string, string>; faults: string[]; count: number | null }[];

/** The UCH as the app lets it be read: `21AA` (the key's secrets) is refused, a request with no reply is silence. */
class CarLink extends DemoLink {
  constructor(private readonly replies: Record<string, string>) {
    super(replies);
  }
  override async request(req: string): Promise<string> {
    if (req === '21AA') throw new BoardRefused('key_secret');
    return this.replies[req] ?? '';
  }
}

describe('the UCH of the car (uch-flags.json: mo-4580\'s CAN ring, boot 2190, 22.12.2026)', () => {
  const page = async (replies: Record<string, string>) => {
    const s = new EcuSession(defs['10058'], new CarLink(replies));
    s.extraRequest = '17FF00';
    return s.readFaults();
  };
  const car = vectors.find((v) => v.name === 'the car')!;

  it('DF027, stored, is on the page though 21AA is refused, and the list counts it as stored', async () => {
    const l = await page(car.replies);
    expect(l.hits.map((h) => [h.fault.code, h.present, h.stored])).toEqual([['DF027', false, true]]);
    expect(l.warning).toBe('');
    expect(l.withheld).toEqual(['DF002', 'DF029', 'DF030']);
    expect(faultCount(l)).toEqual({ dtc: '1', dtcNow: 0 });
  });

  // The same file is the poller's test (UchFlagsTest.kt): both must find the same faults.
  it.each(vectors)('the page and the poller agree: $name', async (v) => {
    const l = await page(v.replies);
    expect(l.hits.map((h) => `${h.fault.code}${h.present ? '!' : ''}`)).toEqual(v.faults);
    expect(faultCount(l).dtc).toBe(v.count === null ? '?' : String(v.count));
  });

  it('silence is "not read"', async () => {
    await expect(page({})).rejects.toThrow('жодної ознаки');
  });
});

describe('what the poller gets of the flags', () => {
  it('every FAILFLAG ECU of the base has its formulas in postfix', { timeout: 60000 }, async () => {
    const pack = await Pack.open(fileSource(path.join(import.meta.dirname, '../../app/src/main/assets/renscan/renscan.rsdb')));
    const index = await pack.json<DbIndex>('index');
    const all = Object.values(index.ecus).filter((e) => e.stdType === 'FAILFLAG');
    expect(all.length).toBeGreaterThan(5);
    const run = (p: string, v: number[]): number => {
      const st: number[] = [];
      for (const t of p.split(' ')) {
        if (/^\d+$/.test(t)) st.push(Number(t));
        else if (t[0] === 'v') st.push(v[Number(t.slice(1))]);
        else {
          const b = st.pop()!;
          const a = st.pop()!;
          if (t === '?') st.push(st.pop() ? a : b);
          else st.push({ '||': a || b ? 1 : 0, '&&': a && b ? 1 : 0, '==': a === b ? 1 : 0, '!=': a !== b ? 1 : 0, '&': a & b, '#': (a >> b) & 1 }[t]!);
        }
      }
      return st[0];
    };
    let seed = 1;
    const rnd = (n: number) => (seed = (seed * 48271) % 2147483647) % n;
    for (const e of all) {
      const def = await loadEcuDef(pack, e, {}, nodeXml);
      expect(flagData(def).list.length, e.name).toBeGreaterThan(0);
      for (const f of Object.values(def.faults)) {
        for (const [c, names] of [[f.computation, f.mnemos], [f.infoPeriod, f.infoPeriodMnemos]] as const) {
          if (!c) continue;
          for (let i = 0; i < 20; i++) {
            const v = names.map((n) => (rnd(2) ? rnd(2) : rnd(2 ** def.mnemonics[n].bits)));
            expect(run(postfix(c, names), v), `${e.name} ${f.code}`).toBe(calculate(c, Object.fromEntries(names.map((n, k) => [n, v[k]]))).value);
          }
        }
      }
    }
  });

  it('is in the fixture the poller is tested with', () => {
    const [c] = JSON.parse(fs.readFileSync(path.join(import.meta.dirname, '../../app/src/test/resources/car-x84.json'), 'utf8')) as { ecus: { name: string; poll?: { flags?: { list: { code: string; in: string[]; on: string; state: string }[] } } }[] }[];
    const strip = (l: { code: string; in: string[]; on: string; state: string }[]) => l.map(({ code, in: i, on, state }) => ({ code, in: i, on, state }));
    expect(strip(c.ecus.find((x) => x.name === '10058')!.poll!.flags!.list)).toEqual(strip(flagData(defs['10058']).list));
  });
});
