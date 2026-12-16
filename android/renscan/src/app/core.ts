/** App state shared by all screens: adapter connection, database, settings, log, navigation. */
import { Capacitor } from '@capacitor/core';
import type { Texts } from '../db/ecuDef';
import { blobSource, Pack } from '../db/pack';
import { loadPack } from '../db/store';
import type { DbIndex } from '../db/types';
import { BoardLink, BoardRefused, needsArm, type BoardStatus } from '../diag/boardLink';
import { ElmLink } from '../diag/link';
import { carStore, loadCars, pollData, saveCar, type Car, type ScanLink } from '../diag/scan';
import { ecuEntries, loadEcuDef } from '../db/ecuDef';
import { browserXml } from '../db/xml';
import { FAMILY_TEXT } from '../diag/families';
import { Elm } from '../elm/elm';
import { connectBle } from '../transport/ble';
import { BRIDGE_VERSION, companion, companionPort } from '../transport/companionBridge';
import { connectTcp } from '../transport/tcp';
import type { Transport, TransportEvents } from '../transport/types';
import { connectWebSerial } from '../transport/webserial';

// --- DOM helpers ----------------------------------------------------------------------------

type Child = Node | string | null | undefined | false;
type Props = Record<string, unknown>;

export function h<K extends keyof HTMLElementTagNameMap>(tag: K, props: Props = {}, ...children: Child[]): HTMLElementTagNameMap[K] {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (v === undefined || v === null || v === false) continue;
    if (k === 'class') el.className = String(v);
    else if (k.startsWith('on') && typeof v === 'function') el.addEventListener(k.slice(2).toLowerCase(), v as EventListener);
    else if (k in el) (el as unknown as Props)[k] = v;
    else el.setAttribute(k, String(v));
  }
  for (const c of children) if (c) el.append(c);
  return el;
}

export const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
export const message = (e: unknown) => (e instanceof Error ? e.message : String(e));

// --- settings -------------------------------------------------------------------------------

const flag = (key: string, def = false) => ({
  get: () => (localStorage.getItem(key) ?? (def ? '1' : '0')) === '1',
  set: (v: boolean) => localStorage.setItem(key, v ? '1' : '0'),
});
const text = (key: string, def: string) => ({
  get: () => localStorage.getItem(key) ?? def,
  set: (v: string) => localStorage.setItem(key, v),
});

export const settings = {
  demo: flag('opt.demo'),
  can2: flag('opt.can2'),
  slowInit: flag('opt.si'),
  verbose: flag('opt.verbose'),
  lang: text('db.lang', ''),
  host: text('tcp.host', '192.168.0.10'),
  port: text('tcp.port', '35000'),
};

/** MegaOpen Companion, when the page runs in its «Діагностика» tab: the board, the car's file and the log are its. */
export const host = companion();

// --- log ------------------------------------------------------------------------------------

export type LogClass = 'tx' | 'rx' | 'info' | 'err';
export interface LogLine {
  text: string;
  cls: LogClass;
}

const MAX_LOG = 6000;
export const logLines: LogLine[] = [];
export const logListeners = new Set<(line: LogLine | null) => void>();

export function log(msg: string, cls: LogClass = 'info'): void {
  const line = { text: `${new Date().toISOString().slice(11, 23)} ${msg}`, cls };
  logLines.push(line);
  if (logLines.length > MAX_LOG) logLines.splice(0, 1000);
  logListeners.forEach((l) => l(line));
  if (host) host.log(msg);
  else persistSoon();
}

// The log is mirrored to storage so that a session that hangs or gets killed can still be
// read (and uploaded) on the next start.
const K_LOG = 'log.session';
const PERSIST_LINES = 2000;
let persistTimer: ReturnType<typeof setTimeout> | undefined;

export function persistLog(): void {
  clearTimeout(persistTimer);
  persistTimer = undefined;
  try {
    localStorage.setItem(K_LOG, logLines.slice(-PERSIST_LINES).map((l) => l.text).join('\n'));
  } catch {
    /* storage full: keep running without the mirror */
  }
}

function persistSoon(): void {
  if (persistTimer === undefined) persistTimer = setTimeout(persistLog, 500);
}

/** The log saved by the previous run, removed from storage. Call once, before the first log(). */
export function takePreviousLog(): string {
  const text = localStorage.getItem(K_LOG) ?? '';
  localStorage.removeItem(K_LOG);
  return text;
}

export function clearLog(): void {
  logLines.length = 0;
  logListeners.forEach((l) => l(null));
}

export const logText = () => logLines.map((l) => l.text).join('\n');

// --- adapter --------------------------------------------------------------------------------

