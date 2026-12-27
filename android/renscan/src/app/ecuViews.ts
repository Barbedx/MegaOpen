/** Screens for working with one ECU: menu, live values, faults, commands. */
import { ecuEntries, loadEcuDef, type Command, type DataRef, type EcuDef, type Screen } from '../db/ecuDef';
import { readDataRef } from '../db/values';
import { graft } from '../db/graft';
import { functionOffered, hasNoStop, isActuatorTest, offerOf, offeredRefs, screenOffered } from '../diag/offer';
import { currentInput, hollow, keepRest, readBefore, replaces, touched, unread, verify, writeId, type Before, type Touched, type Verdict } from '../diag/before';
import { blockKey, keepFirst, keptStore, loadKept, saidBy, type First } from '../diag/kept';
import { RISK_TEXT, risksOf } from '../diag/risk';
import { boardNever } from '../diag/boardLink';
import { browserXml } from '../db/xml';
import { DemoLink, negativeText, type Copy } from '../diag/link';
import { canTarget, isoTarget, type Car, type CarEcu, saveCar } from '../diag/scan';
import { WATCH_NO, watchAsk, watchedAs, type WatchAsk } from '../diag/watch';
import { demoShape, EcuSession, encodeParam, faultCount, parseDump, udsStatusBits, type CodeInfo, type CommandResult, type FaultHit, type FaultList, type ParamType } from '../diag/session';
import { ddtMenu } from './ddtViews';
import { scenarioScreen } from './scenarioViews';
import { act, armRow, boardArmFor, confirm, db, dialog, h, host, log, message, needDb, needLink, push, refresh, relang, say, settings, sleep, texts, toast, type Text, type View } from './core';

export interface EcuCtx {
  car: Car;
  ecu: CarEcu;
  def: EcuDef;
  session: EcuSession;
  /** Active mask states, or null when the ECU has no masks (then nothing is hidden). */
  masks: Set<string> | null;
  /** This block of this car (diag/kept.ts): what a write keeps is its alone. */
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

/** Which commands of this ECU are on the screens (diag/offer.ts): those the host asks for. */
const offer = (ctx: EcuCtx) => offerOf(host.commands());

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
  const block = blockKey(car.id, ecu.tx, await saidBy((r) => session.link.request(r)));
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
            if (!(await confirm('Стерти несправності?', 'Блок забуде всі запам\'ятовані несправності. Присутні з\'являться знову.', 'Стерти', true))) return;
            const plan = await session.planCommand(erase);
            if (!(await boardArmFor(session.preview(plan, '')))) return;
            const res = await session.execCommand(plan, '', { none: 'стирання несправностей' });
            for (const s of res.steps) log(`стирання: ${s.request} -> ${s.response || 'немає відповіді'} ${negativeText(s.response)}`);
            toast(res.ok ? 'несправності стерто' : `блок відмовив: ${negativeText(res.steps[res.steps.length - 1]?.response ?? '') || 'немає відповіді'}`, !res.ok);
            refresh();
          }) }, 'Стерти несправності');
      root.append(h('div', { class: 'row' }, h('button', { onclick: () => refresh() }, 'Оновити'), clear));
      if (!erase) root.append(h('p', { class: 'muted small' }, 'У цього блока немає команди стирання.'));
      else root.append(...[armRow([{ el: clear }])].filter((x) => x !== null));
      if (warning) root.append(h('div', { class: 'error' }, warning));
      if (withheld.length > 0) root.append(h('p', { class: 'muted small' }, `Не питаємо: ${withheld.join(', ')}. У тій самій відповіді блока секрети ключа.`));
      if (hits.length === 0) {
        if (!warning) root.append(h('p', { class: 'ok' }, 'Несправностей немає.'));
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
    },
  };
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
export function forget(key: string, redraw: () => void): HTMLElement {
  return h('button', { class: 'small-btn', onclick: act(async () => {
    if (!(await confirm('Забути ці значення?', 'Це те, що було в блоці перед першим записом. Перед наступним записом збережеться те, що в блоці тоді.', 'Забути', true))) return;
    keptStore.removeItem(key);
    redraw();
  }) }, 'Забути');
}
const localTime = (): string => new Date(Date.now() - new Date().getTimezoneOffset() * 60000).toISOString();
const inLog = (b: Before): string =>
  `${b.rows.map((r) => `${r.code}=${r.text || '?'}`).join(', ')} · ${Object.entries(b.raw).map(([q, a]) => `${q}:${a}`).join(' ')}`;

