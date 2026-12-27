/** App state shared by all screens: the host's board, the database, settings, log, navigation. */
import type { Texts } from '../db/ecuDef';
import { blobSource, Pack } from '../db/pack';
import type { DbIndex } from '../db/types';
import { BoardLink, BoardRefused, needsArm, type BoardStatus } from '../diag/boardLink';
import { keptFile } from '../diag/kept';
import { begun, stopWrites } from '../diag/link';
import { carStore, loadCars, pollData, saveCar, type Car, type ScanLink } from '../diag/scan';
import { ecuEntries, loadEcuDef } from '../db/ecuDef';
import { browserXml } from '../db/xml';
import { FAMILY_TEXT } from '../diag/families';
import { BRIDGE_VERSION, companion, companionPort, type MODiag } from '../transport/companionBridge';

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
  verbose: flag('opt.verbose'),
  lang: text('db.lang', ''),
};

/**
 * MegaOpen Companion, whose «Діагностика» tab this page is: the board, the car's file and the log are
 * its. The page has no other way to a car; main.ts stops at once when there is no host.
 */
export const host = companion() as MODiag;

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
  host.log(msg);
}

// --- the board --------------------------------------------------------------------------------

export const conn: {
  link: ScanLink | null;
  /** The MegaOpen board: whole requests through Companion. */
  board: BoardLink | null;
  boardStatus: BoardStatus | null;
} = {
  link: null,
  board: null,
  boardStatus: null,
};
export const connListeners = new Set<() => void>();
// Over a copy: a screen that redraws on the change takes its listener out and puts a new one in,
// and a Set being walked would visit that one too, without end.
const connChanged = () => [...connListeners].forEach((l) => l());

/** The board for the status line; null while the app has no link to it. */
export const connLabel = (): string | null => (conn.board && conn.boardStatus?.link ? 'MegaOpen' : null);

/** The car moves (the board's own word): a clear, a write, a command wait until it stands. */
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

/** The app's board, there from the start; the cars are the app's file. */
export async function connectHost(): Promise<void> {
  if (host.version() !== BRIDGE_VERSION) throw new Error('Оновіть MegaOpen Companion: вкладка і застосунок різних версій');
  for (const [k, v] of Object.entries(JSON.parse(host.theme()) as Record<string, string>)) document.documentElement.style.setProperty(`--${k}`, v);
  document.body.classList.add('host');
  carStore.read = () => host.loadCar();
  carStore.write = (json) => host.saveCar(json);
  keptFile.read = () => host.loadKept();
  keptFile.write = (json) => host.saveKept(json);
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
 * go only while it is. Arming is a row of the screen ([armRow]), never a question here.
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
 * (`off`: a button's own reason to be off). The row keeps itself up to date while it is on the
 * screen.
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
      ? `${STOP_FIRST}. Стирання й команди плата пропускає лише на стоянці з увімкненим запалюванням.`
      : armed
        ? `Дозволено ще ${Math.ceil((st?.armLeftS ?? 0) / 60)} хв.`
        : 'Стирання й команди плата пропускає лише після дозволу: 10 хвилин, на стоянці.';
    text.className = `grow ${armed && stopped ? 'ok' : ''}`;
    arm.hidden = armed || !stopped;
    for (const g of guarded) g.el.disabled = !armed || !stopped || !!g.off?.();
  };
  connListeners.add(update);
  update();
  void refreshBoard().catch(() => {});
  return row;
}

export function needLink(): ScanLink {
  if (!conn.link) throw new Error('плату MegaOpen не підключено');
  return conn.link;
}

// --- database -------------------------------------------------------------------------------

export const db: { pack: Pack | null; index: DbIndex | null; texts: Texts; textsLang: string; fileLangs: string[] } = {
  pack: null,
  index: null,
  texts: {},
  textsLang: '',
  /** Languages kept as files beside the app (lang/<L>.json), for a pack that carries none. */
  fileLangs: [],
};

async function openDb(blob: Blob): Promise<void> {
  const pack = await Pack.open(blobSource(blob));
  db.index = await pack.json<DbIndex>('index');
  db.pack = pack;
  db.texts = {};
  db.textsLang = '';
}

