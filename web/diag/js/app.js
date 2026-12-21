// The page: picks a source, reads boots, builds the dataset (model.js) and wires the timeline,
// the signal list, the drives, the pivot, the log and the map to one view and one cursor.
// The address' #... keeps the view (drive, signals, range, cursor, tab), so a link reopens it.

import { GitHubSource, FilesSource, DevSource, forgetAll } from "./source.js";
import { inventory, build, loadUnit, loadRun, dur } from "./model.js";
import { Series } from "./decode.js";
import { healthView } from "./healthui.js";
import { Timeline, clock, day, fmt, unitOf, isDigital, phoneLayout } from "./chart.js";
import { Pivot, LogView, parseFilter, pivotRows, pivotCsv } from "./table.js";
import { TrackMap } from "./map.js";
import { SettingsView } from "./settingsui.js";
import { signalGroups, labelOf, origin, frameId, temperatureNote, lastReading, displayValue, SOURCES } from "./signals.js";

const $ = id => document.getElementById(id);
const PALETTE = ["#50b9ff", "#ff9d67", "#44d4ae", "#eac34c", "#b295ff", "#39c4d6", "#ff7799", "#9aa8b8", "#b5d33d", "#f29e4c"];
const DEFAULT = ["rpm", "speed", "throttle", "batt_v", "eng_temp", "key_on", "starter", "brake", "clutch"];
const BOOTS_FIRST = 6, BYTES_FIRST = 16e6;
const phone = phoneLayout();

const st = {
    table: null, source: null, inv: null, board: null, read: new Map(), runs: new Map(), ds: null,
    selected: [], colors: new Map(), overlay: false, tab: phone.matches ? "chart" : "pivot", view: "logs", marker: null, hover: null, raw: [],
    collapsed: new Map(),
};
let tl, pivot, logv, map, setv;

// ---- the address ----

function readHash() {
    const h = new URLSearchParams(location.hash.slice(1));
    return { sig: h.get("sig")?.split(",").filter(Boolean), t0: +h.get("t0") || null, t1: +h.get("t1") || null, c: +h.get("c") || null,
             tab: h.get("tab"), ov: h.get("ov") === "1", trip: h.get("trip"), boots: +h.get("boots") || 0, from: +h.get("from") || 0,
             raw: h.get("raw")?.split(",").filter(Boolean) || [], step: h.get("step"), filter: h.get("filter"),
             view: h.get("view"), set: h.get("set"), review: h.get("review") === "1" };
}
let hashTimer = 0;
function writeHash() {
    clearTimeout(hashTimer);
    hashTimer = setTimeout(() => {
        const h = new URLSearchParams();
        h.set("sig", st.selected.join(","));
        if (tl && st.ds) { h.set("t0", Math.round(tl.t0)); h.set("t1", Math.round(tl.t1)); }
        if (st.marker !== null) h.set("c", Math.round(st.marker));
        if (st.overlay) h.set("ov", "1");
        if (st.tab !== (phone.matches ? "chart" : "pivot")) h.set("tab", st.tab);
        if (st.view === "settings") h.set("view", "settings");
        if (st.raw.length) h.set("raw", st.raw.join(","));
        const nos = [...st.read.values()].filter(r => String(r.unit).startsWith("boot:")).map(r => r.no);
        if (nos.length && nos.length === st.read.size) h.set("from", Math.min(...nos));
        else if (st.read.size) h.set("boots", st.read.size);
        history.replaceState(null, "", "#" + h.toString().replace(/%2C/g, ","));
    }, 250);
}

// ---- status ----

function status(text, { err = false, done = 0, total = 0 } = {}) {
    const s = $("status");
    s.hidden = !text;
    s.className = "status" + (err ? " err" : "");
    s.textContent = text || "";
    if (total) { const p = document.createElement("progress"); p.max = total; p.value = done; s.append(p); }
}

// ---- sources ----

async function connect(source) {
    st.source = source; st.read.clear(); st.runs.clear(); st.ds = null;
    const chip = $("srcBtn");
    chip.className = "chip";
    chip.textContent = source.kind === "github" ? "GitHub: " + source.repo : source.kind === "folder" ? "Папка на цьому ПК" : "localhost: /logs";
    status("Читаю список файлів…");
    if (source.kind === "github") {
        const a = await source.about();
        chip.classList.add(a.private ? "private" : "public");
        chip.title = a.private ? "Репозиторій приватний" : "УВАГА: репозиторій публічний — логи бачать усі";
    }
    st.inv = inventory(await source.list());
    if (!st.inv.boards.length) throw new Error("у джерелі немає папок плати (mo-XXXX/boot-NNNNN)");
    const sel = $("device");
    sel.replaceChildren(...st.inv.boards.map(b => new Option(b.name, b.name)));
    sel.hidden = st.inv.boards.length < 2;
    // the board with the most to show first (a bench board's folder may hold a few old files)
    st.board = st.inv.boards.reduce((a, b) => (b.units.length > a.units.length ? b : a));
    sel.value = st.board.name;
    const h = readHash();
    await loadMore(h.from ? { from: h.from } : { count: h.boots || BOOTS_FIRST });
    if (h.view === "settings") {
        // set=path:value;path:value proposes changes from a link; nothing is saved without the dialog
        const propose = h.set ? Object.fromEntries(h.set.split(";").map(x => { const i = x.indexOf(":"); return [x.slice(0, i), x.slice(i + 1)]; })) : null;
        showView("settings", propose, h.review);
    }
}

