// The «Налаштування» view: the three files of <board>/config/. app.json as a form by the schema
// (settings.js), edited, checked, shown as "was -> will be" and committed through the source;
// settings.json and car.json as read-only tables with the reason why.

import { FILES, APP_SCHEMA, fieldsOf, get, set, validate, checkField, parseInput, showInput, diff, show, fieldAt,
         commitMessage, encode, base64, colorHex, colorInt, leaves } from "./settings.js";

const dec = new TextDecoder("utf-8");
const el = (tag, cls = "", text) => { const e = document.createElement(tag); if (cls) e.className = cls; if (text !== undefined) e.textContent = text; return e; };

export class SettingsView {
    /** ctx: {source(), board(), status(text, opt)} */
    constructor(host, dlg, ctx) {
        this.host = host; this.dlg = dlg; this.ctx = ctx;
        this.file = "app"; this.docs = {}; this.work = null; this.errors = new Map(); this.loadedFor = "";
        // The token that may write: typed at the commit, kept in this variable only (gone with the
        // tab or a reload), never in the browser's storage or the address.
        this.writeToken = "";
        this.nav = el("nav", "setnav"); this.body = el("div", "setbody"); this.bar = el("div", "setbar");
        host.append(this.nav, el("div", "setmain"));
        host.lastChild.append(this.body, this.bar);
        dlg.querySelector("#saveGo").onclick = e => { e.preventDefault(); this.commit(); };
        dlg.querySelector("#saveFile").onclick = e => { e.preventDefault(); this.download(); };
    }

    /** Reads the board's config files (once per board and source). propose: {path: text} to prefill. */
    async open(propose = null, review = false) {
        const board = this.ctx.board(), source = this.ctx.source();
        if (!board || !source) { this.body.replaceChildren(el("div", "empty", "Спершу вибери джерело логів.")); return; }
        const key = source.kind + ":" + board.name;
        if (this.loadedFor !== key) {
            this.docs = {}; this.work = null; this.errors.clear();
            for (const f of FILES) {
                const entry = board.config[f.id];
                if (!entry) { this.docs[f.id] = { missing: true }; continue; }
                try {
                    const text = dec.decode(await source.read(entry));
                    this.docs[f.id] = { entry, text, obj: JSON.parse(text) };
                } catch (e) { this.docs[f.id] = { entry, broken: String(e.message || e) }; }
            }
            this.loadedFor = key;
            if (this.docs.app.obj) this.work = structuredClone(this.docs.app.obj);
        }
        if (propose && this.work) for (const [path, text] of Object.entries(propose)) {
            const f = fieldsOf(APP_SCHEMA).find(x => x.path === path);
            if (!f || f.type === "json") continue;
            const v = f.type === "bool" ? text === "true" : f.type === "color" ? colorInt(text) : f.type === "enum" || f.type === "text" ? text : parseInput(f, text).value;
            if (v !== undefined) set(this.work, path, v);
        }
        this.render();
        if (review && this.changes().length) this.review();
    }

    changes() { return this.work ? diff(this.docs.app.obj, this.work) : []; }
    problems() { return this.work ? [...validate(this.work), ...[...this.errors].map(([path, msg]) => ({ path, msg }))] : []; }

    render() {
        const board = this.ctx.board();
        this.nav.replaceChildren(el("h2", "", "Файли · " + board.name), ...FILES.map(f => {
            const d = this.docs[f.id], b = el("button", "setfile" + (f.id === this.file ? " on" : ""));
            b.append(el("b", "", f.title), el("small", "", f.name + (d.missing ? " · немає" : f.editable ? " · синхронізується" : " · лише перегляд")));
            b.onclick = () => { this.file = f.id; this.render(); };
            return b;
        }));
        const f = FILES.find(x => x.id === this.file), d = this.docs[f.id];
        const head = el("div", "setabout" + (f.editable ? "" : " stale"));
        head.append(el("b", "", `${f.title} · config/${f.name}`), el("p", "", f.about));
        if (d.obj?.fw) head.append(el("p", "dim", `Записано прошивкою ${d.obj.fw}.`));
        const parts = [head];
        if (d.missing) parts.push(el("div", "empty", "Цього файлу в папці плати немає."));
        else if (d.broken) parts.push(el("div", "empty err", "Файл не читається як JSON: " + d.broken));
        else if (f.editable) parts.push(...this.form());
        else parts.push(this.table(d.obj));
        this.body.replaceChildren(...parts);
        this.renderBar();
    }

