// @vitest-environment happy-dom
/**
 * Every way a block is written, pressed on its own screen: the copy of what the block had is on the disk before the
 * write goes; the copy not saved, nothing goes and the screen says why.
 */
import { readFileSync } from 'node:fs';
import { DOMParser as XmlDom } from '@xmldom/xmldom';
import { beforeAll, beforeEach, describe, expect, it } from 'vitest';
import type { Command, EcuDef } from '../src/db/ecuDef';
import type { EcuCtx } from '../src/app/ecuViews';
import type { CarEcu } from '../src/diag/scan';
import { BoardLink } from '../src/diag/boardLink';
import { replaces, touched } from '../src/diag/before';
import { identOf, injectorCodes, parseScenario, scenarioFile, scenarioKind } from '../src/diag/scenario';
import { DemoLink, needsArm } from '../src/diag/link';
import { nodeXml } from '../tools/node-io';

const ASSETS = '../app/src/main/assets/renscan/';
/** What happened, in order: `copy`, and each request that reached the block. */
let events: string[] = [];
let disk = '';
let room = true;
let silent = false;
let memory = new Map<string, string>();

/** A block that keeps what is written and gives it back; a record nobody wrote is full of differing bytes. */
function block(req: string): string {
  if (/^2[12]/.test(req)) {
    if (silent) return '';
    if (!memory.has(req)) memory.set(req, Array.from({ length: 200 }, (_, i) => (0x41 + (i % 6)).toString(16)).join('').toUpperCase());
    return `6${req.slice(1)}${memory.get(req)}`;
  }
  const id = req.startsWith('3B') ? 4 : req.startsWith('2E') ? 6 : 0;
  if (id) {
    const read = `2${id === 4 ? 1 : 2}${req.slice(2, id)}`;
    memory.set(read, req.slice(id) + (memory.get(read) ?? '').slice(req.length - id));
    return `${id === 4 ? '7B' : '6E'}${req.slice(2, id)}`;
  }
  return (parseInt(req.slice(0, 2), 16) + 0x40).toString(16).toUpperCase() + req.slice(2, 4);
}

type Core = typeof import('../src/app/core');
type Ecu = typeof import('../src/app/ecuViews');
type Ddt = typeof import('../src/app/ddtViews');
let core: Core;
let ecuViews: Ecu;
let ddtViews: Ddt;

beforeAll(async () => {
  document.body.innerHTML = '<button id="back"></button><h1 id="title"></h1><main id="page"></main>';
  (globalThis as { DOMParser: unknown }).DOMParser = XmlDom; // the base's XML: its tags keep their case
  globalThis.fetch = (async (path: string) => {
    const bytes = readFileSync(ASSETS + path);
    return { ok: true, blob: async () => new Blob([bytes]), json: async () => JSON.parse(bytes.toString('utf8')) };
  }) as unknown as typeof fetch;
  const nothing = () => {};
  window.MODiag = {
    version: () => 6, theme: () => '{}', loadCar: () => '[]', saveCar: nothing, log: nothing, nav: nothing, scan: nothing, kick: nothing,
    commands: () => true, target: () => '', watched: () => '[]', codes: () => '[]', codesRequest: () => '', watch: () => '{}', unwatch: () => false,
    status: () => JSON.stringify({ link: true, armed: true, armLeftS: 600, standing: true, holder: '' }),
    arm: nothing,
    loadKept: () => disk,
    saveKept: (json: string) => room && ((disk = json), events.push('copy'), true),
    request(id: number, _tx: string, hex: string) {
      events.push(hex);
      queueMicrotask(() => window.__moDiag!(id, JSON.stringify({ st: 'ok', resp: block(hex) })));
    },
  } as unknown as typeof window.MODiag;
  core = await import('../src/app/core');
  ecuViews = await import('../src/app/ecuViews');
  ddtViews = await import('../src/app/ddtViews');
  await core.restoreDb();
  await core.connectHost();
  await core.texts();
});

beforeEach(() => {
  events = [];
  disk = '';
  room = true;
  silent = false;
  memory = new Map();
});

const page = () => document.getElementById('page')!;
const writes = () => events.filter((e) => e !== 'copy' && needsArm(e));
async function until<T>(what: string, get: () => T | null | undefined | false): Promise<T> {
  for (let i = 0; i < 400; i++) {
    const v = get();
    if (v) return v;
    await core.sleep(10);
  }
  throw new Error(`не дочекались: ${what}; на екрані: ${page().textContent!.slice(0, 600)}`);
}
const button = (root: ParentNode, label: string) => [...root.querySelectorAll('button')].find((b) => b.textContent!.startsWith(label) && !b.disabled);
const press = async (label: string, root: ParentNode = page()) => (await until(`кнопка «${label}»`, () => button(root, label))).click();
/** The confirmation: read, then agreed to. */
async function agree(yes: string): Promise<void> {
  const sheet = await until('підтвердження', () => document.querySelector('.modal'));
  expect(sheet.textContent).toContain('Буде надіслано');
  await press(yes, sheet);
}

