import test from "node:test";
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import path from "node:path";
import { extract, Series, Decoder, DF_SIGNED, DF_LE, DF_STATE2, DF_STATE2_INV, GAP_MS } from "../js/decode.js";
import { table, here } from "./helpers.mjs";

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
