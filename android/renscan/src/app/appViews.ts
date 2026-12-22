/** Screens around the car: home, model choice, scan, ECU list, settings. */
import { ecuEntries, loadEcuDef } from '../db/ecuDef';
import type { VehicleModel, VehicleRef } from '../db/types';
import { browserXml } from '../db/xml';
import { BoardRefused } from '../diag/boardLink';
import { FAMILY_TEXT } from '../diag/families';
import { canTarget, deleteCar, demoCar, isoTarget, loadCars, saveCar, scanCar, type Car } from '../diag/scan';
import { EcuSession, faultCount, type CodeInfo } from '../diag/session';
import {
  act, boardStateText, fillPoll, confirm, conn, dialog, connListeners, currentLang, db, h, host, langs, log, refreshBoard, setLang,
  message, needDb, needLink, pop, push, refresh, replace, settings, texts, type View,
} from './core';
import { openEcu } from './ecuViews';

/**
 * The first screen is the car: its blocks (the home, with Scan and the settings, is
 * one Back away). With `tx`, that block is opened at once (the host led here from a fault it shows).
 */
export async function openCar(tx: string): Promise<void> {
  const car = loadCars()[0];
  if (!car) return;
  push(carView(car.id));
  const ecu = tx ? car.ecus.find((e) => e.tx.toUpperCase() === tx.toUpperCase()) : undefined;
  if (ecu) await openEcu(car, ecu);
}

export function homeView(): View {
  return {
    title: 'RenScan',
    render(root) {
      const demo = settings.demo.get();
      const card = h('div', { class: 'card' });
      const st = conn.boardStatus;
      if (demo) {
        card.append(h('div', {}, 'Демо-режим: без плати, блоки відповідають з дампів або нулями.'));
      } else if (st) {
        // The board is the app's: only its state, and who else holds the bus.
        card.append(
          h('div', { class: 'row between' },
            h('span', { class: st.link && !st.holder ? 'ok' : 'error' }, `Плата MegaOpen: ${boardStateText(st)}`),
            st.holder ? h('button', { onclick: act(async () => {
              host.kick();
              await refreshBoard();
            }) }, 'Відключити її') : null),
        );
      }
      root.append(card);

      if (!db.index) {
        root.append(h('div', { class: 'warn' }, 'База не завантажена.'));
      }

      const cars = loadCars();
      root.append(h('h3', {}, 'Мої авто'));
      if (cars.length === 0) root.append(h('p', { class: 'muted' }, 'Ще немає. Проскануй авто, і воно збережеться тут разом зі знайденими блоками.'));
      const list = h('div', { class: 'list' });
      for (const car of cars) {
        list.append(
          h('button', { class: 'item', onclick: () => push(carView(car.id)) },
            h('span', { class: 'grow' },
              h('div', {}, car.note || car.title),
              h('div', { class: 'muted small' }, `${car.note ? `${car.title} · ` : ''}${car.ecus.length} блоків · ${car.scanned.slice(0, 10)}${car.can2 ? ' · CAN2' : ''}`)),
            h('span', { class: 'chev' }, '›')),
        );
      }
      root.append(list);
      root.append(
        h('div', { class: 'row' },
          h('button', { class: 'primary', onclick: act(() => {
            needDb();
            if (!settings.demo.get()) needLink();
            const { index } = needDb();
            push(index.vehicles.length === 1 ? scanView(index.vehicles[0]) : modelsView());
          }) }, 'Сканувати авто'),
          h('button', { onclick: () => push(settingsView()) }, 'Налаштування')),
      );
      const l = () => refresh();
      connListeners.add(l);
      return () => connListeners.delete(l);
    },
  };
}

function modelsView(): View {
  return {
    title: 'Модель авто',
    render(root) {
      const { index } = needDb();
      const models = [...index.vehicles].sort((a, b) => a.name.localeCompare(b.name));
      const list = h('div', { class: 'list' });
      const draw = (filter: string) => {
        const f = filter.trim().toLowerCase();
        list.replaceChildren(
          ...models
            .filter((m) => !f || `${m.code} ${m.name}`.toLowerCase().includes(f))
            .map((m) =>
              h('button', { class: 'item', onclick: () => replace(scanView(m)) },
                h('span', { class: 'code' }, m.code), h('span', { class: 'grow' }, m.name), h('span', { class: 'chev' }, '›'))),
        );
      };
      const search = h('input', { placeholder: 'пошук: megane, X84, duster…', autocomplete: 'off', spellcheck: false, oninput: () => draw(search.value) });
      root.append(h('div', { class: 'row' }, search), list);
      draw('');
    },
  };
}

