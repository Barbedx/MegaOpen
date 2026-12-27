/** DDT2000's screens of a block: the file picked by its identification, live values, inputs and buttons. */
import { blobSource, Pack } from '../db/pack';
import { BoardRefused, needsArm } from '../diag/boardLink';
import { identOf2180, identOf22, isLive, isRead, packRequest, pickDdt, rawFrom, rawOf, readerOf, recordOf, requestScreen, textOf, whyNot, writeBack, type DdtFile, type DdtHead, type DdtIdent, type DdtScreen } from '../diag/ddt';
import { isPositive, negativeText } from '../diag/link';
import { RISK_TEXT, type Risk } from '../diag/risk';
import { act, armRow, boardArmFor, dialog, h, log, message, push, refresh, sleep, toast, type View } from './core';
import { refusal, type EcuCtx } from './ecuViews';

let pack: Promise<Pack> | null = null;
const base = (): Promise<Pack> =>
  (pack ??= fetch('ddt.rsdb').then(async (r) => {
    if (!r.ok) throw new Error('екранів DDT у застосунку немає');
    return Pack.open(blobSource(await r.blob()));
  }).catch((e: unknown) => {
    pack = null;
    throw e;
  }));

interface Ddt {
  ctx: EcuCtx;
  head: DdtHead;
  /** The file is not this block's own but the nearest one. */
  near: boolean;
  file: DdtFile;
}

async function identify(ctx: EcuCtx): Promise<DdtIdent | null> {
  const ask = (r: string) => ctx.session.link.request(r);
  const id = identOf2180(await ask('2180'));
  if (id) return id;
  const a0 = await ask('22F1A0');
  return a0.startsWith('62') ? identOf22(a0, await ask('22F18A'), await ask('22F194'), await ask('22F195')) : null;
}

const chosen = new Map<string, string>();
const NEAR = 'Точного файла DDT для цієї версії блока немає, відкрито найближчий. Значення й адреси в ньому можуть бути іншими: не записуйте нічого, чого не перевірили.';

export function ddtMenu(ctx: EcuCtx): View {
  return {
    title: 'Екрани DDT',
    async render(root) {
      const p = await base();
      const id = await identify(ctx);
      const list = pickDdt(await p.json<DdtHead[]>('index'), ctx.ecu.tx, id);
      if (list.length === 0) return void root.append(h('p', { class: 'muted' }, 'Для цього блока в базі DDT немає файла.'));
      const pick = list.find((x) => x.head.f === chosen.get(ctx.ecu.name)) ?? list[0];
      const d: Ddt = { ctx, head: pick.head, near: pick.far > 0, file: await p.json<DdtFile>(pick.head.f) };
      const other = h('button', { onclick: act(async () => {
        const n = await dialog('Файл DDT', [h('p', { class: 'muted small' }, 'Перший найближчий до блока.')], list.slice(0, 12).map((x) => ({ label: `${x.head.f}${x.far === 0 ? ' · точний' : ''}` })));
        if (n < 0) return;
        chosen.set(ctx.ecu.name, list[n].head.f);
        refresh();
      }) }, 'Інший файл');
      root.append(
        h('p', { class: 'muted small' }, `Файл: ${d.head.f}${id ? ` · блок ${id.diag} / ${id.supplier} / ${id.soft} / ${id.version}` : ''}`),
        ...(d.near ? [h('div', { class: 'warn' }, id ? NEAR : `Блок не назвав своєї версії. ${NEAR}`)] : []),
        h('p', { class: 'help' }, 'DDT — заводська програма. Її екрани французькою чи англійською, умов безпечного виконання в них немає.'),
        ...(list.length > 1 ? [h('div', { class: 'row' }, other)] : []),
      );
      const open = (s: DdtScreen) => h('button', { class: 'item', onclick: () => push(screenView(d, s)) }, h('span', { class: 'grow' }, s.n), h('span', { class: 'chev' }, '›'));
      for (const c of [...new Set(d.file.scr.map((s) => s.c))]) {
        root.append(h('h3', {}, c || 'Екрани'), h('div', { class: 'list' }, ...d.file.scr.filter((s) => s.c === c).map(open)));
      }
      const all = Object.entries(d.file.req).sort((a, b) => a[0].localeCompare(b[0]));
      root.append(h('h3', {}, 'Інше'), h('div', { class: 'list' }, h('button', { class: 'item', onclick: () => push({
        title: 'Усі запити DDT',
        render: (r) => void r.append(h('div', { class: 'list' }, ...all.map(([n, q]) =>
          h('button', { class: 'item', onclick: () => push(screenView(d, requestScreen(n, q))) }, h('span', { class: 'code' }, q.b.length > 12 ? `${q.b.slice(0, 12)}…` : q.b), h('span', { class: 'grow' }, n), h('span', { class: 'chev' }, '›'))))),
      }) }, h('span', { class: 'grow' }, 'Усі запити'), h('span', { class: 'chev' }, `${all.length} ›`))));
    },
  };
}