/** The values before a command (kept in the app's file and the log), and what became of them. */
export class Kept {
  readonly el = h('div', {});
  private readonly ctx: EcuCtx;
  private readonly key: string;
  readonly what: Touched;
  constructor(ctx: EcuCtx, name: string) {
    this.ctx = ctx;
    this.key = `before.${ctx.block}.${ctx.def.info.name}.${name}`;
    this.what = touched(ctx.def, name);
    this.show(this.first);
  }

  /** What the block had before the first of these writes. */
  private get first(): Before | null {
    return loadKept<Before & First>(keptStore, this.key)[0] ?? null;
  }

  /** What stops a write: the base can read what it changes, and the block did not answer. '' nothing; a test changes nothing kept. */
  stop(command: Command, b: Before | null): string {
    const no = !b ? [] : replaces(this.ctx.def, command) ? unread(this.ctx.def, this.what, b)
      : this.any && !Object.keys(b.raw).length && !isActuatorTest(this.ctx.def, command.name) ? ['жодної відповіді'] : [];
    return no.length ? `Запис не зроблено: блок не віддав теперішніх даних (${no.join(', ')}), тож повернути їх було б нізвідки.` : '';
  }

  get any(): boolean {
    return this.what.refs.length + this.what.pages.length > 0;
  }

  read(): Promise<Before> {
    return readBefore(this.ctx.session, this.what, localTime());
  }

  /** What the link keeps before the command goes ([WriteGate]). */
  copy(b: Before | null): Copy {
    if (!b || !Object.keys(b.raw).length) return { none: this.any ? 'блок не віддав значень' : 'база не має чим їх прочитати' };
    return { keep: () => {
      keepFirst(keptStore, this.key, [{ ...b, id: 'first' }]);
      log(`було: ${inLog(b)}`);
      this.show(b);
    } };
  }

  /** The block may be starting again after the command: a few tries, then what there is. */
  async after(before: Before): Promise<Before> {
    let now = await this.read();
    for (let i = 0; i < 5 && Object.keys(now.raw).length === 0; i++) {
      await sleep(1000);
      now = await this.read();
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
      ...(first ? [h('div', { class: 'row' }, forget(this.key, () => this.show(null)))] : []),
    );
  }
}