export const conn: {
  transport: Transport | null;
  elm: Elm | null;
  link: ScanLink | null;
  /** MegaOpen board instead of an ELM: no transport, whole requests through Companion. */
  board: BoardLink | null;
  boardStatus: BoardStatus | null;
} = {
  transport: null,
  elm: null,
  link: null,
  board: null,
  boardStatus: null,
};
export const connListeners = new Set<() => void>();
// Over a copy: a screen that redraws on the change takes its listener out and puts a new one in,
// and a Set being walked would visit that one too, without end.
const connChanged = () => [...connListeners].forEach((l) => l());

/** What the adapter is, for the status line; null when nothing is connected (the host's board: not on its link). */
export const connLabel = (): string | null =>
  conn.transport?.label ?? (conn.board && conn.boardStatus?.link ? 'MegaOpen' : null);

function dropLink(reason?: string): void {
  conn.elm?.closed();
  conn.elm = null;
  conn.link = null;
  conn.transport = null;
  conn.board = null;
  conn.boardStatus = null;
  if (reason !== undefined) log(`відключено: ${reason}`, 'err');
  connChanged();
}

/** The car moves (the board's own word): a scan, a clear, a command wait until it stands. */
export const moving = (): boolean => !!host && conn.boardStatus?.standing === false;
export const STOP_FIRST = 'Авто рухається: зупиніться';

export const boardStateText = (s: BoardStatus): string =>
  !s.link
    ? 'плату не підключено'
    : s.holder
      ? 'шину тримає зовнішня програма'
      : `готова${s.standing === false ? ' · авто рухається' : ''}${s.armed ? ` · запис дозволено ще ${s.armLeftS} с` : ''}`;

/** Ask the board for its state again; the screens hear of it only when it changed. */
export async function refreshBoard(): Promise<BoardStatus> {
  if (!conn.board) throw new Error('плату MegaOpen не підключено');
  const was = JSON.stringify(conn.boardStatus);
  conn.boardStatus = await conn.board.status();
  if (JSON.stringify(conn.boardStatus) !== was) connChanged();
  return conn.boardStatus;
}

/** Inside Companion the adapter is the app's board, there from the start; the cars are the app's file. */
export async function connectHost(): Promise<void> {
  if (!host) return;
  if (host.version() !== BRIDGE_VERSION) throw new Error('Оновіть MegaOpen Companion: вкладка і застосунок різних версій');
  for (const [k, v] of Object.entries(JSON.parse(host.theme()) as Record<string, string>)) document.documentElement.style.setProperty(`--${k}`, v);
  document.body.classList.add('host');
  carStore.read = () => host.loadCar();
  carStore.write = (json) => host.saveCar(json);
  const board = new BoardLink(companionPort(host, window));
  conn.board = board;
  conn.link = board;
  conn.boardStatus = await board.status();
  log(`MegaOpen: ${boardStateText(conn.boardStatus)}`);
  connChanged();
  // The board's state (its link, who holds the bus, moving, the arm) is asked while the page lives.
  setInterval(() => void refreshBoard().catch(() => {}), 2000);
  window.__moBack = pop;
}

/**
 * Before requests that the board only lets through armed (clear, write, actuator tests...): they
 * go only while it is. Arming is a row of the screen ([armRow]), never a question here. Nothing
 * to check for an ELM.
 */
export async function boardArmFor(requests: string[]): Promise<boolean> {
  if (!conn.board || !requests.some(needsArm)) return true;
  const st = await refreshBoard();
  if (!st.armed) throw new BoardRefused(st.standing === false ? 'obd_moving' : 'obd_arm');
  return true;
}

/**
 * The board's arm as a row of a screen that clears, writes or commands: its state in words and
 * the button that arms (10 minutes, standing). The buttons in `guarded` are off until it is armed
 * (`off`: a button's own reason to be off). null outside a host: an ELM has no arm. The row keeps
 * itself up to date while it is on the screen.
 */
export function armRow(guarded: { el: HTMLButtonElement; off?: () => boolean }[]): HTMLElement | null {
  const board = conn.board;
  if (!board) return null;
  const text = h('span', { class: 'grow' });
  const arm = h('button', { class: 'primary', onclick: act(async () => {
    await board.arm();
    log('плата MegaOpen: запис дозволено на 10 хв');
    await refreshBoard();
  }) }, 'Дозволити');
  const row = h('div', { class: 'card arm row' }, text, arm);
  let shown = false;
  const update = (): void => {
    if (row.isConnected) shown = true;
    else if (shown) return void connListeners.delete(update); // the screen is gone
    const st = conn.boardStatus;
    const armed = !!st?.armed;
    const stopped = st?.standing !== false;
    text.textContent = !stopped
      ? `${STOP_FIRST}. Стирання, запис і команди плата пропускає лише на стоянці.`
      : armed
        ? `Запис дозволено ще ${Math.ceil((st?.armLeftS ?? 0) / 60)} хв.`
        : 'Стирання, запис і команди плата пропускає лише після дозволу: 10 хвилин, на стоянці.';
    text.className = `grow ${armed && stopped ? 'ok' : ''}`;
    arm.hidden = armed || !stopped;
    for (const g of guarded) g.el.disabled = !armed || !stopped || !!g.off?.();
  };
  connListeners.add(update);
  update();
  void refreshBoard().catch(() => {});
  return row;
}