/** The database is the app's own file, beside the page (assets/renscan/renscan.rsdb, lang/). */
export async function restoreDb(): Promise<void> {
  try {
    const res = await fetch('renscan.rsdb');
    if (!res.ok) return;
    await openDb(await res.blob());
    const langs = await fetch('lang/index.json');
    if (langs.ok) db.fileLangs = (await langs.json()) as string[];
  } catch {
    /* no database beside the page */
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
 * after a change of language.
 */
export async function fillPoll(car: Car): Promise<void> {
  if (!db.pack || !db.index) return;
  const t = await texts();
  const lang = currentLang();
  for (const ecu of car.ecus) {
    const info = db.index.ecus[ecu.name];
    if (!info || !ecuEntries(db.pack, info)) continue;
    ecu.poll = pollData(await loadEcuDef(db.pack, info, t, browserXml), lang, t[FAMILY_TEXT[ecu.idf] ?? ''] ?? ecu.doc);
  }
  saveCar(car);
}

/** The newest car as a Companion before 2.0.18 saved it knows no flags: filled once, at the start, with no new scan. */
export async function fillFlags(): Promise<void> {
  const car = loadCars()[0];
  if (car?.ecus.some((e) => e.stdType === 'FAILFLAG' && e.poll && !e.poll.flags)) await fillPoll(car);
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
  if (!db.pack || !db.index) throw new Error('база не завантажена');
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
  host.nav(stack.length);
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

/**
 * A write from its button to what the block has after it: the screen stays till then, so it neither goes on unseen
 * nor loses its result. Back stops it after the request on its way.
 */
let held: { writes: number; stopping: boolean; leave: boolean } | null = null;
export async function hold<T>(fn: () => Promise<T>): Promise<T> {
  if (held) throw new Error('попередня дія ще триває');
  const h0 = (held = { writes: begun.n, stopping: false, leave: false });
  try {
    return await fn();
  } finally {
    held = null;
    if (h0.leave && begun.n === h0.writes) pop();
  }
}
/** Another block, a scan: not while an action holds the screen. */
export function needFree(): void {
  if (held) throw new Error('Йде запис: дочекайтесь результату');
}
/** Back was pressed under the running action. */
export const stopping = (): boolean => held?.stopping === true;

/** true: the screen stays, a write is under way. */
function stays(back = false): boolean {
  if (!held) return false;
  if (begun.n === held.writes) {
    held.leave ||= back; // nothing was sent yet: it ends here and the screen goes
    held.stopping ||= back;
    if (!back) toast('Зачекайте: дія ще триває');
    return true;
  }
  if (back) {
    held.stopping = true;
    stopWrites();
  }
  toast(back ? 'Йде запис: зупиняю після поточного запиту, результат буде на екрані' : 'Йде запис: дочекайтесь результату');
  return true;
}

export function push(view: View): void {
  if (stays()) return;
  leave(stack[stack.length - 1]);
  stack.push({ view });
  void show();
}

export function pop(): void {
  // Back over an open question is «no» to it; the screen under it stays.
  if (question) return question();
  if (stays(true) || stack.length < 2) return;
  leave(stack.pop());
  void show();
}

/** Replace the current view (e.g. scan progress -> result). */
export function replace(view: View): void {
  if (stays()) return;
  leave(stack.pop());
  stack.push({ view });
  void show();
}

/** Re-render the current view. */
export function refresh(): void {
  if (stays()) return;
  leave(stack[stack.length - 1]);
  void show();
}

// --- dialogs --------------------------------------------------------------------------------

export function toast(msg: string, isError = false): void {
  const el = h('div', { class: `toast${isError ? ' bad' : ''}` }, msg);
  document.body.append(el);
  setTimeout(() => el.remove(), isError ? 5000 : 2500);
}

/** Dismisses the dialog on show. */
let question: (() => void) | null = null;

/** Modal with a message and buttons; resolves with the index of the pressed button, -1 if dismissed. */
export function dialog(title: string, body: Child[], buttons: { label: string; danger?: boolean }[]): Promise<number> {
  if (stopping()) return Promise.resolve(-1);
  return new Promise((resolve) => {
    const before = question;
    const close = (i: number) => {
      question = before;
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
    question = () => close(-1);
  });
}

export async function confirm(title: string, textBody: string, yes = 'Так', danger = false): Promise<boolean> {
  return (await dialog(title, [h('p', {}, textBody)], [{ label: 'Скасувати' }, { label: yes, danger }])) === 1;
}

/** Run an action from a button: errors become a toast and a log line, and stay in `box` when the action has one. */
export function act(fn: () => unknown | Promise<unknown>, box?: HTMLElement): () => void {
  let running = false;
  return () => {
    if (running) return;
    running = true;
    Promise.resolve()
      .then(fn)
      .catch((e: unknown) => {
        log(message(e), 'err');
        toast(message(e), true);
        box?.replaceChildren(h('div', { class: 'error' }, message(e)));
      })
      .finally(() => (running = false));
  };
}
