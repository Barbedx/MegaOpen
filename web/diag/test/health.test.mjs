import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import { drive, table, v1File } from "./helpers.mjs";
import { build, readBoot } from "../js/model.js";
import { Series } from "../js/decode.js";
import { classify } from "../js/logs.js";
import { evaluateTrip, history } from "../js/health.js";
import { clock } from "../js/chart.js";

const rules = table.health;
const trip = { start: 60000, end: 240000 };
function data(v, extra = {}, logs = []) {
    const series = new Map();
    for (const [name, f] of Object.entries({ rpm: t => t < 0 ? 0 : 800, batt_v: v, ...extra })) {
        const s = new Series(name, {});
        for (let t = -60; t <= 180; t++) s.push(trip.start + t * 1000, typeof f === "function" ? f(t) : f);
        series.set(name, s.seal());
    }
    const items = logs.map(text => ({ ...classify("", "I", text), t0: trip.start }));
    return { series, trips: [trip], lanes: ["dtc", "misfire"].map(id => ({ id, items: items.filter(e => e.lane === id) })) };
}
const evaluate = ds => Object.fromEntries(evaluateTrip(rules, ds, trip).topics.map(x => [x.id, x]));

test("charge on the bus, adjusted to the ECU", () => {
    for (const [v, level] of [[14.1, "ok"], [13.2, "warn"], [12.7, "bad"], [13.5, "ok"], [14.2, "ok"], [14.8, "bad"]])
        assert.equal(evaluate(data(v)).charge.level, level);
    const q = evaluate(data(t => t < 15 ? 9 : 14, { [rules.charge.ecu]: 14.3 })).charge;
    assert.equal(q.min, 14);
    assert.ok(q.details.some(d => d.includes("14.30")));
});

test("dips, start delay, and charge lamp", () => {
    const q = evaluate(data(t => t >= 30 && t < 70 ? 12.5 : 14)).charge;
    assert.deepEqual(q.spans, [{ t0: 90000, t1: 130000, min: 12.5 }]);
    assert.equal(q.level, "warn");
    assert.equal(evaluate(data(14, { batt_lamp: t => +(t >= 20 && t < 22) })).charge.level, "bad");
    assert.equal(evaluate(data(14, { batt_lamp: t => +(t < 15) })).charge.level, "ok");
    assert.equal(evaluate(data(t => t >= 20 && t < 23 ? 12 : 14)).charge.spans.length, 0);
});

test("a restart resets the delay, even inside a trip", () => {
    const ds = data(t => t >= 50 && t < 66 ? 10 : 14, { rpm: t => t === 50 ? 0 : 800 });
    assert.equal(evaluate(ds).charge.min, 14);
});

test("zero ring codes override a stale poll and keep clear events", () => {
    const recs = [...drive(), { t: 20000, id: 0x7E8, data: [2, 0x57, 0] }];
    const ds = build(table, [readBoot(7, { can: [v1File(recs, { wallSec: 1800000000 })], log: [] })]);
    const t0 = ds.trips[0].start;
    ds.lanes.find(l => l.id === "dtc").items.push({ t0, kind: "clear" }, { t0, kind: "dtc", text: "blk_engine: 2502 (6E)" });
    const h = history(rules, ds);
    assert.deepEqual(h.days[0].clears, [t0]);
    assert.equal(h.trips[0].topics[2].level, "ok");
});

test("parked readings exclude the starter", () => {
    for (const [v, level] of [[12.4, "ok"], [12.1, "warn"], [11.8, "bad"]]) {
        const ds = data(t => t < -10 ? 9 : v, { starter: t => +(t < -30), eng_state: t => t < -10 ? 3 : 0 });
        assert.equal(evaluate(ds).rest.level, level);
    }
    assert.equal(evaluate(data(14, { starter: 1 })).rest.level, "none");
});