/**
 * Reads more of the board's history: the newest `count` units not read yet (boots with a CAN ring,
 * before them the 1.x capture sessions), within a byte budget; or everything from boot `from` on.
 */
async function loadMore({ count = BOOTS_FIRST, from = 0 } = {}) {
    const todo = [];
    const units = st.board.units;
    let bytes = 0;
    for (let i = units.length - 1; i >= 0; i--) {
        const u = units[i];
        if (st.read.has(u.id)) continue;
        if (from ? (u.kind === "cap" || u.no < from) : (todo.length >= count || (todo.length && bytes + u.bytes > BYTES_FIRST))) break;
        todo.push(u); bytes += u.bytes;
    }
    let done = 0;
    const total = todo.reduce((a, u) => a + u.can.length + u.log.length, 0);
    for (const u of todo) {
        const name = u.kind === "cap" ? "захоплення CAN " + u.session : "завантаження плати " + u.no;
        st.read.set(u.id, await loadUnit(st.source, st.board, u, () => status(`Читаю: ${name} (${todo.indexOf(u) + 1} з ${todo.length})…`, { done: ++done, total: Math.max(total, done) }),
                                        no => [...st.read.values()].some(r => r.no === no && r.log.lines.length)));
    }
    // the head unit's runs of the days the boots cover
    const days = new Set();
    for (const r of st.read.values()) {
        if (r.offset === null || !r.n) continue;
        for (let t = r.t[r.order[0]] + r.offset - 86400000; t <= r.t[r.order[r.n - 1]] + r.offset + 86400000; t += 43200000) days.add(day(t));
    }
    for (const hu of st.inv.hus) for (const run of hu.runs) {
        const id = hu.name + "/" + run.day + "/" + run.run;
        if (!days.has(run.day) || st.runs.has(id)) continue;
        status(`Читаю журнал Companion ${run.run}…`);
        st.runs.set(id, await loadRun(st.source, run));
    }
    status("Декодую…");
    await new Promise(r => setTimeout(r));
    if (!st.read.size) { status(`У папці ${st.board.name} немає ні кільця CAN, ні захоплень: нічого показати.`, { err: true }); return; }
    const left = units.filter(u => !st.read.has(u.id)).length;
    rebuild(left ? $("older").onclick : null);
    $("older").disabled = !left;
    $("older").textContent = left ? `Старіші… (${left})` : "Усе прочитано";
    status("");
}

let health;
function rebuild(older) {
    const first = !st.ds;
    const keep = tl && st.ds ? [tl.t0, tl.t1] : null;
    st.ds = build(st.table, [...st.read.values()], [...st.runs.values()]);
    for (const spec of st.raw) addRaw(spec, false);
    health?.destroy();
    health = healthView(st.ds, st.table.health, tr => {
        if (phone.matches) showTab("chart");
        zoomTrip(tr);
        setMarker(tr.start);
    }, s => {
        if (phone.matches) { showTab("chart"); $("health").open = false; }
        tl.setView(s.t0 - 5000, s.t1 + 5000);
        setMarker(s.t0);
    }, older);
    tl.setData(st.ds);
    map.set(st.ds.track, st.ds.lanes.filter(l => l.id === "misfire" || l.id === "mil").flatMap(l => l.items));
    const h = readHash();
    if (first) {
        st.selected = (h.sig || DEFAULT).filter(n => st.ds.series.has(n));
        st.overlay = h.ov; st.marker = h.c;
        st.tab = h.tab || (phone.matches ? "chart" : "pivot");
        if (h.step) $("pvStep").value = h.step;
        if (h.filter) $("pvFilter").value = h.filter;
        for (const spec of h.raw) addRaw(spec, false);
        st.selected = (h.sig || st.selected).filter(n => st.ds.series.has(n));
        tl.showEvents = !phone.matches || !st.selected.length;
        $("events").setAttribute("aria-pressed", String(tl.showEvents));
    }
    renderTrips(); applyPanes(); renderData();
    if (first && h.t0 && h.t1) tl.setView(h.t0, h.t1);
    else if (first) {
        const tr = h.trip ? st.ds.trips.find(t => t.id === h.trip) : st.ds.trips[st.ds.trips.length - 1];
        if (tr) zoomTrip(tr); else tl.setView(st.ds.t0, st.ds.t1);
    } else if (keep) tl.setView(keep[0], keep[1]);
    renderSignals(); showTab(st.tab); setMarker(st.marker, false);
}

// ---- the two views ----

