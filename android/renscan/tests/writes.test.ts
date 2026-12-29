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
import { closed, replaces, touched } from '../src/diag/before';
import { release } from '../src/diag/release';
import { identOf, injectorCodes, parseScenario, scenarioFile, scenarioKind } from '../src/diag/scenario';
import { DemoLink, needsArm } from '../src/diag/link';
import { nodeXml } from '../tools/node-io';

const ASSETS = '../app/src/main/assets/renscan/';
/** What happened, in order: `copy`, and each request that reached the block. */
let events: string[] = [];
/** Each request with the block it went to: `745 3BA014FF`. */
let wire: string[] = [];
type Reply = { st: string; resp?: string; code?: string };
/** What the block or the board does instead of the usual; undefined: the usual. */
let instead: (tx: string, hex: string) => Reply | undefined = () => undefined;
let lag = 0;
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
  release.writes = true; // the code that waits, off in this release (tests/release.test.ts)
  document.body.innerHTML = '<button id="back"></button><h1 id="title"></h1><main id="page"></main>';
  (globalThis as { DOMParser: unknown }).DOMParser = XmlDom; // the base's XML: its tags keep their case
  globalThis.fetch = (async (path: string) => {
    const bytes = readFileSync(ASSETS + path);
    return { ok: true, blob: async () => new Blob([bytes]), json: async () => JSON.parse(bytes.toString('utf8')) };
  }) as unknown as typeof fetch;
  const nothing = () => {};
  window.MODiag = {
    version: () => 7, theme: () => '{}', loadCar: () => '[]', saveCar: nothing, log: nothing, nav: nothing, scan: nothing, kick: nothing,
    commands: () => true, target: () => '', watched: () => '[]', codes: () => '[]', codesRequest: () => '', watch: () => '{}', unwatch: () => false,
    lockSigns: nothing, status: () => JSON.stringify({ link: true, armed: true, armLeftS: 600, standing: true, holder: '' }),
    arm: nothing,
    loadKept: () => disk,
    saveKept: (json: string) => room && ((disk = json), events.push('copy'), true),
    request(id: number, tx: string, hex: string) {
      events.push(hex);
      wire.push(`${tx} ${hex}`);
      const r = instead(tx, hex) ?? { st: 'ok', resp: block(hex) };
      setTimeout(() => window.__moDiag!(id, JSON.stringify(r)), lag);
    },
  } as unknown as typeof window.MODiag;
  core = await import('../src/app/core');
  ecuViews = await import('../src/app/ecuViews');
  ddtViews = await import('../src/app/ddtViews');
  await core.restoreDb();
  await core.connectHost();
  await core.texts();
});

/** The action of the screen is over, its result on it. */
async function over(): Promise<void> {
  for (let i = 0; i < 2000; i++) {
    try {
      return core.needFree();
    } catch {
      await core.sleep(10);
    }
  }
  throw new Error('дія не закінчилась');
}