function ring(hex) {
    const bytes = hex.split(" ").map(x => parseInt(x, 16));
    const recs = drive({ blinkFor: 0 });
    recs.push({ t: 20000, id: 0x7E8, data: [16, bytes.length, ...bytes.splice(0, 6)] });
    for (let i = 1; bytes.length; i++) recs.push({ t: 20000 + i, id: 0x7E8, data: [32 + i, ...bytes.splice(0, 7)] });
    return build(table, [readBoot(7, { can: [v1File(recs, { wallSec: 1800000000 })], log: [] })]);
}
test("KWP ring reads preserve all statuses and outrank the log", () => {
    for (const [hex, level] of [["57 04 06 38 FE 25 02 6E 06 38 C1 06 38 CA", "bad"], ["57 02 25 02 4E 06 38 CA", "warn"]]) {
        const ds = ring(hex);
        ds.lanes.find(l => l.id === "dtc").items.push({ t0: ds.trips[0].start, text: "blk_engine: FFFF (20)", kind: "dtc" });
        const { topics } = evaluateTrip(rules, ds, ds.trips[0]);
        for (const i of [2, 3]) assert.equal(topics[i].level, level);
        assert.equal(topics[0].level, "ok");                 // the charge card: the voltage, not the code (owner, 2026-12-21)
        assert.equal(topics[2].records.length, level === "bad" ? 4 : 2);
        assert.equal(topics[2].records.find(r => r.code === "2502").present, level === "bad");
    }
});

test("log status lists, unknown codes, clear, zero and no poll", () => {
    const read = text => evaluate(data(14, {}, ["poll: blk_engine codes " + text, "<- 14 FF 00"])).codes;
    assert.equal(read("2: 2502 A, 0638 DF079 B").level, "warn");
    assert.equal(read("2: 2502 A (6E), 0638 DF079 B (FE C1 CA)").records.length, 4);
    assert.equal(read("1: FFFF X (20)").level, "bad");
    assert.match(read("1: FFFF X").text, /невідомий код FFFF/);
    assert.equal(read("0").level, "ok");
    assert.equal(read("0:").clears.length, 1);
    assert.equal(evaluate(data(14)).codes.level, "none");
});

test("flags and per-cylinder events", () => {
    const ds = data(14, { limp_181: 1, oil_press_sw: 1 }, ["misfire: cylinder 2", "misfire: cylinder 2"]);
    const x = evaluate(ds);
    assert.equal(x.throttle.level, "bad");
    assert.equal(x.other.level, "bad");
    assert.equal(x.misfire.level, "warn");
    assert.match(x.misfire.details[0], /2: 2/);
    assert.equal(evaluate(data(14, { mil_lamp: 2 })).misfire.level, "bad");
});

test("days newest first, earliest reading across trips", () => {
    const ds = data(14, {}, ["poll: blk_engine codes 1: 2502 A"]);
    const next = trip.start + 86400000;
    ds.trips.unshift({ start: next, end: next + 60000 });
    ds.lanes[0].items.unshift({ ...ds.lanes[0].items[0], t0: next });
    const h = history(rules, ds);
    assert.equal(h.first.get("2502"), trip.start);
    assert.equal(h.days[0].trips[0].trip.start, next);
});

test("a present 2502 does not colour the charge card: the voltage does", () => {
    const at = v => evaluate(data(v, {}, ["poll: blk_engine codes 1: 2502 A (6E)"]));
    assert.equal(at(14.1).charge.level, "ok");
    assert.equal(at(14.1).codes.level, "bad");
    assert.equal(at(13.2).charge.level, "warn");
    assert.equal(at(12.7).charge.level, "bad");
});

test("charge keeps voltage and annotates only the first status with the source and hint", () => {
    const ds = data(13.4, { batt_lamp: 1 }, ["poll: blk_engine codes 1: 2502 A (4E 6E)"]);
    const { charge, codes } = evaluate(ds);
    assert.equal(charge.text, "≈ 13.7 V на акумуляторі (норма 13.8–14.5) · є код 2502 Генератор");
    const { hint, src } = rules.codes["2502"];
    for (const card of [charge, codes]) {
        assert.deepEqual(card.details.filter(d => d.includes("2502")), [
            clock(trip.start) + " · 2502 Генератор — присутній зараз (6E) · " + hint + " · " + src,
            clock(trip.start) + " · 2502 Генератор — збережений (4E)"
        ]);
    }
});

test("known status without either flag differs from missing status", () => {
    const read = suffix => evaluate(data(14, {}, ["poll: blk_engine codes 1: 2502 A" + suffix])).codes.text;
    for (const byte of ["00", "81"]) assert.equal(read(" (" + byte + ")"), "2502 Генератор — не підтверджений (" + byte + ")");
    assert.equal(read(""), "2502 Генератор — статус невідомий");
});