function showView(name, propose = null, review = false) {
    st.view = name;
    $("logsView").hidden = name !== "logs";
    $("settingsView").hidden = name !== "settings";
    $("viewLogs").classList.toggle("on", name === "logs");
    $("viewSettings").classList.toggle("on", name === "settings");
    if (name === "settings") setv.open(propose, review).catch(fail);
    else tl?.draw();
    writeHash();
}

// ---- drives ----

function tripNote(tr) {
    const out = [];
    const inTrip = id => (st.ds.lanes.find(l => l.id === id)?.items || []).filter(i => i.t0 >= tr.start && i.t0 <= tr.end);
    if (tr.blinks) out.push(["", `Check Injection блимала ${tr.blinks}× · ${Math.round(tr.blinkMs / 1000)} с`]);
    const mis = inTrip("misfire").length;
    if (mis) out.push(["", `пропуски: ${mis}`]);
    const dtc = inTrip("dtc").filter(i => i.kind === "dtc").length;
    if (dtc) out.push(["w", `Читання кодів ×${dtc}`]);
    const dips = inTrip("volt").filter(i => !/стартер/.test(i.text)).length;
    if (dips) out.push(["w", `провали напруги: ${dips}`]);
    return out;
}

function renderTrips() {
    const box = $("trips");
    $("tripCount").textContent = st.ds.trips.length;
    if (!st.ds.trips.length) { box.replaceChildren(el("div", "empty", "У прочитаних логах поїздок немає.")); return; }
    box.replaceChildren(...[...st.ds.trips].reverse().map(tr => {
        const d = el("button", "trip");
        d.dataset.id = tr.id;
        const title = el("span", "t1", `${clock(tr.start).slice(0, 5)} – ${clock(tr.end).slice(0, 5)}`);
        title.prepend(health.badge(tr));
        title.append(el("span", "date", day(tr.start)));
        d.append(title);
        const parts = [dur(tr.end - tr.start)];
        if (tr.maxSpeed !== null) parts.push(tr.maxSpeed < 3 ? "на місці" : `до ${Math.round(tr.maxSpeed)} км/год`);
        if (tr.maxRpm !== null) parts.push(`${Math.round(tr.maxRpm)} об/хв`);
        if (tr.fuelL) parts.push(`${tr.fuelL.toFixed(2)} л` + (tr.km >= 1 ? ` · ${(tr.fuelL / tr.km * 100).toFixed(1)} л/100 км` : ""));
        const meta = el("span", "t2");
        for (const part of parts) meta.append(el("span", "", part));
        d.append(meta);
        const notes = tripNote(tr);
        if (notes.length) { const n = el("span", "notes"); for (const [c, t] of notes) n.append(el("span", "badge " + c, t)); d.append(n); }
        d.onclick = () => {
            if (phone.matches) {
                $("picker").close();
                if (st.marker !== null && (st.marker < tr.start || st.marker > tr.end)) setMarker(null);
                $("timeline").scrollTop = 0;
            }
            zoomTrip(tr);
        };
        return d;
    }));
    markTrip();
}
function zoomTrip(tr) { const p = Math.max(15000, (tr.end - tr.start) * 0.03); tl.setView(tr.start - p, tr.end + p); }
function markTrip() {
    if (!tl || !st.ds) return;
    const mid = (tl.t0 + tl.t1) / 2;
    let active;
    for (const d of $("trips").children) {
        const tr = st.ds.trips.find(t => t.id === d.dataset.id);
        const selected = !!tr && tr.start <= mid && tr.end >= mid && tl.t1 - tl.t0 <= Math.max(tr.end - tr.start + 30000, (tr.end - tr.start) * 3);
        d.classList.toggle("on", selected);
        if (selected) active = tr;
    }
    health?.select(active);
}
function stepTrip(dir) {
    const mid = (tl.t0 + tl.t1) / 2, trips = st.ds.trips;
    const tr = dir > 0 ? trips.find(t => t.start > mid) || trips.find(t => t.end > tl.t1) : [...trips].reverse().find(t => t.end < mid);
    if (tr) zoomTrip(tr);
}

// ---- signals ----

function colorOf(name) {
    if (!st.colors.has(name)) {
        const used = new Set(st.selected.map(n => st.colors.get(n)));
        st.colors.set(name, PALETTE.find(c => !used.has(c)) || PALETTE[st.colors.size % PALETTE.length]);
    }
    return st.colors.get(name);
}

