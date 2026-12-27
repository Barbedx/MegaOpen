/** DDT2000's screens of a block: the file picked by its identification, live values, inputs and buttons. */
import { blobSource, Pack } from '../db/pack';
import { BoardRefused, needsArm } from '../diag/boardLink';
import { blindWrite, ddtRisks, fillWrite, identOf2180, identOf22, isLive, isRead, isWrite, listOf, packRequest, pickDdt, rawFrom, rawOf, readerOf, recordOf, requestScreen, textOf, valueNow, wanted, whyNot, writeBack, type DdtFile, type DdtHead, type DdtIdent, type DdtScreen, type FilledWrite, type Now } from '../diag/ddt';
import { isPositive, negativeText, NotKept, Stopped, type Copy } from '../diag/link';
import { keepFirst, loadKept, storeOf, UNNAMED, type First } from '../diag/kept';
import { release, WRITES_OFF } from '../diag/release';
import { NO_COPY, RESET_TEXT, RISK_TEXT } from '../diag/risk';
import { endOf, endOfError, endsTest, type Step } from '../diag/session';
import { act, armRow, boardArmFor, dialog, h, hold, log, message, push, refresh, sleep, toast, type View } from './core';
import { forget, stepText, type EcuCtx } from './ecuViews';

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

/** `given`: the values the person set; `hex`: the request as it is, the block's values not put in. */
interface Send {
  name: string;
  delay: number;
  given?: Record<string, bigint | undefined>;
  hex?: string;
}
/** What the block had before the first write of `id` (the request's name; of a list, the value picked too). */
interface KeptWrite extends First {
  name: string;
  at: string;
  /** Raw values as hex. */
  items: { name: string; raw: string }[];
  /** The request that puts it back; null: the block's data are not of its form. */
  undo: string | null;
  record: string;
}