beforeEach(async () => {
  instead = () => undefined;
  lag = 0;
  silent = false;
  document.querySelector<HTMLButtonElement>('.modal button')?.click(); // a question left open: no
  await over();
  events = [];
  wire = [];
  instead = () => undefined;
  lag = 0;
  document.querySelectorAll('.modal').forEach((m) => m.remove());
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
  throw new Error(`не дочекались: ${what}; на екрані: ${page().textContent!.slice(0, 300)} … ${page().textContent!.slice(-900)}`);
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

// --- the second review: what the first tests did not see ---------------------------------------------------

const cmd = (def: EcuDef, code: string) => Object.values(def.commands).find((c) => c.codeMR === code)!;
const text = () => page().textContent!.replace(/\s+/g, ' ');
const sent = () => wire.filter((w) => needsArm(w.split(' ')[1]));
const ended = () => until('кінець', () => /(Не виконано|Виконано|Записано|Невідомо, чи записано|Зупинено)/.test(text()) && !text().includes('Виконується') && !text().includes('Читаю назад'));
const uch = async (code: string) => {
  const { ctx, def } = await open('10019', '745');
  await show(ctx, cmd(def, code));
  return { ctx, def, go: async () => { await press('Виконати'); await agree('Виконати'); } };
};
/** The roof's CF001, its first value; the block has `FFAA01`. */
const roof = async () => {
  const { ctx, def } = await open('10037', '74B');
  memory.set('210D', 'FFAA01');
  await show(ctx, cmd(def, 'CF001'));
  return async () => {
    (await until('значення', () => page().querySelector<HTMLButtonElement>('button.item'))).click();
    await press('Виконати');
    await agree('Виконати');
  };
};
/** A request of a DDT file by its name, on its own screen. */
async function ddtRequest(name: string, tx: string, file: string, request: string, own?: (ctx: EcuCtx) => EcuCtx, screen = ''): Promise<void> {
  const { ctx } = await open(name, tx);
  if (file) { // the block names the version that file is for: it is the first of the list
    const heads = await (await (await import('../src/db/pack')).Pack.open((await import('../src/db/pack')).blobSource(await (await fetch('ddt.rsdb')).blob()))).json<{ f: string; ids: string[][] }[]>('index');
    const [diag, supplier, soft, version] = heads.find((x) => x.f === file)!.ids[0].map((x) => x.replace(/\?/g, '0'));
    const hex = (s: string) => [...s].map((c) => c.charCodeAt(0).toString(16).padStart(2, '0')).join('').toUpperCase();
    memory.set('2180', `${'0'.repeat(10)}${Number(diag).toString(16).padStart(2, '0')}${hex(supplier.padEnd(3).slice(0, 3))}${'0'.repeat(10)}${soft.padStart(4, '0').slice(0, 4)}${version.padStart(4, '0').slice(0, 4)}`.toUpperCase());
  }
  core.push(ddtViews.ddtMenu(own ? own(ctx) : ctx));
  await until('меню', () => button(page(), 'Усі запити'));
  if (file && !text().includes(`Файл: ${file}`)) {
    await press('Інший файл');
    await press(file, await until('файли', () => document.querySelector('.modal')));
    await until('файл', () => text().includes(`Файл: ${file}`));
  }
  if (screen) return void (await until('екран', () => [...page().querySelectorAll<HTMLButtonElement>('button.item')].find((b) => b.textContent!.includes(screen)))).click();
  await press('Усі запити');
  (await until('запит', () => [...page().querySelectorAll<HTMLButtonElement>('button.item')].find((b) => b.textContent!.includes(request)))).click();
  await until('екран запиту', () => [...page().querySelectorAll('button')].find((b) => b.textContent === 'Надіслати'));
}

describe('a write belongs to its block from the first request to the last', () => {
  it('leaving in the middle: the rest does not go, to no block; what was done is on the screen', async () => {
    const { go } = await uch('CF055');
    lag = 30;
    wire = [];
    await go();
    await until('перший запис', () => sent().length === 1);
    core.pop();
    const car = { id: 'car2', ecus: [{ name: '10088', doc: 'e', idf: '1', bus: 'can', dst: '7A', tx: '7E0', rx: '7E8', brp: '0', stdType: 'STD_A', dtc: '' }] } as unknown as EcuCtx['car'];
    await ecuViews.openEcu(car, car.ecus[0]).catch(() => {});
    await ended();
    expect(sent()).toEqual(['745 3BA014FF']);
    expect(wire.some((w) => w.startsWith('7E0'))).toBe(false);
    expect(text()).toMatch(/Записано частково: 1 з 7/);
    expect(text()).toContain('Не надіслано');
  }, 30000);
  it('another block opened under a running write: its requests wait, the write ends where it began', async () => {
    const { ctx } = await uch('CF055');
    const board = core.conn.link as BoardLink;
    lag = 10;
    wire = [];
    const plan = await ctx.session.planCommand(cmd(ctx.def, 'CF055'));
    const done = ctx.session.execCommand(plan, '', { none: 'a test' });
    await until('перший запис', () => sent().length === 1);
    await board.initCan();
    await board.openCan({ dst: '7A', tx: '7E0', rx: '7E8', brp: '0' });
    await board.startSession('10C0');
    expect((await done).ok).toBe(true);
    await ctx.session.link.request('2110', { cache: false });
    expect(sent()).toHaveLength(7);
    expect(sent().every((w) => w.startsWith('745 '))).toBe(true);
    expect(wire.indexOf('7E0 10C0')).toBeGreaterThan(wire.lastIndexOf('745 3BA100FA32'));
    expect(wire.at(-1)).toBe('745 2110');
  }, 30000);
  it('«Back» over an open question answers it with no; the screen stays', async () => {
    await uch('CF055');
    await press('Виконати');
    await until('підтвердження', () => document.querySelector('.modal'));
    core.pop();
    expect(document.querySelector('.modal')).toBeNull();
    expect(text()).toContain('CF055');
    expect(sent()).toEqual([]);
  }, 30000);
});

describe('a test of the actuators', () => {
  it('«Back» ends the asking; what was started is told to stop, nothing new starts (10037 AC001, AC002)', async () => {
    const { ctx, def } = await open('10037', '74B');
    await show(ctx, cmd(def, 'AC001')); // on and off
    lag = 30;
    await press('Виконати');
    await agree('Виконати');
    await until('перший запуск', () => sent().length === 1);
    core.pop();
    await over();
    expect(sent()).toEqual(['74B 3005200001', '74B 3005110001']);
    lag = 0;
    core.pop();
    wire = [];
    await show(ctx, cmd(def, 'AC002')); // five times on and off
    lag = 30;
    await press('Виконати');
    await agree('Виконати');
    await until('перший запуск', () => sent().length === 1);
    core.pop();
    await over();
    expect(sent().every((w) => /^74B 3005(20|11)/.test(w))).toBe(true);
    expect(sent().filter((w) => w.startsWith('74B 300520'))).toHaveLength(1);
    expect(sent().at(-1)).toMatch(/^74B 300511/);
    expect(text()).toContain('Не надіслано');
    expect(disk).toBe('');
  }, 30000);
  it('a DDT button that starts and stops: stopped after the start, its own stop still goes', async () => {
    await ddtRequest('10088', '743', 'Tdb_J84_Serie_03-01-05', '', undefined, 'Pilotages segments afficheurs');
    await press("Demande d'extinction jauge à carburant");
    const sheet = await until('підтвердження', () => document.querySelector('.modal'));
    expect(sheet.textContent).toContain('копії старого стану немає');
    lag = 30;
    await press('Надіслати', sheet);
    await until('пуск', () => sent().length === 1);
    core.pop();
    await over();
    expect(sent()).toEqual(['743 30062000', '743 30061100']);
  }, 30000);
  it('«Back» before anything went: nothing goes, and the screen is left', async () => {
    await uch('CF055');
    lag = 20;
    await press('Виконати');
    await until('читання', () => { try { core.needFree(); return false; } catch { return true; } });
    core.pop();
    await over();
    await core.sleep(50);
    expect(sent()).toEqual([]);
    expect(document.querySelector('.modal')).toBeNull();
    expect(text()).not.toContain('Було');
    expect(page().querySelector('.list button')).not.toBeNull(); // the list it was opened from
  }, 30000);
});

describe('a typed value', () => {
  it('has the length of the block\'s record: a shorter or a longer one does not go; a VIN is only a VIN', async () => {
    const { ctx, def, c } = await ecuWith('typed', (d, x) => !x.scenario && !closed(d, x) && !Object.keys(x.inputs).length && x.serviceIds.length === 1
      && /^3B(?!81)..$/.test(d.services[x.serviceIds[0]].startReq) && d.services[x.serviceIds[0]].params.length === 1 && !parseInt(d.services[x.serviceIds[0]].params[0].size, 10)
      && touched(d, x.name).pages.join() === `21${d.services[x.serviceIds[0]].startReq.slice(2, 4)}`);
    const id = def.services[c.serviceIds[0]].startReq.slice(2, 4);
    memory.set(`21${id}`, 'A1B2C3');
    await show(ctx, c);
    const input = await until('поле', () => page().querySelector('input'));
    page().querySelector('select')!.value = 'HEX';
    for (const v of ['A1B2', 'A1B2C3D4']) {
      input.value = v;
      await press('Виконати');
      await until('довжина', () => text().includes('потрібно рівно 3'));
      await core.sleep(50);
    }
    input.value = 'D1D2D3';
    await press('Виконати');
    await agree('Виконати');
    await until('запис', () => sent().length === 1);
    await over();
    expect(sent()[0].slice(4)).toBe(`3B${id}D1D2D3`);
  }, 30000);
  it('without a length known the write is closed (10019 CF084)', async () => {
    await uch('CF084');
    await until('причина', () => text().includes('скільки байтів'));
    expect(button(page(), 'Виконати')).toBeUndefined();
  }, 30000);
});

describe('a block that did not name itself', () => {
  it('is not written: its copy would not be found again', async () => {
    const { ctx, def } = await open('10019', '745');
    await show({ ...ctx, block: '' }, cmd(def, 'CF055'));
    await press('Виконати');
    await until('причина', () => text().includes('не назвав себе'));
    expect(sent()).toEqual([]);
  }, 30000);
});

describe('the VIN on a DDT screen', () => {
  it('goes with its own check bytes, shown before it goes; what is no VIN does not go', async () => {
    const { vinWithCrc } = await import('../src/diag/session');
    memory.set('2181', vinWithCrc('VF1EM1G0H12345678'));
    await ddtRequest('10019', '745', 'UCH_84_J84_05_00', 'Ecriture du VIN');
    const input = await until('поле', () => page().querySelector('input'));
    const type = (v: string) => { input.value = v; input.dispatchEvent(new Event('input')); };
    type('VF1BM0C0H8765432');
    await press('Надіслати');
    await until('відмова', () => text().includes('17 знаків'));
    type('vf1bm0c0h87654321');
    await press('Надіслати');
    await agree('Надіслати');
    await until('запис', () => sent().length === 1);
    expect(sent()).toEqual([`745 3B81${vinWithCrc('VF1BM0C0H87654321')}`]);
    // and back bit for bit
    await until('звірка', () => text().includes('Прочитано назад: збігається'));
    await press('Повернути, як було');
    await agree('Надіслати');
    await until('повернення', () => sent().length === 2);
    expect(sent()[1]).toBe(`745 3B81${vinWithCrc('VF1EM1G0H12345678')}`);
  }, 30000);
});

describe('the copy is whole, or there is no write', () => {
  it('one record of two not read: nothing goes, the missing one is named', async () => {
    await uch('CF055');
    instead = (_t, h) => (h === '2113' ? { st: 'timeout' } : undefined);
    await press('Виконати');
    await until('причина', () => /Запис не зроблено.*2113/.test(text()));
    expect(sent()).toEqual([]);
    expect(disk).toBe('');
  }, 30000);
  it('the UCH\'s «RAZ EEPROM»: closed, with the reason beside the button', async () => {
    await ddtRequest('10019', '745', 'UCH_84_J84_05_00', 'RAZ EEPROM');
    const b = [...page().querySelectorAll('button')].find((x) => x.textContent === 'Надіслати')!;
    expect(b.disabled).toBe(true);
    expect(text()).toContain('Запис закрито');
  }, 30000);
  it('a command the base has no reading for: closed, with the reason', async () => {
    await uch('CF003');
    expect([...page().querySelectorAll('button')].find((x) => x.textContent === 'Виконати')!.disabled).toBe(true);
    expect(text()).toContain('Запис закрито');
  }, 30000);
  it('what a demo «had» never takes the place of the block\'s own', async () => {
    const { parseDump, demoShape, EcuSession } = await import('../src/diag/session');
    const request = 'Ecriture Autonomie de vidange en mois';
    const go = async () => {
      const i = await until('поле', () => page().querySelector('input'));
      i.value = '7';
      i.dispatchEvent(new Event('input'));
      await press('Надіслати');
      await agree('Надіслати');
      await until('звірка', () => text().includes('Прочитано назад'));
    };
    await ddtRequest('10007', '743', '', request, (ctx) => {
      const l = new DemoLink(parseDump(`211A:611A${'11'.repeat(200)}`));
      l.shape = demoShape(ctx.def);
      return { ...ctx, session: new EcuSession(ctx.def, l) };
    });
    await go();
    expect(sent()).toEqual([]);
    expect(disk).toBe('');
    memory.set('211A', '55'.repeat(200));
    await ddtRequest('10007', '743', '', request);
    await go();
    await press('Повернути, як було');
    await agree('Надіслати');
    await until('повернення', () => sent().length === 2);
    expect(sent()).toEqual(['743 3B1407', '743 3B1455']);
  }, 30000);
});

describe('what the screen says of a write', () => {
  for (const [name, r] of [['no answer', { st: 'timeout' }], ['«taken, wait» (78)', { st: 'negative', resp: '7F3B78' }], ['the link lost', { st: 'lost', code: 'board_timeout' }]] as [string, Reply][]) {
    it(`written, but ${name}: read back, never «not done»`, async () => {
      const go = await roof();
      instead = (_t, h) => (h.startsWith('3B') ? (block(h), r) : undefined);
      await go();
      await until('звірка', () => text().includes('Прочитано назад'));
      expect(text()).toContain('Прочитано назад: збігається');
      expect(text()).not.toContain('Не виконано');
      expect(text()).not.toContain('Блок відмовив');
    }, 30000);
  }
  it('no answer and nothing written: read back, and said to be another value', async () => {
    const go = await roof();
    instead = (_t, h) => (h.startsWith('3B') ? { st: 'timeout' } : undefined);
    await go();
    await until('звірка', () => text().includes('Прочитано назад'));
    expect(text()).toContain('у блоці інше значення');
    expect(text()).toContain('Невідомо, чи записано');
  }, 30000);
  it('a refusal is a refusal', async () => {
    const go = await roof();
    instead = (_t, h) => (h.startsWith('3B') ? { st: 'negative', resp: '7F3B33' } : undefined);
    await go();
    await ended();
    expect(text()).toContain('Не виконано');
    expect(text()).toContain('вимагає доступу');
  }, 30000);
  it('the board stops it in the middle: how many went, which did not, and what the block has', async () => {
    const { go } = await uch('CF055');
    let n = 0;
    instead = (_t, h) => (h.startsWith('3B') && ++n > 3 ? { st: 'refused', code: 'obd_moving' } : undefined);
    wire = [];
    await go();
    await ended();
    expect(text()).toContain('Записано частково: 3 з 7');
    expect(text()).toContain('3BA100EC1F');
    expect(wire.filter((w) => w === '745 2110').length).toBeGreaterThan(1); // before it and after
  }, 30000);
  it('a write not answered: the ones after it do not go', async () => {
    const { go } = await uch('CF055');
    let n = 0;
    instead = (_t, h) => (h.startsWith('3B') && ++n === 2 ? { st: 'timeout' } : undefined);
    await go();
    await ended();
    expect(sent()).toHaveLength(2);
    expect(text()).toContain('Невідомо, чи записано');
  }, 30000);
  it('a DDT write not answered is read back too', async () => {
    const { go } = await ddt();
    instead = (_t, h) => (h.startsWith('3B') ? (memory.set('211A', '07'), { st: 'timeout' }) : undefined);
    await go();
    await until('звірка', () => text().includes('Прочитано назад'));
    expect(text()).toContain('Невідомо, чи записано');
    expect(text()).toContain('Прочитано назад: збігається');
  }, 30000);
  it('a repair, the VIN and the injectors\' codes not answered are read back too', async () => {
    for (const i of [1, 2, 3]) {
      memory = new Map();
      instead = () => undefined;
      const go = await PATHS[i].open();
      instead = (_t, h) => (h.startsWith('3B') ? (block(h), { st: 'timeout' }) : undefined);
      await go();
      await until(PATHS[i].name, () => /Прочитано назад: [^.]*збіга/.test(text()));
      expect(text()).toContain('Невідомо, чи записано');
    }
  }, 60000);
});

describe('a reset through DDT', () => {
  for (const [name, tx, file, request, req] of [
    ['10037', '74B', 'UCT_E84_SERIE_3', 'EcuReset: Reset EEPROM', '11FA'],
    ['10037', '74B', 'UCT_E84_SERIE_3', 'EcuReset: Reset Teach-Ins', '11FF'],
    ['10088', '7E0', 'S3000_A791_Can_1_X84', 'ECUReset Reinit des Apprentissages', '11FF'],
  ] as const) {
    it(`${file} ${req}: the question says there is no way back and no copy`, async () => {
      await ddtRequest(name, tx, file, request);
      await press('Надіслати');
      const s = await until('підтвердження', () => document.querySelector('.modal'));
      expect(s.textContent).toMatch(/назад.*не.*старих значень не збережено/i);
      await press('Надіслати', s);
      await until('запит', () => sent().length === 1);
      expect(sent()).toEqual([`${tx} ${req}`]);
      expect(disk).toBe('');
    }, 30000);
  }
});

describe('the bytes that go', () => {
  it('a write carries the rest of the record from the block, not from the base (CF001)', async () => {
    const go = await roof();
    memory.set('210D', 'FF5533');
    await go();
    await until('запис', () => sent().length === 1);
    expect(sent()[0].slice(-4)).toBe('5533');
  }, 30000);
  it('a write without its values is closed: the base\'s zeros do not go (10014 VP002)', async () => {
    const { ctx, def } = await open('10014');
    await show(ctx, cmd(def, 'VP002'));
    expect(text()).toContain('Запис закрито');
    expect(button(page(), 'Виконати')).toBeUndefined();
  }, 30000);
  it('a block that is silent: no path writes', async () => {
    for (const p of PATHS) {
      silent = false;
      const go = await p.open();
      silent = true;
      wire = [];
      const pressed = go().catch(() => {});
      await until(p.name, () => [...page().querySelectorAll('.error')].some((e) => /не віддав|не зроблено/.test(e.textContent!)));
      await pressed;
      expect(sent(), p.name).toEqual([]);
    }
  }, 120000);
  it('the check after a DDT write sees another value', async () => {
    const { go } = await ddt();
    memory.set('211A', '05');
    await go();
    await until('звірка', () => text().includes('Прочитано назад')); // the test's block keeps 3B14 apart from 211A
    expect(text()).toContain('це не те, що записано');
  }, 30000);
  it('«as it was» puts back the bytes the block had: DDT, a repair, a command, the VIN, the injectors', async () => {
    for (const p of PATHS) {
      memory = new Map();
      wire = [];
      await (await p.open())();
      await until(`${p.name}: перший запис`, () => sent().length === 1);
      await over();
      // Once more, with a record just as long as its write, as a real block has it.
      const w = sent()[0].split(' ')[1];
      if (p.name !== 'a DDT screen' && p.name !== 'the values after a repair') memory = new Map([[`21${w.slice(2, 4)}`, 'ABCDEF1234567890'.repeat(20).slice(0, w.length - 4)]]);
      else memory = new Map();
      disk = '';
      const go = await p.open();
      const had = new Map<string, string>();
      wire = [];
      instead = (_t, h) => {
        if (/^2[12]/.test(h) && !had.has(h)) had.set(h, block(h).slice(h.length));
        return undefined;
      };
      await go();
      await until(`${p.name}: запис`, () => sent().length === 1);
      await over();
      const back = await until(`${p.name}: повернення`, () => [...page().querySelectorAll('button')].find((b) => b.textContent!.startsWith('Повернути') && !b.disabled && sent().length === 1));
      const [, first] = sent()[0].split(' ');
      back.click();
      await press(p.name === 'a DDT screen' ? 'Надіслати' : 'Виконати', await until('підтвердження', () => document.querySelector('.modal')));
      await until(p.name, () => sent().length === 2);
      await over();
      const undo = sent()[1].split(' ')[1];
      const read = p.name === 'a DDT screen' ? '211A' : `21${first.slice(2, 4)}`;
      expect(undo.slice(0, 4), p.name).toBe(first.slice(0, 4));
      expect(undo, p.name).not.toBe(first);
      expect(had.get(read)!.startsWith(undo.slice(4)), p.name).toBe(true);
    }
  }, 120000);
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
      for (const r of ['3B0101', '2E010101', '14FF00', '30010700', '3101', '1101', '2701']) {
        await expect(link.request(r)).rejects.toThrow('без копії');
        // nor while another write is running
        await link.modify({ none: 'a test' }, () => expect(link.request(r)).rejects.toThrow('без копії'));
      }
      await link.request('2180');
    }
    expect(events.filter((e) => needsArm(e))).toEqual([]);
    expect(events).toContain('2180');
  });
  it('closes behind a write, also one that failed', async () => {
    const link = new DemoLink();
    await expect(link.modify({ none: 'a test' }, async () => { throw new Error('x'); })).rejects.toThrow('x');
    await link.modify({ none: 'a test' }, (to) => to.request('3B0101'));
    await expect(link.request('3B0101')).rejects.toThrow('без копії');
    expect(link.sent).toEqual(['3B0101']);
  });
});
