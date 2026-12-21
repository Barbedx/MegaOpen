import test from "node:test";
import assert from "node:assert/strict";
import { table } from "./helpers.mjs";
import { Series, Decoder } from "../js/decode.js";
import { labelOf, signalGroups, origin, inWindow, temperatureNote } from "../js/signals.js";
import { pivotCsv } from "../js/table.js";

test("the time filters keep held values and ignore gaps, old recordings and constant flags", () => {
    const s = new Series("x", {});
    s.push(1000, 0); s.push(2000, 0); s.none(3000);
    s.push(4000, 0); s.push(5000, 1); s.push(6000, 1);
    s.seal();
    assert.equal(inWindow(s, 1500, 1600, false), true);
    assert.equal(inWindow(s, 1500, 1600, true), false);
    assert.equal(inWindow(s, 3000, 3900, false), false);
    assert.equal(inWindow(s, 1500, 4000, true), false);
    assert.equal(inWindow(s, 4500, 5000, true), true);
    assert.equal(inWindow(s, 5000, 6000, true), false);
    assert.equal(inWindow(s, 6001, 9000, false), false);
    assert.equal(inWindow(s, 0, 999, false), false);
});

test("outside temperature: CAN and DDT remain separate with stable names and distinct provenance", () => {
    const d = new Decoder(table);
    const frame = (t, id, ...bytes) => d.frame(t, id, Uint8Array.from(bytes), bytes.length);
    frame(0, 0x60D, 0, 0, 0, 0, 45, 0, 0, 0);
    frame(100, 0x764, 16, 13, 97, 193, 0, 45, 0, 110);
    frame(105, 0x764, 33, 0, 90, 117, 20, 0, 0, 0);
    frame(200, 0x765, 3, 97, 193, 45);
    for (const s of d.series.values()) s.seal();
    const names = (query, options = {}) => signalGroups(d.series, {
        query, selected: ["out_temp"], scope: "window", a: 0, b: 200, ...options,
    }).flatMap(g => g.list.map(s => s.name));
    const climate = "d.climate.21C1.Température extérieure";
    const uch = "d.uch.21C1.Température extérieure trame C1";
    assert.deepEqual(names("зовнішня темп"), ["out_temp", climate, uch]);
    assert.deepEqual(names("ext"), ["out_temp", climate, uch]);
    assert.deepEqual(names("ext", { scope: "selected" }), ["out_temp"]);
    assert.deepEqual(names("ext", { source: "diag" }), [climate, uch]);
    assert.deepEqual(names("Клімат 21c1 temperature exterieure"), [climate]);
    assert.deepEqual(names("ext 0x765"), [uch]);
    assert.deepEqual(names("0x60d зовні"), ["out_temp"]);
    assert.deepEqual(names("ext", { a: 199 }), [uch]);
    const both = [d.series.get("out_temp"), d.series.get(climate)];
    assert.deepEqual(both.map(labelOf), ["Зовнішня температура", "Зовнішня температура"]);
    assert.deepEqual(both.map(origin), ["CAN 0x60D", "Клімат 21C1"]);
    assert.deepEqual(both.map(s => s.at(105)), [5, 5]);
    assert.match(temperatureNote(d.series.get(uch)), /та сама зовнішня температура/);
    assert.ok(pivotCsv([105], both).includes(climate));
});

test("translated fields within a reply are distinguishable, including the UCH flags", () => {
    for (const e of table.ddt.ecus) for (const q of e.req) {
        const labels = new Set();
        for (const [k] of q.it) {
            const d = e.data[k];
            if (!d || !["n", "e"].includes(d.k) || d.bits > 32) continue;
            if (["uch", "climate"].includes(e.id)) assert.ok(d.uk, k);
            assert.ok(!labels.has(d.uk || k), `${e.id} ${q.b} ${k}`);
            labels.add(d.uk || k);
        }
    }
});

test("DDT labels for the owner's temperature search and the sources for the climate profile", () => {
    const uch = table.ddt.ecus.find(e => e.id === "uch");
    assert.deepEqual(uch.files, ["UCH_84_J84_05_00"]);
    for (const [k, d] of Object.entries(uch.data)) {
        if (/ext/i.test(k) && ["n", "e"].includes(d.k)) assert.match(d.uk, /[А-Яа-яІі]/, k);
    }
    assert.match(uch.data["Température extérieure (16 bits, °C)"].uk, /шкала невідома/);
    const climate = table.ddt.ecus.find(e => e.id === "climate");
    for (const q of climate.req) assert.equal(q.file, ["2190", "21A0"].includes(q.b) ? "Clim_X84_SERIE" : climate.files[0]);
});
