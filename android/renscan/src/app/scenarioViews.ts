/** pyren's scenarios on the screen: those it has a script for are run, the rest is shown with its values and commands. */
import type { Command, DataRef } from '../db/ecuDef';
import { readDataRef } from '../db/values';
import { browserXml } from '../db/xml';
import { injectorCodes, injectorParam, obdTest, obdVerdict, parseScenario, partsOf, repairButtons, repairWrite, scenarioFile, scenarioKind, commandOf, identOf, type InjectorCodes, type ObdTest, type RepairWrite, type Scenario } from '../diag/scenario';
import { closed } from '../diag/before';
import { negativeText, type Copy } from '../diag/link';
import type { CommandResult } from '../diag/session';
import { act, armRow, boardArmFor, db, dialog, h, hold, log, message, needDb, push, sleep, toast } from './core';
import { keepFirst, loadKept, storeOf, UNNAMED, type First } from '../diag/kept';
import { forget, Kept, mayHaveDone, outcome, perform, risks, valuesView, wayBack, type EcuCtx } from './ecuViews';

type Cleanup = void | (() => void);
const text = (s: Scenario, key: string): string => db.texts[s.params[key] ?? ''] ?? '';
const warn = (t: string) => (t ? h('div', { class: 'warn' }, t) : null);
const row = (label: string, value: string | HTMLElement) => h('div', { class: 'item' }, h('span', { class: 'grow' }, label), h('span', { class: 'value' }, value));

export async function scenarioScreen(ctx: EcuCtx, command: Command, root: HTMLElement): Promise<Cleanup> {
  const { pack } = needDb();
  const file = scenarioFile(command);
  if (!file || !pack.has(file)) {
    const name = decodeURIComponent(/scen=([^&]*)/.exec(command.scenario)?.[1] ?? command.scenario);
    root.append(h('div', { class: 'warn' }, `Це сценарій програми CLIP «${name}». У базі pyren його даних немає, тож і pyren його не виконує.`));
    return;
  }
  const s = parseScenario(browserXml(await pack.text(file)));
  const kind = scenarioKind(command);
  if (kind === 'sondeo21') {
    const t = obdTest(ctx.def, s, db.texts);
    if (t) return obdScreen(ctx, s, t, root);
  } else if (kind === 'calinj1') {
    const c = injectorCodes(ctx.def, s);
    if (c) return injectorScreen(ctx, s, c, root);
  } else if (kind === 'paraminj1') return repairScreen(ctx, command, s, root);
  return shown(ctx, kind, s, root);
}

/** What pyren does with a scenario it has no script for (`SHOW`), and its values and commands to use by hand. */
async function shown(ctx: EcuCtx, kind: string, s: Scenario, root: HTMLElement): Promise<Cleanup> {
  const p = partsOf(ctx.def, s, db.texts);
  const scripted = ['sondeo21', 'calinj1'].includes(kind);
  root.append(h('div', { class: 'warn' }, scripted
    ? 'Запустити цей сценарій не можна: у базі для цього блока немає його команди. Нижче його значення й тексти.'
    : p.commands.length
    ? 'Сам по кроках цей сценарій не виконується: порядку кроків у базі немає, pyren теж лише показує його дані. Нижче його тексти, значення й команди. Команди можна виконати по одній.'
    : 'Сам по кроках цей сценарій не виконується: порядку кроків у базі немає, pyren теж лише показує його дані. Нижче його тексти й значення.'));
  if (p.missing.length) root.append(warn(`Сценарій називає те, чого в цьому блоці немає: ${p.missing.join(', ')}.`)!);
  const box = h('div', {});
  root.append(box);
  const stop = p.commands.length + p.values.length
    ? await valuesView('', ctx, [{ title: 'Команди сценарію', refs: p.commands }, { title: 'Значення сценарію', refs: p.values }]).render(box)
    : undefined;
  if (p.texts.length) root.append(h('h3', {}, 'Тексти сценарію'), ...p.texts.map((t) => h('p', { class: 'help' }, t)));
  root.append(h('details', { class: 'muted small' }, h('summary', {}, 'Усі дані сценарію'),
    h('pre', {}, Object.entries(s.params).map(([k, v]) => `${k}: ${v}${db.texts[v] ? ` · ${db.texts[v]}` : ''}`).join('\n'))));
  return stop ?? undefined;
}

