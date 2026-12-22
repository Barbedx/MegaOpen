import test from "node:test";
import assert from "node:assert/strict";
import { IsoTp, DiagRing } from "../js/diagring.js";
import { Decoder } from "../js/decode.js";
import { build, readBoot } from "../js/model.js";
import fs from "node:fs";
import { spawnSync } from "node:child_process";
import path from "node:path";
import { table, v1File, here, drive } from "./helpers.mjs";
import { displayValue, lastReading, inWindow } from "../js/signals.js";
import { visibleRange } from "../js/chart.js";
import { pivotCsv } from "../js/table.js";

const b = (...x) => Uint8Array.from(x);
// `61 C1`, 13 bytes: outside r[3] = 45 (5 C), coolant r[5], evaporator r[7] = 90 (5 C), cabin r[8] = 117 (18.5 C), sun r[9] = 20 (60 W/m2)
const C1 = [0x61, 0xC1, 0, 45, 0, 110, 0, 90, 117, 20, 0, 0, 0];
const ff = r => b(0x10, r.length, ...r.slice(0, 6));
const cf = (r, n) => b(0x20 | n, ...r.slice(6 + (n - 1) * 7, 6 + n * 7), ...new Array(Math.max(0, 7 - r.slice(6 + (n - 1) * 7, 6 + n * 7).length)).fill(0));

test("ISO-TP: a single frame, a reply in two frames, a lost frame drops the reply", () => {
    const s = new IsoTp();
    assert.deepEqual([...s.feed(b(0x03, 0x7F, 0x21, 0x80, 0, 0, 0, 0), 8)], [0x7F, 0x21, 0x80]);
    assert.equal(s.feed(ff(C1), 8), null);
    assert.equal(s.feed(b(0x30, 0, 0, 0, 0, 0, 0, 0), 8), null);                 // flow control is not data
    assert.deepEqual([...s.feed(cf(C1, 1), 8)], C1);
    const long = Array.from({ length: 26 }, (_, i) => i + 1);
    assert.equal(s.feed(ff(long), 8), null);
    assert.equal(s.feed(cf(long, 1), 8), null);
    assert.equal(s.feed(cf(long, 2), 8), null);
    assert.deepEqual([...s.feed(cf(long, 3), 8)], long);
    s.feed(ff(long), 8);
    assert.equal(s.feed(cf(long, 2), 8), null);                                   // frame 1 never came
    assert.equal(s.feed(cf(long, 3), 8), null);
    assert.equal(s.feed(b(0x21, 1, 2, 3, 4, 5, 6, 7), 8), null);                   // a stray consecutive frame
    assert.equal(s.feed(b(0x00), 1), null);
});

// A whole reply as the ring holds it: ISO-TP frames of 8 bytes.
function frames(r) {
    if (r.length <= 7) return [b(r.length, ...r, ...new Array(7 - r.length).fill(0))];
    const out = [b(0x10 | (r.length >> 8), r.length & 255, ...r.slice(0, 6))];
    for (let i = 6, n = 1; i < r.length; i += 7, n++) {
        const p = r.slice(i, i + 7);
        out.push(b(0x20 | (n & 15), ...p, ...new Array(7 - p.length).fill(0)));
    }
    return out;
}
const CAB = "d.climate.21C1.Température intérieure";

