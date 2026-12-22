// From the files of megaopen-logs to one dataset on one clock: series, lanes, log lines, drives.
// A source gives list() -> [{path, sha, size}] and read(path) -> Uint8Array (source.js).

import { readFile, FRAME, KEYFRAME, MARKER, idOf, busOf, extOf, Markers } from "./mocap.js";
import { CABIN, Decoder, Series } from "./decode.js";
import { parseBoardLog, parseHuLog, parseGps, counters, driveLine, classify, appLine, PERIODIC } from "./logs.js";
import { bodyEvents, nodeSpans, KIND_COLOR } from "./body.js";
import { findTrips, summarize, holds, states, voltageDips, fuel, fuelUse } from "./trips.js";

const dec = new TextDecoder("utf-8");

/**
 * What is in the repository: boards with their boots and capture sessions, head units with their
 * runs. Both layouts of the board's folder are read:
 *   2.0:  boot-NNNNN/can-NNNNNN.bin + log-NNNNNN.txt (the rings)
 *   1.x:  boot-NNNNN/NNNN.log + flash-NN.log, the CAN in cap/<session>/*.bin (its header names the boot)
 *   bb/NNNNNN-<event>-bootNNNNN.bin: a blackbox dump (MOBB1) whose CAN segments belong to that boot
 *   (2.0.9's `sleep` holds the ring's last segment, the one the board loses with its power)
 * A board's `units` are what can be put on the time axis, oldest first: capture sessions, then
 * the boots with a CAN ring.
 */
export function inventory(list) {
    const boards = new Map(), hus = new Map();
    const board = name => {
        if (!boards.has(name)) boards.set(name, { name, boots: new Map(), caps: new Map(), config: {} });
        return boards.get(name);
    };
    for (const f of list) {
        let m = /^(mo-[^/]+)\/boot-(\d+)\/([^/]+)$/.exec(f.path);
        if (m) {
            const kind = /^can-\d+\.bin$/.test(m[3]) ? "can" : /^(log-\d+\.txt|\d+\.log|flash-\d+\.log|log-end\.txt)$/.test(m[3]) ? "log" : "";
            if (!kind) continue;
            const boots = board(m[1]).boots, no = +m[2];
            if (!boots.has(no)) boots.set(no, { kind: "boot", id: "boot:" + no, device: m[1], no, can: [], log: [], bb: [], bytes: 0 });
            boots.get(no)[kind].push(f);
            boots.get(no).bytes += f.size || 0;
            continue;
        }
        m = /^(mo-[^/]+)\/bb\/\d+-[a-z0-9]+-boot(\d+)\.bin$/.exec(f.path);
        if (m) {
            const boots = board(m[1]).boots, no = +m[2];
            if (!boots.has(no)) boots.set(no, { kind: "boot", id: "boot:" + no, device: m[1], no, can: [], log: [], bb: [], bytes: 0 });
            boots.get(no).bb.push(f);
            boots.get(no).bytes += f.size || 0;
            continue;
        }
        m = /^(mo-[^/]+)\/config\/(app|settings|car)\.json$/.exec(f.path);
        if (m) { board(m[1]).config[m[2]] = f; continue; }
        m = /^(mo-[^/]+)\/cap\/(\d+)\/[^/]+\.bin$/.exec(f.path);
        if (m) {
            const caps = board(m[1]).caps, no = +m[2];
            if (!caps.has(no)) caps.set(no, { kind: "cap", id: "cap:" + no, device: m[1], session: no, can: [], log: [], bytes: 0 });
            caps.get(no).can.push(f);
            caps.get(no).bytes += f.size || 0;
            continue;
        }
        m = /^(hu-[^/]+)\/(\d{4}-\d\d-\d\d)\/(run-[^/]+)\/(log|gps)-(\d+)\.(txt|csv)$/.exec(f.path);
        if (m) {
            if (!hus.has(m[1])) hus.set(m[1], new Map());
            const runs = hus.get(m[1]);
            const id = m[2] + "/" + m[3];
            if (!runs.has(id)) runs.set(id, { device: m[1], day: m[2], run: m[3], log: [], gps: [] });
            (m[4] === "log" ? runs.get(id).log : runs.get(id).gps).push(f);
        }
    }
    const byPath = (a, b) => (a.path < b.path ? -1 : 1);
    const out = { boards: [], hus: [] };
    for (const b of boards.values()) {
        const boots = [...b.boots.values()].sort((x, y) => x.no - y.no), caps = [...b.caps.values()].sort((x, y) => x.session - y.session);
        for (const u of [...boots, ...caps]) { u.can.sort(byPath); u.log.sort(byPath); (u.bb || []).sort(byPath); }
        out.boards.push({ name: b.name, boots, caps, config: b.config, units: [...caps, ...boots.filter(x => x.can.length || x.bb.length)] });
    }
    for (const [name, runs] of hus) {
        const list = [...runs.values()].sort((a, b) => (a.day + a.run < b.day + b.run ? -1 : 1));
        for (const r of list) { r.log.sort(byPath); r.gps.sort(byPath); }
        out.hus.push({ name, runs: list });
    }
    return out;
}

