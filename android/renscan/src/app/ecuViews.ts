/** Screens for working with one ECU: menu, live values, faults, commands. */
import { ecuEntries, loadEcuDef, type Command, type DataRef, type EcuDef, type Screen } from '../db/ecuDef';
import { readDataRef } from '../db/values';
import { graft } from '../db/graft';
import { functionOffered, hasNoStop, isActuatorTest, offerOf, onlyInScenario, offeredRefs, screenOffered } from '../diag/offer';
import { closed, currentInput, keepRest, readBefore, replaces, restore, touched, typedSize, unread, verify, writeId, type Before, type Touched, type Verdict } from '../diag/before';
import { blockKey, keepFirst, loadKept, saidBy, storeOf, UNNAMED, type First } from '../diag/kept';
import { commandAllowed, RESET } from '../diag/release';
import { RISK_TEXT, risksOf } from '../diag/risk';
import { boardNever, type BoardLink } from '../diag/boardLink';
import { browserXml } from '../db/xml';
import { DemoLink, negativeText, type Copy } from '../diag/link';
import { canTarget, isoTarget, type Car, type CarEcu, saveCar } from '../diag/scan';
import { WATCH_NO, watchAsk, watchedAs, type WatchAsk } from '../diag/watch';
import { demoShape, EcuSession, encodeParam, faultCount, parseDump, udsStatusBits, type CodeInfo, type CommandPlan, type CommandResult, type Step, type FaultHit, type FaultList, type ParamType } from '../diag/session';
import { ddtMenu } from './ddtViews';
import { scenarioScreen } from './scenarioViews';
import { act, armRow, boardArmFor, confirm, conn, db, dialog, h, hold, host, log, message, needDb, needFree, needLink, push, refresh, relang, say, settings, sleep, stopping, texts, toast, type Text, type View } from './core';

export interface EcuCtx {
  car: Car;
  ecu: CarEcu;
  def: EcuDef;
  session: EcuSession;
  /** Active mask states, or null when the ECU has no masks (then nothing is hidden). */
  masks: Set<string> | null;
  /** This block of this car (diag/kept.ts): what a write keeps is its alone. '' it did not name itself: nothing is written. */
  block: string;
}

const SCREEN_NAMES: Record<string, string> = {
  DE: 'Несправності',
  ID: 'Ідентифікація',
  SY: 'Стан системи',
  LC: 'Конфігурація системи',
  SP: 'Параметри системи',
  AC: 'Тести виконавчих механізмів',
  CF: 'Зміна конфігурації',
  VP: 'Запис параметрів і VIN',
  RZ: 'Скидання',
  SC: 'Сценарії конфігурації',
  SCS: 'Сценарії безпеки',
  EZ: 'EZSTEP',
};

/** Which commands of this ECU are on the screens: those of this release (diag/release.ts), if the host asks for any. */
const offer = (ctx: EcuCtx) => (host.commands() ? (c: string) => commandAllowed(ctx.def, c) && !onlyInScenario(ctx.def, c) : offerOf(false));

/** The values the host reads constantly now (`MODiag.watched()`). */
interface Watched {
  name: string;
  tx: string;
  req: string;
  byte: number;
  bit: number;
  len: number;
}
function watched(): Watched[] {
  try {
    const v = JSON.parse(host.watched());
    return Array.isArray(v) ? (v as Watched[]) : [];
  } catch {
    return [];
  }
}

const WATCH_REFUSED: Record<string, string> = {
  already: 'це значення вже читається постійно',
  full: 'постійно читаються вже 6 значень: приберіть одне у «Сервіс › Фонове читання»',
  not_read: 'застосунок читає фоном лише запити читання',
  bad: 'застосунок не прийняв опис значення',
};

const dumpKey = (ecuName: string) => `dump.${ecuName}`;
const favKey = (ecuName: string) => `fav.${ecuName}`;

function loadFavs(ecuName: string): DataRef[] {
  try {
    const v = JSON.parse(localStorage.getItem(favKey(ecuName)) ?? '[]');
    return Array.isArray(v) ? (v as DataRef[]) : [];
  } catch {
    return [];
  }
}

function toggleFav(ecuName: string, ref: DataRef): boolean {
  const favs = loadFavs(ecuName);
  const i = favs.findIndex((f) => f.name === ref.name && f.type === ref.type);
  if (i >= 0) favs.splice(i, 1);
  else favs.push({ name: ref.name, type: ref.type });
  localStorage.setItem(favKey(ecuName), JSON.stringify(favs));
  return i < 0;
}

/** Connect to an ECU of a saved car and open its menu. */
export async function openEcu(car: Car, ecu: CarEcu): Promise<void> {
  needFree();
  const { pack, index } = needDb();
  const info = index.ecus[ecu.name];
  if (!info || !ecuEntries(pack, info)) throw new Error(`у базі немає опису блока ${ecu.name}`);
  const def = await loadEcuDef(pack, info, await texts(), browserXml);
  let session: EcuSession;
  let masks: Set<string> | null = null;
  if (settings.demo.get()) {
    const link = new DemoLink(parseDump(localStorage.getItem(dumpKey(ecu.name)) ?? ''));
    link.shape = demoShape(def);
    session = new EcuSession(def, link);
  } else {
    const link = needLink();
    log(`# блок ${ecu.name} ${ecu.doc} (${ecu.bus}, адреса ${ecu.dst})`);
    if (ecu.bus === 'can') {
      await link.initCan();
      await link.openCan(canTarget(ecu));
    } else {
      await link.initIso();
      if (!(await link.openIso(isoTarget(info)))) {
        throw new Error('блок не відповів на ініціалізацію K-line. Запалювання увімкнене?');
      }
    }
    const rsp = await link.startSession(info.startDiagReq);
    if (!rsp && info.startDiagReq) throw new Error('блок не відповідає. Запалювання увімкнене?');
    if (rsp.startsWith('7F')) log(`сесія ${info.startDiagReq}: ${negativeText(rsp)}`, 'err');
    session = new EcuSession(def, link);
    masks = await session.activeMasks().catch(() => null);
  }
  session.codeInfo = (rsp) => JSON.parse(host.codes(ecu.tx, rsp)) as CodeInfo[];
  if (!session.link.demo) session.extraRequest = host.codesRequest(ecu.tx);
  // The same objects, new texts: every view of this ECU, whatever part of the definition it
  // holds, reads its labels from them when it is drawn.
  relang.ecu = async () => graft(def, await loadEcuDef(pack, info, await texts(), browserXml));
  const said = await saidBy((r) => session.link.request(r));
  const block = said === null ? '' : blockKey(car.id, ecu.tx, said);
  push(ecuView({ car, ecu, def, session, masks, block }));
}

interface Section {
  title?: Text;
  refs: DataRef[];
  memorised?: boolean;
}