async function open(name: string, tx = '7E0'): Promise<{ ctx: EcuCtx; def: EcuDef }> {
  const { pack, index } = core.needDb();
  const { loadEcuDef } = await import('../src/db/ecuDef');
  const def = await loadEcuDef(pack, index.ecus[name], core.db.texts, nodeXml);
  // No waits of the base between requests: the test's block answers at once.
  for (const s of Object.values(def.services)) Object.assign(s, { delay: '0', startNextDelay: '', repeatNextDelay: '' });
  const link = core.conn.link as BoardLink;
  await link.initCan();
  await link.openCan({ dst: '7A', tx, rx: '7E8', brp: '0' });
  const { EcuSession } = await import('../src/diag/session');
  const ecu = { name, doc: name, idf: '', bus: 'can', dst: '7A', tx, rx: '7E8', brp: '0', stdType: '', dtc: '' } as CarEcu;
  return { def, ctx: { car: { id: 'car', ecus: [ecu] } as unknown as EcuCtx['car'], ecu, def, session: new EcuSession(def, link), masks: null, block: `car.${tx}.x` } };
}
/** The command's own screen, reached as a person does: from a list. */
async function show(ctx: EcuCtx, c: Command): Promise<void> {
  core.push(ecuViews.valuesView('список', ctx, [{ refs: [{ name: c.name, type: 'Command' }] }]));
  await until('список команд', () => page().querySelector('.list button'));
  page().querySelector<HTMLButtonElement>('.list button')!.click();
  await until('екран команди', () => page().querySelector('p.muted.small')?.textContent!.includes(c.codeMR));
}
const found = new Map<string, [string, string]>();
/** The first block of the base with such a command; `kind` is remembered, the base is walked once. */
async function ecuWith(kind: string, ok: (def: EcuDef, c: Command) => boolean): Promise<{ ctx: EcuCtx; def: EcuDef; c: Command }> {
  const { pack, index } = core.needDb();
  const known = found.get(kind);
  if (known) {
    const o = await open(known[0]);
    return { ...o, c: o.def.commands[known[1]] };
  }
  const { loadEcuDef } = await import('../src/db/ecuDef');
  for (const id of Object.keys(index.ecus)) {
    const def = await loadEcuDef(pack, index.ecus[id], core.db.texts, nodeXml).catch(() => null);
    const c = def && Object.values(def.commands).find((x) => ok(def, x));
    if (!c) continue;
    found.set(kind, [id, c.name]);
    const o = await open(id);
    return { ...o, c: o.def.commands[c.name] };
  }
  throw new Error('у базі немає такої команди');
}
const scenarioOf = async (c: Command) => parseScenario(nodeXml(await core.needDb().pack.text(scenarioFile(c))));

interface Path {
  name: string;
  /** Opens the screen; gives what presses its button and agrees. */
  open(): Promise<() => Promise<void>>;
}