    form() {
        const out = [];
        for (const g of APP_SCHEMA) {
            const box = el("section", "setgroup");
            box.append(el("h3", "", g.group));
            for (const f of g.fields) box.append(this.row(f));
            out.push(box);
        }
        const known = new Set(["v", ...fieldsOf(APP_SCHEMA).map(f => f.path.split(".")[0])]);
        const extra = Object.keys(this.work).filter(k => !known.has(k));
        if (extra.length) out.push(el("p", "dim", "Ключі, яких ця сторінка не знає, лишаються як є: " + extra.join(", ")));
        return out;
    }

    row(f) {
        const row = el("div", "setrow"), was = get(this.docs.app.obj, f.path), now = get(this.work, f.path);
        const name = el("div", "setname");
        name.append(el("label", "", f.label), el("code", "", f.path));
        if (f.desc) name.append(el("small", "", f.desc));
        const ctl = el("div", "setctl"), msg = el("div", "seterr");
        const changed = JSON.stringify(was) !== JSON.stringify(now);
        if (changed) row.classList.add("changed");
        const put = v => { this.errors.delete(f.path); set(this.work, f.path, v); this.render(); };
        const bad = text => { this.errors.set(f.path, text); msg.textContent = text; row.classList.add("bad"); this.renderBar(); };
        let input;
        if (f.type === "bool") {
            input = el("input"); input.type = "checkbox"; input.checked = now === true;
            input.onchange = () => put(input.checked);
        } else if (f.type === "enum") {
            input = el("select");
            for (const [v, t] of f.options) input.append(new Option(t, v));
            if (!f.options.some(o => o[0] === now)) input.append(new Option(`${now} (невідоме)`, now ?? ""));
            input.value = now ?? "";
            input.onchange = () => put(input.value);
        } else if (f.type === "color") {
            input = el("input"); input.type = "color"; input.value = typeof now === "number" ? colorHex(now) : "#000000";
            input.onchange = () => put(colorInt(input.value));
            ctl.append(el("code", "", typeof now === "number" ? colorHex(now) : "—"));
        } else if (f.type === "plate") {
            input = el("input"); input.value = now?.text ?? ""; input.placeholder = "без знака"; input.maxLength = 12;
            const c = el("input"); c.value = now?.country ?? ""; c.placeholder = "країна"; c.maxLength = 3; c.className = "short";
            const go = () => put(input.value.trim() ? { text: input.value.trim(), country: c.value.trim() } : null);
            input.onchange = go; c.onchange = go;
            ctl.append(c);
        } else if (f.type === "json") {
            input = el("code", "", showInput(f, now) || "{}");
        } else {
            input = el(f.type === "map" ? "textarea" : "input");
            input.value = showInput(f, now);
            if (f.type === "map") input.rows = Math.max(2, Object.keys(now || {}).length + 1);
            if (f.type === "int" || f.type === "num") { input.inputMode = "decimal"; input.className = "short"; }
            input.onchange = () => {
                const r = parseInput(f, input.value);
                if (r.error) return bad(r.error);
                const why = checkField(f, r.value);
                if (why) return bad(why);
                put(r.value);
            };
            if (f.min !== undefined) ctl.append(el("small", "dim", `${f.min}…${f.max}${f.unit ? " " + f.unit : ""}`));
        }
        input.id = "set-" + f.path;
        name.firstChild.htmlFor = input.id;
        ctl.prepend(input);
        const stale = checkField(f, now) || this.errors.get(f.path);
        if (stale) { msg.textContent = stale; row.classList.add("bad"); }
        if (changed) {
            const undo = el("button", "ghost", "↺");
            undo.title = "Повернути: " + show(was, f);
            undo.onclick = () => { this.errors.delete(f.path); if (was === undefined) delete this._parent(f.path)[f.path.split(".").pop()]; else set(this.work, f.path, structuredClone(was)); this.render(); };
            ctl.append(undo);
        }
        row.append(name, ctl, msg);
        return row;
    }
    _parent(path) { return path.split(".").slice(0, -1).reduce((a, k) => a[k], this.work); }

