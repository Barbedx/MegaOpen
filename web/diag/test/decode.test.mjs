import test from "node:test";
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import path from "node:path";
import { extract, field, Series, Decoder, DF_NONE, DF_SIGNED, DF_LE, DF_STATE2, DF_STATE2_INV, GAP_MS } from "../js/decode.js";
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

// A frame of the row's id with its field set to a raw number: by the row's place in the frame
// (start, length, shift, byte order) only, never by its scale or offset.
function rawFrame(row, value) {
    const d = new Array(8).fill(0);
    let x = value * 2 ** row.shift;
    for (let k = 0; k < row.n; k++) { const i = row.flags & DF_LE ? row.start + k : row.start + row.n - 1 - k; d[i] = x % 256; x = Math.floor(x / 256); }
    return d;
}

test("a field of all ones is \"no value\" where the sender means it: a break, never a number", () => {
    const row = n => table.rows.find(r => r.name === n);
    // the rows are the table's own: every one the board flags DF_NONE, whichever they are
    const flagged = table.rows.filter(r => r.flags & DF_NONE).map(r => r.name);
    assert.equal(table.flags.DF_NONE, DF_NONE);
    assert.ok(flagged.length > 0, "signals.json carries the flag");
    for (const name of ["eng_temp", "clim_evap", "steering"]) assert.ok(flagged.includes(name), name + " is flagged by the board (seen on the rings)");
    for (const name of flagged) {
        const r = row(name), d = new Decoder(table), ones = r.mask, a = Math.floor(r.mask / 3), b = a + 1;
        assert.equal(field(r, rawFrame(r, ones), 8), ones);
        assert.equal(field(r, rawFrame(r, a), 8), a);
        for (const [t, raw] of [[1000, a], [2000, a], [3000, ones], [4000, ones], [5000, b]]) d.frame(t, r.id, rawFrame(r, raw), 8);
        const s = d.series.get(name).seal();
        const first = s.at(2500), back = s.at(5000);
        assert.notEqual(first, null, name + " holds until the marker");
        assert.notEqual(back, null, name + " comes back");
        assert.notEqual(first, back);
        assert.equal(s.at(3000), null, name + " at the marker");
        assert.equal(s.at(4500), null, name + " while it lasts");
        // nothing in the series but the two readings and one break: whatever number the row's
        // scale would make of all ones, it is not there
        const values = [...s.v];
        assert.deepEqual([...new Set(values.filter(v => !Number.isNaN(v)))].sort((x, y) => x - y), [first, back].sort((x, y) => x - y), name);
        assert.equal(values.filter(Number.isNaN).length, 1, name + ": two markers in a row are one break");
        assert.deepEqual([s.min, s.max].sort((x, y) => x - y), [first, back].sort((x, y) => x - y), name + ": min and max are readings");
    }
    assert.equal(field(row("eng_temp"), [1, 2], 0), null);
});

test("all ones stays a reading where it is one: the backlight's \"off\", a counter's 255", () => {
    for (const name of ["backlight", "fuel_counter"]) {
        const r = table.rows.find(x => x.name === name), d = new Decoder(table);
        assert.equal(r.flags & DF_NONE, 0, name + " is not flagged");
        d.frame(1000, r.id, rawFrame(r, 100), 8); d.frame(3000, r.id, rawFrame(r, r.mask), 8);
        const s = d.series.get(name).seal();
        assert.notEqual(s.at(3000), null, name);
        assert.notEqual(s.at(3000), s.at(1000), name);
        assert.equal([...s.v].some(Number.isNaN), false, name);
    }
});

test("a marker skips its own row only: the frame's other rows, hypothesis rows and a late first value", () => {
    const hw = table.rows.find(r => r.name === "heater_w");
    const mates = table.rows.filter(r => r.id === hw.id && r.name !== "heater_w").map(r => r.name);
    assert.ok(mates.length >= 2, "0x35D carries other rows");
    assert.ok(hw.flags & 32, "heater_w is a hypothesis row");
    const d = new Decoder(table);
    // the very first frame is a marker: no heater_w series yet, the other rows of the frame are decoded
    const f1 = rawFrame(hw, hw.mask);
    d.frame(1000, hw.id, f1, 8);
    assert.equal(d.series.has("heater_w"), false);
    for (const n of mates) if (table.rows.find(r => r.name === n).flags & 64) continue; else assert.ok(d.series.has(n), n + " decoded from the marker's frame");
    // then a reading: the series is made then, with the row's hypothesis flag and note
    d.frame(2000, hw.id, rawFrame(hw, 10), 8);
    const s = d.series.get("heater_w");
    assert.equal(s.meta.hypothesis, true);
    assert.equal(s.meta.id, hw.id);
    assert.ok(s.meta.label.length > 0);
    assert.equal(s.at(2000), 1000);
    // a marker again, with the mates still counted frame by frame
    d.frame(3000, hw.id, rawFrame(hw, hw.mask), 8);
    d.frame(4000, hw.id, rawFrame(hw, 5), 8);
    const mate = d.series.get(mates.find(n => d.series.has(n)));
    assert.equal(mate.n, 4, "the other row saw all four frames");
    assert.deepEqual([s.at(2500), s.at(3500), s.at(4000)], [1000, null, 500]);
    // every flagged row, hypothesis or not, still decodes a plain reading
    for (const r of table.rows.filter(x => x.flags & DF_NONE)) {
        const name = r.name, e = new Decoder(table);
        e.frame(1000, r.id, rawFrame(r, 1), 8);
        assert.equal(e.series.get(name).meta.hypothesis, !!(r.flags & 32), name);
    }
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

test("the flag alone decides: a row is a marker row because the table says so, not by its name", () => {
    // the same frame through two tables that differ only in the flag of one row
    const pick = table.rows.find(r => r.name === "backlight");                    // not flagged by the board
    const withFlag = { ...table, rows: table.rows.map(r => (r === pick ? { ...r, flags: r.flags | DF_NONE } : r)) };
    const eng = table.rows.find(r => r.name === "eng_temp");                       // flagged by the board
    const noFlag = { ...table, rows: table.rows.map(r => (r === eng ? { ...r, flags: r.flags & ~DF_NONE } : r)) };
    const run = (tbl, r) => {
        const d = new Decoder(tbl);
        d.frame(1000, r.id, rawFrame(r, 5), 8); d.frame(2000, r.id, rawFrame(r, r.mask), 8);
        return d.series.get(r.name).seal().at(2000);
    };
    assert.notEqual(run(table, pick), null);
    assert.equal(run(withFlag, pick), null);
    assert.equal(run(table, eng), null);
    assert.notEqual(run(noFlag, eng), null);
});

test("the page keeps no list of marker rows of its own", async () => {
    const fs = await import("node:fs"), path = await import("node:path");
    const src = fs.readFileSync(path.join(here, "..", "js", "decode.js"), "utf8");
    assert.doesNotMatch(src, /NO_VALUE/);
    assert.doesNotMatch(src, /new Set\(\[\s*"[a-z_]+"/, "no set of signal names in the decoder");
});
