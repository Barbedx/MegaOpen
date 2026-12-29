/** The page's screens walked with every button pressed: used by release.test.ts and releaseUch.test.ts (two files run side by side). */
import { readFileSync } from 'node:fs';
import { DOMParser as XmlDom } from '@xmldom/xmldom';
import { beforeAll, describe, expect, it } from 'vitest';
import type { EcuCtx } from '../src/app/ecuViews';
import { loadEcuDef } from '../src/db/ecuDef';
import type { BoardLink } from '../src/diag/boardLink';
import { changes } from '../src/diag/link';
import { changeAllowed, WRITES_OFF } from '../src/diag/release';
import type { CarEcu } from '../src/diag/scan';
import { EcuSession } from '../src/diag/session';
import { nodeXml } from '../tools/node-io';

export type Own = [string, string, string];
export const ASSETS = '../app/src/main/assets/renscan/';
/** Blocks of the owner's car (its scans of 2026-12-16 and 12-22; the roof and 10007 by their files): the base's name, the request's id, its address. */
export const OWN: Own[] = [['10088', '7E0', '7A'], ['10058', '745', '26'], ['10037', '74B', '1C'], ['10032', '752', '2C'], ['10007', '743', '51']];

export const walkScreens = (own: Own[]) => describe('the screens', () => {
  const wire: string[] = [];
  let core: typeof import('../src/app/core');
  let ecuViews: typeof import('../src/app/ecuViews');
  beforeAll(async () => {
    document.body.innerHTML = '<button id="back"></button><h1 id="title"></h1><main id="page"></main>';
    (globalThis as { DOMParser: unknown }).DOMParser = XmlDom;
    globalThis.fetch = (async (path: string) => {
      const bytes = readFileSync(ASSETS + path);
      return { ok: true, blob: async () => new Blob([bytes]), json: async () => JSON.parse(bytes.toString('utf8')) };
    }) as unknown as typeof fetch;
    const nothing = () => {};
    window.MODiag = {
      version: () => 7, theme: () => '{}', loadCar: () => '[]', saveCar: nothing, log: nothing, nav: nothing, scan: nothing, kick: nothing,
      commands: () => true, target: () => '', watched: () => '[]', codes: () => '[]', codesRequest: () => '', watch: () => '{}', unwatch: () => false,
      lockSigns: nothing, status: () => JSON.stringify({ link: true, armed: true, armLeftS: 600, standing: true, holder: '' }), arm: nothing, loadKept: () => '', saveKept: () => true,
      request(id: number, tx: string, hex: string) {
        wire.push(`${tx} ${hex}`);
        const read = /^2[12]/.test(hex);
        setImmediate(() => window.__moDiag!(id, JSON.stringify({ st: 'ok', resp: `${(parseInt(hex.slice(0, 2), 16) + 0x40).toString(16).toUpperCase()}${hex.slice(2)}${read ? '41'.repeat(60) : ''}` })));
      },
    } as unknown as typeof window.MODiag;
    core = await import('../src/app/core');
    ecuViews = await import('../src/app/ecuViews');
    await core.restoreDb();
    await core.connectHost();
    await core.texts();
  });

  const page = () => document.getElementById('page')!;
  const tick = () => new Promise<void>((done) => { setImmediate(done); });
  const settle = async () => {
    for (let since = performance.now(), was = ''; performance.now() - since < 25;) {
      await tick();
      const now = String(page().innerHTML.length);
      if (now !== was || /^\s*$|Читаю|Шукаю/.test(page().textContent!)) since = performance.now();
      was = now;
    }
  };
  /** What the screen and the question said before a command went, by its first request. */
  const said = new Map<string, { screen: string; asked: string; page: string; box: string }>();
  /** Every button of the screen pressed, its question agreed to; every item opened, and so on down. */
  async function walk(depth: number, seen: Set<string>, closed: Set<string>): Promise<void> {
    await settle();
    const title = document.getElementById('title')!.textContent!;
    const labels = [...page().querySelectorAll('button')].map((b, i) => ({ i, text: b.textContent!, item: b.classList.contains('item') }));
    for (const l of labels) {
      const b = page().querySelectorAll('button')[l.i] as HTMLButtonElement | undefined;
      if (!b || b.textContent !== l.text || /Дозволити|дамп|Оновити|Інший файл|★|☆/.test(l.text)) continue;
      if (b.disabled) {
        if (page().textContent!.includes(WRITES_OFF)) closed.add(`${title} › ${l.text}`);
        continue;
      }
      if (l.item && seen.has(`${title}\n${l.text}`)) continue;
      seen.add(`${title}\n${l.text}`);
      b.click();
      await settle();
      const yes = [...document.querySelectorAll<HTMLButtonElement>('.modal button.danger')].at(-1);
      if (yes) {
        const red = (e: Element) => [...e.querySelectorAll('.error')].map((x) => x.textContent).join(' ');
        const box = document.querySelector('.modal')!;
        for (const r of (box.querySelector('pre')?.textContent ?? '').split('\n')) said.set(r, { screen: red(page()), asked: red(box), page: page().textContent!, box: box.textContent! });
        yes.click();
        for (;;) {
          await tick();
          try { core.needFree(); break; } catch { /* still running */ }
        }
        await settle();
      }
      document.querySelectorAll<HTMLButtonElement>('.modal button').forEach((x) => x.click());
      if (document.getElementById('title')!.textContent !== title) {
        if (depth > 0) await walk(depth - 1, seen, closed);
        for (let n = 0; document.getElementById('title')!.textContent !== title; n++) {
          if (n > 500) throw new Error(`no way back to ${title}`);
          core.pop();
          await settle();
        }
      }
    }
  }

  it.each(own)('%s (%s): everything pressed, only the three left the app', async (name, tx, dst) => {
    const def = await loadEcuDef(core.needDb().pack, core.needDb().index.ecus[name], core.db.texts, nodeXml);
    for (const s of Object.values(def.services)) Object.assign(s, { delay: '0', startNextDelay: '', repeatNextDelay: '' });
    const link = core.conn.link as BoardLink;
    await link.initCan();
    await link.openCan({ dst, tx, rx: '7E8', brp: '0' });
    const ecu = { name, doc: name, idf: '', bus: 'can', dst, tx, rx: '7E8', brp: '0', stdType: '', dtc: '' } as CarEcu;
    core.push(ecuViews.ecuView({ car: { id: 'car', ecus: [ecu] }, ecu, def, session: new EcuSession(def, link), masks: null, block: `car.${tx}.x` } as unknown as EcuCtx));
    wire.length = 0;
    const closed = new Set<string>();
    const seen = new Set<string>();
    await walk(4, seen, closed);
    const listed = [...seen].map((s) => s.split('\n')[1].match(/^(CF|VP|SC|RZ)\d{3}/)?.[0]).filter((c) => c);
    expect(new Set(listed), 'commands offered besides the tests').toEqual(new Set(name === '10088' ? ['RZ001', 'RZ005', 'SC006', 'SC007'] : ['RZ001']));
    const went = new Set(wire.map((w) => w.split(' ')[1]).filter(changes));
    for (const r of went) expect(changeAllowed(tx, r), r).toBe(true);
    expect([...went].filter((r) => /^(3B|2E|27)/.test(r))).toEqual([]);
    expect(went).toContain('14FF00');
    expect(closed.size, 'DDT buttons that change something say they are off').toBeGreaterThan(0);
    if (name === '10088') expect([...went]).toEqual(expect.arrayContaining(['11FF', '30250005', '31080002', '31080003']));
    // Red, and both before the press and in the question.
    const warned = (r: string, words: string) => expect([said.get(r)?.screen, said.get(r)?.asked], r).toEqual([expect.stringContaining(words), expect.stringContaining(words)]);
    if (name === '10088') warned('11FF', 'стирає ВСЕ навчене');
    if (name === '10088') {
      // The OBD tests: from SC006 / SC007 alone, where the engine's own revs and its restart at the end are told.
      expect([...seen].filter((x) => /\nAC02[23]/.test(x))).toEqual([]);
      for (const r of ['31080002', '31080003']) {
        for (const id of ['23951', '23952']) for (const at of ['page', 'box'] as const) expect(said.get(r)?.[at], `${r} ${at}`).toContain(core.db.texts[id]);
        expect(said.get(r)!.page + said.get(r)!.box).not.toContain('двигун заглушено');
      }
      expect(core.db.texts['23951']).toContain('2500');
    }
    if (name === '10037') for (const r of ['30042001', '30042002']) warned(r, 'Приберіть з отворів руки');
    if (name === '10037') expect([...went]).toEqual(expect.arrayContaining(['30042001', '30042002', '30010003']));
    if (name === '10032') expect([...went].filter((r) => !r.startsWith('14'))).toEqual([]);
    core.pop();
  }, 240000);
});
