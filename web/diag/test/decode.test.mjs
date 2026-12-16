import test from "node:test";
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import path from "node:path";
import { extract, field, Series, Decoder, NO_VALUE, DF_SIGNED, DF_LE, DF_STATE2, DF_STATE2_INV, GAP_MS } from "../js/decode.js";
import { table, here, put, idOfSignal } from "./helpers.mjs";

const row = (o) => ({ start: 0, n: 1, shift: 0, mask: 0xFF, mul: 1, div: 1, add: 0, flags: 0, ...o });
const byName = n => table.rows.find(r => r.name === n);

test("extract: the board's rows on known bytes", () => {
    // rpm: 0x181 bytes 0-1, raw / 8
    assert.equal(extract(byName("rpm"), [0x17, 0x70, 0, 0, 0, 0, 0, 0], 8), 750);
    // throttle: raw x 423 / 100 - 68, C division toward zero; 0x10 is the released pedal
    assert.equal(extract(byName("throttle"), [0, 0, 0, 0x10, 0, 0, 0, 0], 8), -1);
    assert.equal(extract(byName("throttle"), [0, 0, 0, 0xFF, 0, 0, 0, 0], 8), 1010);
    // intake temperature: raw - 40
    assert.equal(extract(byName("intake_temp"), [0, 0, 0, 0, 0, 0, 0, 60], 8), 20);
});

test("extract: short frames, signs, byte order, two-bit states", () => {
    assert.equal(extract(row({ start: 7 }), [1, 2, 3], 3), null);
    assert.equal(extract(row({ n: 2, mask: 0xFFFF, flags: DF_SIGNED }), [0xFF, 0xFE], 2), -2);
    assert.equal(extract(row({ n: 2, mask: 0xFFFF, flags: DF_LE }), [0x34, 0x12], 2), 0x1234);
    assert.equal(extract(row({ n: 2, mask: 0xFFF, shift: 4, flags: DF_SIGNED }), [0x80, 0x10], 2), -2047);
    assert.equal(extract(row({ mul: -7, div: 2 }), [3], 1), -10);          // -21 / 2 toward zero
    assert.equal(extract(row({ n: 4, mask: 0xFFFFFFFF }), [0xFF, 0xFF, 0xFF, 0xFF], 4), 0xFFFFFFFF);
    const st = row({ shift: 2, mask: 3, flags: DF_STATE2 });
    assert.equal(extract(st, [0b0100], 1), 1);
    assert.equal(extract(st, [0b0000], 1), 0);
    assert.equal(extract(st, [0b1000], 1), null);                           // 2 and 3: not a yes, not a no
    assert.equal(extract(st, [0b1100], 1), null);
    const inv = row({ mask: 3, flags: DF_STATE2 | DF_STATE2_INV });
    assert.equal(extract(inv, [0], 1), 1);
    assert.equal(extract(inv, [1], 1), 0);
});

test("a series keeps changes, the last moment a value held, and silences", () => {
    const s = new Series("x", {});
    for (let t = 0; t <= 10000; t += 100) s.push(t, t < 5000 ? 1 : 2);
    s.push(10000 + GAP_MS + 500, 3);                                         // after a silence
    s.push(10000 + GAP_MS + 600, 3);
    s.seal();
    assert.deepEqual([...s.t], [0, 4900, 5000, 10000, 10001, 22500, 22600]);
    assert.deepEqual([...s.v].map(v => (Number.isNaN(v) ? "gap" : v)), [1, 1, 2, 2, "gap", 3, 3]);
    assert.equal(s.at(-1), null);
    assert.equal(s.at(0), 1);
    assert.equal(s.at(4950), 1);
    assert.equal(s.at(5000), 2);
    assert.equal(s.at(15000), null);                                         // the bus was silent
    assert.equal(s.at(22550), 3);
    assert.equal(s.at(22600 + GAP_MS + 1), null);                            // after the data ended
    assert.equal(s.n, 103);
    assert.deepEqual([s.min, s.max], [1, 3]);
});

test("the decoder: table rows and the engine ECU's own bytes", () => {
    const d = new Decoder(table);
    d.frame(1000, 0x181, [0x17, 0x70, 0, 0x10, 0, 0x80, 0, 0], 8);
    d.frame(1000, 0x551, [0, 0, 0, 0x44, 0, 0x02, 0, 0], 8);                  // MIL blinking, flag bit, running
    d.frame(2000, 0x551, [0, 0, 0, 0x00, 0, 0x03, 0, 0], 8);
    d.frame(2000, 0x7FF, [1], 1);
    for (const s of d.series.values()) s.seal();
    const at = (n, t) => d.series.get(n).at(t);
    assert.equal(at("rpm", 1000), 750);
    assert.equal(at("throttle", 1000), -0.1);
    assert.equal(at("limp_181", 1000), 1);
    assert.equal(at("mil_lamp", 1000), 2);
    assert.equal(at("limp_551", 1000), 1);
    assert.equal(at("eng_state", 1000), 2);
    assert.equal(at("eng_state", 2000), 3);
    assert.equal(at("mil_lamp", 2000), 0);
    assert.equal(d.series.get("rpm").meta.label.length > 0, true);
    assert.equal(d.ids.get(0x7FF), 1);
});

