import test from "node:test";
import assert from "node:assert/strict";
import { IsoTp, DiagRing } from "../js/diagring.js";
import { Decoder } from "../js/decode.js";
import { paramLine } from "../js/logs.js";
import { build, readBoot } from "../js/model.js";
import { table, v1File } from "./helpers.mjs";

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

test("the climate ECU's 61 C1 and 61 90 from the ring: the cabin, the setpoint", () => {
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
    assert.equal(at("cabin_temp", 1010), 18.5);
    assert.equal(at("cabin_temp", 2999), 18.5);
    assert.equal(at("cabin_temp", 3010), null);
    assert.equal(d.series.get("cabin_temp").max, 18.5);
    assert.equal(at("clim_sun", 1010), 60);
    assert.deepEqual(["clim_set", "clim_blower", "clim_dist", "clim_recirc", "clim_ac_req", "clim_clear"].map(n => at(n, 2003)), [20, 5, 2, 1, 1, 1]);
    assert.equal(d.series.get("cabin_temp").meta.label, "Клімат: температура в салоні");
    // where the byte comes from is on the signal itself (DDT's numbering: byte 1 is the 0x61)
    assert.match(d.series.get("cabin_temp").meta.note, /21C1 байт 9 «Température intérieure», x\*0\.5-40/);
    assert.match(d.series.get("clim_sun").meta.note, /21C1 байт 10 «Sonde d'ensoleillement», x\*3/);
    assert.equal(d.series.get("cabin_temp").meta.group, 4);
    assert.deepEqual([...d.diag.count], [["764 61 C1", 2], ["764 61 90", 1]]);
});

test("a boot's ring with climate replies: the cabin is a series beside the heater", () => {
    const recs = [];
    for (let t = 0; t <= 60000; t += 2500) {
        const r = [...C1]; r[8] = 100 + Math.floor(t / 5000);                       // 10 C warming by 0.5 C / 5 s
        recs.push({ t, id: 0x764, data: [...ff(r)] }, { t: t + 5, id: 0x764, data: [...cf(r, 1)] });
    }
    const ds = build(table, [readBoot(1, { can: [v1File(recs, { wallSec: 1800000000 })], log: [] })]);
    const s = ds.series.get("cabin_temp");
    assert.equal(s.at(1800000000000 + 5), 10);
    assert.equal(s.at(1800000000000 + 60005), 16);
    assert.equal(ds.replies.get("764 61 C1"), 25);
});

test("Companion's parameter lines (ParamLog): numbers become values, escapes are undone", () => {
    assert.deepEqual(paramLine("climate 21C1 (all): Température habitacle=18.5 °C; Ensoleillement=60 W/m²; Etat=ON; a\\;b\\=c=7"),
        { ecu: "climate", req: "21C1", values: [["Température habitacle", 18.5, "°C"], ["Ensoleillement", 60, "W/m²"], ["a;b=c", 7, ""]] });
    assert.deepEqual(paramLine("12-17 10:00:00 engine 21a0 2/3: Régime moteur=812 tr/min").values, [["Régime moteur", 812, "tr/min"]]);
    assert.equal(paramLine("poll: blk_engine codes 2: 0638 DF079"), null);
    assert.equal(paramLine("usb link: up, HELLO x"), null);
    assert.equal(paramLine("uch 2114: Etat=OFF"), null);                           // no number in it
});

test("parameter lines in the app's log become series", () => {
    const ds = build(table, [], [{ logs: ["2026-12-17 10:00:00.000+0100 climate 21C1 (all): Température habitacle=18.5 °C\n" +
        "2026-12-17 10:00:10.000+0100 climate 21C1: Température habitacle=19 °C\n"], gps: [] }]);
    const s = ds.series.get("p.climate.21C1.Température habitacle");
    assert.deepEqual([[...s.v], s.meta.unit, s.meta.source], [[18.5, 19], "°C", "param"]);
});