    table(obj) {
        const wrap = el("div", "settable"), q = el("input");
        q.type = "search"; q.placeholder = "Пошук ключа або значення";
        const t = el("table", "plain"), rows = leaves(obj);
        const fill = () => {
            const s = q.value.trim().toLowerCase();
            t.replaceChildren(...rows.filter(r => !s || r[0].toLowerCase().includes(s) || r[1].toLowerCase().includes(s)).map(([k, v]) => {
                const tr = el("tr"); tr.append(el("td", "", k), el("td", "", v.length > 160 ? v.slice(0, 160) + "…" : v)); return tr;
            }));
        };
        q.oninput = fill; fill();
        wrap.append(q, el("p", "dim", `${rows.length} значень`), t);
        return wrap;
    }

    renderBar() {
        const n = this.changes().length, bad = this.problems();
        const info = el("span", bad.length ? "err" : "dim", !this.work ? "" : bad.length ? `Помилок: ${bad.length} (${bad[0].path}: ${bad[0].msg})`
            : n ? `Змін: ${n}. Нічого не збережено, поки не закомічено.` : "Змін немає.");
        const reset = el("button", "ghost", "Скинути зміни"), go = el("button", "primary", "Було → стане…");
        reset.disabled = !n && !this.errors.size; go.disabled = !n || bad.length > 0;
        reset.onclick = () => { this.work = structuredClone(this.docs.app.obj); this.errors.clear(); this.render(); };
        go.onclick = () => this.review();
        this.bar.replaceChildren(info, el("div", "grow"), reset, go);
        this.bar.hidden = this.file !== "app" || !this.work;
    }

    review() {
        const ch = this.changes(), board = this.ctx.board(), source = this.ctx.source(), d = this.dlg;
        const t = d.querySelector("#saveDiff");
        t.replaceChildren(...ch.map(c => {
            const f = fieldAt(c.path), tr = el("tr");
            tr.append(el("td", "", (f?.label ? f.label + " " : "")), el("td", "", show(c.from, f)), el("td", "", "→"), el("td", "", show(c.to, f)));
            tr.firstChild.append(el("code", "", c.path));
            return tr;
        }));
        d.querySelector("#saveMsg").value = commitMessage(board.name, "app.json", ch);
        d.querySelector("#saveMsg").rows = Math.min(16, ch.length + 5);
        const can = source.kind === "github";
        d.querySelector("#saveGo").disabled = !can;
        d.querySelector("#saveTokenRow").hidden = !can;
        d.querySelector("#saveToken").value = this.writeToken;
        const note = d.querySelector("#saveNote");
        note.className = "dim";
        note.textContent = can ? `Коміт у ${source.repo}, файл ${board.name}/config/app.json. Companion забере його при наступній перевірці (старт апки або до 10 хв), якщо в апці за цей час нічого не міняли.`
            : "Це джерело лише для читання: закомітити можна, відкривши логи з GitHub токеном із правом запису. Файл можна завантажити й покласти вручну.";
        if (!d.open) d.showModal();
        d.querySelector("#saveMsg").scrollTop = 0;
    }

    async commit() {
        const d = this.dlg, note = d.querySelector("#saveNote"), board = this.ctx.board(), source = this.ctx.source();
        const bad = this.problems();
        if (bad.length || !this.changes().length) return;
        const doc = this.docs.app, message = d.querySelector("#saveMsg").value.trim();
        if (!message) { note.className = "err"; note.textContent = "Повідомлення коміту порожнє."; return; }
        const token = d.querySelector("#saveToken").value.trim();
        if (!token) { note.className = "err"; note.textContent = "Введи токен із правом запису: збережений токен лише читає."; return; }
        d.querySelector("#saveGo").disabled = true;
        note.className = "dim"; note.textContent = "Комічу…";
        try {
            const text = encode(this.work);
            const r = await source.write(doc.entry.path, base64(text), doc.entry.sha, message + "\n", token);
            this.writeToken = token;                                           // for the next commit of this tab
            doc.entry.sha = r.sha; doc.text = text; doc.obj = structuredClone(this.work);
            d.close();
            this.render();
            this.ctx.status(`Закомічено ${board.name}/config/app.json (${r.commit.slice(0, 8)}). Companion забере при наступній перевірці.`);
        } catch (e) {
            note.className = "err"; note.textContent = String(e.message || e);
            d.querySelector("#saveGo").disabled = false;
        }
    }

    download() {
        const a = el("a");
        a.href = URL.createObjectURL(new Blob([encode(this.work)], { type: "application/json" }));
        a.download = "app.json";
        a.click();
        setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    }
}