function scanView(ref: VehicleRef): View {
  return {
    title: `Скан: ${ref.name}`,
    render(root) {
      const { pack, index } = needDb();
      let cancelled = false;
      const bar = h('progress', { max: 1, value: 0 });
      const line = h('div', { class: 'muted' }, 'Готуюсь…');
      const found = h('div', { class: 'list' });
      root.append(
        h('p', {}, 'Запалювання має бути увімкнене.'),
        bar, line, found,
        h('div', { class: 'row' }, h('button', { onclick: () => {
          cancelled = true;
          line.textContent = 'Зупиняю…';
        } }, 'Зупинити')),
      );
      void (async () => {
        host.scan(true); // the app's own polls wait while the whole car is asked
        try {
          const model = await pack.json<VehicleModel>(`veh/${ref.file}`);
          log(`# скан ${ref.code} ${ref.name}`);
          const ecus = settings.demo.get()
            ? demoCar(model, index, (info) => !!ecuEntries(pack, info))
            : await scanCar(model, index, needLink(), {
                cancelled: () => cancelled,
                onProgress: (done, total, got, current) => {
                  bar.max = Math.max(total, 1);
                  bar.value = done;
                  line.textContent = `${done}/${total} · знайдено ${got.length}${current ? ` · ${current}` : ''}`;
                  found.replaceChildren(...got.map((e) => h('div', { class: 'item' }, h('span', { class: 'grow' }, e.doc), h('span', { class: 'chip' }, e.bus.toUpperCase()))));
                },
              });
          log(`# скан завершено: ${ecus.map((e) => `${e.name}(${e.doc})`).join(', ') || 'нічого'}`);
          if (ecus.length === 0) {
            line.textContent = cancelled ? 'Зупинено, блоків не знайдено.' : 'Жоден блок не відповів. Перевір запалювання і чи та модель.';
            return;
          }
          const car: Car = {
            id: Date.now().toString(36),
            title: `${ref.name} (${ref.code})`,
            file: ref.file,
            can2: false,
            scanned: new Date().toISOString(),
            vin: '',
            note: '',
            ecus,
          };
          saveCar(car);
          await fillPoll(car);
          if (!settings.demo.get()) await readCounts(car, (doc) => (line.textContent = `Читаю помилки: ${doc}`)).catch((e: unknown) => log(message(e), 'err'));
          replace(carView(car.id));
        } catch (e) {
          line.textContent = `Помилка: ${message(e)}`;
          log(message(e), 'err');
        } finally {
          host.scan(false);
        }
      })();
      return () => {
        cancelled = true;
      };
    },
  };
}

/**
 * Each block's faults read as its own page reads them (flags too), so the list says what the page
 * shows. One that did not answer is "not read", never "none".
 */
async function readCounts(car: Car, onEcu: (doc: string) => void): Promise<void> {
  const link = needLink();
  const { pack, index } = needDb();
  const t = await texts();
  let bus = '';
  for (const ecu of car.ecus) {
    const info = index.ecus[ecu.name];
    if (!info || !ecuEntries(pack, info) || (link.reaches && !link.reaches(ecu.bus, ecu.tx, ecu.brp))) continue;
    onEcu(ecu.doc);
    ecu.dtc = '?';
    delete ecu.dtcNow;
    if (ecu.bus !== bus) await (ecu.bus === 'can' ? link.initCan() : link.initIso());
    bus = ecu.bus;
    if (ecu.bus === 'can') await link.openCan(canTarget(ecu));
    else if (!(await link.openIso(isoTarget(info)))) continue;
    if (!(await link.startSession(info.startDiagReq)) && info.startDiagReq) continue;
    const session = new EcuSession(await loadEcuDef(pack, info, t, browserXml), link);
    session.codeInfo = (rsp) => JSON.parse(host.codes(ecu.tx, rsp)) as CodeInfo[];
    session.extraRequest = host.codesRequest(ecu.tx);
    try {
      Object.assign(ecu, faultCount(await session.readFaults()));
    } catch (e) {
      if (e instanceof BoardRefused) throw e; // the board, not the block
      log(`${ecu.doc}: ${message(e)}`, 'err');
    }
  }
  saveCar(car);
}