/** The confirmation, the board's arm, the command, the log. null: not sent. */
async function send(ctx: EcuCtx, command: Command, param: string, title: string, body: (HTMLElement | null)[], copy: Copy): Promise<CommandResult | null> {
  const plan = await ctx.session.planCommand(command);
  const reqs = ctx.session.preview(plan, param);
  const ok = await dialog(title, [...risks(ctx, command), warn(command.prerequisite), ...body,
    h('p', { class: 'muted small' }, 'Буде надіслано:'), h('pre', {}, reqs.join('\n'))], [{ label: 'Скасувати' }, { label: 'Виконати', danger: true }]);
  if (ok !== 1 || !(await boardArmFor(reqs))) return null;
  log(`# сценарій: ${command.codeMR} ${command.label}`);
  const res = await ctx.session.execCommand(plan, param, copy);
  for (const s of res.steps) log(`${s.request} -> ${s.response || s.why || 'немає відповіді'} ${s.status} ${negativeText(s.response)}`);
  return res;
}

async function readText(ctx: EcuCtx, ref: DataRef): Promise<string> {
  const r = readDataRef(ctx.def, ref, { hex: await ctx.session.read([ref], { fresh: true }) });
  return r?.ok ? r.text : '';
}
const labelOf = (ctx: EcuCtx, ref: DataRef): string => ctx.def.states[ref.name]?.label || ctx.def.identifications[ref.name]?.label || ref.name;

// --- the OBD tests: started by one command, then the engine runs and the block says when it is done -----------

async function obdScreen(ctx: EcuCtx, s: Scenario, t: ObdTest, root: HTMLElement): Promise<Cleanup> {
  let alive = true;
  let watching = false;
  for (const k of ['TexteContenuInformationsE1', 'TexteContenuInformationsE4', 'TexteProcedureFin']) {
    const x = text(s, k);
    if (x) root.append(warn(x)!);
  }
  const conditions = h('div', {});
  const check = async (): Promise<boolean> => {
    const rows: HTMLElement[] = [];
    let good = true;
    for (const c of t.conditions) {
      const now = await readText(ctx, c.state);
      const ok = now !== '' && now === c.want;
      good &&= ok;
      rows.push(row(labelOf(ctx, c.state), now || 'не прочитано'));
      if (!ok) rows.push(h('div', { class: 'warn' }, c.text, c.also && c.also.name !== c.state.name ? ` ${labelOf(ctx, c.also)}: ${(await readText(ctx, c.also)) || 'не прочитано'}.` : ''));
    }
    conditions.replaceChildren(h('h3', {}, 'Умови тесту'), ...rows);
    return good;
  };
  const phase = h('span', {}, '…');
  const result = h('span', {}, '…');
  const live = h('div', {});
  const watch = async (said: HTMLElement[]) => {
    if (watching) return;
    watching = true;
    const start = Date.now();
    const time = h('span', {}, '0:00');
    const head = h('h3', {}, 'Тест триває');
    live.replaceChildren(...said, head, h('div', { class: 'list' }, row('Час', time), row(labelOf(ctx, t.phase), phase), row(labelOf(ctx, t.result), result)));
    while (alive) {
      const p = await readText(ctx, t.phase).catch(() => '');
      const r = await readText(ctx, t.result).catch(() => '');
      if (p) phase.textContent = p;
      if (r) result.textContent = r;
      const sec = Math.floor((Date.now() - start) / 1000);
      time.textContent = `${Math.floor(sec / 60)}:${String(sec % 60).padStart(2, '0')}`;
      if (p && p === t.done) {
        head.textContent = 'Тест закінчено';
        const v = obdVerdict(t, r);
        live.append(h('div', { class: v.cls }, v.text));
        log(`# тест OBD: ${p}, ${r} ${v.text}`);
        break;
      }
      await sleep(500);
    }
    watching = false;
  };
  const run = h('button', { class: 'danger', onclick: act(async () => {
    const good = await check();
    const res = await hold(() => send(ctx, t.command, '', 'Запустити тест?', [good ? null : warn('Блок каже, що умов тесту не виконано: результату може не бути.'), warn(text(s, 'TexteContenuInformationsE4')), warn(text(s, 'TexteProcedureFin')), warn('Тест нічого не записує в блок, тож копії немає.')], { none: 'тест нічого не записує' }));
    if (!res) return;
    if (!mayHaveDone(res)) return void live.replaceChildren(...outcome(res, false));
    void watch(res.ok ? [] : outcome(res, false)); // no clear answer to the start: its phase says whether it runs
  }, live) }, 'Запустити тест');
  root.append(conditions, h('div', { class: 'row' }, run), ...[armRow([{ el: run }])].filter((x) => x !== null), live);
  await check();
  return () => {
    alive = false;
  };
}

// --- the injectors' codes ----------------------------------------------------------------------------