interface ValuesOptions {
  intro?: () => string[];
  /** Fault whose context is shown; services take it as a parameter. */
  dtc?: string;
}

const isValue = (r: DataRef) => r.type === 'Parameter' || r.type === 'State' || r.type === 'Identification';

function visible(ctx: EcuCtx, ref: DataRef): boolean {
  const { def, masks } = ctx;
  const item =
    ref.type === 'Parameter'
      ? def.parameters[ref.name]
      : ref.type === 'State'
        ? def.states[ref.name]
        : ref.type === 'Identification'
          ? def.identifications[ref.name]
          : ref.type === 'Command'
            ? def.commands[ref.name]
            : undefined;
  if (ref.type === 'Text') return true;
  if (!item) return false;
  return !masks || !item.mask || masks.has(item.mask);
}

/** Live list of values (and commands, if the screen has them). */
export function valuesView(title: Text, ctx: EcuCtx, sections: Section[], opts: ValuesOptions = {}): View {
  return {
    title,
    render(root) {
      const { def, session } = ctx;
      let alive = true;
      let paused = false;
      const status = h('div', { class: 'muted small' }, '');
      const pause = h('button', { class: 'small-btn', onclick: () => {
        paused = !paused;
        pause.textContent = paused ? 'Продовжити' : 'Пауза';
      } }, 'Пауза');
      const cells = new Map<string, HTMLElement>();
      const favs = loadFavs(ctx.ecu.name);
      let reading = watched();
      let hasValues = false;

      for (const line of opts.intro?.() ?? []) root.append(h('p', { class: 'help' }, line));

      for (const sec of sections) {
        const refs = offeredRefs(sec.refs, offer(ctx)).filter((r) => visible(ctx, r));
        if (refs.length === 0) continue;
        if (sec.title) root.append(h('h3', {}, say(sec.title)));
        const list = h('div', { class: 'list' });
        for (const ref of refs) {
          if (ref.type === 'Text') {
            list.append(h('div', { class: 'row-head' }, ref.name.trim()));
          } else if (ref.type === 'Command') {
            const c = def.commands[ref.name];
            list.append(
              h('button', { class: 'item', onclick: () => push(commandView(ctx, c)) },
                h('span', { class: 'code' }, c.codeMR),
                h('span', { class: 'grow' }, c.label || c.name),
                h('span', { class: 'chev' }, c.scenario ? 'сценарій ›' : '›')),
            );
          } else if (isValue(ref)) {
            hasValues = true;
            const r = readDataRef(def, ref, () => undefined);
            if (!r) continue;
            const item = ref.type === 'Parameter' ? def.parameters[ref.name] : ref.type === 'State' ? def.states[ref.name] : def.identifications[ref.name];
            const value = h('span', { class: 'value' }, '…');
            cells.set(`${sec.memorised ? 'm' : 'c'}|${ref.type}|${ref.name}`, value);
            const isFav = () => favs.some((f) => f.name === ref.name && f.type === ref.type);
            const star = h('span', { class: 'star' }, isFav() ? '★' : '');
            // «Читати постійно»: can the host read this value by itself (memorised context: no), does it now
            const ask: WatchAsk | string = sec.memorised ? 'request' : watchAsk(def, ref, ctx.ecu);
            const kept = () => (typeof ask === 'string' ? undefined : watchedAs(reading, ask));
            const mark = h('span', { class: 'watch', title: 'читається постійно' }, kept() ? '⟳' : '');
            const row = h('div', { class: 'item value-row', onclick: act(async () => {
              const now = kept();
              const buttons = [{ label: 'Закрити' }, { label: isFav() ? 'Прибрати з обраного' : 'В обране' }];
              if (typeof ask !== 'string') buttons.push({ label: now ? 'Не читати постійно' : 'Читати постійно' });
              const note =
                typeof ask === 'string'
                  ? `Читати постійно не можна: ${WATCH_NO[ask as keyof typeof WATCH_NO]}.`
                  : now
                    ? 'Читається постійно: застосунок сам питає це значення фоном. Видно у «Сервіс › Фонове читання» і в логах.'
                    : '«Читати постійно»: застосунок сам читатиме це значення фоном, і коли цю вкладку закрито. Лише читання. Видно у «Сервіс › Фонове читання» і в логах.';
              const pick = await dialog(r.label || ref.name, [h('p', { class: 'muted small' }, note)], buttons);
              if (pick === 1) {
                const on = toggleFav(ctx.ecu.name, ref);
                if (on) favs.push(ref);
                else favs.splice(favs.findIndex((f) => f.name === ref.name && f.type === ref.type), 1);
                star.textContent = on ? '★' : '';
                toast(on ? 'додано в обране' : 'прибрано з обраного');
              } else if (pick === 2 && typeof ask !== 'string') {
                if (now) host.unwatch(now.name);
                else {
                  const st = (JSON.parse(host.watch(JSON.stringify(ask))) as { st: string }).st;
                  if (st !== 'ok') throw new Error(WATCH_REFUSED[st] ?? `застосунок відмовив: ${st}`);
                }
                reading = watched();
                mark.textContent = kept() ? '⟳' : '';
                toast(now ? 'більше не читається постійно' : 'читається постійно: «Сервіс › Фонове читання»');
              }
            }) },
              h('span', { class: 'grow' },
                h('span', { class: 'code' }, item.codeMR), ' ', r.label || ref.name, ' ', star, mark,
                settings.verbose.get() && item.helps.length ? h('div', { class: 'help' }, item.helps.join(' ')) : null),
              value);
            list.append(row);
          }
        }
        root.append(list);
      }
      if (hasValues) root.prepend(h('div', { class: 'row between' }, status, pause), h('p', { class: 'muted small' }, 'Торкніться значення: «В обране» або «Читати постійно».'));
      if (root.childElementCount === 0) root.append(h('p', { class: 'muted' }, 'Тут порожньо для цієї комплектації.'));

      const prev = session.curDtc;
      if (opts.dtc) session.curDtc = opts.dtc;

      const loop = async () => {
        let n = 0;
        while (alive && hasValues) {
          if (paused) {
            await sleep(200);
            continue;
          }
          const t0 = performance.now();
          try {
            let fresh = true;
            for (const sec of sections) {
              const refs = sec.refs.filter((r) => isValue(r) && visible(ctx, r));
              if (refs.length === 0) continue;
              const src = await session.read(refs, { memorised: sec.memorised, fresh });
              fresh = false;
              if (!alive) return;
              for (const ref of refs) {
                const cell = cells.get(`${sec.memorised ? 'm' : 'c'}|${ref.type}|${ref.name}`);
                const r = readDataRef(def, ref, { hex: src });
                if (cell && r) {
                  cell.textContent = r.ok ? `${r.text} ${r.unit}`.trim() : '—';
                  cell.classList.toggle('nodata', !r.ok);
                }
              }
            }
            status.textContent = `оновлено ${++n} · ${Math.round(performance.now() - t0)} мс`;
          } catch (e) {
            if (!alive) return;
            status.textContent = `помилка: ${message(e)}`;
            log(message(e), 'err');
            await sleep(1500);
          }
          // Identification-only screens do not change: read once.
          if (sections.every((s) => s.refs.every((r) => r.type === 'Identification' || !isValue(r)))) return;
          await sleep(session.link.demo ? 1000 : 100);
        }
      };
      void loop();
      return () => {
        alive = false;
        session.curDtc = prev;
      };
    },
  };
}