export async function connect(kind: 'tcp' | 'ble' | 'serial'): Promise<void> {
  if (conn.transport || conn.board) return;
  const open = (ev: TransportEvents): Promise<Transport> => {
    if (kind === 'ble') return connectBle(ev);
    if (kind === 'serial') return connectWebSerial(38400, ev);
    const host = settings.host.get().trim();
    const port = Number(settings.port.get());
    if (!host || !Number.isInteger(port) || port < 1 || port > 65535) throw new Error('невірна адреса або порт адаптера');
    log(`підключення до ${host}:${port}…`);
    return connectTcp(host, port, ev);
  };
  // Data can arrive before open() resolves, so it is routed through a late-bound Elm.
  let pending: Elm | null = null;
  const early: Uint8Array[] = [];
  const t = await open({
    onData: (b) => (pending ? pending.feed(b) : early.push(b)),
    onClose: (reason) => dropLink(reason),
    onInfo: (line) => log(line),
  });
  pending = new Elm(t, {
    tx: (cmd) => log(`> ${cmd}`, 'tx'),
    rx: (rsp, ms) => log(`${rsp.replace(/\n/g, ' | ')}   [${ms} мс]`, 'rx'),
    err: (e) => log(e, 'err'),
  });
  early.forEach((b) => pending!.feed(b));
  conn.transport = t;
  conn.elm = pending;
  conn.link = new ElmLink(pending);
  log(`підключено: ${t.label}`);
  connChanged();
}

export function disconnect(): void {
  const t = conn.transport;
  if (!t && !conn.board) return;
  dropLink();
  log('відключено');
  t?.close().catch((e: unknown) => log(`close: ${message(e)}`, 'err'));
}

export function needLink(): ScanLink {
  if (!conn.link) throw new Error('адаптер не підключено');
  return conn.link;
}

export const isNative = () => Capacitor.isNativePlatform();

// --- database -------------------------------------------------------------------------------

export const db: { pack: Pack | null; index: DbIndex | null; texts: Texts; textsLang: string; fileLangs: string[] } = {
  pack: null,
  index: null,
  texts: {},
  textsLang: '',
  /** Languages kept as files beside the app (lang/<L>.json), for a pack that carries none. */
  fileLangs: [],
};

export async function openDb(blob: Blob): Promise<void> {
  const pack = await Pack.open(blobSource(blob));
  db.index = await pack.json<DbIndex>('index');
  db.pack = pack;
  db.texts = {};
  db.textsLang = '';
}

/** Where the database in use came from: picked by the user, or shipped inside the app. */
export let dbOrigin: 'stored' | 'bundled' | '' = '';

export async function restoreDb(): Promise<void> {
  // Inside Companion the database is the app's own file, never a stored copy.
  const blob = host ? null : await loadPack().catch(() => null);
  if (blob) {
    await openDb(blob);
    dbOrigin = 'stored';
    return;
  }
  // A database put into the app bundle with tools/embed-db.ts.
  try {
    const res = await fetch('renscan.rsdb');
    if (!res.ok) return;
    await openDb(await res.blob());
    dbOrigin = 'bundled';
    const langs = await fetch('lang/index.json');
    if (langs.ok) db.fileLangs = (await langs.json()) as string[];
  } catch {
    /* no bundled database */
  }
}

/** The languages the texts can be shown in. */
export const langs = (): string[] => (db.index?.langs.length ? db.index.langs : db.fileLangs);

export function currentLang(): string {
  const all = langs();
  const want = settings.lang.get();
  return all.includes(want) ? want : all.includes('GB') ? 'GB' : (all[0] ?? '');
}

export async function texts(): Promise<Texts> {
  const lang = currentLang();
  if (db.pack && lang && lang !== db.textsLang) {
    db.texts = db.pack.has(`lang/${lang}`)
      ? await db.pack.json<Texts>(`lang/${lang}`)
      : ((await (await fetch(`lang/${lang}.json`)).json()) as Texts);
    db.textsLang = lang;
  }
  return db.texts;
}

/**
 * The host's background poll reads the faults of the car's blocks by itself: each block gets its
 * faults request and the codes' names in the language on show (CarEcu.poll). After a scan and
 * after a change of language; nothing outside a host.
 */
