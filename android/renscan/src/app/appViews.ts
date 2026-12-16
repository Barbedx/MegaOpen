/** Screens around the car: home, model choice, scan, ECU list, terminal, settings. */
import { ecuEntries } from '../db/ecuDef';
import { deletePack, loadPack, savePack } from '../db/store';
import type { VehicleModel, VehicleRef } from '../db/types';
import { FAMILY_TEXT } from '../diag/families';
import { canTarget, deleteCar, demoCar, dtcCount, dtcRequest, isoTarget, loadCars, saveCar, scanCar, type Car } from '../diag/scan';
import { ADAPTER_TEST, runSteps } from '../elm/sequences';
import { clearLogPushToken, logPushSettings, saveLogPushSettings, uploadLog } from '../logUpload';
import {
  act, boardStateText, fillPoll, moving, STOP_FIRST, clearLog, confirm, conn, dialog, connect, connLabel, connListeners, currentLang, db, disconnect, h, host, isNative, langs, log, logLines, logListeners, refreshBoard, setLang,
  logText, message, needDb, dbOrigin, needLink, openDb, pop, push, refresh, replace, settings, texts, toast, type LogLine, type View,
} from './core';
import { openEcu } from './ecuViews';

async function sendLog(tag: string): Promise<void> {
  if (!logPushSettings().hasToken) throw new Error('спершу задай токен у Налаштування → Логи на GitHub');
  const path = await uploadLog(logText(), tag);
  log(`лог надіслано: ${path}`);
  toast('лог надіслано');
}