function screenView(d: Ddt, s: DdtScreen): View {
  const { file, ctx } = d;
  const { link } = ctx.session;
  const store = storeOf(link);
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
      const edited = new Set<string>();  // inputs the person changed
      const fresh = new Set<string>();   // inputs still to be filled from the block
      const status = h('div', { class: 'muted small' }, '');
      const note = h('div', {});
      const result = h('div', {});
      const guarded: { el: HTMLButtonElement }[] = [];
      const kept = h('div', {});
      const keptKey = `before.ddt.${ctx.block}.${d.head.f}.${s.n}`;

      const setInput = (name: string, raw: bigint) => {
        const el = inputs.get(name)!;
        const data = file.data[name];
        if (el instanceof HTMLSelectElement) {
          const key = [...el.options].find((o) => o.value !== '' && rawFrom(o.value, data) === raw)?.value;
          if (key === undefined) el.append(h('option', { value: `0x${raw.toString(16)}` }, textOf(raw, data)));
          el.value = key ?? `0x${raw.toString(16)}`;
        } else el.value = textOf(raw, data);
        filled.set(name, { text: el.value, raw });
        edited.delete(name);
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

      const typed = (n: string): bigint | undefined => {
        const el = inputs.get(n);
        if (!el || el.value === '') return undefined;
        const was = filled.get(n);
        if (was && was.text === el.value) return was.raw;
        try {
          return rawFrom(el.value, file.data[n]);
        } catch (e) {
          throw new Error(`«${n}»: ${message(e)}`);
        }
      };
      /** What a button sends: of a write only what the person changed, of the rest every value on the screen. */
      const toSend = (n: string, delay: number): Send => {
        const q = file.req[n];
        if (isWrite(q.b)) return { name: n, delay, given: Object.fromEntries(q.s.filter(([x]) => edited.has(x) || listOf(file, q)).map(([x]) => [x, typed(x)])) };
        const v = Object.fromEntries(q.s.map(([x]) => [x, typed(x)]));
        const empty = needsArm(q.b) ? q.s.find(([x]) => inputs.has(x) && v[x] === undefined) : undefined;
        if (empty) throw new Error(`«${empty[0]}»: поле порожнє`);
        return { name: n, delay, hex: packRequest(file, q, v) };
      };

      const ask = (b: string): Promise<string> => link.request(b, { cache: false }).catch((e: unknown) => {
        if (e instanceof BoardRefused) return '';
        throw e;
      });
      /** What the block says now of `names` and of the record the request changes; each read once in `got`. */
      const readNow = async (b: string, names: string[], got: Map<string, string>): Promise<Now> => {
        const once = async (q: string) => got.get(q) ?? got.set(q, await ask(q)).get(q)!;
        const values: Now['values'] = new Map();
        for (const n of names) {
          const by = readerOf(file, n);
          const q = by ? file.req[by] : null;
          const rsp = q ? await once(q.b) : '';
          values.set(n, q && isPositive(q.b, rsp) ? rawOf(rsp, file.data[n], q.r.find((i) => i[0] === n)!) : null);
        }
        const rec = recordOf(file, b);
        const rsp = rec ? await once(rec) : '';
        return { values, record: rec && isPositive(rec, rsp) ? rsp : '' };
      };
      const word = (n: string, raw: bigint | null | undefined): string => (raw === null || raw === undefined ? 'не прочитано' : `${textOf(raw, file.data[n])} ${unit(n)}`.trim());

      const send = (title: string, asked: Send[], message_: string): Promise<void> => hold(async () => {
        busy = true;
        try {
          const got = new Map<string, string>();
          const list: { name: string; delay: number; hex: string; fill?: FilledWrite; rec: string }[] = [];
          for (const x of asked) {
            const q = file.req[x.name];
            if (!isWrite(q.b)) {
              list.push({ name: x.name, delay: x.delay, hex: x.hex ?? q.b, rec: '' });
              continue;
            }
            const no = blindWrite(file, q);
            if (no) throw new Error(no);
            // A request to put back is whole: its own values are what is given.
            const given = x.given ?? Object.fromEntries(q.s.map((i) => [i[0], rawOf(x.hex!, file.data[i[0]], i)!]));
            const now = await readNow(q.b, wanted(file, q, given), got);
            const fill = fillWrite(file, d.head.tx, x.name, given, now, x.hex);
            list.push({ name: x.name, delay: x.delay, hex: x.hex ?? fill.hex, fill, rec: now.record });
          }
          // Once more with the typed values in: a list may name the programming session.
          const why = list.map((x) => whyNot(d.head.tx, { ...file.req[x.name], b: x.hex })).find((x) => x);
          if (why) throw new Error(why);
          const changes = list.filter((x) => needsArm(x.hex));
          if (changes.length && !release.writes) throw new Error(WRITES_OFF);
          const writes = list.flatMap((x) => (x.fill ? [{ ...x, fill: x.fill }] : []));
          if (writes.length && !ctx.block) throw new Error(UNNAMED);
          if (changes.length) {
            const row = (n: string, v: string) => h('div', { class: 'item' }, h('span', { class: 'grow' }, n), h('span', { class: 'value' }, v));
            const rows: HTMLElement[] = [];
            // A write DDT describes no fields of: its bytes go as the base has them.
            const bare = writes.filter((x) => !x.fill.items.length);
            const unnamed = writes.reduce((n, x) => n + x.fill.unnamed, 0);
            for (const x of changes) {
              if (x.fill) rows.push(...x.fill.items.map((i) => row(i.name, i.was === i.now ? `${word(i.name, i.now)} · без змін` : `${word(i.name, i.was)} → ${word(i.name, i.now)}`)));
              else for (const it of file.req[x.name].s) rows.push(row(`${it[0]}${inputs.has(it[0]) ? '' : ' (на екрані немає, значення бази)'}`, word(it[0], rawOf(x.hex, file.data[it[0]], it))));
            }
            const ok = await dialog(title, [
              ...ddtRisks(d.head.tx, file, list).map((r) => h('div', { class: r === 'airbag' ? 'error' : 'warn' }, RISK_TEXT[r])),
              ...(d.near ? [h('div', { class: 'warn' }, NEAR)] : []),
              message_ ? h('div', { class: 'warn' }, message_) : null,
              h('p', {}, 'DDT не каже умов. Запалювання ввімкнено, двигун зупинено, авто стоїть.'),
              rows.length ? h('div', { class: 'list' }, ...rows) : null,
              ...bare.map((x) => h('div', { class: 'error' }, `DDT не описує полів цього запису: у блок підуть саме ці байти. Теперішні дані блока вони замінять або зітруть: ${x.rec.slice(4)}.`)),
              unnamed ? h('div', { class: 'warn' }, `У запиті ${unnamed} біт перед першим значенням DDT не називає (зазвичай це номер того, що пишеться): вони підуть такими, як у базі.`) : null,
              ...writes.filter((x) => x.fill.crc).map((x) => h('div', { class: 'warn' }, `Контрольна сума цього VIN: ${x.fill.crc}. Її пораховано заново, стара до нового VIN не підходить.`)),
              changes.some((x) => x.hex.startsWith('11')) ? h('div', { class: 'error' }, RESET_TEXT) : changes.length > writes.length ? h('div', { class: 'warn' }, NO_COPY) : null,
              writes.some((x) => x.fill.undo === null) ? h('div', { class: 'warn' }, 'Старі дані збережуться, але повернути їх кнопкою не вийде: блок віддає їх не в тому вигляді, у якому їх пишуть.') : null,
              h('p', { class: 'muted small' }, 'Буде надіслано:'), h('pre', {}, list.map((x) => x.hex).join('\n')),
            ], [{ label: 'Скасувати' }, { label: 'Надіслати', danger: true }]);
            if (ok !== 1 || !(await boardArmFor(changes.map((x) => x.hex)))) return;
          }
          log(`# DDT ${d.head.f} › ${s.n} › ${title}`);
          const out: HTMLElement[] = [];
          const steps: Step[] = [];
          const did = new Map<(typeof list)[number], Step>();
          const at = new Date().toLocaleString('uk');
          const copy: Copy = writes.length ? { keep: () => {
            keepFirst<KeptWrite>(store, keptKey, writes.map((x) => ({
              id: `${x.name}|${x.fill.pick?.data ?? ''}`, name: x.name, at, undo: x.fill.undo, record: x.rec,
              items: x.fill.items.map((i) => ({ name: i.name, raw: i.was.toString(16) })),
            })));
            for (const [q, a] of got) log(`було: ${q}:${a}`);
          } } : { none: 'це не запис' };
          await link.modify(copy, async (to) => {
            let halted = false;
            for (const x of list) {
              const anyway = endsTest(x.hex, steps); // a test already started is not left running
              if (halted && !anyway) continue;
              let rsp = '';
              let why = '';
              let end: Step['end'];
              if (x.hex.startsWith('10')) session = true;
              try {
                rsp = x.hex.startsWith('10') ? await to.startSession(x.hex) : await link.slow(() => to.request(x.hex, { cache: false, delayMs: x.delay > 0 ? Math.max(1000, x.delay) : 0, anyway }));
                end = isPositive(x.hex, rsp) ? 'ok' : endOf(rsp);
              } catch (e) {
                if (e instanceof NotKept) throw e;
                if (e instanceof Stopped) {
                  log(`${x.hex}: зупинено, не надіслано`);
                  halted = true;
                  continue;
                }
                why = message(e);
                end = endOfError(e);
              }
              const step: Step = { request: x.hex, response: rsp, status: '', ok: end === 'ok', end, why };
              steps.push(step);
              did.set(x, step);
              log(`${x.hex} -> ${rsp || why || 'немає відповіді'} ${negativeText(rsp)}`);
              show(x.name, rsp);
              if (changes.length || !step.ok) out.push(h('div', { class: step.ok ? 'ok' : end === 'refused' ? 'error' : 'warn' }, `${x.hex.length > 24 ? `${x.hex.slice(0, 24)}…` : x.hex}: ${step.ok ? 'блок прийняв' : stepText(step)}`));
              if (!step.ok) halted = true;
            }
          });
          const left = list.filter((x) => !did.has(x));
          const good = !left.length && steps.every((x) => x.ok);
          const wrote = writes.length ? steps.filter((x) => isWrite(x.request) && x.ok).length : 0;
          if (changes.length && !good) {
            out.unshift(h('h3', {}, steps.some((x) => x.end === 'unknown') ? `Невідомо, чи ${writes.length ? 'записано' : 'виконано'}${wrote ? `. Записано частково: ${wrote} з ${writes.length}` : ''}`
              : wrote ? `Записано частково: ${wrote} з ${writes.length}` : steps.some((x) => x.ok) ? 'Виконано частково' : 'Не виконано'));
          }
          if (left.length) out.push(h('div', { class: 'warn' }, 'Не надіслано:', h('pre', {}, left.map((x) => x.hex).join('\n'))));
          // Whatever the block answered but a plain refusal, it may have been written: what it holds now is read.
          const went = writes.filter((x) => [...did].some(([y, s0]) => y.hex === x.hex && y.name === x.name && s0.end !== 'refused'));
          if (went.length) {
            result.replaceChildren(...out, h('p', { class: 'muted' }, 'Читаю назад…'));
            const rows: HTMLElement[] = [];
            let same = true;
            let unknown = 0;
            const back = new Map<string, string>();
            const row = (n: string, v: string) => rows.push(h('div', { class: 'item' }, h('span', { class: 'grow' }, n), h('span', { class: 'value' }, v)));
            for (const x of went) {
              const now = await readNow(x.hex, x.fill.items.map((i) => i.name), back);
              for (const i of x.fill.items) {
                const is = valueNow(file, file.req[x.name], i.name, now);
                if (is === null) unknown++;
                else if (is !== i.now) same = false;
                if (is !== i.was) row(i.name, `${word(i.name, i.was)} → ${word(i.name, is)}`);
              }
              if (!x.fill.items.length) {
                if (writeBack(x.hex, now.record) === null) unknown++;
                else same &&= writeBack(x.hex, now.record) === x.hex;
                if (now.record !== x.rec) row(x.hex.slice(0, 6), `${x.rec || 'не прочитано'} → ${now.record || 'не прочитано'}`);
              }
            }
            for (const [q, a] of back) log(`стало: ${q}:${a}`);
            out.push(h('div', { class: same && !unknown ? 'ok' : 'warn' }, !same
              ? 'Прочитано назад: це не те, що записано.'
              : unknown ? `Після запису ${unknown} значень звірити не вийшло: блок їх не віддав або віддає в іншому вигляді.` : 'Прочитано назад: збігається.'), rows.length ? h('div', { class: 'list' }, ...rows) : h('p', { class: 'muted small' }, 'Жодне значення не змінилося.'));
          }
          result.replaceChildren(...out);
          if (writes.length) showKept();
          for (const n of inputs.keys()) if (changes.length && (good || went.length)) fresh.add(n);
          if (!changes.length && good) toast('прочитано');
        } finally {
          busy = false;
        }
      });

      const showKept = () => {
        const all = release.writes ? loadKept<KeptWrite>(store, keptKey).filter((w) => file.req[w.name]) : [];
        const back = all.filter((w) => w.undo !== null);
        kept.replaceChildren(...(all.length ? [
          h('h3', {}, 'Було до першого запису з цього екрана'),
          h('div', { class: 'list' }, ...all.flatMap((w) => (w.items.length ? w.items.map((i) => ({ n: i.name, v: word(i.name, BigInt(`0x${i.raw}`)) })) : [{ n: w.name, v: w.record || 'не прочитано' }])
            .map((i) => h('div', { class: 'item' }, h('span', { class: 'grow' }, i.n, h('div', { class: 'help' }, w.at)), h('span', { class: 'value' }, i.v))))),
          h('div', { class: 'row' },
            back.length ? h('button', { class: 'danger', onclick: act(() => (busy ? undefined : send('Повернути, як було?', back.map((w) => ({ name: w.name, delay: 0, hex: w.undo! })), '')), result) }, 'Повернути, як було') : null,
            forget(ctx, keptKey, showKept)),
          back.length < all.length ? h('p', { class: 'muted small' }, 'Не все з цього повертається кнопкою: блок віддає частину даних в іншому вигляді.') : null,
        ].filter((x) => x !== null) : []));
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
            ? h('select', {}, isWrite(file.req[e[2]].b) ? h('option', { value: '' }, '—') : null, ...Object.entries(data.e!).map(([k, t]) => h('option', { value: k }, t)))
            : h('input', { autocomplete: 'off', spellcheck: false, placeholder: data.k === 'n' ? 'число' : data.k === 'a' ? `до ${data.bits / 8} знаків` : data.k === 'B' ? '0 і 1' : 'HEX' });
          inputs.set(e[1], el);
          const q = file.req[e[2]];
          const it = q.s.find((i) => i[0] === e[1]);
          const own = it ? rawOf(q.b, data, it) : null;
          // A write's input shows what the block has, never the base's own value
          if (own !== null && !isWrite(q.b)) setInput(e[1], own);
          const by = readerOf(file, e[1]);
          if (by && isLive(file.req[by])) {
            live.add(by);
            fresh.add(e[1]);
          }
          el.addEventListener('input', () => {
            fresh.delete(e[1]);
            edited.add(e[1]);
          });
          list.append(h('div', { class: 'item' }, h('span', { class: 'grow' }, `${e[1]}${data.u ? `, ${data.u}` : ''}`, data.c ? h('div', { class: 'help' }, data.c) : null), el));
        } else {
          const [, label, sends, msg] = e;
          const change = sends.some(([n]) => needsArm(file.req[n].b));
          const name = label || sends[0][0];
          const said = h('span', { class: 'muted small' });
          const names = sends.map(([n]) => n).join(', ');
          const btn = h('button', { class: change ? 'danger' : '', onclick: act(async () => {
            if (busy) return;
            said.textContent = names;
            await send(name, sends.map(([n, delay]) => toSend(n, delay)), msg);
          }, result) }, name);
          const why = change && !release.writes ? WRITES_OFF : sends.map(([n]) => whyNot(d.head.tx, file.req[n]) || blindWrite(file, file.req[n])).find((x) => x) ?? '';
          said.textContent = why || names;
          if (why) btn.disabled = true;
          else if (change) guarded.push({ el: btn });
          block(h('div', { class: 'row' }, btn, said));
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