/** A list of screens. pyren's screen codes (DE, SP, PRA...) are not shown: this is a car's screen. */
function menu(title: Text, items: { label: Text; note?: string; open: () => void }[]): View {
  return {
    title,
    render(root) {
      const list = h('div', { class: 'list' });
      for (const it of items) {
        list.append(
          h('button', { class: 'item', onclick: act(it.open) },
            h('span', { class: 'grow' }, say(it.label)),
            h('span', { class: 'chev' }, `${it.note ?? ''} ›`)),
        );
      }
      root.append(list);
    },
  };
}

function screenView(ctx: EcuCtx, screen: Screen, title: Text): View {
  if (screen.functions.length === 0) return valuesView(title, ctx, [{ refs: screen.datarefs }]);
  return menu(
    title,
    screen.functions.filter((f) => functionOffered(f, offer(ctx))).map((f) => ({
      label: () => f.text || f.name,
      open: () =>
        push(
          f.subfunctions.length
            ? menu(
                () => f.text || f.name,
                f.subfunctions.filter((sf) => functionOffered(sf, offer(ctx))).map((sf) => ({
                  label: () => sf.text || sf.name,
                  open: () => push(valuesView(() => sf.text || sf.name, ctx, [{ refs: sf.datarefs }])),
                })),
              )
            : valuesView(() => f.text || f.name, ctx, [{ refs: f.datarefs }]),
        ),
    })),
  );
}

const byCode = (a: { codeMR: string }, b: { codeMR: string }) => a.codeMR.localeCompare(b.codeMR, undefined, { numeric: true });

export function ecuView(ctx: EcuCtx): View {
  const { def, ecu, session } = ctx;
  const readable = (mnemos: string[]) => mnemos.length > 0 && (def.mnemonics[mnemos[0]]?.serviceIds.length ?? 0) > 0;
  return {
    title: () => def.title || ecu.doc,
    render(root) {
      root.append(
        h('p', { class: 'muted small' }, `${ecu.doc} · ${ecu.name} · ${def.info.stdType} · ${ecu.bus === 'can' ? `CAN ${ecu.tx}/${ecu.rx}` : `K-line ${ecu.dst}`}${session.link.demo ? ' · ДЕМО' : ''}`),
      );
      const items: Parameters<typeof menu>[1] = [];
      for (const s of def.screens) {
        if (s.name === 'ED') continue;
        if (s.name !== 'DE' && !screenOffered(s, offer(ctx))) continue; // nothing of it is offered here
        const title = () => SCREEN_NAMES[s.name] ?? (s.text || s.name);
        items.push({
          label: title,
          open: () => push(s.name === 'DE' ? faultsView(ctx) : screenView(ctx, s, title)),
        });
      }
      if (!def.screens.some((s) => s.name === 'DE') && Object.keys(def.faults).length) {
        items.unshift({ label: SCREEN_NAMES.DE, open: () => push(faultsView(ctx)) });
      }
      const all = (type: string, list: { name: string; codeMR: string; agcdRef: string; mnemos?: string[] }[]) =>
        list
          .filter((x) => !x.agcdRef.endsWith('FF') && (type === 'Identification' || readable(x.mnemos ?? [])))
          .sort(byCode)
          .map((x) => ({ name: x.name, type }));
      const favs = loadFavs(ecu.name);
      items.push({ label: 'Обране', note: String(favs.length), open: () => push(valuesView('Обране', ctx, [{ refs: loadFavs(ecu.name) }])) });
      const pra = all('Parameter', Object.values(def.parameters));
      const eta = all('State', Object.values(def.states));
      const ida = all('Identification', Object.values(def.identifications));
      const ecm = Object.values(def.commands).filter((c) => offer(ctx)(c.name)).sort(byCode).map((c) => ({ name: c.name, type: 'Command' }));
      if (pra.length) items.push({ label: 'Усі параметри', note: String(pra.length), open: () => push(valuesView('Усі параметри', ctx, [{ refs: pra }])) });
      if (eta.length) items.push({ label: 'Усі стани', note: String(eta.length), open: () => push(valuesView('Усі стани', ctx, [{ refs: eta }])) });
      if (ida.length) items.push({ label: 'Уся ідентифікація', note: String(ida.length), open: () => push(valuesView('Уся ідентифікація', ctx, [{ refs: ida }])) });
      if (ecm.length) items.push({ label: 'Усі команди', note: String(ecm.length), open: () => push(valuesView('Усі команди', ctx, [{ refs: ecm }])) });
      if (ecu.bus === 'can') items.push({ label: 'Екрани DDT', open: () => push(ddtMenu(ctx)) });
      void menu('', items).render(root);

      if (!session.link.demo) {
        const hasDump = !!localStorage.getItem(dumpKey(ecu.name));
        const btn = h('button', { onclick: act(async () => {
          btn.disabled = true;
          try {
            const text = await session.dump((d, t) => (btn.textContent = `Дамп: ${d}/${t}`));
            localStorage.setItem(dumpKey(ecu.name), text);
            log(`# дамп ${ecu.name}\n${text}`);
            toast('дамп збережено; у демо-режимі блок відповідатиме з нього');
          } finally {
            btn.disabled = false;
            btn.textContent = 'Оновити дамп блока';
          }
        }) }, hasDump ? 'Оновити дамп блока' : 'Зберегти дамп блока');
        root.append(h('div', { class: 'row' }, btn), h('p', { class: 'muted small' }, 'Дамп — усі відповіді блока на читання. Потрібен для демо-режиму без машини і щоб розібратись, якщо щось показує не так.'));
      }
    },
  };
}

// --- faults ---------------------------------------------------------------------------------