/**
 * Inside a host the first screen is the car: its blocks (the home, with Scan and the settings, is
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
      const label = connLabel();
      const card = h('div', { class: 'card' });
      const st = conn.boardStatus;
      if (demo) {
        card.append(h('div', {}, 'Демо-режим: без адаптера, блоки відповідають з дампів або нулями.'));
      } else if (host && st) {
        // In Companion the board is the app's: only its state, and who else holds the bus.
        card.append(
          h('div', { class: 'row between' },
            h('span', { class: st.link && !st.holder ? 'ok' : 'error' }, `Плата MegaOpen: ${boardStateText(st)}`),
            st.holder ? h('button', { onclick: act(async () => {
              host?.kick();
              await refreshBoard();
            }) }, 'Відключити її') : null),
        );
      } else if (label) {
        card.append(
          h('div', { class: 'row between' }, h('span', { class: 'ok' }, `Підключено: ${label}`), h('button', { onclick: () => disconnect() }, 'Відключити')),
        );
      } else {
        card.append(
          h('div', {}, 'Адаптер не підключено'),
          h('div', { class: 'row' },
            isNative() ? h('button', { onclick: act(() => connect('tcp')) }, `WiFi ${settings.host.get()}`) : null,
            h('button', { onclick: act(() => connect('ble')) }, 'Bluetooth LE'),
            !isNative() && 'serial' in navigator ? h('button', { onclick: act(() => connect('serial')) }, 'Serial (ПК)') : null),
        );
      }
      root.append(card);

      if (!db.index) {
        root.append(h('div', { class: 'warn' }, 'База не завантажена. ', h('button', { onclick: () => push(settingsView()) }, 'Завантажити')));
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
          host ? null : h('button', { onclick: () => push(terminalView()) }, 'Термінал'),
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
      const can2 = settings.can2.get();
      let cancelled = false;
      const bar = h('progress', { max: 1, value: 0 });
      const line = h('div', { class: 'muted' }, 'Готуюсь…');
      const found = h('div', { class: 'list' });
      root.append(
        h('p', {}, `Запалювання має бути увімкнене.${can2 ? ' Скан другої шини CAN (піни 13/12).' : ''}`),
        bar, line, found,
        h('div', { class: 'row' }, h('button', { onclick: () => {
          cancelled = true;
          line.textContent = 'Зупиняю…';
        } }, 'Зупинити')),
      );
      void (async () => {
        host?.scan(true); // the app's own polls wait while the whole car is asked
        try {
          const model = await pack.json<VehicleModel>(`veh/${ref.file}`);
          log(`# скан ${ref.code} ${ref.name}${can2 ? ' CAN2' : ''}`);
          const ecus = settings.demo.get()
            ? demoCar(model, index, (info) => !!ecuEntries(pack, info))
            : await scanCar(model, index, needLink(), {
                can2,
                slowInit: settings.slowInit.get(),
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
            line.textContent = cancelled ? 'Зупинено, блоків не знайдено.' : 'Жоден блок не відповів. Перевір запалювання, адаптер і чи та модель.';
            return;
          }
          const car: Car = {
            id: Date.now().toString(36),
            title: `${ref.name} (${ref.code})`,
            file: ref.file,
            can2,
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
          host?.scan(false);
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
            else if (!(await link.openIso(isoTarget(info), settings.slowInit.get()))) continue;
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

function terminalView(): View {
  return {
    title: 'Термінал',
    render(root) {
      const box = h('div', { class: 'log' });
      const add = (l: LogLine) => box.append(h('div', { class: l.cls }, l.text));
      logLines.slice(-800).forEach(add);
      const listener = (l: LogLine | null) => {
        if (!l) box.replaceChildren();
        else {
          add(l);
          if (box.childElementCount > 1500) box.firstElementChild?.remove();
          box.scrollTop = box.scrollHeight;
        }
      };
      logListeners.add(listener);
      const cmd = h('input', { placeholder: 'команда, напр. ATI', autocapitalize: 'characters', autocomplete: 'off', spellcheck: false });
      const send = act(async () => {
        const v = cmd.value.trim();
        if (!v) return;
        if (!conn.elm) throw new Error('адаптер не підключено');
        await conn.elm.send(v).catch(() => {});
      });
      cmd.addEventListener('keydown', (e) => e.key === 'Enter' && send());
      root.append(
        h('div', { class: 'row' },
          h('button', { onclick: act(async () => {
            if (!conn.elm) throw new Error('адаптер не підключено');
            await runSteps(conn.elm, ADAPTER_TEST);
          }) }, 'Тест адаптера'),
          h('button', { onclick: act(() => sendLog('manual')) }, 'Надіслати лог'),
          h('button', { onclick: act(async () => {
            await navigator.clipboard.writeText(logText());
            toast('лог скопійовано');
          }) }, 'Копіювати'),
          h('button', { onclick: () => clearLog() }, 'Очистити')),
        h('div', { class: 'row' }, cmd, h('button', { onclick: send }, 'Надіслати')),
        box,
      );
      root.classList.add('fill');
      setTimeout(() => (box.scrollTop = box.scrollHeight));
      return () => {
        logListeners.delete(listener);
        root.classList.remove('fill');
      };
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
      const file = h('input', { type: 'file', onchange: act(async () => {
        const f = file.files?.[0];
        file.value = '';
        if (!f) return;
        log(`база: читаю ${f.name} (${(f.size / 1e6).toFixed(1)} МБ)…`);
        await openDb(f); // validates the file before anything is stored
        await savePack(f);
        const stored = await loadPack();
        if (!stored) throw new Error('база не збереглась у сховищі телефона');
        await openDb(stored);
        log(`база збережена: ${db.index!.source}`);
        refresh();
      }) });
      root.append(
        h('h3', {}, 'База'),
        h('p', { class: db.index ? 'ok' : 'muted' }, db.index ? `${db.index.vehicles.length} моделей · ${Object.keys(db.index.ecus).length} блоків${dbOrigin === 'bundled' ? ' · вшита в апку' : ''}` : 'не завантажена'),
        // Inside a host the database is the app's own: nothing to pick, nothing to delete.
        ...(host ? [] : [h('div', { class: 'row' }, file)]),
        h('div', { class: 'row' }, h('span', {}, 'Мова текстів'), lang,
          host ? null : h('button', { disabled: !db.index, onclick: act(async () => {
            if (!(await confirm('Видалити базу?', 'Файл бази зникне з телефона. Збережені авто лишаться.', 'Видалити', true))) return;
            await deletePack();
            db.pack = null;
            db.index = null;
            refresh();
          }) }, 'Видалити базу')),
      );

      // adapter and modes
      const tcpHost = h('input', { value: settings.host.get(), inputmode: 'decimal', onchange: () => settings.host.set(tcpHost.value.trim()) });
      const port = h('input', { value: settings.port.get(), inputmode: 'numeric', class: 'short', onchange: () => settings.port.set(port.value.trim()) });
      root.append(
        h('h3', {}, 'Адаптер і режими'),
        ...(host ? [] : [h('div', { class: 'row' }, h('span', {}, 'WiFi-адаптер'), tcpHost, port)]),
        h('div', { class: 'list' },
          toggle('Демо-режим', 'Без адаптера: блоки відповідають зі збережених дампів або нулями.', settings.demo),
          toggle('CAN2 (піни 13/12)', 'Сканувати другу шину CAN (мультимедіа) замість основної.', settings.can2),
          toggle('Повільна ініціалізація K-line', 'Для старих блоків, які не відповідають на швидку.', settings.slowInit),
          toggle('Показувати підказки', 'Довідковий текст з бази під кожним значенням.', settings.verbose)),
      );

      // logs: inside Companion they are the app's own
      if (host) {
        root.append(h('p', { class: 'muted small' }, `RenScan ${__APP_VERSION__}`));
        return;
      }
      const lp = logPushSettings();
      const repo = h('input', { value: lp.repo, placeholder: 'owner/name', autocapitalize: 'off', autocomplete: 'off', spellcheck: false });
      const token = h('input', { type: 'password', placeholder: 'токен (порожньо = не міняти)', autocomplete: 'off' });
      root.append(
        h('h3', {}, 'Логи на GitHub'),
        h('p', { class: 'muted small' }, `${lp.hasToken ? 'токен збережено' : 'токена немає'} · пристрій ${lp.device}`),
        h('div', { class: 'row' }, repo),
        h('div', { class: 'row' }, token,
          h('button', { onclick: act(() => {
            saveLogPushSettings(repo.value, token.value);
            toast('збережено');
            refresh();
          }) }, 'Зберегти'),
          h('button', { onclick: () => {
            clearLogPushToken();
            refresh();
          } }, 'Стерти токен')),
        h('p', { class: 'muted small' }, `RenScan ${__APP_VERSION__}`),
      );
    },
  };
}