async function injectorScreen(ctx: EcuCtx, s: Scenario, c: InjectorCodes, root: HTMLElement): Promise<Cleanup> {
  const no = closed(ctx.def, c.command);
  if (no) return void root.append(h('div', { class: 'error' }, no));
  const result = h('div', {});
  const kept: Kept = new Kept(ctx, c.command.name, (first) => wayBack(ctx, c.command, first, () => kept, result));
  const refs = c.idents.map((i) => ({ name: i.name, type: 'Identification' }));
  const cells = c.idents.map(() => h('span', {}, '…'));
  const inputs = c.idents.map((_, i) => h('input', { placeholder: `циліндр ${i + 1}, ${c.length} знаків`, autocapitalize: 'characters', autocomplete: 'off', spellcheck: false, maxlength: c.length }));
  const show = async (): Promise<string[]> => {
    const now: string[] = [];
    for (const [i, r] of refs.entries()) {
      now.push(await readText(ctx, r));
      cells[i].textContent = now[i] || 'не прочитано';
    }
    return now;
  };
  const run = h('button', { class: 'danger', onclick: act(async () => {
    const codes = inputs.map((x) => x.value.trim().toUpperCase());
    const param = injectorParam(c, codes);
    const old = await show();
    const asked = c.idents.flatMap((i) => i.mnemos.map((m) => ctx.def.mnemonics[m]?.request.toUpperCase() ?? '')).filter((r) => r);
    const plan = await ctx.session.planCommand(c.command);
    const did = await perform(ctx, c.command, kept, {
      title: 'Записати коди форсунок?', plan, param,
      reqs: (before) => {
        const none = asked.filter((r) => !before?.raw[r]);
        if (none.length) throw new Error(`Запис не зроблено: блок не віддав теперішніх кодів (${[...new Set(none)].join(', ')}), тож повернути їх було б нізвідки.`);
        return ctx.session.preview(plan, param);
      },
      body: () => [
        warn(c.command.prerequisite),
        h('div', { class: 'list' }, ...codes.map((x, i) => row(`Циліндр ${i + 1}`, `${old[i] || 'не прочитано'} → ${x}`))),
        old.some((x) => !x) ? warn('Не всі теперішні коди можна показати: у блоці замість них порожньо.') : null,
      ],
    }, result);
    if (!did?.after) return;
    const now = await show();
    const bad = codes.map((x, i) => (now[i] === x ? 0 : i + 1)).filter((x) => x > 0);
    result.append(h('div', { class: bad.length ? 'warn' : 'ok' }, bad.length ? `Прочитано назад: у циліндрах ${bad.join(', ')} не ті коди, що записувалися.` : 'Прочитано назад: усі чотири коди збігаються.'));
  }, result) }, 'Записати коди');
  root.append(
    h('p', {}, text(s, 'TexteTitre')),
    h('div', { class: 'list' }, ...c.idents.map((i, n) => row(i.label || `Циліндр ${n + 1}`, cells[n]))),
    h('p', { class: 'muted small' }, `Дозволені знаки: ${c.allowed}`),
    ...inputs.map((x) => h('div', { class: 'row' }, x)),
    h('div', { class: 'row' }, run), ...[armRow([{ el: run }])].filter((x) => x !== null), result, kept.el,
  );
  await show();
}

// --- after a repair -----------------------------------------------------------------------------------

/** `id`: the record's request. */
interface OldRecord extends First {
  at: string;
  command: string;
  request: string;
  data: string;
}

const BUTTON_TEXT: Record<number, string> = { 1: 'Injectors', 2: 'EGR_VALVE', 3: 'INLET_FLAP', 4: 'Button4Text', 5: 'Button5Text', 6: 'Button6Text', 8: 'Button8Text' };