test("the climate ECU's 61 C1 and 61 90 from the ring, by DDT: the cabin, the setpoint", () => {
    const d = new Decoder(table);
    const at = (n, t) => d.series.get(n)?.at(t) ?? null;
    d.frame(1000, 0x764, ff(C1), 8); d.frame(1010, 0x764, cf(C1, 1), 8);
    // 61 90: r[2] = recirc 1, setpoint (10 + 30) / 2 = 20.0; r[3] = dist 2, blower 5; r[4] = clear 1, ac 1
    const P = [0x61, 0x90, 0x20 | 10, 0x25, 0x11, ...new Array(21).fill(0)];
    d.frame(2000, 0x764, ff(P), 8);
    for (let n = 1; n <= 3; n++) d.frame(2000 + n, 0x764, cf(P, n), 8);
    // the ECU has no cabin value (0xFF): the value ends there, it is not 87.5 C
    const none = [...C1]; none[8] = 0xFF;
    d.frame(3000, 0x764, ff(none), 8); d.frame(3010, 0x764, cf(none, 1), 8);
    // the same bytes on another id are not the climate's
    d.frame(3500, 0x7E8, ff(C1), 8); d.frame(3510, 0x7E8, cf(C1, 1), 8);
    for (const s of d.series.values()) s.seal();
    assert.equal(at(CAB, 1010), 18.5);
    assert.equal(at(CAB, 2999), 18.5);
    assert.equal(at(CAB, 3010), null);
    assert.equal(d.series.get(CAB).max, 18.5);
    assert.equal(at("d.climate.21C1.Sonde d'ensoleillement", 1010), 60);
    // what the hand-written layout gave before (LOG-AUDIT W8: the file's words now)
    assert.deepEqual(["Mode recirculation", "Consigne Température", "Distribution", "Niveau pulseur", "Mode Voir Clair", "Demande AC"]
        .map(n => at("d.climate.2190.depBA " + n, 2003)), [1, 20, 2, 5, 1, 1]);
    const m = d.series.get(CAB).meta;
    assert.equal(m.label, "Температура в салоні");
    assert.equal(m.original, "Température intérieure");
    assert.equal(m.file, "Climatisation_regulee_Redesign_P0_X84_SERIE");
    assert.equal(m.request, "21C1");
    assert.equal(d.series.get("d.climate.2190.depBA Temperature Ext").meta.file, "Clim_X84_SERIE");
    assert.deepEqual(d.series.get("d.climate.2190.depBA Demande AC").meta.states, ["Авто", "Вимкнено", "Увімкнено"]);
    assert.equal(m.source, "diag");
    assert.equal(m.group, 4);
    assert.match(m.note, /21C1 .* байт 9/);
    // the same bytes on 0x7E8 are the engine's own 21 C1 (its file has one), never the climate's
    assert.deepEqual([...d.diag.count], [["764 61 C1", 2], ["764 61 90", 1], ["7E8 61 C1", 1]]);
    assert.ok(d.series.get(CAB).at(3510) === null);
});

test("the car's own replies (boot 2155's ring) decode by DDT: the engine's 21 A0 is the engine idling", () => {
    const d = new Decoder(table);
    const rx = { "7E0": 0x7E8, "744": 0x764, "745": 0x765 };
    const lines = fs.readFileSync(path.join(here, "data", "ring-2155-replies.txt"), "utf8").split("\n").filter(l => l && !l.startsWith("#"));
    let t = 0;
    for (const l of lines) {
        const [tx, , hex] = l.split(" ");
        for (const f of frames(hex.match(/../g).map(h => parseInt(h, 16)))) d.frame(t++, rx[tx], f, 8);
    }
    const v = n => d.series.get("d.engine.21A0." + n)?.at(t);
    assert.equal(v("Régime moteur"), 768);
    assert.equal(v("Température eau mesurée"), 78.75);
    assert.ok(Math.abs(v("Tension batterie mesurée") - 13.787) < 1e-6);
    assert.equal(d.series.get("d.engine.21A0.Régime moteur").meta.unit, "tr/min");
    assert.equal(d.series.get("d.engine.21A0.Régime moteur").meta.group, 9);
    // every 21 xx of the file that the ring holds gave values (2182 is text only)
    for (const l of lines) {
        const [tx, q] = l.split(" "), ecu = { "7E0": "engine", "744": "climate", "745": "uch" }[tx];
        if (q === "2182") continue;
        assert.ok([...d.series.keys()].some(k => k.startsWith(`d.${ecu}.${q}.`)), `${tx} ${q}`);
    }
    // an enum keeps the file's words as its states
    const en = [...d.series.values()].find(s => s.meta.source === "diag" && s.meta.states);
    assert.ok(en && en.meta.states.some(x => x), "an enum with words");
});

test("the UCH's key-secret reads are not in the page's file", () => {
    const uch = table.ddt.ecus.find(e => e.id === "uch");
    for (const q of ["2108", "210A", "210B", "210C", "216F", "21AA"]) assert.ok(!uch.req.some(r => r.b === q), q);
    assert.ok(uch.req.some(r => r.b === "2114"));
});

test("a boot's ring with climate replies: the cabin is a series beside the heater", () => {
    const recs = [];
    for (let t = 0; t <= 60000; t += 2500) {
        const r = [...C1]; r[8] = 100 + Math.floor(t / 5000);                       // 10 C warming by 0.5 C / 5 s
        recs.push({ t, id: 0x764, data: [...ff(r)] }, { t: t + 5, id: 0x764, data: [...cf(r, 1)] });
    }
    const ds = build(table, [readBoot(1, { can: [v1File(recs, { wallSec: 1800000000 })], log: [] })]);
    const s = ds.series.get(CAB);
    assert.equal(s.at(1800000000000 + 5), 10);
    assert.equal(s.at(1800000000000 + 60005), 16);
    assert.equal(ds.replies.get("764 61 C1"), 25);
});

