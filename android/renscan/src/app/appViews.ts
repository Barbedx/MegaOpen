/** Screens around the car: home, model choice, scan, ECU list, settings. */
import { ecuEntries } from '../db/ecuDef';
import type { VehicleModel, VehicleRef } from '../db/types';
import { FAMILY_TEXT } from '../diag/families';
import { canTarget, deleteCar, demoCar, dtcCount, dtcRequest, isoTarget, loadCars, saveCar, scanCar, type Car } from '../diag/scan';
import {
  act, boardStateText, fillPoll, moving, STOP_FIRST, confirm, conn, dialog, connListeners, currentLang, db, h, host, langs, log, refreshBoard, setLang,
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
          h('button', { class: 'primary', disabled: moving(), onclick: act(() => {
            needDb();
            if (!settings.demo.get()) needLink();
            const { index } = needDb();
            push(index.vehicles.length === 1 ? scanView(index.vehicles[0]) : modelsView());
          }) }, 'Сканувати авто'),
          h('button', { onclick: () => push(settingsView()) }, 'Налаштування')),
        ...(moving() ? [h('p', { class: 'muted small' }, `${STOP_FIRST}, щоб сканувати.`)] : []),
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
            ecu.dtc === 'N/A' ? null : h('span', { class: `chip ${n > 0 ? 'bad' : ''}` }, n > 0 ? `DTC ${n}` : 'OK'),
            busy),
        );
      }
      const recount = h('button', { onclick: act(async () => {
        const link = needLink();
        const { index } = needDb();
        recount.disabled = true;
        try {
          let bus = '';
          for (const ecu of car.ecus) {
            const info = index.ecus[ecu.name];
            const req = dtcRequest(ecu.stdType);
            if (!info || !req || (link.reaches && !link.reaches(ecu.bus, ecu.tx, ecu.brp))) continue;
            recount.textContent = `Читаю: ${ecu.doc}`;
            if (ecu.bus !== bus) await (ecu.bus === 'can' ? link.initCan() : link.initIso());
            bus = ecu.bus;
            if (ecu.bus === 'can') await link.openCan(canTarget(ecu));
            else if (!(await link.openIso(isoTarget(info)))) continue;
            await link.startSession(info.startDiagReq);
            ecu.dtc = dtcCount(ecu.stdType, await link.slow(() => link.request(req, { cache: false })));
          }
          saveCar(car);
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
