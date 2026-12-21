import { WARN } from "./model.js";
import { day, clock } from "./chart.js";

const levels = ["none", "ok", "warn", "bad"];
const worst = (...values) => values.reduce((a, b) => levels.indexOf(a) >= levels.indexOf(b) ? a : b, "none");
const volts = v => v == null ? "—" : v.toFixed(2) + " V";
const duration = s => (s.t1 - s.t0) / 1000 + " с";
const topic = (id, title, level, value, text) => ({ id, title, level, value, text, details: [], spans: [] });

function median(values) {
    if (!values.length) return null;
    values.sort((a, b) => a - b);
    const i = values.length >> 1;
    return values.length % 2 ? values[i] : (values[i - 1] + values[i]) / 2;
}

function append(spans, t0, t1, min) {
    const prev = spans.at(-1);
    if (prev && prev.t1 === t0) {
        prev.t1 = t1;
        prev.min = Math.min(prev.min, min);
    } else spans.push({ t0, t1, min });
}

function voltage({ charge: c, rest: r }, series, { start, end }) {
    const at = (name, t) => series.get(name)?.at(t) ?? null;
    const starting = t => at("starter", t) === 1 || at("eng_state", t) === 3;
    const bus = series.get(c.signal), ecu = series.get(c.ecu);
    const { run, range } = c;
    const before = [], measured = [], df = [], rotor = [];
    for (let t = start - r.windowMs; t < start; t += run.stepMs) {
        const v = bus?.at(t);
        if (v != null && (at("rpm", t) ?? Infinity) < r.rpmBelow && !starting(t)) before.push(v);
    }
    const parked = before.length >= r.points ? median(before) : null;
    const rest = topic("rest", "Акумулятор на стоянці",
        parked === null ? "none" : parked < r.badBelow ? "bad" : parked < r.okMin ? "warn" : "ok",
        volts(parked), parked === null ? "немає даних до пуску" : "Медіана перед пуском");
    rest.details.push("Точок без стартера: " + before.length);

    const values = [], dips = [], off = [], running = [];
    let since = null, low = 0;
    for (let t = start; t < end; t += run.stepMs) {
        const rpm = at("rpm", t), stop = Math.min(end, t + run.stepMs);
        if (rpm === null || rpm < run.rpm || starting(t)) {
            since = null;
            if (rpm !== null) append(off, t, stop, rpm);
            continue;
        }
        since ??= t;
        if (t - since < run.delayMs) continue;
        append(running, t, stop, rpm);
        const sample = ecu?.at(t);
        if (sample != null) measured.push(sample);
        const duty = series.get(c.df)?.at(t), amps = series.get(c.rotor)?.at(t);
        if (duty != null) df.push(duty);
        if (amps != null) rotor.push(amps);
        const v = bus?.at(t);
        if (v == null) continue;
        values.push(v);
        if (v < c.lowV) { low++; append(dips, t, stop, v); }
    }
    const med = median(values), adjusted = med === null ? null : med + c.ecuOffsetV;
    const level = med === null ? "none" : adjusted < range.badBelow || adjusted > range.badAbove ? "bad" :
        adjusted < range.okMin || adjusted > range.okMax ? "warn" : "ok";
    const charge = topic("charge", "Зарядка", level, volts(med),
        med === null ? "Немає вимірів на ходу" : "≈ " + adjusted.toFixed(1) + ` V на акумуляторі (норма ${range.okMin}–${range.okMax})`);
    charge.median = med;
    charge.min = values[0] ?? null;
    charge.off = off;
    charge.spans = dips.filter(s => s.t1 - s.t0 > c.lowMinMs);
    charge.lowMs = charge.spans.reduce((sum, s) => sum + s.t1 - s.t0, 0);
    if (med !== null) charge.details.push(volts(med) + " на шині · " + charge.text,
        "Мінімум " + volts(charge.min) + " · нижче " + c.lowV + " V на ходу: " +
        (100 * low / values.length).toFixed(1) + "% · тривалі просідання: " + charge.lowMs / 1000 + " с");
    if (measured.length >= run.ecuPoints) charge.details.push("ЕБУ двигуна: " + volts(median(measured)));
    if (df.length >= run.ecuPoints) charge.details.push("Генератор (0x215): клема DF " + median(df).toFixed(0) + " %" +
        (rotor.length ? " · струм ротора " + median(rotor).toFixed(1) + " A" : "") + " (медіани на ходу)");
    if (charge.lowMs >= c.dips.warnMs) charge.level = worst(level, charge.lowMs >= c.dips.badMs ? "bad" : "warn");
    return { charge, rest, running };
}

