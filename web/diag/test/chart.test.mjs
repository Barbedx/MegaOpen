import test from "node:test";
import assert from "node:assert/strict";
import { Series } from "../js/decode.js";
import { visibleRange, drawSpan, fmt, unitOf } from "../js/chart.js";

function series(points) {
    const s = new Series("x", {});
    for (const [t, v] of points) s.push(t, v);
    return s.seal();
}

test("the axis is set by what the window shows, not by the first point past its right edge", () => {
    // 20 C all along, then one far value (215) just after the window
    const s = series([[0, 18], [1000, 19], [2000, 20], [3000, 21], [4000, 215], [5000, 22]]);
    assert.deepEqual(visibleRange(s, 500, 3500), [18, 21]);       // the value held at the left edge counts
    assert.deepEqual(visibleRange(s, 1000, 3000), [19, 21]);      // a point exactly on an edge is inside
    assert.deepEqual(visibleRange(s, 500, 4000), [18, 215]);      // once it is inside, it is shown
    assert.deepEqual(visibleRange(s, 4500, 6000), [22, 215]);
    assert.equal(visibleRange(s, -500, -100), null);              // before any data
    assert.equal(visibleRange(s, 6000, 9000), null);              // after the recording
    assert.equal(visibleRange(new Series("e", {}).seal(), 0, 10), null);
});

test("the line still runs off the right edge: it is drawn to the first point past the window", () => {
    const s = series([[0, 18], [1000, 19], [2000, 20], [3000, 21], [4000, 215], [5000, 22]]);
    // the window ends at 3500: the range stops at index 3, the line goes on to index 4
    assert.deepEqual(drawSpan(s, 500, 3500), [0, 4]);
    assert.ok(s.t[drawSpan(s, 500, 3500)[1]] > 3500, "the last drawn point is past the edge, so the segment crosses it");
    assert.ok(s.t[drawSpan(s, 500, 3500)[0]] <= 500, "and the first is at or before the left edge");
    assert.deepEqual(drawSpan(s, 1000, 3000), [1, 4]);
    assert.deepEqual(drawSpan(s, 4500, 9000), [4, 5]);            // nothing past the data's end
    assert.deepEqual(drawSpan(s, -500, 500), [0, 1]);
    // the two agree on everything but that one point
    const [i0, i1] = drawSpan(s, 500, 3500), r = visibleRange(s, 500, 3500);
    const drawn = [...s.v.slice(i0, i1 + 1)];
    assert.equal(Math.max(...drawn), 215);                        // drawn (and clipped by the pane), not scaled to
    assert.equal(r[1], 21);
});

test("a break inside the window is not a value of the axis", () => {
    const s = new Series("x", {});
    s.push(0, 10); s.push(1000, 12); s.none(2000); s.push(3000, 11);
    s.seal();
    assert.deepEqual(visibleRange(s, 0, 3000), [10, 12]);
});

test("values as text", () => {
    assert.equal(fmt(null, {}), "—");
    assert.equal(fmt(18.5, { dec: 1 }), "18.5");
    assert.equal(fmt(1, { bool: true }), "так");
    assert.equal(fmt(2, { states: ["a", "b", "c"] }), "2 · c");
    assert.deepEqual([unitOf({ unit: "C" }), unitOf({ unit: "0-9" }), unitOf({ unit: "raw" }), unitOf({ unit: "W/m2" })], ["°C", "", "", "W/m2"]);
});