function faultsView(ctx: EcuCtx): View {
  const { def, session } = ctx;
  return {
    title: 'Несправності',
    async render(root) {
      const t = db.texts;
      const present = t['16882'] ?? 'ПРИСУТНЯ';
      const memorised = t['646'] ?? "ЗАПАМ'ЯТОВАНА";
      root.append(h('p', { class: 'muted' }, 'Читаю несправності…'));
      let list: FaultList;
      try {
        list = await session.readFaults();
      } catch (e) {
        ctx.ecu.dtc = '?';
        saveCar(ctx.car);
        root.replaceChildren(
          h('div', { class: 'error' }, `Несправності не прочитано: ${message(e)}`),
          h('div', { class: 'row' }, h('button', { onclick: () => refresh() }, 'Оновити')));
        return;
      }
      const { hits, warning, withheld, same } = list;
      root.replaceChildren();
      // What this session read stays with the car.
      ctx.ecu.faults = {
        at: new Date().toISOString(),
        list: hits.map((x) => ({ code: x.fault.code, label: x.fault.label || x.fault.name, present: x.present })),
      };
      Object.assign(ctx.ecu, faultCount(list));
      saveCar(ctx.car);
      const erase = def.commands[def.eraseCommand];
      const clear = h('button', { class: 'danger', disabled: !erase, onclick: act(async () => {
            const res = await hold(async () => {
              if (!(await confirm('Стерти несправності?', 'Блок забуде всі запам\'ятовані несправності, копії не буде: назад їх не повернути. Присутні з\'являться знову.', 'Стерти', true))) return null;
              const plan = await session.planCommand(erase);
              if (!(await boardArmFor(session.preview(plan, '')))) return null;
              return session.execCommand(plan, '', { none: 'стирання несправностей' });
            });
            if (!res) return;
            inLogSteps('стирання: ', res);
            const bad = res.steps.find((s) => !s.ok);
            toast(res.ok ? 'несправності стерто' : bad ? stepText(bad) : 'зупинено', !res.ok);
            refresh(); // what the block has now is read again, whatever it answered
          }) }, 'Стерти несправності');
      root.append(h('div', { class: 'row' }, h('button', { onclick: () => refresh() }, 'Оновити'), clear));
      if (!erase) root.append(h('p', { class: 'muted small' }, 'У цього блока немає команди стирання.'));
      else root.append(...[armRow([{ el: clear }])].filter((x) => x !== null));
      if (warning) root.append(h('div', { class: 'error' }, warning));
      if (withheld.length > 0) root.append(h('p', { class: 'muted small' }, `Не визначаємо: ${withheld.join(', ')}. У тій самій відповіді блока секрети ключа.`));
      const lock = conn.board && !session.link.demo && ctx.ecu.tx === UCH_TX ? [lockSignsBox(conn.board, list)] : [];
      if (hits.length === 0) {
        if (!warning) root.append(h('p', { class: 'ok' }, 'Несправностей немає.'));
        root.append(...lock);
        return;
      }
      const rows = h('div', { class: 'list' });
      for (const hit of hits) {
        const f = hit.fault;
        const dtc = def.info.stdType === 'FAILFLAG' ? '' : ` · DTC ${hit.key}`;
        rows.append(
          h('button', { class: 'item', onclick: () => push(faultView(ctx, hit)) },
            h('span', { class: 'grow' },
              h('div', {}, faultTitle(hit)),
              h('div', { class: 'muted small' }, `${f.agcdRef}${dtc}${hit.interpretation ? ` · ${hit.interpretation}` : ''}`.replace(/^ · /, '')),
              hit.note ? h('div', { class: 'help' }, hit.note) : null),
            h('span', { class: `chip ${hit.present && !hit.note ? 'bad' : ''}` }, hit.present ? present : hit.stored ? memorised : 'НЕ ПІДТВЕРДЖЕНА')),
        );
      }
      root.append(rows);
      if (same.length > 0) root.append(h('p', { class: 'muted small' }, `У списку кодів блока ці самі несправності: ${same.join(', ')}.`));
      root.append(...lock);
    },
  };
}

const UCH_TX = '745';
const LOCK_CODE = '9500';

/**
 * The steering lock's signs under the UCH's faults (the app's LockSigns.kt): what may stand behind 9500, its one
 * code for all the flags. Read after the faults, so a lock that does not answer costs them nothing.
 */
function lockSignsBox(board: BoardLink, list: FaultList): HTMLElement {
  const there = list.hits.some((x) => x.fault.code === LOCK_CODE) || list.same.some((x) => x.startsWith(LOCK_CODE));
  const box = h('div', {}, h('h3', {}, 'Замок керма'), h('p', { class: 'muted' }, 'Читаю ознаки замка…'));
  const show = (...rows: HTMLElement[]) => box.replaceChildren(h('h3', {}, 'Замок керма'), ...rows);
  board.lockSigns().then((r) => {
    if (!r) return show(h('p', { class: 'muted' }, 'Ознаки не прочитано: блок не віддав відповіді.'));
    if (!r.signs) return show(h('p', { class: 'muted' }, `Ознаки не розібрано: відповідь блока має ${r.length} байтів, а за DDT їх 26.`));
    const on = r.signs.filter((s) => s.on).length;
    show(
      h('p', {}, on ? `Є ознак: ${on} із ${r.signs.length}.${there ? ` Можлива причина коду ${LOCK_CODE}.` : ''}` : `Жодної з ${r.signs.length} ознак зараз немає.`),
      h('div', { class: 'list' }, ...[...r.signs].sort((a, b) => Number(b.on) - Number(a.on)).map((s) =>
        h('div', { class: 'item' }, h('span', { class: 'grow' }, s.name), h('span', { class: `chip ${s.on ? 'bad' : ''}` }, s.on ? 'Є' : 'НЕМАЄ')))),
      h('p', { class: 'muted small' }, 'Не підтверджено: місця ознак узято з DDT (UCH_84_J84_05_00), точного файлу для прошивки цього блока немає. Це підказка, а не діагноз.'));
  }).catch((e) => show(h('p', { class: 'muted' }, `Ознаки не прочитано: ${message(e)}`)));
  return box;
}

/** A fault's name; a code the database does not have goes with its number. */
function faultTitle(hit: FaultHit): string {
  const f = hit.fault;
  if (hit.inBase) return f.label || f.name;
  return f.label ? `${f.code} · ${f.label}` : `${f.code} · назви в базі нема`;
}

function faultView(ctx: EcuCtx, hit: FaultHit): View {
  const f = hit.fault;
  const sections: Section[] = [];
  if (f.memorised.length) sections.push({ title: () => db.texts['299'] ?? "Запам'ятований контекст", refs: f.memorised, memorised: true });
  if (f.current.length) sections.push({ title: () => db.texts['300'] ?? 'Поточний контекст', refs: f.current });
  const ed = ctx.def.screens.find((s) => s.name === 'ED');
  if (ed && ctx.def.info.stdType !== 'STD_A' && ctx.def.info.stdType !== 'FAILFLAG') {
    sections.push({ title: () => db.texts['1691'] ?? 'Додаткова інформація', refs: ed.datarefs, memorised: true });
  }
  const intro = () => {
    const lines = [...hit.helps.map((l) => l.trim()).filter(Boolean)];
    if (hit.interpretation) lines.unshift(hit.interpretation);
    if (hit.note) lines.unshift(hit.note);
    if (hit.statusByte) {
      const uds = ctx.def.info.stdType !== 'STD_A' && ctx.def.info.stdType !== 'FAILFLAG';
      const bits = uds ? udsStatusBits(hit.statusByte) : [hit.present ? 'присутня' : '', hit.stored ? 'збережена' : ''].filter(Boolean);
      lines.push(`Байт стану ${hit.statusByte}: ${bits.join(', ') || '—'}`);
    }
    if (sections.length === 0) lines.push('Для цієї несправності блок не дає додаткових даних.');
    return lines;
  };
  const dtc = ctx.def.info.stdType === 'FAILFLAG' ? undefined : hit.key;
  return valuesView(() => faultTitle(hit), ctx, sections, { intro, dtc });
}