function logRecords(text) {
    const records = [];
    for (const part of text.slice(text.indexOf(":") + 1).split(",")) {
        const code = /^\s*([\dA-F]{4})\b/i.exec(part)?.[1].toUpperCase();
        if (!code) continue;
        const statuses = /\(([\dA-F]{2}(?: [\dA-F]{2})*)\)\s*$/i.exec(part);
        for (const status of statuses ? statuses[1].toUpperCase().split(" ") : [null]) records.push({ code, status });
    }
    return records;
}

// Keep each distinct KWP status, but not every repeat of a poll.
function collect(records) {
    const seen = new Map();
    for (const r of records) {
        const key = r.code + r.status;
        if (!seen.has(key) || seen.get(key).t > r.t) seen.set(key, r);
    }
    return [...seen.values()].sort((a, b) => Number(b.present) - Number(a.present) || a.t - b.t);
}

function faults(rules, items) {
    const ring = items.filter(i => i.records);
    const reads = ring.length ? ring : items.filter(i => /^blk_engine:/.test(i.text));
    const codes = topic("codes", "Коди", reads.length ? "ok" : "none", reads.length ? "0" : "—",
        reads.length ? "Кодів немає" : "коди не читались");
    codes.clears = items.filter(i => i.kind === "clear").map(i => i.t0);
    codes.records = collect(reads.flatMap(i => (i.records || logRecords(i.text)).map(({ code, status }) => {
        const def = rules.codes[code], bits = parseInt(status, 16);
        const present = !!(bits & 0x20), stored = !!(bits & 0x40);
        const state = present ? "присутній зараз" : stored ? "збережений" : status == null ? "статус невідомий" : "не підтверджений";
        const name = def ? code + " " + def.name : "невідомий код " + code;
        return { ...def, topic: def?.topic || "other", code, status, present, stored, t: i.t0,
                 label: name + " — " + state + (status ? " (" + status + ")" : "") };
    })));
    if (codes.records.length) {
        codes.value = String(new Set(codes.records.map(r => r.code)).size);
        codes.text = codes.records[0].label;
    } else if (reads.some(i => i.kind === "dtc")) {
        codes.level = "warn";
        codes.text = "Список кодів неповний";
        codes.value = "—";
    }
    for (const t of codes.clears) codes.details.push(clock(t) + " · стирання кодів");
    return codes;
}

function flags(series, name, trip, value = 1) {
    const s = series.get(name), out = [];
    if (!s) return out;
    for (let i = Math.max(0, s.index(trip.start)); i < s.t.length && s.t[i] <= trip.end; i++) {
        if (s.v[i] !== value) continue;
        const t0 = Math.max(trip.start, s.t[i]), t1 = Math.min(trip.end, s.t[i + 1] ?? s.t[i]);
        if (t1 >= t0) append(out, t0, t1, value);
    }
    return out;
}