export async function fillPoll(car: Car): Promise<void> {
  if (!host || !db.pack || !db.index) return;
  const t = await texts();
  const lang = currentLang();
  for (const ecu of car.ecus) {
    const info = db.index.ecus[ecu.name];
    if (!info || !ecuEntries(db.pack, info)) continue;
    ecu.poll = pollData(await loadEcuDef(db.pack, info, t, browserXml), lang, t[FAMILY_TEXT[ecu.idf] ?? ''] ?? ecu.doc);
  }
  saveCar(car);
}

/** What an open ECU does when the language changes (ecuViews: its texts are read again). */
export const relang: { ecu: (() => Promise<void>) | null } = { ecu: null };

/** Another language, now: the texts, the open ECU's labels, the screen on show. */
export async function setLang(lang: string): Promise<void> {
  settings.lang.set(lang);
  await texts();
  await relang.ecu?.();
  refresh();
  // The poller's names follow, in the background: the screen does not wait for them.
  const car = loadCars()[0];
  if (car) void fillPoll(car).catch((e: unknown) => log(message(e), 'err'));
}

export function needDb(): { pack: Pack; index: DbIndex } {
  if (!db.pack || !db.index) throw new Error('база не завантажена (Налаштування → База)');
  return { pack: db.pack, index: db.index };
}

// --- navigation -----------------------------------------------------------------------------

/** A text shown on a screen: fixed, or read when the screen is drawn (so it follows the language). */
export type Text = string | (() => string);
export const say = (t: Text): string => (typeof t === 'function' ? t() : t);

export interface View {
  title: Text;
  /** Fill the page; may return a cleanup that runs when the view is left. */
  render(root: HTMLElement): void | (() => void) | Promise<void | (() => void)>;
}

interface Entry {
  view: View;
  cleanup?: () => void;
}

const stack: Entry[] = [];
let token = 0;

async function show(): Promise<void> {
  const my = ++token;
  const top = stack[stack.length - 1];
  const root = document.getElementById('page')!;
  root.replaceChildren();
  root.scrollTop = 0;
  document.getElementById('title')!.textContent = say(top.view.title);
  (document.getElementById('back') as HTMLButtonElement).hidden = stack.length < 2;
  host?.nav(stack.length);
  try {
    const c = await top.view.render(root);
    if (my === token) top.cleanup = c ?? undefined;
    else c?.();
  } catch (e) {
    root.append(h('div', { class: 'error' }, message(e)));
    log(message(e), 'err');
  }
}

function leave(e: Entry | undefined): void {
  try {
    e?.cleanup?.();
  } catch {
    /* a view's cleanup must not break navigation */
  }
  if (e) e.cleanup = undefined;
}

export function push(view: View): void {
  leave(stack[stack.length - 1]);
  stack.push({ view });
  void show();
}

export function pop(): void {
  if (stack.length < 2) return;
  leave(stack.pop());
  void show();
}

/** Replace the current view (e.g. scan progress -> result). */
export function replace(view: View): void {
  leave(stack.pop());
  stack.push({ view });
  void show();
}

/** Re-render the current view. */
export function refresh(): void {
  leave(stack[stack.length - 1]);
  void show();
}

// --- dialogs --------------------------------------------------------------------------------

export function toast(msg: string, isError = false): void {
  const el = h('div', { class: `toast${isError ? ' bad' : ''}` }, msg);
  document.body.append(el);
  setTimeout(() => el.remove(), isError ? 5000 : 2500);
}

/** Modal with a message and buttons; resolves with the index of the pressed button, -1 if dismissed. */
export function dialog(title: string, body: Child[], buttons: { label: string; danger?: boolean }[]): Promise<number> {
  return new Promise((resolve) => {
    const close = (i: number) => {
      back.remove();
      resolve(i);
    };
    const back = h(
      'div',
      { class: 'modal', onclick: (e: Event) => e.target === back && close(-1) },
      h(
        'div',
        { class: 'sheet' },
        h('h2', {}, title),
        h('div', { class: 'sheet-body' }, ...body),
        h(
          'div',
          { class: 'row end' },
          ...buttons.map((b, i) => h('button', { class: b.danger ? 'danger' : '', onclick: () => close(i) }, b.label)),
        ),
      ),
    );
    document.body.append(back);
  });
}

export async function confirm(title: string, textBody: string, yes = 'Так', danger = false): Promise<boolean> {
  return (await dialog(title, [h('p', {}, textBody)], [{ label: 'Скасувати' }, { label: yes, danger }])) === 1;
}

/** Run an action from a button: errors become a toast and a log line. */
export function act(fn: () => unknown | Promise<unknown>): () => void {
  let running = false;
  return () => {
    if (running) return;
    running = true;
    Promise.resolve()
      .then(fn)
      .catch((e: unknown) => {
        log(message(e), 'err');
        toast(message(e), true);
      })
      .finally(() => (running = false));
  };
}