const wall = 1800000000000;
function cabinBoot(readings, offset = 0, recs = drive()) {
    for (const [t, byte] of readings) {
        const r = [...C1]; r[8] = byte;
        recs.push({ t: t - 5, id: 0x764, data: ff(r) }, { t, id: 0x764, data: cf(r, 1) });
    }
    const can = [v1File(recs.sort((a, b) => a.t - b.t), { wallSec: wall / 1000 + offset })];
    return readBoot(offset + 1, { can, log: [] });
}

test("the last cabin reading stays visible after silence and keeps the actual repeat time, without changing CSV", () => {
    const ds = build(table, [cabinBoot([[12000, 105], [15000, 105], [18000, 105]])]);
    const s = ds.series.get(CAB), a = wall + 65000, end = ds.trips[0].end;
    assert.equal(displayValue(s, wall + 11999), null);
    assert.equal(lastReading(s, wall + 15500).t, wall + 15000);
    assert.equal(lastReading(s, a).t, wall + 18000);
    assert.equal(displayValue(s, a), 12.5);
    assert.deepEqual(visibleRange(s, a, end + 10000), [12.5, 12.5]);
    assert.equal(inWindow(s, a, end, false), true);
    assert.equal(inWindow(s, a, end, true), false);
    assert.equal(displayValue(s, end), 12.5);
    assert.equal(displayValue(s, end + 1), null);
    assert.equal(visibleRange(s, end + 1, end + 50000), null);
    assert.equal(inWindow(s, end + 1, end + 50000, false), false);
    assert.equal(s.at(a), null);
    assert.ok(pivotCsv([a], [s]).trimEnd().endsWith(","));
    assert.equal(displayValue(ds.series.get("d.climate.21C1.Température extérieure"), a), null);
});

test("an explicit 0xFF ends the cabin hold immediately, including after a long gap", () => {
    const ds = build(table, [cabinBoot([[12000, 105], [50000, 255], [63000, 110]])]);
    const s = ds.series.get(CAB);
    assert.equal(displayValue(s, wall + 49999), 12.5);
    assert.equal(displayValue(s, wall + 50000), null);
    assert.equal(visibleRange(s, wall + 50000, wall + 62999), null);
    assert.equal(displayValue(s, wall + 63000), 15);
    assert.deepEqual(visibleRange(s, wall + 49000, wall + 65000), [12.5, 15]);
});

test("a cabin reading never leaks across boots, even when two recordings share a drive", () => {
    const ds = build(table, [cabinBoot([[79000, 105]]), cabinBoot([], 82)]);
    const s = ds.series.get(CAB);
    assert.equal(ds.trips.length, 1);
    assert.equal(displayValue(s, wall + 80000), 12.5);
    assert.equal(displayValue(s, wall + 82000), null);
    const parked = build(table, [cabinBoot([[500, 105]], 0, [])]).series.get(CAB);
    assert.equal(displayValue(parked, wall + 500), 12.5);
    assert.equal(displayValue(parked, wall + 501), null);
});

test("ddt.json is what Companion's DDT asset gives today", t => {
    const r = spawnSync("py", ["-3", path.join(here, "..", "..", "..", "tools", "gen_webdiag_ddt.py"), "--check"], { encoding: "utf8" });
    if (r.error) return t.skip("no Python launcher here");
    assert.equal(r.status, 0, r.stdout + r.stderr);
});

test("the other blocks' 17 FF 00 replies are reads on the codes lane, the engine's keep their records", () => {
    const d = new DiagRing({ ecus: [] });
    const sf = b => { const a = new Uint8Array(8); a[0] = b.length; a.set(b, 1); return a; };
    d.frame(1000, 0x76D, sf([0x57, 0x01, 0x92, 0x0F, 0x47]), 8);     // mo-4580, 16.12 16:09:35: the UPC
    d.frame(2000, 0x760, sf([0x57, 0x00]), 8);
    d.frame(3000, 0x7E8, sf([0x57, 0x01, 0x25, 0x02, 0x6E]), 8);
    d.frame(4000, 0x76F, sf([0x57, 0x00]), 8);                       // not a block of the car's
    assert.deepEqual(d.reads.map(r => [r.t, r.kind, r.text, !!r.records]), [
        [1000, "dtc", "UPC: 920F (47)", false], [2000, "dtc0", "ABS / ESP: кодів немає", false], [3000, "dtc", "S3000: 2502 (6E)", true]]);
});