function signalInfo(s) {
    const m = s.meta;
    $("signalTitle").textContent = labelOf(s);
    const details = $("signalDetails"), fields = el("dl");
    const field = (key, value) => fields.append(el("dt", "", key), el("dd", "", value));
    const descriptions = {
        can: "Автомобіль передає цей кадр на шині CAN. Сайт читає його з запису за таблицею сигналів MegaOpen.",
        diag: "Блок відповів на діагностичний запит. Сайт збирає відповідь із кадрів CAN і розбирає за профілем DDT. Наявність поля у відповіді не підтверджує наявність опції в авто.",
        derived: "Сайт обчислює цей показник із записаних даних про пальне.",
        log: "Значення з текстового журналу плати.",
        gps: "Дані GPS із запису Companion.",
        raw: "Значення окремого байта записаного кадру CAN.",
    };
    field("Джерело", origin(s));
    const last = lastReading(s, st.marker);
    if (last) field("Останній вимір", fmt(last.v, m) + " " + unitOf(m) + " · " + clock(last.t, true));
    if (m.source === "diag") {
        field("Запит → відповідь", "0x" + m.tx + " → " + frameId(m.id));
        field("Назва DDT", m.original);
    }
    field("Ключ CSV", s.name);
    if (m.note) field("Опис", m.note);
    if (m.hypothesis) field("Перевірка", "Гіпотеза. Розшифрування ще не підтверджене на авто.");
    field("Усі записи", day(s.start) + " " + clock(s.start) + " – " + day(s.end) + " " + clock(s.end));
    const note = temperatureNote(s);
    details.replaceChildren(el("p", "dim", descriptions[m.source]));
    if (note) details.append(el("p", "explain", note));
    details.append(fields);
    $("signalDlg").showModal();
}

// A single expanded UCH group can have over a thousand fields. Only the rows
// in and just outside the viewport need updating when the cursor moves.
const visibleSignals = new Set();
const signalObserver = new IntersectionObserver(entries => {
    for (const { target, isIntersecting } of entries) {
        if (isIntersecting && target.isConnected) visibleSignals.add(target);
        else visibleSignals.delete(target);
    }
    renderValues();
}, { root: $("signals"), rootMargin: "100px 0px" });

function renderSignals() {
    if (!st.ds) return;
    const query = $("sigSearch").value.trim(), scope = $("sigScope").value, source = $("sigSource").value;
    const groups = signalGroups(st.ds.series, { query, source, scope, selected: st.selected, a: tl.t0, b: tl.t1 });
    const n = groups.reduce((sum, g) => sum + g.list.length, 0);
    $("sigCount").textContent = `${n} з ${st.ds.series.size}`;
    $("chosenCount").textContent = st.selected.length;
    $("sigNone").disabled = st.selected.length === 0;
    $("sigNone").textContent = st.selected.length ? `Зняти (${st.selected.length})` : "Зняти";
    const list = $("signals"), focus = list.contains(document.activeElement) ? document.activeElement.dataset.key : null;
    const frag = document.createDocumentFragment();
    let refocus;
    for (const g of groups) {
        const closed = st.collapsed.get(g.order) ?? (!query && !source && scope !== "selected" && g.order >= 14);
        const head = el("button", "grp disclosure " + g.source);
        head.append(el("span", "source", SOURCES[g.source]), document.createTextNode(g.title), el("span", "count", g.list.length));
        head.setAttribute("aria-expanded", String(!closed));
        head.dataset.key = "group-" + g.order;
        if (head.dataset.key === focus) refocus = head;
        head.onclick = () => { st.collapsed.set(g.order, !closed); renderSignals(); };
        frag.append(head);
        if (closed) continue;
        for (const s of g.list) {
            const on = st.selected.includes(s.name);
            const row = el("div", "sig" + (on ? " on" : ""));
            row.dataset.name = s.name;
            const btn = el("button", "pick"), box = el("span", "box", on ? "✓" : "");
            btn.setAttribute("aria-pressed", String(on));
            btn.dataset.key = s.name;
            if (s.name === focus) refocus = btn;
            if (on) box.style.background = colorOf(s.name);
            const name = el("span", "name", labelOf(s));
            if (s.meta.hypothesis) name.append(el("span", "hyp", " ?"));
            const sub = s.meta.source === "diag" ? s.meta.request : s.name === unitOf(s.meta) ? "" : s.name;
            btn.append(box, name, el("small", "", sub), el("span", "val"));
            btn.title = [labelOf(s), origin(s), temperatureNote(s), s.name, s.meta.hypothesis ? "Гіпотеза" : "", s.meta.note].filter(Boolean).join("\n");
            btn.onclick = () => toggle(s.name);
            const info = el("button", "info", "i");
            info.title = "Джерело й опис";
            info.setAttribute("aria-label", "Джерело й опис · " + labelOf(s) + " · " + origin(s));
            info.dataset.key = "info-" + s.name;
            if (info.dataset.key === focus) refocus = info;
            info.onclick = () => signalInfo(s);
            row.append(btn, info);
            frag.append(row);
        }
    }
    if (!n) {
        const reset = el("button", "", "Усі завантажені показники");
        reset.onclick = () => {
            $("sigSearch").value = $("sigSource").value = "";
            $("sigScope").value = "all";
            filterSignals();
        };
        frag.append(el("p", "empty", "За цими умовами показників немає."), reset);
    }
    signalObserver.disconnect();
    visibleSignals.clear();
    list.replaceChildren(frag);
    for (const row of list.querySelectorAll(".sig")) signalObserver.observe(row);
    refocus?.focus({ preventScroll: true });
}

function filterSignals() {
    st.collapsed.clear();
    $("signals").scrollTop = 0;
    renderSignals();
}