export function evaluateTrip(rules, ds, trip) {
    const { series } = ds;
    const inside = t => t >= trip.start && t <= trip.end;
    const lane = (id, from = trip.start) => (ds.lanes?.find(l => l.id === id)?.items || []).filter(i => i.t0 >= from && i.t0 <= trip.end);
    const { charge, rest, running } = voltage(rules, series, trip);
    let from = trip.start - rules.codesRead.beforeMs;
    for (const prev of ds.trips || []) {
        if (prev.start < trip.start) from = Math.max(from, prev.end);
    }
    const codes = faults(rules, lane("dtc", from));
    const throttle = topic("throttle", "Заслінка", codes.level === "none" ? "none" : "ok", "—",
        codes.level === "none" ? "коди не читались" : "Без ознак несправності");
    const events = lane("misfire");
    const misfire = topic("misfire", "Пропуски запалювання", events.length ? "warn" : "ok",
        String(events.length), events.length ? "Події за циліндрами" : "Без подій");
    misfire.count = events.length;
    const cylinders = {};
    for (const e of events) {
        const n = e.cyl ?? /cylinder (\d+)/.exec(e.text)?.[1] ?? "?";
        cylinders[n] = (cylinders[n] || 0) + 1;
    }
    for (const [n, count] of Object.entries(cylinders)) misfire.details.push("Циліндр " + n + ": " + count);
    const errors = (ds.lines || []).filter(l => inside(l.t) && l.src === "board" && l.lvl === "E").length;
    const other = topic("other", "Інше", errors ? "warn" : "ok", String(errors), errors ? "Помилки журналу плати" : "Без зауважень");
    other.details.push("Помилки журналу плати: " + errors);
    const topics = [charge, rest, codes, throttle, misfire, other];
    const withCode = new Set(), seenCodes = new Set();
    for (const record of codes.records) {
        const first = !seenCodes.has(record.code);
        seenCodes.add(record.code);
        const line = [clock(record.t), record.label];
        if (first) line.push(record.hint, record.src);
        for (const item of [codes, topics.find(x => x.id === record.topic)]) {
            // the charge card's colour is the voltage's (and the lamp's): a code is a note there, its colour is on «Коди»
            if (item !== charge) item.level = worst(item.level, record.present ? "bad" : "warn");
            if (item === other && first) item.value = String(Number(item.value) + 1);
            if (!withCode.has(item)) {
                if (item === throttle || (item === misfire && !events.length)) item.value = record.code;
                if (item === charge) item.text += " · є код " + record.code + (record.name ? " " + record.name : "");
                else if (item !== other || !errors) item.text = record.label;
                withCode.add(item);
            }
            item.details.push(line.filter(Boolean).join(" · "));
        }
    }
    function alarm(item, label, span, level) {
        if (item === other) {
            if (item.value === "0") item.text = label;
            item.value = String(Number(item.value) + 1);
        } else if (item !== charge && worst(item.level, level) === level && !withCode.has(item)) item.text = label;
        item.level = worst(item.level, level);
        item.details.push(clock(span.t0) + " · " + label + " · " + duration(span));
    }
    for (const [name, label] of WARN) {
        for (const span of flags(series, name, trip)) {
            if (name.startsWith("limp")) alarm(throttle, label, span, "bad");
            else if (name === "batt_lamp") {
                for (const run of running) {
                    const t0 = Math.max(run.t0, span.t0), t1 = Math.min(run.t1, span.t1);
                    if (t1 - t0 >= rules.charge.lamp.ms) alarm(charge, "Лампа заряду", { t0, t1 }, "bad");
                }
            } else {
                const oil = name === "oil_press_sw" && running.some(r => r.t0 <= span.t1 && r.t1 > span.t0);
                alarm(other, label, span, oil ? "bad" : "warn");
            }
        }
    }
    for (const s of flags(series, "mil_lamp", trip)) alarm(other, "Check Injection горить", s, "bad");
    const blinks = flags(series, "mil_lamp", trip, 2);
    for (const s of blinks) alarm(misfire, "Check Injection блимає", s, "bad");
    if (trip.blinks) {
        misfire.level = "bad";
        misfire.text = "Check Injection блимає";
        misfire.details.unshift("Блимань: " + trip.blinks + " · " + trip.blinkMs / 1000 + " с");
    }
    return { level: worst(...topics.map(x => x.level)), topics };
}

export function history(rules, ds) {
    const trips = [], days = new Map(), first = new Map();
    for (const trip of [...ds.trips].sort((a, b) => a.start - b.start)) {
        const result = evaluateTrip(rules, ds, trip);
        const [charge, , codes, , misfire] = result.topics;
        const date = day(trip.start);
        if (!days.has(date)) days.set(date, { date, trips: [], level: "none", lowMs: 0, records: [], clears: [], misfires: 0 });
        const d = days.get(date);
        const row = { trip, ...result, median: charge.median, min: charge.min, lowMs: charge.lowMs,
                      records: codes.records, clears: codes.clears, misfires: misfire.count };
        for (const r of row.records) first.set(r.code, Math.min(first.get(r.code) ?? Infinity, r.t));
        trips.push(row);
        d.trips.push(row);
        d.level = worst(d.level, row.level);
        d.lowMs += row.lowMs;
        d.records.push(...row.records);
        d.clears.push(...row.clears);
        d.misfires += row.misfires;
    }
    for (const d of days.values()) {
        const values = d.trips.map(x => x.median).filter(Number.isFinite);
        d.median = median(values);
        d.min = values[0];
        d.max = values.at(-1);
        d.records = collect(d.records);
    }
    return { trips, days: [...days.values()].reverse(), first };
}