async function repairScreen(ctx: EcuCtx, own: Command, s: Scenario, root: HTMLElement): Promise<Cleanup> {
  const { def, session } = ctx;
  const ident = async (key: string): Promise<string> => {
    const i = identOf(def, s.params[key] ?? '');
    return i ? readText(ctx, { name: i.name, type: 'Identification' }) : '';
  };
  const vdiag = await ident('VDiag');
  const buttons = repairButtons(s, vdiag, await ident('Ncalib'));
  root.append(...[warn(text(s, 'Message1'))].filter((x) => x !== null));
  if (buttons.length === 0) {
    root.append(h('div', { class: 'error' }, `База не знає цієї версії блока${vdiag ? ` (${vdiag})` : ''}: дій для неї немає.`));
    return;
  }
  const result = h('div', {});
  const undo = h('div', {});
  const key = `repair.${ctx.block}.${ctx.ecu.name}.${own.name}`;

  const store = storeOf(session.link);
  const write = (command: Command, request: string, data: string, title: string, body: (HTMLElement | null)[], old: string) => hold(async () => {
    if (!ctx.block) throw new Error(UNNAMED);
    const res = await send(ctx, command, data, title, body, { keep: () => {
      keepFirst<OldRecord>(store, key, [{ id: request, at: new Date().toLocaleString('uk'), command: command.name, request, data: old }]);
      log(`було: ${request}:${old}`);
      showUndo();
    } });
    if (!res) return;
    const said = outcome(res, true);
    if (mayHaveDone(res)) {
      const now = await session.link.request(request, { cache: false }).catch((e: unknown) => (log(message(e), 'err'), ''));
      log(`стало: ${request}:${now}`);
      const got = now.startsWith(`61${request.slice(2)}`) ? now.slice(4) : null;
      const same = got?.startsWith(data);
      said.push(h('div', { class: same ? 'ok' : 'warn' }, same ? 'Прочитано назад: збігається із записаним.'
        : got === null ? 'Після запису блок не віддав даних: звірити не вийшло.' : got.startsWith(old) ? 'Прочитано назад: у блоці те, що було до запису.' : `Прочитано назад: у блоці інше, ніж записане: ${got}.`));
    }
    result.replaceChildren(...said);
  });
  const showUndo = () => {
    const all = loadKept<OldRecord>(store, key);
    undo.replaceChildren(...all.map((o) => h('div', { class: 'row' }, h('button', { onclick: act(async () => {
      const c = def.commands[o.command];
      const now = await session.link.request(o.request, { cache: false });
      if (!now.startsWith(`61${o.request.slice(2)}`) || now.length < 4 + o.data.length) throw new Error('блок не віддав теперішніх даних: повернення не зроблено');
      await write(c, o.request, o.data, 'Повернути дані до першого запису?', [h('p', {}, `Прочитані ${o.at}.`), h('p', { class: 'muted small' }, 'Зараз у блоці:'), h('pre', {}, now.slice(4)), h('p', { class: 'muted small' }, 'Стане:'), h('pre', {}, o.data)], now.slice(4, 4 + o.data.length));
    }, result) }, `Повернути дані від ${o.at} (${o.request})`))), all.length ? h('div', { class: 'row' }, forget(ctx, key, showUndo)) : '');
  };

  const press = async (n: number, label: string) => {
    if (n === 1) {
      const refs = [1, 2, 3, 4].map((i) => commandOf(def, s.params[`Cmd${i}`] ?? '')).filter((x) => x !== undefined).map((x) => ({ name: x.name, type: 'Command' }));
      push(valuesView(label, ctx, [{ refs }], { intro: () => [text(s, 'Message21')] }));
      return;
    }
    const given: { mileage?: number; plugs?: string } = {};
    if (n === 6) {
      const km = h('input', { placeholder: 'пробіг, км', inputmode: 'numeric', maxlength: 6 });
      if ((await dialog(label, [h('p', {}, text(s, 'Message262')), km], [{ label: 'Скасувати' }, { label: 'Далі' }])) !== 1) return;
      if (!/^\d{2,6}$/.test(km.value.trim()) || Number(km.value) < 10) throw new Error('пробіг: від 2 до 6 цифр');
      given.mileage = Number(km.value);
    } else if (n === 8) {
      const pick = await dialog(label, [warn(text(s, 'Message282'))], [{ label: 'Скасувати' }, { label: text(s, 'Slow') }, { label: text(s, 'Fast') }]);
      if (pick !== 1 && pick !== 2) return;
      given.plugs = pick === 1 ? s.params.ValueSlowParam : s.params.ValueFastParam;
    }
    const answers: Record<string, string> = {};
    let w: RepairWrite;
    for (;;) {
      // The record to change is known only from the base: its read is asked for when it is wanted.
      let wanted = '';
      try {
        w = repairWrite(def, s, n, (req) => { if (!(req in answers)) wanted = req; return answers[req]; }, given);
        break;
      } catch (e) {
        if (!wanted) throw e;
        answers[wanted] = await session.link.request(wanted, { cache: false });
      }
    }
    const changes = w.cells.filter((c) => c.old !== c.now);
    if (changes.length === 0) return toast('у блоці вже ці значення: змінювати нічого');
    await write(w.command, w.request, w.cells.map((c) => c.now).join(''), label, [
      h('p', {}, 'Зміняться значення (HEX):'),
      h('div', { class: 'list' }, ...changes.map((c) => row(c.label || c.code, `${c.old} → ${c.now}`))),
      h('p', { class: 'muted small' }, 'Решта запису лишиться як є. Теперішні дані збережуться: їх можна буде повернути.'),
    ], w.cells.map((c) => c.old).join(''));
  };
  const items = buttons.map((n) => {
    const label = text(s, BUTTON_TEXT[n]) || `Дія ${n}`;
    return h('button', { class: 'item', onclick: act(() => press(n, label), result) }, h('span', { class: 'grow' }, label), h('span', { class: 'chev' }, '›'));
  });
  root.append(h('div', { class: 'list' }, ...items), ...[armRow([])].filter((x) => x !== null), result, undo);
  showUndo();
}