function renderValues() {
    if (!st.ds) return;
    const t = st.hover ?? st.marker;
    for (const row of visibleSignals) {
        const s = st.ds.series.get(row.dataset.name), c = row.firstChild.lastChild;
        const u = s.meta.bool ? "" : unitOf(s.meta);
        const point = lastReading(s, t);
        const v = displayValue(s, t, point);
        const text = t === null ? u : v === null ? "—" : fmt(v, s.meta) + (u ? " " + u : "") + (point ? "\n" + clock(point.t) : "");
        if (c.textContent !== text) c.title = c.textContent = text;
        c.classList.toggle("last-reading", !!point);
        c.classList.toggle("nil", v === null);
    }
    $("cursorInfo").textContent = t === null ? "Клацни на графіку, щоб закріпити час" : `${st.hover !== null ? "Вказівник" : "Курсор"}  ${day(t)} ${clock(t, true)}`;
}

function toggle(name) {
    const i = st.selected.indexOf(name);
    if (i >= 0) { st.selected.splice(i, 1); st.colors.delete(name); } else { st.selected.push(name); colorOf(name); }
    renderSignals(); applyPanes(); refreshPivot(); writeHash();
}

function applyPanes() {
    const sigs = st.selected.map(n => st.ds.series.get(n)).filter(Boolean);
    const digital = sigs.filter(s => isDigital(s.meta)), analog = sigs.filter(s => !isDigital(s.meta));
    const q = s => ({ name: s.name, color: colorOf(s.name) });
    const panes = [];
    if (st.overlay) { if (analog.length) panes.push({ kind: "overlay", signals: analog.map(q) }); }
    else {
        const by = new Map();
        for (const s of analog) { const u = unitOf(s.meta) || "·" + s.name; if (!by.has(u)) by.set(u, []); by.get(u).push(q(s)); }
        for (const signals of by.values()) panes.push({ kind: "analog", signals });
    }
    if (digital.length) panes.push({ kind: "digital", signals: digital.map(q) });
    tl.setPanes(panes);
    $("modeSplit").classList.toggle("on", !st.overlay);
    $("modeOver").classList.toggle("on", st.overlay);
    $("modeOver").setAttribute("aria-pressed", String(st.overlay));
}

// ---- cursor, view ----

function setMarker(t, scroll = true) {
    st.marker = t;
    $("cursorBar").hidden = t === null;
    $("pinTime").textContent = t === null ? "" : clock(t, true);
    $("logDetail").hidden = true;
    $("eventDetail").hidden = true;
    tl.setMarker(t); map.setMarker(t);
    if (st.tab === "pivot") pivot.setMarker(t, scroll);
    if (st.tab === "log") logv.setMarker(t, scroll);
    renderValues(); writeHash();
}

let viewTimer = 0;
function onView() {
    const a = tl.t0, b = tl.t1;
    $("eventDetail").hidden = true;
    $("tripDay").textContent = day(a) === day(b) ? day(a) : day(a).slice(5) + " – " + day(b).slice(5);
    $("tripRange").textContent = clock(a) + " – " + clock(b);
    $("range").replaceChildren(el("span", "date", day(a)), el("b", "", `${clock(a)} – ${day(a) === day(b) ? "" : day(b) + " "}${clock(b)}`), el("span", "duration", dur(b - a)));
    map.setView(a, b);
    markTrip();
    clearTimeout(viewTimer);
    viewTimer = setTimeout(() => {
        if (["window", "changes"].includes($("sigScope").value)) renderSignals();
        refreshPivot(); refreshLog();
    }, 140);
    writeHash();
}

// ---- pivot, log ----

let pvRows = [], pvCols = [];
function refreshPivot() {
    if (!st.ds || st.tab !== "pivot") return;
    const mode = $("pvCols").value;
    const all = [...st.ds.series.values()];
    pvCols = mode === "sel" ? st.selected.map(n => st.ds.series.get(n)).filter(Boolean)
        : mode === "car" ? all.filter(s => s.meta.source !== "log") : all;
    const f = parseFilter($("pvFilter").value, st.ds.series);
    const step = +$("pvStep").value;
    $("tab-pivot").querySelector(".filters").classList.toggle("active",
        !!$("pvFilter").value.trim() || $("pvChanges").checked || mode !== "sel" || step !== 1000);
    $("noCols").hidden = !!pvCols.length;
    $("pivot").hidden = !pvCols.length;
    $("pvCsv").disabled = !pvCols.length;
    pvRows = pvCols.length ? pivotRows(tl.t0, tl.t1, step, pvCols, f.tests, $("pvChanges").checked) : [];
    pivot.set(pvRows, pvCols);
    pivot.setMarker(markerInView(), true);
    $("pvInfo").textContent = f.errors.length ? f.errors.join("; ") : pvCols.length ? `${pvRows.length} × ${pvCols.length}` : "";
    $("pvInfo").title = "Рядки × стовпці у вікні графіка";
    $("pvInfo").className = f.errors.length ? "err" : "dim";
}

