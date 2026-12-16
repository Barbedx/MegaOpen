import test from "node:test";
import assert from "node:assert/strict";
import { readFile, readHeader, Markers, FRAME, KEYFRAME, MARKER, STATS, GAP, BITRATE, MODE, idOf, busOf, extOf } from "../js/mocap.js";
import { v1File } from "./helpers.mjs";

// src/capture/CapFormat.cpp encodes golden_recs() to these bytes (tools/can_dump.py GOLDEN_V2,
// test/test_capture golden_v2.inc): the same bytes must read back to the same records here.
const GOLDEN = Uint8Array.from(Buffer.from(
    "4D4F434150325000050000000700000020A10700000000000300000000000000" +
    "000000008813E803676F6C64656E000000000000000000000000000000000000" +
    "E80300009D000000070000000D0000000008FF2301000003010203A0000209F1" +
    "904E00000B001401E80798FF10F1DAB801AA2800020109220109000868692074" +
    "6865726502010901012124030CB009250190A10F0601F3D20F00AC0200", "hex"));

function all(bytes) {
    const out = [];
    const r = readFile(bytes, (t, w, len, kind, data) => out.push({ t, w, len, kind, data: [...data.slice(0, Math.min(len, 8))] }));
    return { out, headers: r.headers };
}

test("the golden v2 segment reads back record for record", () => {
    const { out, headers } = all(GOLDEN);
    assert.equal(headers.length, 1);
    const h = headers[0];
    assert.deepEqual([h.version, h.session, h.part, h.boot, h.build, h.t0, h.segLen, h.seq, h.records], [2, 5, 7, 3, "golden", 1000, 157, 7, 13]);
    assert.deepEqual(h.bitrate, [500000, 0]);
    const ext = ((0x18DAF110 | 1 << 29) | 0x80000000) >>> 0;
    assert.deepEqual(out.map(r => [r.t, r.kind]), [[1000, FRAME], [1005, FRAME], [6005, KEYFRAME], [6005, STATS], [6000, FRAME], [6001, FRAME],
        [6002, MARKER], [6002, MARKER], [6003, GAP], [6003, GAP], [6004, BITRATE], [6004, MODE], [7005, STATS]]);
    assert.deepEqual(out[0], { t: 1000, w: 0x123, len: 3, kind: FRAME, data: [1, 2, 3] });
    assert.deepEqual(out[1].data, [1, 9, 3]);                        // only the changed byte was stored
    assert.deepEqual(out[2].data, [1, 9, 3]);
    assert.equal(out[4].w, ext);
    assert.deepEqual([idOf(ext), busOf(ext), extOf(ext)], [0x18DAF110, 1, true]);
    assert.deepEqual(out[5], { t: 6001, w: 0x123, len: 2, kind: FRAME, data: [1, 9] });
    const dv = new DataView(Uint8Array.from(out[3].data).buffer);
    assert.deepEqual([dv.getUint32(0, true), dv.getUint16(4, true), dv.getUint16(6, true)], [20, 1000, 1]);
    const st2 = new DataView(Uint8Array.from(out[12].data).buffer);
    assert.deepEqual([st2.getUint32(0, true), st2.getUint16(4, true)], [300, 1000]);
    assert.equal(new DataView(Uint8Array.from(out[9].data).buffer).getUint32(0, true), 1200);
    assert.equal(new DataView(Uint8Array.from(out[10].data).buffer).getUint32(0, true), 250000);
});

test("marker pieces make their text", () => {
    const m = new Markers();
    readFile(GOLDEN, (t, w, len, kind, data) => { if (kind === MARKER) m.add(t, w, len, data); });
    assert.deepEqual(m.list, [{ no: 1, t: 6002, text: "hi there!" }]);
});

test("segments back to back, and a stale segLen is read to the next header", () => {
    const two = new Uint8Array(GOLDEN.length * 2);
    two.set(GOLDEN); two.set(GOLDEN, GOLDEN.length);
    assert.equal(all(two).out.length, 26);
    new DataView(two.buffer).setUint32(68, 120, true);              // the first header says less than it holds
    const r = all(two);
    assert.equal(r.out.length, 26);
    assert.equal(r.headers.length, 2);
});

test("a segment cut short gives its whole records and stops", () => {
    const cut = GOLDEN.slice(0, GOLDEN.length - 3);
    const r = all(cut);
    assert.equal(r.out.length, 12);
    assert.equal(r.headers.length, 1);
});

test("v1 files: fixed records, the wall clock in the header", () => {
    const f = v1File([{ t: 100, id: 0x181, data: [1, 2, 3, 4, 5, 6, 7, 8] }, { t: 200, id: 0x551, data: [9], kind: KEYFRAME }], { wallSec: 1797434400, wallAtMs: 5000, boot: 42 });
    const { out, headers } = all(f);
    assert.deepEqual([headers[0].version, headers[0].boot, headers[0].wallSec, headers[0].wallAtMs, headers[0].build], [1, 42, 1797434400, 5000, "test"]);
    assert.deepEqual(out, [{ t: 100, w: 0x181, len: 8, kind: FRAME, data: [1, 2, 3, 4, 5, 6, 7, 8] }, { t: 200, w: 0x551, len: 1, kind: KEYFRAME, data: [9] }]);
});

test("not a capture", () => {
    assert.throws(() => readHeader(new Uint8Array(80)), /not a MegaOpen capture/);
    assert.throws(() => readHeader(new Uint8Array(10)), /short header/);
});