test("other counts findings and code-only misfires do not inflate history", () => {
    assert.equal(evaluate(data(14)).other.text, "Без зауважень");
    const ds = data(14, { fuel_low: 1, mil_lamp: 1 }, ["poll: blk_engine codes 2: FFFF X (20 40), 1301 A (40)"]);
    assert.equal(evaluate(ds).other.value, "3");
    ds.lines = [{ t: trip.start, src: "board", lvl: "E" }];
    const { other, misfire } = evaluate(ds);
    assert.equal(other.value, "4");
    assert.equal(other.text, "Помилки журналу плати");
    assert.equal(misfire.value, "1301");
    assert.equal(history(rules, ds).days[0].misfires, 0);
});

test("pre-start reads and clears stop at five minutes or the previous trip end", () => {
    assert.equal(rules.codesRead.beforeMs, 300000);
    for (const previous of [false, true]) {
        const ds = data(14);
        const from = trip.start - (previous ? 30000 : 300000);
        if (previous) ds.trips.push({ start: from - 60000, end: from });
        for (const t0 of [from - 1, from, trip.start - 1, trip.end, trip.end + 1]) {
            ds.lanes[0].items.push({ t0, kind: "clear" }, { t0, records: [{ code: "2502", status: "20" }] });
            ds.lanes[1].items.push({ t0, cyl: 1 });
        }
        const { codes, misfire } = evaluate(ds);
        assert.equal(codes.records[0].t, from);
        assert.deepEqual(codes.clears, [from, trip.start - 1, trip.end]);
        assert.equal(misfire.value, "1");
    }
});

test("parked and ECU samples count seconds held, not frames", () => {
    const ds = data(14);
    for (const name of ["batt_v", rules.charge.ecu]) {
        const s = new Series(name, {});
        for (let t = 0; t <= trip.end; t += 10000) s.push(t, 14);
        ds.series.set(name, s.seal());
        assert.equal("times" in s, false);
    }
    const { rest, charge } = evaluate(ds);
    assert.equal(rest.details[0], "Точок без стартера: 60");
    assert.ok(charge.details.includes("ЕБУ двигуна: 14.00 V"));
    for (const name of ["batt_v", rules.charge.ecu]) {
        const s = new Series(name, {});
        const start = trip.start + (name === "batt_v" ? -1000 : 20000);
        for (let i = 0; i < 100; i++) s.push(start + i, 14);
        s.none(start + 100);
        ds.series.set(name, s.seal());
    }
    assert.equal(evaluate(ds).rest.level, "none");
    assert.ok(!evaluate(ds).charge.details.some(d => d.includes("ЕБУ двигуна")));
});

test("only the JSON owns the S3000 dictionary", () => {
    assert.equal(rules.v, 1);
    assert.equal(Object.keys(rules.codes).length, 71);
    for (const d of Object.values(rules.codes)) assert.ok(d.name && d.src && d.topic);
    const dir = new URL("../js/", import.meta.url);
    for (const f of fs.readdirSync(dir).filter(x => x.endsWith(".js")))
        assert.doesNotMatch(fs.readFileSync(new URL(f, dir), "utf8"), /FirstDTC|pyren 10088|13\.8|14\.5|12\.9/);
});

test("the alternator's frame 0x215 by the X84 matrix: DF and rotor current, 0xFF is no value", async () => {
    const { Decoder } = await import("../js/decode.js");
    const d = new Decoder(table);
    d.frame(1000, 0x215, Uint8Array.of(0xFF, 0, 0xFF, 4, 0, 0, 0, 0), 4);
    assert.equal(d.series.get("alt_df"), undefined);
    d.frame(2000, 0x215, Uint8Array.of(103, 0, 37, 4, 0, 0, 0, 0), 4);
    assert.equal(d.series.get("alt_df").at(2000), 40.23);            // 103 * 0.390625
    assert.equal(d.series.get("alt_rotor").at(2000), 1.75);          // 37 * 0.0472
    d.frame(3000, 0x215, Uint8Array.of(0xFF, 0, 0xFF, 4, 0, 0, 0, 0), 4);
    assert.equal(d.series.get("alt_df").at(3500), null);
});