function refreshLog() {
    if (!st.ds || st.tab !== "log") return;
    const q = $("lgFilter").value.trim().toLowerCase(), lv = $("lgLevel").value, src = $("lgSrc").value;
    $("tab-log").querySelector(".filters").classList.toggle("active", !!(q || lv || src));
    $("logDetail").hidden = true;
    const lines = st.ds.lines.filter(l => l.t >= tl.t0 && l.t <= tl.t1 && (!lv || lv.includes(l.lvl)) && (!src || l.src === src)
        && (!q || l.text.toLowerCase().includes(q) || l.tag.toLowerCase().includes(q)));
    logv.set(lines);
    logv.setMarker(markerInView(), true);
    $("lgInfo").textContent = `${lines.length} рядків у вікні графіка`;
}

function markerInView() {
    return st.marker !== null && st.marker >= tl.t0 && st.marker <= tl.t1 ? st.marker : null;
}

function showTab(name) {
    if (!["pivot", "log", "map", "health", "data"].includes(name)) name = phone.matches ? "chart" : "pivot";
    st.tab = name;
    st.hover = tl.hover = null;
    tl.tip.hidden = true;
    $("logsView").dataset.tab = name;
    for (const b of document.querySelectorAll(".tabs button")) {
        b.classList.toggle("on", b.dataset.tab === name);
        b.setAttribute("aria-pressed", String(b.dataset.tab === name));
    }
    for (const t of ["pivot", "log", "map", "health", "data"]) $("tab-" + t).hidden = t !== name;
    refreshPivot(); refreshLog(); map.draw(); tl.draw(); renderValues(); writeHash();
}

// ---- the data tab ----

function addRaw(spec, select = true) {
    const m = /^([0-9a-f]{1,3})\.([0-7])$/i.exec(spec.replace(/^0x/i, ""));
    if (!m || !st.ds) return false;
    const id = parseInt(m[1], 16), byte = +m[2], name = `raw.${m[1].toLowerCase()}.${byte}`;
    if (!st.ds.series.has(name)) {
        const s = new Series(name, { unit: "raw", dec: 0, bool: false, group: 12, label: `0x${m[1].toUpperCase()} байт ${byte}`, source: "raw", id });
        const boots = [...st.read.values()].filter(b => b.offset !== null).sort((a, b) => a.offset - b.offset);
        for (const b of boots) for (let k = 0; k < b.n; k++) {
            const i = b.order[k];
            if (b.id[i] === id && b.len[i] > byte) s.push(b.t[i] + b.offset, b.data[i * 8 + byte]);
        }
        if (!s.t.length) return false;
        st.ds.series.set(name, s.seal());
    }
    const key = `${m[1].toLowerCase()}.${byte}`;
    if (!st.raw.includes(key)) st.raw.push(key);
    if (select && !st.selected.includes(name)) toggle(name);
    return true;
}

function renderData() {
    const box = $("tab-data");
    const known = new Set(st.table.rows.map(r => r.id));
    const tb = (head, rows) => {
        const t = el("table", "plain"), h = el("tr");
        for (const c of head) h.append(el("th", "", c));
        t.append(h);
        for (const r of rows) { const tr = el("tr"); for (const c of r) tr.append(el("td", "", String(c))); t.append(tr); }
        return t;
    };
    const ids = [...st.ds.ids].sort((a, b) => a[0] - b[0]);
    const grid = el("div", "idgrid");
    for (const [id, n] of ids) {
        const s = el("span", known.has(id) ? "known" : "", "0x" + id.toString(16).toUpperCase().padStart(3, "0"));
        s.title = `${n} кадрів у кільці` + (known.has(id) ? " · є в таблиці плати" : " · не декодується: додай байт графіком");
        grid.append(s);
    }
    const row = el("div", "row");
    const idIn = el("input"), byIn = el("input"), go = el("button", "", "Додати графік байта"), msg = el("span", "dim", "");
    idIn.placeholder = "id, напр. 551"; byIn.placeholder = "байт 0–7";
    go.onclick = () => { msg.textContent = addRaw(idIn.value.trim() + "." + byIn.value.trim()) ? "додано до графіків" : "немає таких кадрів"; };
    row.append(idIn, byIn, go, msg);
    box.replaceChildren(
        el("h3", "", "Завантаження плати, що прочитані"),
        tb(["завантаження №", "початок", "кінець", "прошивка", "збірка", "причина", "кадрів CAN", "годинник"],
           st.ds.boots.map(b => [b.no, day(b.start) + " " + clock(b.start), clock(b.end), b.fw, b.build, b.reason, b.frames,
                                 b.clock === "can" ? "з кільця CAN" : "з рядка [time]"])),
        st.ds.skipped.length ? el("p", "err", `Без годинника (не показані): завантаження ${st.ds.skipped.join(", ")}`) : "",
        el("h3", "", `CAN id у кільці (${ids.length}; зелена рамка — є в таблиці сигналів плати)`), grid,
        el("h3", "", "Сирий байт як графік"), row,
        el("h3", "", "Джерело"),
        el("p", "dim", `${st.source.kind === "github" ? "GitHub API, запитів за цей сеанс: " + st.source.calls : st.source.kind === "folder" ? "папка на цьому комп'ютері" : "локальний сервер tools/webdiag_serve.py"} · рядків журналу: ${st.ds.lines.length} · точок GPS: ${st.ds.track.length}`));
}