test("signals.json is what the board's table gives today", t => {
    const r = spawnSync("py", ["-3", path.join(here, "..", "..", "..", "tools", "gen_webdiag_signals.py"), "--check"], { encoding: "utf8" });
    if (r.error) return t.skip("no Python launcher here");
    assert.equal(r.status, 0, r.stdout + r.stderr);
});

test("a field of all ones is \"no value\" where the sender means it: a break, never 215 C", () => {
    // a decoder a signal: two rows of one frame would write over each other's bytes here
    const ds = new Map();
    const dec = name => { if (!ds.has(name)) ds.set(name, new Decoder(table)); return ds.get(name); };
    const frame = (t, name, value, len = 8) => dec(name).frame(t, idOfSignal(name), put(new Array(8).fill(0), name, value), len);
    const d = { series: { get: name => dec(name).series.get(name) } };
    const row = n => table.rows.find(r => r.name === n);
    // the marker is the row's whole field: 0xFF, 0xFFFF, 31 of 5 bits
    assert.equal(field(row("eng_temp"), put(new Array(8).fill(0), "eng_temp", 215), 8), 0xFF);
    assert.equal(field(row("steering"), put(new Array(8).fill(0), "steering", 3276.8), 8), 0xFFFF);
    assert.equal(field(row("heater_w"), put(new Array(8).fill(0), "heater_w", 3100), 8), 31);
    assert.equal(field(row("eng_temp"), [1, 2], 0), null);
    for (const name of ["eng_temp", "out_temp", "intake_temp", "clim_air_set", "clim_evap", "steering", "heater_w"]) {
        assert.ok(NO_VALUE.has(name), name);
        const m = table.signals[name], r = row(name), ok = name === "heater_w" ? 1000 : name === "steering" ? 12.5 : 20;
        const none = (r.mask * r.mul / (r.div || 1) + r.add) / 10 ** m.dec;          // what the table would make of all ones
        frame(1000, name, ok); frame(2000, name, ok); frame(3000, name, none); frame(4000, name, none); frame(5000, name, ok + (name === "heater_w" ? 100 : 1));
    }
    // these keep their all-ones: it is a reading
    frame(1000, "backlight", 100); frame(3000, "backlight", 255);
    frame(1000, "fuel_counter", 254); frame(3000, "fuel_counter", 255);
    for (const x of ds.values()) for (const s of x.series.values()) s.seal();
    for (const name of NO_VALUE) {
        const s = d.series.get(name);
        assert.notEqual(s.at(2500), null, name + " holds until the marker");
        assert.equal(s.at(3000), null, name + " at the marker");
        assert.equal(s.at(4500), null, name + " while it lasts");
        assert.notEqual(s.at(5000), null, name + " back");
        const r = row(name), marker = (r.mask * r.mul / (r.div || 1) + r.add) / 10 ** table.signals[name].dec;
        assert.ok(s.max < marker, `${name}: ${marker} is never a value (max ${s.max})`);
        assert.equal([...s.v].filter(Number.isNaN).length, 1, name + ": two markers in a row are one break");
    }
    assert.equal(d.series.get("eng_temp").max, 21);
    assert.equal(d.series.get("backlight").at(3000), 255);
    assert.equal(d.series.get("fuel_counter").at(3000), 255);
    // a marker before any value makes no series; two in a row make one break
    const e = new Decoder(table);
    e.frame(1000, idOfSignal("eng_temp"), put(new Array(8).fill(0), "eng_temp", 215), 8);
    assert.equal(e.series.has("eng_temp"), false);
});

test("a series ends at a marker and starts again", () => {
    const s = new Series("x", {});
    s.none(50);                                                                  // nothing yet
    s.push(100, 5); s.push(200, 5); s.none(300); s.none(400); s.push(500, 7); s.none(600);
    s.seal();
    assert.deepEqual([...s.t], [100, 200, 300, 500, 600]);
    assert.deepEqual([...s.v].map(v => (Number.isNaN(v) ? "none" : v)), [5, 5, "none", 7, "none"]);
    assert.deepEqual([s.at(250), s.at(300), s.at(450), s.at(550), s.at(700)], [5, null, null, 7, null]);
});