/**
 * One boot read: the car bus' frames (uptime), the segments' clocks, the log. Nothing decoded yet.
 * files: {can: [Uint8Array], log: [string]}
 */
export function readBoot(no, files) {
    let cap = 1 << 15, n = 0;
    let t = new Float64Array(cap), id = new Uint16Array(cap), len = new Uint8Array(cap), data = new Uint8Array(cap * 8);
    const clocks = [], markers = new Markers(), builds = new Set(), errors = [];
    let headBoot = null;
    let records = 0, segments = 0;
    for (const bytes of files.can) {
        try {
            const r = readFile(bytes, (rt, w, ln, kind, d) => {
                records++;
                if (kind === MARKER) { markers.add(rt, w, ln, d); return; }
                if (kind !== FRAME && kind !== KEYFRAME) return;
                if (busOf(w) !== 0 || extOf(w)) return;
                if (n === cap) {
                    cap *= 2;
                    const g = (A, k = 1) => { const x = new A.constructor(cap * k); x.set(A); return x; };
                    t = g(t); id = g(id); len = g(len); data = g(data, 8);
                }
                t[n] = rt; id[n] = idOf(w); len[n] = Math.min(ln, 8);
                data.set(d.subarray(0, 8), n * 8);
                n++;
            });
            for (const h of r.headers) {
                segments++;
                if (h.build) builds.add(h.build);
                if (headBoot === null) headBoot = h.boot;
                if (h.wallSec) clocks.push({ up: h.wallAtMs, wall: h.wallSec * 1000, seq: h.seq });
            }
        } catch (e) { errors.push(String(e.message || e)); }
    }
    const order = new Uint32Array(n);
    for (let i = 0; i < n; i++) order[i] = i;
    let sorted = true;
    for (let i = 1; i < n; i++) if (t[i] < t[i - 1]) { sorted = false; break; }
    if (!sorted) order.sort((a, b) => t[a] - t[b] || a - b);
    const log = parseBoardLog(files.log);
    // one clock for the boot: the newest the segments carry, else the log's [time] line
    let offset = null, clock = "none";
    if (clocks.length) { offset = clockOffset(clocks); clock = "can"; }
    else if (log.offset !== null) { offset = log.offset; clock = "log"; }
    if (no === null || no === undefined) no = headBoot;
    return { no, n, t, id, len, data, order, offset, clock, clocks, markers: markers.list, log, records, segments,
             build: [...builds].join(" "), errors };
}

/**
 * wall ms = uptime + offset, from the segments' clocks [{up, wall}]. A header carries whole
 * seconds, so each clock is up to a second early: the largest offset of those that agree with the
 * newest one (within 5 s; a clock set again mid-boot disagrees) is the closest.
 */
export function clockOffset(clocks) {
    const newest = clocks.reduce((a, b) => (b.up >= a.up ? b : a));
    const base = newest.wall - newest.up;
    let best = base;
    for (const c of clocks) { const o = c.wall - c.up; if (Math.abs(o - base) <= 5000 && o > best) best = o; }
    return best;
}

const BOARD_GROUP = 13;