// --- what a command changed: kept per car, block and command, the first one ---------------------

/** Forgets what was kept before the first write: the next write keeps the block's values anew. */
export function forget(ctx: EcuCtx, key: string, redraw: () => void): HTMLElement {
  return h('button', { class: 'small-btn', onclick: act(async () => {
    if (!(await confirm('Забути ці значення?', 'Це те, що було в блоці перед першим записом. Перед наступним записом збережеться те, що в блоці тоді.', 'Забути', true))) return;
    storeOf(ctx.session.link).removeItem(key);
    redraw();
  }) }, 'Забути');
}
const localTime = (): string => new Date(Date.now() - new Date().getTimezoneOffset() * 60000).toISOString();
const inLog = (b: Before): string =>
  `${b.rows.map((r) => `${r.code}=${r.text || '?'}`).join(', ')} · ${Object.entries(b.raw).map(([q, a]) => `${q}:${a}`).join(' ')}`;

/** Of the first write: what it sent and the value picked, by which the way back is made. */
interface Sent extends First {
  sent?: string[];
  input?: string;
}

/** The values before a command (kept in the app's file and the log), and what became of them. */
export class Kept {
  readonly el = h('div', {});
  private readonly ctx: EcuCtx;
  private readonly key: string;
  private readonly undo: ((first: Before & Sent) => HTMLElement) | null;
  readonly what: Touched;
  /** `undo`: the way back from what the block had first, as a button or in words. */
  constructor(ctx: EcuCtx, name: string, undo: ((first: Before & Sent) => HTMLElement) | null = null) {
    this.ctx = ctx;
    this.undo = undo;
    this.key = `before.${ctx.block}.${ctx.def.info.name}.${name}`;
    this.what = touched(ctx.def, name);
    this.show(this.first);
  }

  /** What the block had before the first of these writes. */
  private get first(): (Before & Sent) | null {
    return loadKept<Before & Sent>(storeOf(this.ctx.session.link), this.key)[0] ?? null;
  }

  /** What stops a write: some of what it changes was not read, so the copy would not be whole. '' nothing; a test changes nothing kept. */
  stop(command: Command, b: Before | null): string {
    const writes = replaces(this.ctx.def, command);
    if (writes && !this.ctx.block) return UNNAMED;
    const no = !b ? [] : writes ? unread(this.ctx.def, this.what, b)
      : this.any && !Object.keys(b.raw).length && !isActuatorTest(this.ctx.def, command.name) ? ['жодної відповіді'] : [];
    if (!no.length) return '';
    const hidden = no.filter((r) => b?.secret?.includes(r));
    return hidden.length ? `Запис не зроблено: теперішніх даних (${hidden.join(', ')}) застосунок не читає, у цій відповіді секрети ключа. Копія була б неповна.`
      : `Запис не зроблено: блок не віддав теперішніх даних (${no.join(', ')}), тож повернути їх було б нізвідки.`;
  }

  get any(): boolean {
    return this.what.refs.length + this.what.pages.length > 0;
  }

  read(): Promise<Before> {
    return readBefore(this.ctx.session, this.what, localTime());
  }

  /** What the link keeps before the command goes ([WriteGate]); `sent`: the requests it goes by. */
  copy(b: Before | null, sent: string[], input = ''): Copy {
    if (!b || !Object.keys(b.raw).length) return { none: this.any ? 'блок не віддав значень' : 'база не має чим їх прочитати' };
    return { keep: () => {
      keepFirst<Before & Sent>(storeOf(this.ctx.session.link), this.key, [{ ...b, id: 'first', sent, input }]);
      log(`було: ${inLog(b)}`);
      this.show(b);
    } };
  }

  /** The block may be starting again after the command: a few tries, then what there is. */
  async after(before: Before): Promise<Before> {
    const read = () => this.read().catch((e: unknown): Before => {
      log(message(e), 'err');
      return { ...before, rows: before.rows.map((r) => ({ ...r, text: '' })), raw: {} };
    });
    let now = await read();
    for (let i = 0; i < 5 && Object.keys(now.raw).length === 0 && !stopping(); i++) {
      await sleep(1000);
      now = await read();
    }
    this.show(before, now);
    log(`стало: ${inLog(now)}`);
    return now;
  }

  private show(b: Before | null, now?: Before): void {
    if (!b) return this.el.replaceChildren();
    const row = (r: Before['rows'][number], i: number, both = now !== undefined) => h('div', { class: 'item' }, h('span', { class: 'grow' }, h('span', { class: 'code' }, r.code), ' ', r.label),
      h('span', { class: 'value' }, both && now ? `${r.text || '—'} → ${now.rows[i]?.text || '—'}` : r.text || '—'));
    const rows = b.rows.map((r, i) => ({ el: row(r, i), top: i < b.own || (now !== undefined && now.rows[i]?.text !== r.text) }));
    const top = rows.filter((r) => r.top).map((r) => r.el);
    const rest = rows.filter((r) => !r.top).map((r) => r.el);
    const first = this.first;
    const older = first && first.at !== b.at ? first : null;
    this.el.replaceChildren(
      ...(older ? [h('h3', {}, `До першого запису · ${older.at.slice(0, 16).replace('T', ' ')}`),
        h('div', { class: 'list' }, ...older.rows.slice(0, older.own).map((r, i) => row(r, i, false))),
        h('details', { class: 'muted small' }, h('summary', {}, 'Відповіді блока тоді'), h('pre', {}, Object.entries(older.raw).map(([q, a]) => `${q}: ${a}`).join('\n')))] : []),
      h('h3', {}, `Було · ${b.at.slice(0, 16).replace('T', ' ')}`),
      ...(top.length ? [h('div', { class: 'list' }, ...top)] : []),
      h('details', { class: 'muted small' }, h('summary', {}, `Усе, що збережено${rest.length ? `: ще ${rest.length}` : ''}`),
        h('div', { class: 'list' }, ...rest),
        h('pre', {}, Object.entries(b.raw).map(([q, a]) => `${q}: ${a}`).join('\n'))),
      ...(first ? [h('div', { class: 'row' }, this.undo?.(first) ?? null, forget(this.ctx, this.key, () => this.show(null)))] : []),
    );
  }
}