const PATHS: Path[] = [
  {
    name: 'a configuration with a list of values',
    async open() {
      const { ctx, c } = await ecuWith('CF', (d, x) => !x.scenario && x.codeMR.startsWith('CF') && Object.keys(x.inputs).length > 1 && x.serviceIds.length === 1 && replaces(d, x) && touched(d, x.name).refs.length > 0);
      await show(ctx, c);
      return async () => {
        (await until('значення', () => page().querySelector<HTMLButtonElement>('button.item'))).click();
        await press('Виконати');
        await agree('Виконати');
      };
    },
  },
  {
    name: 'the VIN',
    async open() {
      const { ctx, c } = await ecuWith('VIN', (d, x) => /scen_ecri_codevin#/i.test(x.scenario) && Object.values(d.identifications).some((i) => i.mnemos.some((m) => d.mnemonics[m]?.request.toUpperCase() === '2181')));
      await show(ctx, c);
      return async () => {
        (await until('поле VIN', () => page().querySelector('input'))).value = 'VF1BM0C0H12345678';
        await press('Записати VIN');
        await agree('Записати');
      };
    },
  },
  {
    name: 'the injectors\' codes',
    async open() {
      const { pack } = core.needDb();
      const { ctx, def, c } = await ecuWith('codes', (_d, x) => !!x.scenario && scenarioKind(x) === 'calinj1' && pack.has(scenarioFile(x)));
      const codes = injectorCodes(def, await scenarioOf(c))!;
      await show(ctx, c);
      return async () => {
        const inputs = await until('поля кодів', () => page().querySelectorAll('input').length === 4 && [...page().querySelectorAll('input')]);
        for (const i of inputs) i.value = codes.allowed[1].repeat(codes.length);
        await press('Записати коди');
        await agree('Виконати');
      };
    },
  },
  {
    name: 'the values after a repair',
    open: async () => (await repair()).go,
  },
  {
    name: 'a DDT screen',
    open: async () => (await ddt()).go,
  },
];

async function repair() {
  const { ctx, def } = await open('10250');
  const c = Object.values(def.commands).find((x) => x.scenario && scenarioKind(x) === 'paraminj1')!;
  const s = await scenarioOf(c);
  // The block is of a version the scenario has the second button for.
  const nest = s.root.kids.find((n) => n.name === 'VDiag' && n.kids.length > 0);
  const flat = s.root.kids.find((n) => /^EGRValveButton..$/.test(n.name) && n.value === 'true');
  const version = nest?.kids[0].name ?? flat?.name.slice(-2) ?? '';
  const m = def.mnemonics[identOf(def, s.params.VDiag ?? '')?.mnemos[0] ?? ''];
  if (m && version) {
    const raw = block(m.request.toUpperCase());
    memory.set(m.request.toUpperCase(), (raw.slice(0, (m.startByte - 1) * 2) + version + raw.slice((m.startByte - 1) * 2 + version.length)).slice(m.request.length));
  }
  await show(ctx, c);
  return { go: async () => {
    (await until('дія', () => page().querySelector<HTMLButtonElement>('button.item'))).click();
    await agree('Виконати');
  } };
}

/** The cluster's oil interval in months: one value, read by `211A`, written by `3B14`. */
async function ddt() {
  const { ctx } = await open('10088', '743');
  core.push(ddtViews.ddtMenu(ctx));
  await press('Усі запити');
  const one = await until('запит DDT', () => [...page().querySelectorAll<HTMLButtonElement>('button.item')].find((b) => b.textContent!.includes('Ecriture Autonomie de vidange en mois')));
  one.click();
  const input = await until('поле', () => page().querySelector('input'));
  return { go: async () => {
    input.value = '7';
    input.dispatchEvent(new Event('input'));
    await press('Надіслати');
    await agree('Надіслати');
  } };
}

describe.each(PATHS)('$name', ({ open: openPath }) => {
  it('the copy is on the disk before the write goes', async () => {
    const go = await openPath();
    events = [];
    await go();
    await until('запис', () => writes().length > 0);
    expect(events).toContain('copy');
    expect(events.indexOf('copy')).toBeLessThan(events.indexOf(writes()[0]));
    expect(disk.length).toBeGreaterThan(10);
  }, 60000);

  it('the copy is not saved: nothing goes, the screen says why', async () => {
    const go = await openPath();
    room = false;
    await go();
    await until('причина', () => [...page().querySelectorAll('.error')].some((e) => e.textContent!.includes('у блок нічого не надіслано') && e.textContent!.includes('не збереглися')));
    expect(writes()).toEqual([]);
    expect(disk).toBe('');
  }, 60000);
});

describe('the way back', () => {
  for (const [name, make, label, yes] of [['after a repair', repair, 'Повернути дані', 'Виконати'], ['of a DDT screen', ddt, 'Повернути, як було', 'Надіслати']] as const) {
    it(`${name}: with the copy gone and no room for a new one nothing goes`, async () => {
      await (await make()).go();
      await until('запис', () => writes().length === 1);
      const back = await until('кнопка повернення', () => button(page(), label));
      disk = '';
      room = false;
      events = [];
      back.click();
      await agree(yes);
      await until('причина', () => [...page().querySelectorAll('.error')].some((e) => e.textContent!.includes('у блок нічого не надіслано')));
      expect(writes()).toEqual([]);
    }, 60000);
  }
});

describe('a block that does not answer', () => {
  it('a write the base can read is not sent, and the screen says why', async () => {
    const go = await PATHS[0].open();
    silent = true;
    await go().catch(() => {});
    await until('причина', () => [...page().querySelectorAll('.error')].some((e) => e.textContent!.includes('не віддав теперішніх даних')));
    expect(writes()).toEqual([]);
  }, 60000);
});

describe('what replaces nothing', () => {
  it('the faults are cleared with no room on the disk too: there is nothing to keep', async () => {
    const { ctx, def } = await open('10088');
    const c = def.commands[def.eraseCommand];
    room = false;
    const r = await ctx.session.execCommand(await ctx.session.planCommand(c), '', { none: 'the faults' });
    expect(r.ok).toBe(true);
    expect(writes()).toHaveLength(1);
    expect(events).not.toContain('copy');
  });
});

describe('the door itself', () => {
  it('a change sent past it does not leave, whoever sends it; a read does', async () => {
    const { ctx } = await open('10088');
    events = [];
    for (const link of [ctx.session.link, new DemoLink()]) {
      for (const r of ['3B0101', '2E010101', '14FF00', '30010700', '3101', '1101', '2701']) await expect(link.request(r)).rejects.toThrow('без копії');
      await link.request('2180');
    }
    expect(events).toEqual(['2180']);
  });
  it('closes behind a write, also one that failed', async () => {
    const link = new DemoLink();
    await expect(link.modify({ none: 'a test' }, async () => { throw new Error('x'); })).rejects.toThrow('x');
    await link.modify({ none: 'a test' }, () => link.request('3B0101'));
    await expect(link.request('3B0101')).rejects.toThrow('без копії');
    expect(link.sent).toEqual(['3B0101']);
  });
});