// ---- helpers, wiring ----

function el(tag, cls = "", text) { const e = document.createElement(tag); if (cls) e.className = cls; if (text !== undefined) e.textContent = text; return e; }

function fail(e) { console.error(e); status(String(e.message || e), { err: true }); }

// Both layouts share the same lists, filters and chart. On phones the dialog
// owns the sidebar just while the user is choosing a trip or signals.
function openPicker(panel) {
    if (!st.ds) return;
    const picker = $("picker");
    picker.dataset.panel = panel;
    picker.setAttribute("aria-label", panel === "trips" ? "Поїздки" : "Показники");
    picker.prepend($("sidebar"));
    if (panel === "trips") $("trips").hidden = false;
    picker.showModal();
    if (panel === "trips") $("trips").querySelector(".on")?.scrollIntoView({ block: "nearest" });
}

function fullChart(on) {
    $("logsView").classList.toggle("fullscreen", on);
    $("fullChart").setAttribute("aria-pressed", String(on));
    $("fullChart").setAttribute("aria-label", on ? "Вийти з повного екрана" : "Графік на весь екран");
    document.querySelector("header").hidden = on;
}

function zoom(factor) {
    if (!st.ds) return;
    const t = markerInView() ?? (tl.t0 + tl.t1) / 2;
    tl.setView(t + (tl.t0 - t) * factor, t + (tl.t1 - t) * factor);
}

function movePin(delta) {
    if (!st.ds || st.marker === null) return;
    const t = Math.max(st.ds.t0, Math.min(st.marker + delta, st.ds.t1));
    const half = (tl.t1 - tl.t0) / 2;
    if (t < tl.t0 || t > tl.t1) tl.setView(t - half, t + half);
    setMarker(t);
}

function bindPhoneControls() {
    $("pickTrip").onclick = () => openPicker("trips");
    $("sideToggle").onclick = () => openPicker("signals");
    $("picker").onclose = () => {
        $("logsView").prepend($("sidebar"));
        $("trips").hidden = $("tripToggle").getAttribute("aria-expanded") !== "true";
    };
    $("zoomIn").onclick = () => zoom(0.5);
    $("zoomOut").onclick = () => zoom(2);
    $("fullChart").onclick = () => fullChart(!$("logsView").classList.contains("fullscreen"));
    $("clearPin").onclick = () => setMarker(null);
    $("backSec").onclick = () => movePin(-1000);
    $("nextSec").onclick = () => movePin(1000);
    $("pinTime").onclick = () => { showTab("chart"); movePin(0); };
    for (const button of document.querySelectorAll(".filters")) button.onclick = () => {
        const open = button.parentElement.classList.toggle("expanded");
        button.setAttribute("aria-expanded", String(open));
        if (st.marker !== null) setMarker(st.marker);
    };
    phone.addEventListener("change", () => {
        if ($("picker").open) $("picker").close();
        fullChart(false);
        if (st.ds) showTab(phone.matches && st.tab === "pivot" ? "chart" : st.tab);
    });
}

function openDialog(err) {
    $("ghRepo").value = localStorage.getItem("mo-diag-repo") || "";
    $("ghToken").value = localStorage.getItem("mo-diag-token") || "";
    $("srcErr").hidden = !err; $("srcErr").textContent = err || "";
    if (!$("srcDlg").open) $("srcDlg").showModal();
}