const VERDICT: Record<Verdict['st'], string> = {
  same: 'Прочитано назад: збігається із записаним.',
  differs: 'Прочитано назад: у блоці інше значення, ніж записане. Вимкніть і ввімкніть запалювання та перевірте ще раз.',
  unknown: 'База не дає способу звірити запис з прочитаним.',
};
function verdictBox(v: Verdict, now: Before): HTMLElement {
  if (Object.keys(now.raw).length === 0) return h('div', { class: 'warn' }, 'Після запису блок не віддав значень: звірити не вийшло. Відкрийте цей екран ще раз і порівняйте з «Було».');
  return h('div', { class: v.st === 'same' ? 'ok' : 'warn' },
    v.st === 'unknown' ? `${VERDICT.unknown} ${v.changed ? `Змінилось значень: ${v.changed}, вони нижче.` : 'Жодне з прочитаних значень не змінилось.'}` : VERDICT[v.st]);
}

/** A block that wants its key first: the base has none, and nothing here tries to find one. */
const NEEDS_KEY = ['33', '35', '36', '37'];
export function refusal(rsp: string): string {
  const t = negativeText(rsp);
  if (!t) return '';
  return `Блок відмовив, ${t}.${NEEDS_KEY.includes(rsp.slice(4, 6)) ? ' Для цього блок вимагає доступу, якого в базі pyren немає. Застосунок його не підбирає.' : ''}`;
}

/** One request that did not end as wanted, in words. */
export function stepText(s: Step): string {
  if (s.ok) return s.status;
  if (s.end === 'running') return s.why || s.status;
  if (/^7F..78/.test(s.response)) return 'Блок прийняв запит, але не сказав, чи виконав його.';
  if (s.why) return `${s.why.replace(/^./, (c) => c.toUpperCase())}.${s.end === 'unknown' ? ' Чи дійшов запит до блока, невідомо.' : ''}`;
  if (s.response) return refusal(s.response) || s.status || `Блок відповів: ${s.response}`;
  return s.request.startsWith('11') ? 'Блок не відповів: після скидання він міг перезапуститись. Звірте значення нижче.' : 'Блок не відповів. Перевірте, чи ввімкнено запалювання.';
}
const inLogSteps = (what: string, r: CommandResult): void => {
  for (const s of r.steps) log(`${what}${s.request} -> ${s.response || s.why || 'немає відповіді'} ${s.status} ${negativeText(s.response)}`);
  if (r.left.length) log(`${what}не надіслано: ${r.left.join(' ')}`);
};
/** The block has, or may have, done something of it: what it holds now is worth reading. */
export const mayHaveDone = (r: CommandResult): boolean => r.steps.some((s) => s.end !== 'refused');

/** What became of the requests: how many were done, which is not known, which never left. */
export function outcome(r: CommandResult, writes: boolean): HTMLElement[] {
  const all = r.steps.length + r.left.length;
  const done = r.steps.filter((s) => s.ok).length;
  const unknown = r.steps.some((s) => s.end === 'unknown');
  const word = writes ? 'Записано' : 'Виконано';
  const part = done > 0 ? `${word} частково: ${done} з ${all}` : '';
  const head = r.ok ? 'Виконано'
    : unknown ? `Невідомо, чи ${writes ? 'записано' : 'виконано'}${part ? `. ${part}` : ''}`
      : r.running ? (r.stopped ? 'Зупинено: тест міг ще тривати' : 'Блок ще виконує тест, результату не дочекались')
        : part || (r.stopped ? 'Зупинено, нічого не надіслано' : 'Не виконано');
  return [
    h('h3', {}, head),
    ...r.steps.map((s) => h('div', { class: s.ok ? 'ok' : s.end === 'refused' ? 'error' : 'warn' }, h('pre', {}, `${s.request}\n→ ${s.response || 'немає відповіді'}`), stepText(s) || null)),
    ...(r.left.length ? [h('div', { class: 'warn' }, 'Не надіслано:', h('pre', {}, r.left.join('\n')))] : []),
  ];
}

/**
 * A command from its button to what the block has after it: what is there now is read and kept, the question is asked,
 * the requests go to this block alone, and after anything but a plain refusal it is all read again.
 */
export interface Job {
  title: string;
  yes?: string;
  plan: CommandPlan;
  param: string;
  /** The requests, once the block's present values are read. */
  reqs: (before: Before | null) => string[];
  /** The base's name of the value picked, '' none. */
  input?: string;
  body: (before: Before | null) => (HTMLElement | null)[];
}
export async function perform(ctx: EcuCtx, command: Command, kept: Kept, job: Job, result: HTMLElement): Promise<{ res: CommandResult; before: Before | null; after: Before | null } | null> {
  return hold(async () => {
    const before = kept.any ? await kept.read() : null;
    const stop = closed(ctx.def, command) || kept.stop(command, before);
    if (stop) {
      result.replaceChildren(h('div', { class: 'error' }, stop));
      return null;
    }
    const reqs = job.reqs(before);
    const ok = await dialog(job.title, [...risks(ctx, command), ...job.body(before), h('p', { class: 'muted small' }, 'Буде надіслано:'), h('pre', {}, reqs.join('\n'))],
      [{ label: 'Скасувати' }, { label: job.yes ?? 'Виконати', danger: true }]);
    if (ok !== 1 || !(await boardArmFor(reqs))) return null;
    log(`# команда ${command.codeMR} ${command.label}`);
    const live = h('pre', {}, reqs[0]);
    result.replaceChildren(h('h3', {}, 'Виконується…'), live);
    let res: CommandResult;
    try {
      res = await ctx.session.execCommand(job.plan, job.param, kept.copy(before, reqs, job.input), (req, rsp, status) => {
        live.textContent = `${req}\n→ ${rsp || 'немає відповіді'}${status ? ` · ${status}` : ''}`;
      }, reqs);
    } catch (e) {
      result.replaceChildren(h('h3', {}, 'Не виконано'), h('div', { class: 'error' }, message(e)));
      throw e;
    }
    inLogSteps('', res);
    const writes = reqs.some((r) => writeId(r) !== '');
    const said = outcome(res, writes);
    let after: Before | null = null;
    if (before && mayHaveDone(res)) {
      result.replaceChildren(...said, h('p', { class: 'muted' }, 'Читаю назад…'));
      after = await kept.after(before);
      const went = res.steps.filter((s) => s.end !== 'refused').map((s) => s.request);
      if (writes) said.push(verdictBox(verify(command, went, res.left.length ? '' : job.input ?? '', before, after), after));
    }
    result.replaceChildren(...said);
    return { res, before, after };
  });
}