function carView(id: string): View {
  return {
    title: 'Блоки авто',
    async render(root) {
      const car = loadCars().find((c) => c.id === id);
      if (!car) {
        root.append(h('p', { class: 'muted' }, 'Це авто видалено.'));
        return;
      }
      const t = await texts();
      root.append(
        h('h2', {}, car.note || car.title),
        h('p', { class: 'muted small' }, `${car.title} · скановано ${car.scanned.slice(0, 16).replace('T', ' ')}${car.can2 ? ' · CAN2' : ''}`),
      );
      const list = h('div', { class: 'list' });
      for (const ecu of car.ecus) {
        const family = t[FAMILY_TEXT[ecu.idf] ?? ''] ?? `Сімейство ${ecu.idf}`;
        const n = Number(ecu.dtc);
        const busy = h('span', { class: 'chev' }, '›');
        list.append(
          h('button', { class: 'item', onclick: act(async () => {
            busy.textContent = '…';
            try {
              await openEcu(car, ecu);
            } finally {
              busy.textContent = '›';
            }
          }) },
            h('span', { class: 'grow' }, h('div', {}, family), h('div', { class: 'muted small' }, `${ecu.doc} · ${ecu.name} · ${ecu.stdType} · ${ecu.bus === 'can' ? 'CAN' : 'K-line'}`)),
            h('span', { class: `chip ${n > 0 && ecu.dtcNow !== 0 ? 'bad' : ''}` }, Number.isNaN(n) ? 'не прочитано' : n === 0 ? 'OK' : ecu.dtcNow === 0 ? `збережено ${n}` : `DTC ${n}`),
            busy),
        );
      }
      const recount = h('button', { onclick: act(async () => {
        recount.disabled = true;
        try {
          await readCounts(car, (doc) => (recount.textContent = `Читаю: ${doc}`));
        } finally {
          recount.disabled = false;
          refresh();
        }
      }) }, 'Перечитати помилки');
      root.append(
        list,
        h('div', { class: 'row' },
          settings.demo.get() ? null : recount,
          h('button', { onclick: act(async () => {
            const input = h('input', { value: car.note, placeholder: 'напр. Меган кабріо, держномер' });
            if ((await dialog('Назва авто', [input], [{ label: 'Скасувати' }, { label: 'Зберегти' }])) !== 1) return;
            car.note = input.value.trim();
            saveCar(car);
            refresh();
          }) }, 'Назвати'),
          h('button', { class: 'danger', onclick: act(async () => {
            if (!(await confirm('Видалити авто?', 'Список блоків зникне, авто треба буде сканувати знову.', 'Видалити', true))) return;
            deleteCar(car.id);
            pop();
          }) }, 'Видалити')),
        h('p', { class: 'muted small' }, 'Щоб знайти блоки заново, проскануй авто ще раз з головного екрана.'),
      );
    },
  };
}

function settingsView(): View {
  return {
    title: 'Налаштування',
    render(root) {
      const toggle = (label: string, note: string, s: { get(): boolean; set(v: boolean): void }) => {
        const box = h('input', { type: 'checkbox', checked: s.get(), onchange: () => s.set(box.checked) });
        return h('label', { class: 'item' }, h('span', { class: 'grow' }, h('div', {}, label), h('div', { class: 'muted small' }, note)), box);
      };

      // database
      const lang: HTMLSelectElement = h('select', { onchange: act(() => setLang(lang.value)) }, ...langs().map((l) => h('option', { selected: l === currentLang() }, l)));
      root.append(
        h('h3', {}, 'База'),
        // The database is the app's own: nothing to pick, nothing to delete.
        h('p', { class: db.index ? 'ok' : 'muted' }, db.index ? `${db.index.vehicles.length} моделей · ${Object.keys(db.index.ecus).length} блоків` : 'не завантажена'),
        h('div', { class: 'row' }, h('span', {}, 'Мова текстів'), lang),
      );

      root.append(
        h('h3', {}, 'Режими'),
        h('div', { class: 'list' },
          toggle('Демо-режим', 'Без плати: блоки відповідають зі збережених дампів або нулями.', settings.demo),
          toggle('Показувати підказки', 'Довідковий текст з бази під кожним значенням.', settings.verbose)),
      );
      root.append(h('p', { class: 'muted small' }, `RenScan ${__APP_VERSION__}`));
    },
  };
}