const VERDICT: Record<Verdict['st'], string> = {
  same: 'Прочитано назад: збігається із записаним.',
  differs: 'Прочитано назад: у блоці інше значення, ніж записане. Вимкніть і ввімкніть запалювання та перевірте ще раз.',
  unknown: 'База не дає способу звірити запис з прочитаним.',
};
function verdictBox(v: Verdict, now: Before): HTMLElement {
  if (Object.keys(now.raw).length === 0) return h('div', { class: 'warn' }, 'Після запису блок не віддав значень: звірити не вийшло.');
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

  const kept = new Kept(ctx, write.name);
  const current = h('span', { class: 'value' }, '…');
  const showVin = async (): Promise<string> => {
    if (!ident) return '';
    const ref = { name: ident.name, type: 'Identification' };
    const r = readDataRef(def, ref, { hex: await session.read([ref], { fresh: true }) });
    current.textContent = r?.ok ? r.text : '—';
    return r?.ok ? r.text : '';
  };
  const input = h('input', { placeholder: 'новий VIN, 17 знаків', autocapitalize: 'characters', autocomplete: 'off', spellcheck: false, maxlength: 17 });
  const result = h('div', {});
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
      const reqs = session.preview(plan, param);
      const old = await showVin();
      const before = await kept.read();
      const stop = kept.stop(write, before);
      if (stop) return void result.replaceChildren(h('div', { class: 'error' }, stop));
      const ok = await dialog('Записати VIN?', [
        ...risks(ctx, command),
        command.prerequisite ? h('div', { class: 'warn' }, command.prerequisite) : null,
        h('div', { class: 'list' },
          h('div', { class: 'item' }, h('span', { class: 'grow' }, 'Зараз у блоці'), h('span', { class: 'value' }, old || 'не прочитано')),
          h('div', { class: 'item' }, h('span', { class: 'grow' }, 'Буде записано'), h('span', { class: 'value' }, vin))),
        old ? null : h('div', { class: 'warn' }, 'У блоці зараз немає VIN, який можна показати: блок порожній або база не вміє його прочитати.'),
        h('p', { class: 'muted small' }, 'Буде надіслано:'), h('pre', {}, reqs.join('\n')),
      ], [{ label: 'Скасувати' }, { label: 'Записати', danger: true }]);
      if (ok !== 1 || !(await boardArmFor(reqs))) return;
      log(`# запис VIN ${command.codeMR}: ${old || '?'} -> ${vin}`);
      const res = await session.execCommand(plan, param, kept.copy(before));
      for (const s of res.steps) log(`${s.request} -> ${s.response || 'немає відповіді'} ${negativeText(s.response)}`);
      const got = await showVin();
      const last = res.steps[res.steps.length - 1]?.response ?? '';
      if (res.ok) await kept.after(before);
      result.replaceChildren(
        h('div', { class: res.ok ? 'ok' : 'error' }, res.ok ? 'Блок прийняв запис.' : refusal(last) || 'Блок не відповів на запис.'),
        res.ok ? h('div', { class: got === vin ? 'ok' : 'warn' }, got === vin ? `Прочитано назад: ${got}, збігається.` : got ? `Прочитано назад: ${got}. Це не те, що записано.` : 'Після запису VIN не прочитався: звірити не вийшло.') : '',
      );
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
  const conditions = () => [
    ...risks(ctx, command),
    command.prerequisite
      ? h('div', { class: 'warn' }, command.prerequisite)
      : test ? h('div', { class: 'warn' }, 'Запалювання ввімкнено, двигун заглушено, авто стоїть.') : null,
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
      if (hollow(ctx.def, command)) {
        root.append(h('div', { class: 'error' }, `Запис закрито: у базі він без значень, у блок пішли б нулі (${plan.services.map((s) => s.request).join(', ')}).`));
        return;
      }
      const kept = new Kept(ctx, command.name);

      let cleanup: void | (() => void);
      if (command.datarefs.length) {
        const box = h('div', {});
        root.append(h('h3', {}, 'Зараз'), box);
        cleanup = (await valuesView('', ctx, [{ refs: command.datarefs }]).render(box)) ?? undefined;
      }

      const inputs = Object.entries(command.inputs).sort(([a], [b]) => a.localeCompare(b));
      let chosen = '';
      const choice = h('div', { class: 'list' });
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
      type.value = first?.startReq.toUpperCase().startsWith('3B81') ? 'VIN' : first?.params[0]?.type === 'a' ? 'ASCII' : 'HEX';
      const typed = h('input', { placeholder: plan.size ? `значення, ${plan.size} байт(ів)` : 'значення', autocapitalize: 'characters', autocomplete: 'off', spellcheck: false });
      if (inputs.length) root.append(h('h3', {}, 'Вибери значення'), choice);
      if (plan.needsTyped) root.append(h('h3', {}, 'Параметр'), h('div', { class: 'row' }, type, typed));

      const result = h('div', {});
      const run = h('button', { class: 'danger', onclick: act(async () => {
        let param = '';
        if (inputs.length) {
          if (!chosen) throw new Error('спершу вибери значення');
          param = session.inputParam(plan, chosen);
        } else if (plan.needsTyped) {
          param = encodeParam(typed.value, type.value as ParamType, plan.size);
        }
        const before = kept.any ? await kept.read() : null;
        const stop = kept.stop(command, before);
        if (stop) return void result.replaceChildren(h('div', { class: 'error' }, stop));
        const reqs = keepRest(ctx.def, command, session.preview(plan, param), before);
        const own = before?.rows.slice(0, before.own) ?? [];
        const unread = own.filter((r) => !r.text).length;
        const more = before ? before.rows.length - before.own : 0;
        const ok = await dialog(
          test ? 'Запустити тест?' : 'Виконати команду?',
          [h('p', {}, command.label), ...conditions(),
            isReset ? h('div', { class: 'warn' }, 'Скинуті навчені значення назад не записати: блок навчається наново. Теперішні збережуться на цьому екрані для порівняння.') : null,
            own.length ? h('div', { class: 'list' }, ...own.map((r) => h('div', { class: 'item' }, h('span', { class: 'grow small' }, r.label), h('span', { class: 'value' }, r.text || 'не прочитано')))) : null,
            unread ? h('div', { class: 'warn' }, `Не прочитано значень: ${unread}. Їх не буде з чим порівняти.`) : null,
            more ? h('p', { class: 'muted small' }, `Перед записом збережеться ще ${more} значень цих самих даних блока.`) : null,
            writes && !Object.keys(before?.raw ?? {}).length ? h('div', { class: 'warn' }, 'Теперішнього значення не прочитано: зберегти й звірити його не вийде.') : null,
            h('p', { class: 'muted small' }, 'Буде надіслано:'), h('pre', {}, reqs.join('\n'))],
          [{ label: 'Скасувати' }, { label: 'Виконати', danger: true }],
        );
        if (ok !== 1 || !(await boardArmFor(reqs))) return;
        log(`# команда ${command.codeMR} ${command.label}`);
        const live = h('pre', {}, reqs[0]);
        result.replaceChildren(h('h3', {}, 'Виконується…'), live);
        let res: CommandResult;
        try {
          res = await session.execCommand(plan, param, kept.copy(before), (req, rsp, status) => {
            live.textContent = `${req}\n→ ${rsp || 'немає відповіді'}${status ? ` · ${status}` : ''}`;
          }, reqs);
        } catch (e) {
          result.replaceChildren(h('h3', {}, 'Не виконано'), h('div', { class: 'error' }, message(e)));
          throw e;
        }
        result.replaceChildren(
          h('h3', {}, res.running ? 'Блок ще виконує тест, результату не дочекались' : res.ok ? 'Виконано' : res.steps.some((s) => s.ok) ? `Виконано частково: ${res.steps.filter((s) => s.ok).length} з ${res.steps.length}` : 'Не виконано'),
          ...res.steps.map((s) =>
            h('div', { class: s.ok ? 'ok' : res.running ? 'warn' : 'error' },
              h('pre', {}, `${s.request}\n→ ${s.response || 'немає відповіді'}`),
              refusal(s.response) || s.status || (s.response ? null : isReset ? 'Блок не відповів: після скидання він міг перезапуститись. Звірте значення нижче.' : 'Блок не відповів. Перевірте, чи ввімкнено запалювання.'))),
        );
        for (const s of res.steps) log(`${s.request} -> ${s.response || 'немає відповіді'} ${s.status} ${negativeText(s.response)}`);
        if (before && res.steps.some((s) => s.ok)) {
          const after = await kept.after(before);
          if (writes) result.append(verdictBox(verify(command, reqs, inputs.length ? chosen : '', before, after), after));
        }
      }) }, 'Виконати');
      root.append(h('div', { class: 'row' }, run), ...[armRow([{ el: run }])].filter((x) => x !== null), result, kept.el, h('p', { class: 'muted small' }, plan.services.map((s) => s.request + (s.params ? ' + параметр' : '')).join(' · ')));
      return () => cleanup?.();
    },
  };
}