/**
 * The way back of a command: its first write's requests with the record the block had then, or the value of its list
 * the block had then. In words when neither can be told.
 */
export function wayBack(ctx: EcuCtx, command: Command, first: Before & Sent, kept: () => Kept, result: HTMLElement): HTMLElement {
  const { def, session } = ctx;
  const old = currentInput(command, first);
  const whole = first.sent ? restore(first.sent, first) : null;
  if (!whole && !old) {
    return h('p', { class: 'muted small grow' }, replaces(def, command)
      ? 'Кнопкою це не повернути: блок віддає ці дані не в тому вигляді, у якому їх пише команда. Щоб повернути, виконайте команди з тими значеннями, що під «Було».'
      : 'Кнопкою це не повернути.');
  }
  return h('button', { class: 'danger', onclick: act(async () => {
    const plan = await session.planCommand(command);
    const param = whole ? '' : session.inputParam(plan, old);
    await perform(ctx, command, kept(), {
      title: 'Повернути, як було до першого запису?', plan, param, input: old,
      reqs: () => whole ?? keepRest(def, command, session.preview(plan, param), first),
      body: (now) => [
        h('p', {}, `Прочитане ${first.at.slice(0, 16).replace('T', ' ')}.`),
        h('div', { class: 'list' }, ...first.rows.slice(0, first.own).map((r, i) => h('div', { class: 'item' }, h('span', { class: 'grow small' }, r.label), h('span', { class: 'value' }, `${now?.rows[i]?.text || '—'} → ${r.text || '—'}`)))),
      ],
    }, result);
  }, result) }, 'Повернути, як було');
}

export const risks = (ctx: EcuCtx, command: Command) => risksOf(ctx.def, command).map((r) => h('div', { class: r === 'airbag' ? 'error' : 'warn' }, RISK_TEXT[r]));

// --- VIN writing scenario (pyren's scen_ecri_codevin) ---------------------------------------

async function vinScenario(ctx: EcuCtx, command: Command, root: HTMLElement): Promise<void> {
  const { def, session } = ctx;
  const { pack } = needDb();
  const file = `scn/${command.scenario.split('#')[1]?.trim().toLowerCase()}`;
  if (!pack.has(file)) throw new Error('у базі немає даних цього сценарію');
  const params: Record<string, string> = {};
  const doc = browserXml(await pack.text(file));
  for (const p of Array.from(doc.getElementsByTagName('ScmParam'))) params[p.getAttribute('name') ?? ''] = p.getAttribute('value') ?? '';
  const byCodeMR = <T extends { codeMR: string; agcdRef: string }>(items: Record<string, T>, code: string) =>
    Object.values(items).find((x) => x.codeMR === code || x.agcdRef === code);
  const write = byCodeMR(def.commands, params.ConfigurationName ?? '');
  const ident = byCodeMR(def.identifications, params.identVIN ?? '');
  if (!write) throw new Error('у блоці немає команди запису VIN');
  const msg = (key: string) => db.texts[params[key] ?? ''] ?? '';
  const no = closed(def, write);
  if (no) return void root.append(h('div', { class: 'error' }, no));

  const result = h('div', {});
  const kept: Kept = new Kept(ctx, write.name, (first) => wayBack(ctx, write, first, () => kept, result));
  const current = h('span', { class: 'value' }, '…');
  const showVin = async (): Promise<string> => {
    if (!ident) return '';
    const ref = { name: ident.name, type: 'Identification' };
    const r = readDataRef(def, ref, { hex: await session.read([ref], { fresh: true }) });
    current.textContent = r?.ok ? r.text : '—';
    return r?.ok ? r.text : '';
  };
  const input = h('input', { placeholder: 'новий VIN, 17 знаків', autocapitalize: 'characters', autocomplete: 'off', spellcheck: false, maxlength: 17 });
  let writeVin!: HTMLButtonElement;
  root.append(
    msg('TextTitre') ? h('p', {}, msg('TextTitre')) : '',
    msg('MessageBox3') ? h('div', { class: 'warn' }, msg('MessageBox3')) : '',
    h('div', { class: 'list' }, h('div', { class: 'item' }, h('span', { class: 'grow' }, ident?.label || 'VIN'), current)),
    h('div', { class: 'row' }, input),
    h('div', { class: 'row' }, (writeVin = h('button', { class: 'danger', onclick: act(async () => {
      const plan = await session.planCommand(write);
      const param = encodeParam(input.value, 'VIN', 0);
      const vin = input.value.trim().toUpperCase();
      const old = await showVin();
      const did = await perform(ctx, write, kept, { title: 'Записати VIN?', yes: 'Записати', plan, param, reqs: () => session.preview(plan, param), body: () => [
        command.prerequisite ? h('div', { class: 'warn' }, command.prerequisite) : null,
        h('div', { class: 'list' },
          h('div', { class: 'item' }, h('span', { class: 'grow' }, 'Зараз у блоці'), h('span', { class: 'value' }, old || 'не прочитано')),
          h('div', { class: 'item' }, h('span', { class: 'grow' }, 'Буде записано'), h('span', { class: 'value' }, vin))),
        old ? null : h('div', { class: 'warn' }, 'У блоці зараз немає VIN, який можна показати: блок порожній або база не вміє його прочитати.'),
      ] }, result);
      if (!did?.after) return;
      const got = await showVin();
      result.append(h('div', { class: got === vin ? 'ok' : 'warn' }, got === vin ? `Прочитано назад: ${got}, збігається.` : got ? `Прочитано назад: ${got}. Це не те, що записано.` : 'Після запису VIN не прочитався: звірити не вийшло.'));
    }, result) }, 'Записати VIN'))),
    result,
    kept.el,
  );
  const arm = armRow([{ el: writeVin }]);
  if (arm) result.before(arm);
  await showVin();
}

// --- commands -------------------------------------------------------------------------------