/**
 * The dataset of the boots read (readBoot) and the head unit's runs ({logs: [string], gps: [string]}).
 * Everything on wall-clock ms. Boots without a clock are listed in `skipped`.
 */
export function build(table, boots, huRuns = []) {
    const decoder = new Decoder(table);
    const series = decoder.series;
    const lines = [];                 // {t, src, lvl, tag, text}
    const events = [];                // {lane, kind, t, text}
    const info = [], skipped = [];
    const usable = boots.filter(b => { if (b.offset === null) { skipped.push(b.unit || b.no); return false; } return true; })
        .sort((a, b) => (a.offset + (a.n ? a.t[a.order[0]] : 0)) - (b.offset + (b.n ? b.t[b.order[0]] : 0)));
    const board = (name, label, unit, gapMs) => {
        let s = series.get(name);
        if (!s) { s = new Series(name, { unit, dec: 0, bool: false, group: BOARD_GROUP, label, source: "log" }); s.gapMs = gapMs; series.set(name, s); }
        return s;
    };
    const huTexts = new Set();
    const hu = [];
    let track = [];
    for (const r of huRuns) {
        for (const text of r.logs) for (const l of parseHuLog(text)) { hu.push(l); huTexts.add(l.stamp + " " + l.text.slice(0, 60)); }
        for (const text of r.gps) track = track.concat(parseGps(text));
    }
    for (const b of usable) {
        decoder.diag.streams.clear();
        const off = b.offset;
        const firstReading = decoder.cabin.length;
        for (let k = 0; k < b.n; k++) {
            const i = b.order[k];
            decoder.frame(b.t[i] + off, b.id[i], b.data.subarray(i * 8, i * 8 + 8), b.len[i]);
        }
        const start = b.n ? b.t[b.order[0]] + off : (b.log.lines.length ? b.log.lines[0].up + off : NaN);
        const endCan = b.n ? b.t[b.order[b.n - 1]] + off : NaN;
        for (let i = firstReading; i < decoder.cabin.length; i++) decoder.cabin[i].end = endCan;
        const endLog = b.log.lines.length ? b.log.lines[b.log.lines.length - 1].up + off : NaN;
        info.push({ no: b.no, unit: b.unit || "boot:" + b.no, start, end: Math.max(endCan || 0, endLog || 0) || start, canEnd: endCan, frames: b.n, clock: b.clock,
                    fw: b.log.boot?.fw || "", build: b.log.boot?.build || b.build, reason: b.log.boot?.reason || "",
                    errors: b.errors });
        for (const m of b.markers) events.push({ lane: "mark", kind: "mark", t: m.t + off, text: `#${m.no} ${m.text}` });
        for (const l of b.log.lines) {
            const t = l.up + off;
            let dup = false;
            if (l.tag === "app") {                       // Companion's line, also in its own log: keep one
                const a = appLine(l.text);
                dup = !!a.stamp && huTexts.has(a.stamp + " " + a.body.slice(0, 60));
            }
            if (!dup) lines.push({ t, src: "board", boot: b.no, lvl: l.lvl, tag: l.tag, text: l.text });
            if (PERIODIC.has(l.tag)) {
                for (const [k, v, u] of counters(l.text)) board(`b.${l.tag}.${k}`, `[${l.tag}] ${k}`, u, 130000).push(t, v);
            } else if (l.tag === "drive") {
                const d = driveLine(l.text);
                if (d) {
                    board("b.drive.gear", "Передача (плата)", "", 130000).push(t, d.gear);
                    board("b.drive.ratio", "Передатне число (плата)", "", 130000).push(t, d.ratio);
                }
            }
            if (dup) continue;
            const c = classify(l.tag, l.lvl, l.text);
            if (c) events.push({ ...c, t });
        }
    }
    for (const l of hu) {
        lines.push({ t: l.t, src: "hu", lvl: "I", tag: "hu", text: l.text });
        const c = classify("", "I", l.text);
        if (c) events.push({ ...c, t: l.t });
        else if (/^(usb link: (up|lost|no board)|board HELLO|companion \S+ \(code|journal: )/.test(l.text))
            events.push({ lane: "app", kind: "app", t: l.t, text: l.text });
    }
    lines.sort((a, b) => a.t - b.t);

    // derived series: the tank's minute, the GPS
    const f = fuel(series);
    if (f.median.length) {
        const s = new Series("fuel_level_med", { unit: "L", dec: 0, bool: false, group: 3, label: "Пальне, медіана за хвилину", source: "derived" });
        for (const [t, v] of f.median) s.push(t, v);
        series.set(s.name, s);
    }
    // the engine ECU's fuel counter as fuel: litres, L/h, L/100 km (the 80 mm3 scale is the table's hypothesis)
    const use = fuelUse(series);
    for (const [name, label, unit, d, pts] of [["fuel_used", "Витрачено пального (лічильник ЕБУ)", "L", 3, use.used],
        ["fuel_rate", "Витрата за годину (лічильник ЕБУ)", "L/h", 2, use.rate], ["fuel_per100", "Витрата на 100 км (лічильник ЕБУ)", "L/100km", 1, use.per100]]) {
        if (!pts.some(p => !Number.isNaN(p[1]))) continue;
        const s = new Series(name, { unit, dec: d, bool: false, group: 3, label, source: "derived", hypothesis: true,
                                     note: "0x551 байт 1: 8-бітний лічильник, 80 мм³ на відлік, перевертається на 256" });
        s.t = pts.map(p => p[0]); s.v = pts.map(p => p[1]); s._seenT = s.t[s.t.length - 1]; s._last = s.v[s.v.length - 1];
        for (const p of pts) if (!Number.isNaN(p[1])) { if (p[1] < s.min) s.min = p[1]; if (p[1] > s.max) s.max = p[1]; }
        s.n = pts.length;
        series.set(name, s);
    }
    if (track.length) {
        track.sort((a, b) => a.t - b.t);
        const mk = (name, label, unit, d) => new Series(name, { unit, dec: d, bool: false, group: 0, label, source: "gps" });
        const sp = mk("gps_speed", "Швидкість GPS", "km/h", 1), alt = mk("gps_alt", "Висота GPS", "m", 0), acc = mk("gps_acc", "Точність GPS", "m", 1);
        for (const s of [sp, alt, acc]) s.gapMs = 30000;
        for (const p of track) {
            if (p.spd !== null) sp.push(p.t, Math.round(p.spd * 36) / 10);
            if (p.alt !== null) alt.push(p.t, p.alt);
            if (p.acc !== null) acc.push(p.t, p.acc);
        }
        for (const s of [sp, alt, acc]) if (s.t.length) series.set(s.name, s);
    }
    for (const s of series.values()) s.seal();

    // the body and the power, moment by moment: on the timeline (a lane) and in the journal
    const body = bodyEvents(series, decoder.seen, info.filter(b => b.frames).map(b => [b.start, b.canEnd]));
    body.push(...powerEvents(usable, info, hu));
    body.sort((x, y) => x.t - y.t);
    for (const e of body) lines.push({ t: e.t, src: "can", lvl: "I", tag: "кузов", text: e.text });
    lines.sort((a, b) => a.t - b.t);

    const trips = findTrips(series);
    // Keep the display intervals separate from Series.at(), which feeds filters and CSV.
    // No extension beyond a drive, this recording, or the next reply (including 0xFF).
    if (series.has(CABIN)) {
        const samples = decoder.cabin;
        let j = 0;
        for (let i = 0; i < samples.length; i++) {
            const p = samples[i];
            while (j < trips.length && trips[j].end < p.t) j++;
            const trip = trips[j];
            const stop = trip && trip.start <= p.t ? trip.end : p.t;
            p.end = Math.min(p.end, stop, samples[i + 1]?.t ?? Infinity);
        }
        series.get(CABIN).samples = samples;
    }
    for (const tr of trips) Object.assign(tr, summarize(tr, series));
    const lanes = makeLanes(series, events.concat(decoder.diag.reads), f.refuels, trips, body, nodeSpans(decoder.seen), table.health?.timeline);
    let t0 = Infinity, t1 = -Infinity;
    for (const s of series.values()) { if (s.start < t0) t0 = s.start; if (s.end > t1) t1 = s.end; }
    for (const b of info) { if (b.start < t0) t0 = b.start; if (b.end > t1) t1 = b.end; }
    return { series, lanes, lines, trips, track, boots: info, skipped, ids: decoder.ids, seen: decoder.seen, body, replies: decoder.diag.count, t0, t1 };
}

const ENG = ["#5b6472", "#c9882b", "#2e9e5b", "#d4b21f"];          // off, stopping, running, cranking
export const WARN = [["batt_lamp", "заряд"], ["oil_press_sw", "тиск оливи"], ["fuel_low", "мало пального"], ["airbag_fault", "airbag"],
              ["roof_fault", "дах"], ["limp_551", "прапорець ЕБУ 0x551"], ["limp_181", "прапорець ЕБУ 0x181"]];

/** The event lanes: [{id, label, items: [{t0, t1, color, text}]}]; t1 === t0 is a moment. */
export function makeLanes(series, events, refuels, trips, body = [], nodes = [], timeline) {
    const lanes = [];
    const lane = (id, label, items) => { if (items.length) lanes.push({ id, label, items: items.sort((a, b) => (a.z || 0) - (b.z || 0) || a.t0 - b.t0) }); };
    lane("trip", "Поїздки", trips.map(tr => ({ t0: tr.start, t1: tr.end, color: "#3b6fd4", text: "Поїздка " + tr.id.slice(5) })));

    const ign = [];
    for (const x of holds(series.get("key_acc"), v => v === 1)) ign.push({ ...x, color: "#7b8794", text: "ключ: ACC", z: 0 });
    for (const x of holds(series.get("key_on"), v => v === 1)) ign.push({ ...x, color: "#d9a514", text: "запалення увімкнене", z: 1 });
    for (const x of holds(series.get("starter"), v => v === 1)) ign.push({ ...x, color: "#e2572b", text: "стартер", z: 2 });
    lane("ign", "Запалення", ign);

    const eng = series.get("eng_state");
    const names = eng?.meta.states || [];
    lane("eng", "Двигун", states(eng).filter(x => x.v !== 0).map(x => ({ t0: x.t0, t1: x.t1, color: ENG[x.v], text: "двигун: " + names[x.v] })));

    lane("body", "Кузов і живлення", body.map(e => ({ t0: e.t, t1: e.t, color: KIND_COLOR[e.kind] || "#7b8794", text: e.text, kind: e.kind })));
    const open = [];
    for (const [name, word, color] of [["door_fl", "двері водія", "#4c9bff"], ["door_fr", "двері пасажира", "#2ec4c6"], ["door_rl", "задні ліві", "#9aa8b8"],
        ["door_rr", "задні праві", "#9aa8b8"], ["boot", "багажник", "#c77dff"]])
        for (const x of holds(series.get(name), v => v === 1)) open.push({ t0: x.t0, t1: x.t1, color, text: `${word} відчинено, ${dur(x.t1 - x.t0)}` });
    lane("doors", "Двері й багажник", open);
    lane("lock", "Замок", holds(series.get("locked"), v => (v & 2) !== 0).map(x => ({ t0: x.t0, t1: x.t1, color: "#ff7b54", text: `двері замкнено, ${dur(x.t1 - x.t0)}` })));
    const esp = nodes.find(n => n.key === "esp");
    lane("esp", "ABS/ESP на шині", (esp ? esp.spans : []).map(([a, b]) => ({ t0: a, t1: b, color: "#3fc380", text: `ABS/ESP шле кадри (0x284, 0x285, 0x2A0, 0x354, 0x244), ${dur(b - a)}` })));

    const mil = states(series.get("mil_lamp")).filter(x => x.v === 1 || x.v === 2)
        .map(x => ({ t0: x.t0, t1: x.t1, color: x.v === 2 ? "#e0392b" : "#e08a2b",
                     text: `Check Injection ${x.v === 2 ? "блимає" : "горить"}, ${dur(x.t1 - x.t0)}` }));
    lane("mil", "Check Injection", mil);

    const warn = [];
    for (const [name, word] of WARN)
        for (const x of holds(series.get(name), v => v === 1))
            warn.push({ t0: x.t0, t1: x.t1, color: name.startsWith("limp") ? "#e0392b" : "#e08a2b", text: `${word}, ${dur(x.t1 - x.t0)}` });
    for (const x of holds(series.get("mil"), v => v !== 0))
        warn.push({ t0: x.t0, t1: x.t1, color: "#e08a2b", text: `лампа MIL на щитку (${x.v}), ${dur(x.t1 - x.t0)}` });
    lane("warn", "Лампи й прапорці", warn);

    lane("volt", "Провали напруги", voltageDips(series.get("batt_v"), timeline).map(x => {
        const crank = eng && [x.t0, (x.t0 + x.t1) / 2, x.t1].some(t => eng.at(t) === 3);
        return { t0: x.t0, t1: x.t1, color: crank ? "#8a7bd1" : "#c23bd4",
                 text: `до ${x.min.toFixed(2)} V, ${dur(x.t1 - x.t0)}${crank ? " (стартер)" : ""}` };
    }));

    const pick = (id, colors) => events.filter(e => e.lane === id).map(e => ({ ...e, t0: e.t, t1: e.t, color: colors[e.kind] || "#7b8794", text: e.text, kind: e.kind }));
    lane("misfire", "Пропуски запалювання", pick("misfire", { misfire: "#e0392b" }));
    lane("dtc", "Коди несправностей", pick("dtc", { dtc: "#e0392b", dtc0: "#2e9e5b", clear: "#3b6fd4", on: "#a3122a", off: "#1f7a45" }));
    lane("diag", "ЕБУ двигуна (плата)", pick("diag", { warn: "#e0392b", info: "#3b6fd4", state: "#7b8794" }));
    lane("fuel", "Заправки", refuels.map(r => ({ t0: r.t, t1: r.t, color: "#2e9e5b", text: `Заправка: ${r.from} → ${r.to} L` })));
    lane("rule", "Правила плати", pick("rule", { rule: "#c9882b" }));
    lane("mark", "Мітки", pick("mark", { mark: "#3b6fd4" }));
    lane("app", "Companion", pick("app", { app: "#3b6fd4", cov: "#7b5bd1", covbad: "#e0392b" }));
    lane("log", "Журнал плати (W/E)", pick("log", { err: "#e0392b", warn: "#c9882b", boot: "#3b6fd4" }));
    return lanes;
}

export function dur(ms) {
    const s = Math.round(ms / 1000);
    if (s < 60) return s + " с";
    if (s < 3600) return Math.floor(s / 60) + " хв " + (s % 60) + " с";
    return Math.floor(s / 3600) + " год " + Math.floor(s % 3600 / 60) + " хв";
}

/**
 * Reads a unit (a boot with its rings, or a capture session) through a source: readBoot's result.
 * A capture session names its boot in the header: that boot's log files are read with it, unless
 * `haveLog(no)` says another unit already brought them.
 */
export async function loadUnit(source, board, unit, progress = () => {}, haveLog = () => false) {
    const can = [], log = [];
    let done = 0;
    const get = async (f, into, i, text) => {
        const b = await source.read(f);
        into[i] = text ? dec.decode(b) : b;
        progress(++done);
    };
    await pool(unit.can.map((f, i) => () => get(f, can, i, false)), 6);
    let no = unit.kind === "boot" ? unit.no : null, logs = unit.log;
    if (unit.kind === "cap") {
        no = readBoot(null, { can: can.slice(0, 1), log: [] }).no;
        const boot = board.boots.find(b => b.no === no);
        logs = boot && !haveLog(no) ? boot.log : [];
    }
    await pool(logs.map((f, i) => () => get(f, log, i, true)), 6);
    const dumps = [];
    await pool((unit.bb || []).map((f, i) => () => get(f, dumps, i, false)), 6);
    if (dumps.length) mergeDumps(can, dumps);
    const r = readBoot(no, { can, log });
    r.unit = unit.id;
    return r;
}

const u16 = (b, i) => b[i] | b[i + 1] << 8;
const u32 = (b, i) => (b[i] | b[i + 1] << 8 | b[i + 2] << 16 | b[i + 3] << 24) >>> 0;
const MOCAP2 = [77, 79, 67, 65, 80, 50];
const isSeg = (b, i) => i + 80 <= b.length && MOCAP2.every((c, k) => b[i + k] === c);

/**
 * A blackbox dump's CAN segments (MOBB1: a 64-byte header, the stop-frame's reply of u16 at 36
 * bytes, then whole MOCAP2 segments, segLen at 68 and seq at 72) into a boot's ring files [can],
 * in place: a segment the ring has whole is skipped, a longer copy (the ring's newest, cut by the
 * power) replaces it, one the ring never had is added. Pure: model.test.mjs.
 */
export function mergeDumps(can, dumps) {
    const bySeq = new Map();
    can.forEach((b, i) => { if (isSeg(b, 0)) bySeq.set(u32(b, 72), i); });
    for (const d of dumps) {
        if (d.length < 64 || String.fromCharCode(...d.subarray(0, 5)) !== "MOBB1") continue;
        let at = 64 + u16(d, 36);
        while (isSeg(d, at)) {
            const n = u32(d, at + 68);
            if (n < 80 || at + n > d.length) break;
            const seg = d.subarray(at, at + n), seq = u32(seg, 72);
            const i = bySeq.get(seq);
            if (i === undefined) { bySeq.set(seq, can.length); can.push(seg); }
            else if (seg.length > can[i].length) can[i] = seg;
            at += n;
        }
    }
    return can;
}

export async function loadRun(source, run) {
    const logs = [], gps = [];
    await pool([...run.log.map((f, i) => async () => { logs[i] = dec.decode(await source.read(f)); }),
                ...run.gps.map((f, i) => async () => { gps[i] = dec.decode(await source.read(f)); })], 6);
    return { logs, gps };
}

export async function pool(jobs, width) {
    let next = 0;
    const run = async () => { while (next < jobs.length) await jobs[next++](); };
    await Promise.all(Array.from({ length: Math.min(width, jobs.length) }, run));
}

/**
 * The bus and the board going to sleep, the head unit going off: [{t, kind, text}] for the body's
 * lane. From the board's markers (2.0.9: `bus quiet`, `bus back`), its log (`[car] asleep`, the
 * blackbox written, the last line that reached the repository and how the next boot began) and the
 * head unit's (airplane mode on / off: the head unit sleeps or wakes, the board's power with it).
 */
export function powerEvents(boots, info, hu = []) {
    const ev = [], add = (t, kind, text) => { if (Number.isFinite(t)) ev.push({ t, kind, text }); };
    for (const b of boots) {
        for (const m of b.markers) {
            if (m.text === "bus quiet") add(m.t + b.offset, "node", "Шина CAN затихла (2 с без жодного кадру)");
            else if (m.text === "bus back") add(m.t + b.offset, "node", "Шина CAN ожила");
        }
        for (const l of b.log.lines) {
            const t = l.up + b.offset;
            if (l.tag === "car" && /^asleep/.test(l.text)) add(t, "data", "Плата: машина спить, кільце CAN копіюється в чорну скриньку");
            else if (l.tag === "bb" && /dumped seq/.test(l.text)) add(t, "data", "Плата: чорну скриньку записано");
        }
        const last = b.log.lines[b.log.lines.length - 1];
        if (last) {
            const next = info.find(x => x.no > b.no);
            const why = next ? (next.reason === "poweron" ? `; наступний запуск ${next.no} — після зникнення живлення` : `; наступний запуск ${next.no}: ${next.reason || "?"}`) : "";
            add(last.up + b.offset, "data", `Плата: останній рядок лога, що дійшов (запуск ${b.no})${why}`);
        }
    }
    for (const l of hu) {
        if (/airplane_mode_on: 0 -> 1/.test(l.text)) add(l.t, "data", "Магнітола засинає (авіарежим), плата лишається без живлення");
        else if (/airplane_mode_on: 1 -> 0/.test(l.text)) add(l.t, "data", "Магнітола прокинулась");
    }
    return ev;
}