interface Send {
  name: string;
  hex: string;
  delay: number;
}
interface KeptItem {
  name: string;
  /** The item's bits as hex; null: the block did not give it. */
  raw: string | null;
}
/** What a button's writes were about to change. */
interface KeptWrite {
  at: string;
  /** `undo`: the request that puts the old values back; null: they were not all read. */
  sends: { name: string; items: KeptItem[]; undo: string | null }[];
  records: { req: string; rsp: string }[];
}

function risksOf(d: Ddt, sends: Send[]): Risk[] {
  const w = sends.filter((s) => /^(3B|2E)/.test(s.hex));
  const vin = w.some((s) => /^(3B81|2EF190)/.test(s.hex) || d.file.req[s.name].s.some((i) => /\bV\.?I\.?N\b/i.test(i[0])));
  return [...(d.head.tx === '752' ? ['airbag' as const] : []), ...(vin ? ['vin' as const] : []), ...(w.length ? ['config' as const] : [])];
}

function screenView(d: Ddt, s: DdtScreen): View {
  const { file, ctx } = d;
  const { link } = ctx.session;
  const unit = (name: string) => file.data[name]?.u ?? '';
  return {
    title: s.n,
    render(root) {
      let alive = true;
      let busy = false;
      let session = false;
      const cells = new Map<string, HTMLElement[]>();
      const inputs = new Map<string, HTMLInputElement | HTMLSelectElement>();
      // The bits an input was filled with: left as it is, it goes back bit for bit (its text may say less).
      const filled = new Map<string, { text: string; raw: bigint }>();
      const fresh = new Set<string>();   // inputs still to be filled from the block
      const status = h('div', { class: 'muted small' }, '');
      const note = h('div', {});
      const result = h('div', {});
      const guarded: { el: HTMLButtonElement }[] = [];
      const kept = h('div', {});
      const keptKey = `before.ddt.${d.head.f}.${s.n}`;

      const setInput = (name: string, raw: bigint) => {
        const el = inputs.get(name)!;
        const data = file.data[name];
        if (el instanceof HTMLSelectElement) {
          const key = [...el.options].find((o) => rawFrom(o.value, data) === raw)?.value;
          if (key === undefined) el.append(h('option', { value: `0x${raw.toString(16)}` }, textOf(raw, data)));
          el.value = key ?? `0x${raw.toString(16)}`;
        } else el.value = textOf(raw, data);
        filled.set(name, { text: el.value, raw });
      };
      /** A reply of the request `name` on the screen. */
      const show = (name: string, rsp: string) => {
        const q = file.req[name];
        const good = isPositive(q.b, rsp);
        for (const it of q.r) {
          const raw = good ? rawOf(rsp, file.data[it[0]], it) : null;
          for (const c of cells.get(it[0]) ?? []) {
            c.textContent = raw === null ? '—' : `${textOf(raw, file.data[it[0]])} ${unit(it[0])}`.trim();
            c.classList.toggle('nodata', raw === null);
          }
          if (raw !== null && fresh.delete(it[0])) setInput(it[0], raw);
        }
        // DDT shows the whole reply where a display names no value
        for (const c of cells.get(`\n${name}`) ?? []) c.textContent = rsp || '—';
      };

      const values = (q: { s: [string, number, number, number][] }): Record<string, bigint | undefined> =>
        Object.fromEntries(q.s.map(([n]) => {
          const el = inputs.get(n);
          if (!el || el.value === '') return [n, undefined];
          const was = filled.get(n);
          if (was && was.text === el.value) return [n, was.raw];
          try {
            return [n, rawFrom(el.value, file.data[n])];
          } catch (e) {
            throw new Error(`«${n}»: ${message(e)}`);
          }
        }));

      /** What the block says now of the values a write changes. */
      const readItems = async (name: string): Promise<KeptItem[]> => {
        const out: KeptItem[] = [];
        for (const [n] of file.req[name].s) {
          const by = readerOf(file, n);
          let raw: bigint | null = null;
          if (by) {
            const q = file.req[by];
            const rsp = await link.request(q.b, { cache: false }).catch((e: unknown) => {
              if (e instanceof BoardRefused) return '';
              throw e;
            });
            if (isPositive(q.b, rsp)) raw = rawOf(rsp, file.data[n], q.r.find((i) => i[0] === n)!);
          }
          out.push({ name: n, raw: raw === null ? null : raw.toString(16) });
        }
        return out;
      };
      const shown = (i: KeptItem): string => (i.raw === null ? 'не прочитано' : `${textOf(BigInt(`0x${i.raw}`), file.data[i.name])} ${unit(i.name)}`.trim());

      const send = async (title: string, list: Send[], message_: string): Promise<void> => {
        // Once more with the typed values in: a list may name the programming session.
        const why = list.map((x) => whyNot(d.head.tx, { ...file.req[x.name], b: x.hex })).find((x) => x);
        if (why) throw new Error(why);
        busy = true;
        try {
          const changes = list.filter((x) => needsArm(x.hex));
          const writes = list.filter((x) => /^(3B|2E)/.test(x.hex));
          let before: KeptWrite | null = null;
          if (changes.length) {
            if (writes.length) {
              before = { at: new Date().toLocaleString('uk'), sends: [], records: [] };
              for (const w of writes) {
                const items = await readItems(w.name);
                const rec = recordOf(file, w.hex);
                if (rec && !before.records.some((r) => r.req === rec)) before.records.push({ req: rec, rsp: await link.request(rec, { cache: false }).catch(() => '') });
                const undo = items.length === 0
                  ? writeBack(w.hex, before.records.find((r) => r.req === rec)?.rsp ?? '')
                  : items.every((i) => i.raw !== null) ? packRequest(file, file.req[w.name], Object.fromEntries(items.map((i) => [i.name, BigInt(`0x${i.raw}`)]))) : null;
                before.sends.push({ name: w.name, items, undo });
              }
            }
            const rows: HTMLElement[] = [];
            const blind = !!before?.sends.some((w) => w.undo === null);
            // A write DDT describes no fields of: its bytes go as the base has them, zeros as a rule.
            const bare = writes.filter((x) => file.req[x.name].s.length === 0);
            for (const x of changes) {
              const q = file.req[x.name];
              for (const it of q.s) {
                const now = textOf(rawOf(x.hex, file.data[it[0]], it)!, file.data[it[0]]);
                const old = before?.sends.find((w) => w.name === x.name)?.items.find((i) => i.name === it[0]);
                const was = old ? shown(old) : '';
                const to = `${now} ${unit(it[0])}`.trim();
                rows.push(h('div', { class: 'item' }, h('span', { class: 'grow' }, it[0], inputs.has(it[0]) ? '' : ' (на екрані немає, значення бази)'),
                  h('span', { class: 'value' }, old ? (was === to ? `${to} · без змін` : `${was} → ${to}`) : to)));
              }
            }
            const ok = await dialog(title, [
              ...risksOf(d, list).map((r) => h('div', { class: 'warn' }, RISK_TEXT[r])),
              ...(d.near ? [h('div', { class: 'warn' }, NEAR)] : []),
              message_ ? h('div', { class: 'warn' }, message_) : null,
              h('p', {}, 'DDT не каже умов. Запалювання ввімкнено, двигун зупинено, авто стоїть.'),
              rows.length ? h('div', { class: 'list' }, ...rows) : null,
              bare.length ? h('div', { class: 'error' }, `DDT не описує полів цього запису: у блок підуть саме ці байти, ${bare.every((x) => /^0*$/.test(x.hex.slice(4))) ? 'самі нулі' : 'як у базі'}. Теперішні дані блока вони зітруть.`) : null,
              blind ? h('div', { class: 'warn' }, 'Не всі теперішні значення прочитано: повернути їх кнопкою не вийде.') : null,
              h('p', { class: 'muted small' }, 'Буде надіслано:'), h('pre', {}, list.map((x) => x.hex).join('\n')),
            ], [{ label: 'Скасувати' }, { label: 'Надіслати', danger: true }]);
            if (ok !== 1 || !(await boardArmFor(changes.map((x) => x.hex)))) return;
            if (before) {
              localStorage.setItem(keptKey, JSON.stringify(before));
              for (const r of before.records) log(`було: ${r.req}:${r.rsp}`);
            }
          }
          log(`# DDT ${d.head.f} › ${s.n} › ${title}`);
          const out: HTMLElement[] = [];
          let good = true;
          for (const x of list) {
            let rsp = '';
            let refused = '';
            if (x.hex.startsWith('10')) session = true;
            try {
              rsp = x.hex.startsWith('10') ? await link.startSession(x.hex) : await link.slow(() => link.request(x.hex, { cache: false, delayMs: x.delay > 0 ? Math.max(1000, x.delay) : 0 }));
            } catch (e) {
              if (!(e instanceof BoardRefused)) throw e;
              refused = message(e);
            }
            log(`${x.hex} -> ${rsp || refused || 'немає відповіді'} ${negativeText(rsp)}`);
            show(x.name, rsp);
            const ok = isPositive(x.hex, rsp);
            good &&= ok;
            if (changes.length || !ok) out.push(h('div', { class: ok ? 'ok' : 'error' }, `${x.hex.length > 24 ? `${x.hex.slice(0, 24)}…` : x.hex}: ${ok ? 'блок прийняв' : refused || refusal(rsp) || negativeText(rsp) || 'блок не відповів'}`));
            if (!ok) {
              if (x !== list[list.length - 1]) out.push(h('div', { class: 'warn' }, 'Далі не надсилали.'));
              break;
            }
          }
          if (before && good) {
            const rows: HTMLElement[] = [];
            let same = true;
            let unknown = 0;
            for (const w of before.sends) {
              const x = writes.find((y) => y.name === w.name)!;
              for (const now of await readItems(w.name)) {
                const it = file.req[w.name].s.find((i) => i[0] === now.name)!;
                const want = rawOf(x.hex, file.data[now.name], it)!.toString(16);
                if (now.raw === null) unknown++;
                else if (now.raw !== want) same = false;
                const was = w.items.find((i) => i.name === now.name)!;
                if (was.raw !== now.raw || (now.raw !== null && now.raw !== want)) rows.push(h('div', { class: 'item' }, h('span', { class: 'grow' }, now.name), h('span', { class: 'value' }, `${shown(was)} → ${shown(now)}`)));
              }
            }
            for (const r of before.records) {
              const now = await link.request(r.req, { cache: false }).catch(() => '');
              log(`стало: ${r.req}:${now}`);
              const x = writes.find((w) => file.req[w.name].s.length === 0 && recordOf(file, w.hex) === r.req);
              if (x) {
                same &&= writeBack(x.hex, now) === x.hex;
                if (now !== r.rsp) rows.push(h('div', { class: 'item' }, h('span', { class: 'grow' }, r.req), h('span', { class: 'value' }, `${r.rsp || 'не прочитано'} → ${now || 'не прочитано'}`)));
              }
            }
            unknown += writes.filter((x) => file.req[x.name].s.length === 0 && !recordOf(file, x.hex)).length;
            out.push(h('div', { class: same && !unknown ? 'ok' : 'warn' }, !same
              ? 'Прочитано назад: це не те, що записано.'
              : unknown ? `Прочитане назад збігається, але ${unknown} значень звірити нема з чим: блок їх не віддає.` : 'Прочитано назад: збігається.'), rows.length ? h('div', { class: 'list' }, ...rows) : h('p', { class: 'muted small' }, 'Жодне значення не змінилося.'));
          }
          result.replaceChildren(...out);
          if (before) showKept();
          for (const n of inputs.keys()) if (good && changes.length) fresh.add(n);
          if (!changes.length && good) toast('прочитано');
        } finally {
          busy = false;
        }
      };

      const showKept = () => {
        const k = JSON.parse(localStorage.getItem(keptKey) ?? 'null') as KeptWrite | null;
        if (!k) return;
        const all = k.sends.every((w) => w.undo !== null && file.req[w.name]);
        kept.replaceChildren(
          h('h3', {}, `Було · ${k.at}`),
          h('div', { class: 'list' }, ...k.sends.flatMap((w) => w.items).map((i) => h('div', { class: 'item' }, h('span', { class: 'grow' }, i.name), h('span', { class: 'value' }, shown(i))))),
          all
            ? h('div', { class: 'row' }, h('button', { class: 'danger', onclick: act(() => send('Повернути, як було?', k.sends.map((w) => ({ name: w.name, delay: 0, hex: w.undo! })), '')) }, 'Повернути, як було'))
            : h('p', { class: 'muted small' }, 'Кнопки повернення немає: блок віддав не всі ці значення.'));
      };

      const live = new Set<string>();
      const used = (name: string) => {
        if (isLive(file.req[name])) live.add(name);
      };
      let list = h('div', { class: 'list' });
      const parts: HTMLElement[] = [list];
      const block = (el: HTMLElement) => {
        list = h('div', { class: 'list' });
        parts.push(el, list);
      };
      for (const e of s.l) {
        if (e[0] === 't') list.append(h('div', { class: 'row-head' }, e[1]));
        else if (e[0] === 'd') {
          const key = file.data[e[1]] ? e[1] : `\n${e[2]}`;
          const v = h('span', { class: 'value nodata' }, isLive(file.req[e[2]]) ? '…' : '—');
          cells.set(key, [...(cells.get(key) ?? []), v]);
          used(e[2]);
          list.append(h('div', { class: 'item' }, h('span', { class: 'grow' }, e[1] || e[2], file.data[e[1]]?.c ? h('div', { class: 'help' }, file.data[e[1]].c!) : null), v));
        } else if (e[0] === 'i') {
          const data = file.data[e[1]];
          if (!data || inputs.has(e[1])) continue;
          const el = data.k === 'e'
            ? h('select', {}, ...Object.entries(data.e!).map(([k, t]) => h('option', { value: k }, t)))
            : h('input', { autocomplete: 'off', spellcheck: false, placeholder: data.k === 'n' ? 'число' : data.k === 'a' ? `до ${data.bits / 8} знаків` : data.k === 'B' ? '0 і 1' : 'HEX' });
          inputs.set(e[1], el);
          const q = file.req[e[2]];
          const it = q.s.find((i) => i[0] === e[1]);
          const own = it ? rawOf(q.b, data, it) : null;
          if (own !== null) setInput(e[1], own);
          const by = readerOf(file, e[1]);
          if (by && isLive(file.req[by])) {
            live.add(by);
            fresh.add(e[1]);
            el.addEventListener('input', () => fresh.delete(e[1]));
          }
          list.append(h('div', { class: 'item' }, h('span', { class: 'grow' }, `${e[1]}${data.u ? `, ${data.u}` : ''}`, data.c ? h('div', { class: 'help' }, data.c) : null), el));
        } else {
          const [, label, sends, msg] = e;
          const change = sends.some(([n]) => needsArm(file.req[n].b));
          const name = label || sends[0][0];
          const btn = h('button', { class: change ? 'danger' : '', onclick: act(() => {
            if (busy) return;
            return send(name, sends.map(([n, delay]) => ({ name: n, delay, hex: packRequest(file, file.req[n], values(file.req[n])) })), msg);
          }) }, name);
          const why = sends.map(([n]) => whyNot(d.head.tx, file.req[n])).find((x) => x) ?? '';
          if (why) btn.disabled = true;
          else if (change) guarded.push({ el: btn });
          block(h('div', { class: 'row' }, btn, h('span', { class: 'muted small' }, why || sends.map(([n]) => n).join(', '))));
        }
      }
      const by = s.pre.filter((n) => !isRead(file.req[n].b));
      root.append(...[live.size ? status : null, d.near ? h('div', { class: 'warn' }, NEAR) : null, note, ...parts, guarded.length ? armRow(guarded) : null, result, kept].filter((x) => x !== null));
      showKept();

      const run = async () => {
        // What DDT sends as the screen opens: reads and sessions; a command only by the person's button.
        for (const n of by) {
          const q = file.req[n];
          const why = whyNot(d.head.tx, q);
          if (why || !q.b.startsWith('10')) {
            note.append(h('p', { class: 'muted small' }, why ? `${why} Екран працює у звичайній сесії блока.` : `DDT на вході надсилає ще ${q.b} (${n}). Самі ми цього не робимо: він є в «Усі запити».`));
            continue;
          }
          const rsp = await link.startSession(q.b);
          session = true;
          if (!isPositive(q.b, rsp)) note.append(h('p', { class: 'muted small' }, `Сесія ${q.b}: ${negativeText(rsp) || 'блок не відповів'}.`));
        }
        for (const n of s.pre.filter((x) => isRead(file.req[x].b))) show(n, await link.request(file.req[n].b, { cache: false }));
        for (let n = 0; alive && live.size;) {
          if (busy) {
            await sleep(100);
            continue;
          }
          const t0 = performance.now();
          try {
            for (const name of live) {
              if (!alive || busy) break;
              const rsp = await link.request(file.req[name].b, { cache: false }).catch((e: unknown) => {
                if (e instanceof BoardRefused && e.code === 'key_secret') {
                  live.delete(name);
                  note.append(h('p', { class: 'muted small' }, `Не питаємо ${file.req[name].b}: у відповіді блока секрети ключа.`));
                  return null;
                }
                throw e;
              });
              if (rsp !== null && alive && !busy) show(name, rsp);
            }
            status.textContent = `оновлено ${++n} · ${Math.round(performance.now() - t0)} мс`;
          } catch (e) {
            if (!alive) return;
            status.textContent = `помилка: ${message(e)}`;
            log(message(e), 'err');
            await sleep(1500);
          }
          await sleep(link.demo ? 1000 : 100);
        }
      };
      void run().catch((e: unknown) => {
        status.textContent = `помилка: ${message(e)}`;
        log(message(e), 'err');
      });
      return () => {
        alive = false;
        // The block goes back to the session the rest of the tab works in.
        if (session && ctx.def.info.startDiagReq) void link.startSession(ctx.def.info.startDiagReq).catch(() => {});
      };
    },
  };
}