function commandView(ctx: EcuCtx, command: Command): View {
  // No way leads here for a command that is not offered; should one appear, it ends here.
  if (!offer(ctx)(command.name)) return { title: () => command.label || command.name, render: (root) => void root.append(h('div', { class: 'error' }, 'Цю команду в цій вкладці вимкнено.')) };
  const { session } = ctx;
  const test = isActuatorTest(ctx.def, command.name);
  const isReset = command.serviceIds.some((id) => /^11/.test(ctx.def.services[id]?.startReq ?? ''));
  const writes = command.serviceIds.some((id) => writeId(ctx.def.services[id]?.startReq ?? '') !== '');
  const reqs = command.serviceIds.map((id) => ctx.def.services[id]?.startReq.toUpperCase() ?? '');
  const conditions = () => [
    ...risks(ctx, command),
    reqs.includes(RESET) ? h('div', { class: 'error' }, 'Це стирає ВСЕ навчене блоком мотора разом, а не лише заслінку: її упори, відпущену педаль, холостий хід, суміш, маховик. Назад цього не повернути: блок навчається наново.') : null,
    reqs.some((r) => r.startsWith('14')) ? h('div', { class: 'warn' }, 'Блок забуде всі запам\'ятовані несправності, копії не буде: назад їх не повернути.') : null,
    ctx.ecu.tx.toUpperCase() === '74B' && reqs.some((r) => /^3004200[12]$/.test(r)) ? h('div', { class: 'error' }, 'Вікна поїдуть самі, без кнопки. Приберіть з отворів руки, дітей і речі. Зупинити їх звідси не можна.') : null,
    command.prerequisite
      ? h('div', { class: 'warn' }, command.prerequisite)
      : test ? h('div', { class: 'warn' }, 'Запалювання ввімкнено, двигун заглушено, авто стоїть.') : null,
    test ? h('p', { class: 'muted small' }, 'Тест нічого не записує в блок: копії немає, повертати нічого.') : null,
    test && hasNoStop(ctx.def, command.name) ? h('p', { class: 'muted small' }, 'Команди зупинки для цього тесту в базі немає.') : null,
  ];
  return {
    title: () => command.label || command.name,
    async render(root) {
      root.append(h('p', { class: 'muted small' }, `${command.codeMR} · ${command.name}${command.type ? ` · ${command.type}` : ''}`));
      root.append(...conditions().filter((x) => x !== null));
      if (/scen_ecri_codevin#/i.test(command.scenario)) return vinScenario(ctx, command, root);
      if (command.scenario) return scenarioScreen(ctx, command, root);
      const plan = await session.planCommand(command);
      if (plan.services.length === 0) {
        root.append(h('p', { class: 'muted' }, 'У базі pyren ця команда не має запитів до блока: надсилати нічого, pyren теж її не виконує.'));
        return;
      }
      const never = plan.services.filter((s) => boardNever(s.request)).map((s) => s.request);
      if (never.length) {
        root.append(h('div', { class: 'error' }, `Плата MegaOpen не пропускає цю команду (${never.join(', ')}). Потрібна нова прошивка плати.`));
        return;
      }
      const no = closed(ctx.def, command);
      const result = h('div', {});
      const kept: Kept = new Kept(ctx, command.name, writes ? (first) => wayBack(ctx, command, first, () => kept, result) : null);

      let cleanup: void | (() => void);
      if (command.datarefs.length) {
        const box = h('div', {});
        root.append(h('h3', {}, 'Зараз'), box);
        cleanup = (await valuesView('', ctx, [{ refs: command.datarefs }]).render(box)) ?? undefined;
      }

      const inputs = Object.entries(command.inputs).sort(([a], [b]) => a.localeCompare(b));
      let chosen = '';
      const choice = h('div', { class: 'list' });
      const typedNow = plan.needsTyped && !plan.size && kept.any ? await kept.read() : null;
      const now = inputs.length && kept.any ? currentInput(command, await kept.read()) : '';
      for (const [value, label] of inputs) {
        const b = h('button', { class: 'item', onclick: () => {
          chosen = value;
          for (const c of Array.from(choice.children)) c.classList.remove('picked');
          b.classList.add('picked');
        } }, h('span', { class: 'code' }, value), h('span', { class: 'grow' }, label), value === now ? h('span', { class: 'value' }, 'зараз') : null);
        choice.append(b);
      }
      const type = h('select', {}, ...(['HEX', 'DEC', 'ASCII', 'VIN'] as ParamType[]).map((x) => h('option', {}, x)));
      const first = ctx.def.services[command.serviceIds.find((id) => ctx.def.services[id]?.params.length) ?? ''];
      const isVin = /^(3B81|2EF190)/i.test(first?.startReq ?? '');
      if (isVin) type.disabled = true;
      type.value = isVin ? 'VIN' : first?.params[0]?.type === 'a' ? 'ASCII' : 'HEX';
      // A value of a wrong length would shift the record: without one known, nothing is typed.
      const size = isVin ? 0 : plan.size || typedSize(ctx.def, command, typedNow);
      const noSize = plan.needsTyped && writes && !isVin && !size && !no
        ? 'Запис закрито: ні база, ні блок не кажуть, скільки байтів має це значення.' : '';
      const typed = h('input', { placeholder: size ? `значення, ${size} байт(ів)` : 'значення', autocapitalize: 'characters', autocomplete: 'off', spellcheck: false });
      if (inputs.length) root.append(h('h3', {}, 'Вибери значення'), choice);
      if (plan.needsTyped) root.append(h('h3', {}, 'Параметр'), h('div', { class: 'row' }, type, typed));

      const run = h('button', { class: 'danger', onclick: act(async () => {
        // The record a value is packed into is read now, not when the screen was opened.
        const fresh = await session.planCommand(command);
        let param = '';
        if (inputs.length) {
          if (!chosen) throw new Error('спершу вибери значення');
          param = session.inputParam(fresh, chosen);
        } else if (plan.needsTyped) {
          param = encodeParam(typed.value, type.value as ParamType, size);
        }
        await perform(ctx, command, kept, {
          title: test ? 'Запустити тест?' : 'Виконати команду?', plan: fresh, param, input: inputs.length ? chosen : '',
          reqs: (before) => keepRest(ctx.def, command, session.preview(fresh, param), before),
          body: (before) => {
            const own = before?.rows.slice(0, before.own) ?? [];
            const unread = own.filter((r) => !r.text).length;
            const more = before ? before.rows.length - before.own : 0;
            return [h('p', {}, command.label), ...conditions().slice(risks(ctx, command).length),
            isReset ? h('p', { class: 'muted small' }, 'Теперішні значення збережуться на цьому екрані лише для порівняння.') : null,
            own.length ? h('div', { class: 'list' }, ...own.map((r) => h('div', { class: 'item' }, h('span', { class: 'grow small' }, r.label), h('span', { class: 'value' }, r.text || 'не прочитано')))) : null,
            unread ? h('div', { class: 'warn' }, `Не прочитано значень: ${unread}. Їх не буде з чим порівняти.`) : null,
            more ? h('p', { class: 'muted small' }, `Перед записом збережеться ще ${more} значень цих самих даних блока.`) : null,
            ];
          },
        }, result);
      }, result) }, 'Виконати');
      const shut = no || noSize;
      if (shut) run.disabled = true;
      root.append(h('div', { class: 'row' }, run), shut ? h('div', { class: 'error' }, shut) : '', ...[shut ? null : armRow([{ el: run }])].filter((x) => x !== null), result, ...(shut ? [] : [kept.el]), h('p', { class: 'muted small' }, plan.services.map((s) => s.request + (s.params ? ' + параметр' : '')).join(' · ')));
      return () => cleanup?.();
    },
  };
}
