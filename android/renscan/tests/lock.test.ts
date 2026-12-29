// @vitest-environment happy-dom
/** The UCH's faults page with the steering lock's signs under it: what is said, and that the reply they come in is not asked. */
import { readFileSync } from 'node:fs';
import { DOMParser as XmlDom } from '@xmldom/xmldom';
import { beforeAll, beforeEach, expect, it } from 'vitest';
import type { CarEcu } from '../src/diag/scan';
import { nodeXml } from '../tools/node-io';

const ASSETS = '../app/src/main/assets/renscan/';
const NAMES = ['Положення', 'Antiscan', 'Код', 'Серйозна', 'Привід', 'Незначна', 'Напруга', 'Повідомлення'];
let core: typeof import('../src/app/core');
let ecuViews: typeof import('../src/app/ecuViews');
let wire: string[] = [];
let lock: Record<string, unknown> = {};
let codes = '5700';

beforeAll(async () => {
  document.body.innerHTML = '<button id="back"></button><h1 id="title"></h1><main id="page"></main>';
  (globalThis as { DOMParser: unknown }).DOMParser = XmlDom;
  globalThis.fetch = (async (path: string) => {
    const bytes = readFileSync(ASSETS + path);
    return { ok: true, blob: async () => new Blob([bytes]), json: async () => JSON.parse(bytes.toString('utf8')) };
  }) as unknown as typeof fetch;
  const nothing = () => {};
  const answer = (id: number, o: object) => setTimeout(() => window.__moDiag!(id, JSON.stringify(o)));
  window.MODiag = {
    version: () => 7, theme: () => '{}', loadCar: () => '[]', saveCar: nothing, log: nothing, nav: nothing, scan: nothing, kick: nothing,
    commands: () => true, target: () => '', watched: () => '[]', codes: () => '[]', codesRequest: () => '17FF00', watch: () => '{}', unwatch: () => false,
    status: () => JSON.stringify({ link: true, armed: false, armLeftS: 0, standing: true, holder: '' }), arm: nothing, loadKept: () => '', saveKept: () => true,
    lockSigns: (id: number) => (wire.push('lock'), answer(id, lock)),
    request(id: number, tx: string, hex: string) {
      wire.push(`${tx} ${hex}`);
      if (hex === '21AA') return answer(id, { st: 'refused', code: 'key_secret' });
      answer(id, { st: 'ok', resp: hex === '17FF00' ? codes : hex.startsWith('21') ? `61${hex.slice(2)}`.padEnd(80, '0') : `50${hex.slice(2)}` });
    },
  } as unknown as typeof window.MODiag;
  core = await import('../src/app/core');
  ecuViews = await import('../src/app/ecuViews');
  await core.restoreDb();
  await core.connectHost();
  await core.texts();
});
beforeEach(() => { wire = []; codes = '5700'; });

async function faults(name = '10058', tx = '745'): Promise<string> {
  const { index, pack } = core.needDb();
  const def = await (await import('../src/db/ecuDef')).loadEcuDef(pack, index.ecus[name], core.db.texts, nodeXml);
  for (const s of Object.values(def.services)) Object.assign(s, { delay: '0', startNextDelay: '', repeatNextDelay: '' });
  const link = core.needLink();
  await link.initCan();
  await link.openCan({ dst: '26', tx, rx: '765', brp: '0' });
  const { EcuSession } = await import('../src/diag/session');
  const ecu = { name, tx, bus: 'can', dst: '26' } as unknown as CarEcu;
  const session = new EcuSession(def, link);
  session.extraRequest = '17FF00';
  core.push(ecuViews.ecuView({ car: { id: 'car', ecus: [ecu] }, ecu, def, session, masks: null, block: '' } as never));
  const page = document.getElementById('page')!;
  const until = async (f: () => unknown) => { for (let i = 0; i < 500 && !f(); i++) await core.sleep(10); };
  const item = () => [...page.querySelectorAll('button')].find((b) => b.textContent!.includes('Несправності'));
  await until(item);
  item()!.click();
  await until(() => /Оновити/.test(page.textContent!) && !/Читаю/.test(page.textContent!));
  return page.textContent!;
}
const signs = (...on: number[]) => ({ st: 'ok', length: 26, signs: NAMES.map((name, i) => ({ name, on: on.includes(i) })) });

it('says which signs are there, first, as a guess and not a verdict', async () => {
  lock = signs(6);
  codes = '570195002F';
  const text = await faults();
  expect(text).toContain('Замок керма');
  expect(text).toContain('Є ознак: 1 із 8. Можлива причина коду 9500.');
  expect(text.indexOf('НапругаЄ')).toBeGreaterThan(0);
  expect(text.indexOf('НапругаЄ')).toBeLessThan(text.indexOf('ПоложенняНЕМАЄ'));
  expect(text).toContain('Не підтверджено');
  expect(text).toContain('9500');
});

it('names 9500 only when the block\'s list has it', async () => {
  lock = signs(6);
  for (const list of ['5700', '570195012F']) {
    codes = list;
    const text = await faults();
    expect(text).toContain('Є ознак: 1 із 8.');
    expect(text).not.toContain('Можлива причина');
  }
  codes = '570195004F'; // stored
  expect(await faults()).toContain('Можлива причина коду 9500.');
});

it('is there with no faults too, and none of the signs is no verdict either', async () => {
  lock = signs();
  const text = await faults();
  expect(text).toContain('Несправностей немає.');
  expect(text).toContain('Жодної з 8 ознак зараз немає.');
  expect(text).toContain('Не підтверджено');
});

it('says what was not read, and why', async () => {
  lock = { st: 'timeout' };
  expect(await faults()).toContain('блок не віддав відповіді');
  lock = { st: 'refused', code: 'old_board' };
  expect(await faults()).toContain('онови плату MegaOpen');
  lock = { st: 'ok', length: 30 };
  const text = await faults();
  expect(text).toContain('відповідь блока має 30 байтів');
  expect(text).not.toContain('НЕМАЄ');
});

it('is asked of the UCH only, once a reading, and nothing is written', async () => {
  lock = signs();
  await faults();
  expect(wire.filter((w) => w === 'lock').length).toBe(1);
  expect(wire.filter((w) => w !== 'lock' && !/^745 (10|21|17)/.test(w))).toEqual([]);
  wire = [];
  codes = '5700';
  expect(await faults('10088', '7E0')).not.toContain('Замок керма');
  expect(wire).not.toContain('lock');
});