async function start() {
    st.table = await (await fetch("data/signals.json")).json();
    st.table.health = await (await fetch("data/health-rules.json")).json();
    st.table.ddt = await (await fetch("data/ddt.json")).json();
    tl = new Timeline($("timeline"), {
        onView, onHover: t => { st.hover = t; renderValues(); },
        onClick: (t, hit) => {
            setMarker(t);
            if (phone.matches && hit) {
                $("eventDetail").textContent = hit.lane.label + " · " + hit.item.text;
                $("eventDetail").hidden = false;
            }
        },
        onFit: () => tl.setView(st.ds.t0, st.ds.t1),
    });
    pivot = new Pivot($("pivot"), { onPick: t => setMarker(t, false) });
    logv = new LogView($("log"), { onPick: (t, line) => {
        setMarker(t, false);
        if (phone.matches) {
            $("logDetail").textContent = line.text;
            $("logDetail").hidden = false;
        }
    } });
    map = new TrackMap($("map"), { onPick: t => setMarker(t) });
    setv = new SettingsView($("settingsView"), $("saveDlg"), { source: () => st.source, board: () => st.board, status });
    $("viewLogs").onclick = () => showView("logs");
    $("viewSettings").onclick = () => showView("settings");

    $("srcBtn").onclick = () => openDialog();
    $("srcBtn").textContent = "Джерело…";
    $("ghGo").onclick = e => {
        e.preventDefault();
        const repo = $("ghRepo").value.trim().replace(/^https:\/\/github\.com\//, "").replace(/\/$/, ""), token = $("ghToken").value.trim();
        if (!/^[\w.-]+\/[\w.-]+$/.test(repo) || !token) { openDialog("Потрібні репозиторій (власник/назва) і токен."); return; }
        localStorage.setItem("mo-diag-repo", repo); localStorage.setItem("mo-diag-token", token);
        $("srcDlg").close();
        connect(new GitHubSource(repo, token)).catch(x => { fail(x); openDialog(String(x.message || x)); });
    };
    $("forget").onclick = async () => { await forgetAll(); $("ghToken").value = ""; $("srcErr").hidden = false; $("srcErr").textContent = "Токен і кеш логів у цьому браузері стерто."; };
    $("dirPick").onchange = e => { if (!e.target.files.length) return; $("srcDlg").close(); connect(new FilesSource(e.target.files)).catch(fail); };
    $("device").onchange = e => {
        st.board = st.inv.boards.find(b => b.name === e.target.value); st.read.clear(); st.ds = null;
        loadMore().then(() => { if (st.view === "settings") setv.open(); }).catch(fail);
    };
    $("older").onclick = () => loadMore().catch(fail);
    $("fit").onclick = () => { if (st.ds) tl.setView(st.ds.t0, st.ds.t1); };
    $("prevTrip").onclick = () => stepTrip(-1);
    $("nextTrip").onclick = () => stepTrip(1);
    $("modeSplit").onclick = () => { st.overlay = false; applyPanes(); writeHash(); };
    $("modeOver").onclick = () => { st.overlay = !phone.matches || !st.overlay; applyPanes(); writeHash(); };
    bindPhoneControls();
    $("tripToggle").onclick = () => {
        $("trips").hidden = !$("trips").hidden;
        $("tripToggle").setAttribute("aria-expanded", String(!$("trips").hidden));
    };
    $("events").onclick = () => {
        $("eventDetail").hidden = true;
        tl.showEvents = !tl.showEvents;
        $("events").setAttribute("aria-pressed", String(tl.showEvents));
        tl.draw();
    };
    $("sigSearch").oninput = filterSignals;
    $("sigScope").onchange = $("sigSource").onchange = filterSignals;
    $("sigNone").onclick = () => { st.selected = []; st.colors.clear(); renderSignals(); applyPanes(); refreshPivot(); writeHash(); };
    for (const b of document.querySelectorAll(".tabs button")) b.onclick = () => showTab(b.dataset.tab);
    for (const id of ["pvStep", "pvCols", "pvChanges"]) $(id).onchange = refreshPivot;
    $("pvFilter").oninput = refreshPivot;
    for (const id of ["lgLevel", "lgSrc"]) $(id).onchange = refreshLog;
    $("lgFilter").oninput = refreshLog;
    $("pvCsv").onclick = () => {
        const a = el("a");
        a.href = URL.createObjectURL(new Blob([pivotCsv(pvRows, pvCols)], { type: "text/csv" }));
        a.download = `megaopen-${day(tl.t0)}-${clock(tl.t0).replace(/:/g, "")}.csv`;
        a.click();
        setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    };
    // the splitter
    $("split").onpointerdown = e => {
        const b = $("bottom"), y0 = e.clientY, h0 = b.offsetHeight;
        const move = m => { b.style.height = Math.max(80, Math.min(window.innerHeight - 220, h0 + y0 - m.clientY)) + "px"; };
        const up = () => { removeEventListener("pointermove", move); removeEventListener("pointerup", up); };
        addEventListener("pointermove", move); addEventListener("pointerup", up);
    };
    addEventListener("keydown", e => {
        if (!st.ds || document.querySelector("dialog[open]") || /INPUT|SELECT|TEXTAREA/.test(e.target.tagName)) return;
        if (e.key === "Escape" && $("logsView").classList.contains("fullscreen")) { fullChart(false); return; }
        const span = tl.t1 - tl.t0, mid = (tl.t0 + tl.t1) / 2;
        if (e.key === "ArrowLeft" || e.key === "ArrowRight") {
            const d = (e.key === "ArrowLeft" ? -1 : 1) * (e.shiftKey ? 10000 : 1000);
            const t = (st.marker ?? mid) + d;
            setMarker(t);
            if (t < tl.t0 || t > tl.t1) tl.setView(t - span / 2, t + span / 2);
        } else if (e.key === "+" || e.key === "=") tl.setView(mid - span / 4, mid + span / 4);
        else if (e.key === "-") tl.setView(mid - span, mid + span);
        else if (e.key === "f" || e.key === "а") tl.setView(st.ds.t0, st.ds.t1);
        else if (e.key === "Escape") setMarker(null);
        else return;
        e.preventDefault();
    });

    const dev = await DevSource.probe();
    if (dev) return connect(dev);
    const repo = localStorage.getItem("mo-diag-repo"), token = localStorage.getItem("mo-diag-token");
    if (repo && token) return connect(new GitHubSource(repo, token)).catch(x => { fail(x); openDialog(String(x.message || x)); });
    openDialog();
}

start().catch(fail);
