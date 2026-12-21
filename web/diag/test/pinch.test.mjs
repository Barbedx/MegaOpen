import test from "node:test";
import assert from "node:assert/strict";
import { Timeline } from "../js/chart.js";

// Use the canvas pointer handlers and real view limits without a drawing context.
function setup() {
    const canvas = new EventTarget(), host = { scrollTop: 0 }, picks = [], phone = { matches: true };
    canvas.getBoundingClientRect = () => ({ left: 20, top: 50 - host.scrollTop });
    canvas.setPointerCapture = () => {};
    canvas.style = {};
    const tl = Object.assign(Object.create(Timeline.prototype), {
        canvas, host, tip: { hidden: true }, rows: [], gutter: 100, pw: 256,
        ds: { t0: 0, t1: 40000 }, t0: 10000, t1: 18000, draw() {},
        cb: { onClick(t) { picks.push(t); tl.setMarker(t); }, onFit() { tl.setView(0, 40000); } },
    });
    const saved = globalThis.matchMedia;
    globalThis.matchMedia = () => phone;
    try { tl._bind(); } finally {
        if (saved) globalThis.matchMedia = saved;
        else delete globalThis.matchMedia;
    }
    const send = (type, id, x, y = 100, props = {}) => canvas.dispatchEvent(Object.assign(new Event(type), {
        pointerType: "touch", pointerId: id, clientX: x + 20, clientY: y + 50, ...props,
    }));
    return { tl, picks, send, phone, view: () => [tl.t0, tl.t1] };
}

test("tap pins the shared cursor, clearing any previous mouse hover; the gutter is not a time", () => {
    const { tl, picks, send } = setup();
    tl.hover = 12345; tl.tip.hidden = false;
    send("pointerdown", 1, 228);
    send("pointermove", 1, 230);
    send("pointerup", 1, 228);
    send("pointerdown", 2, 40);
    send("pointerup", 2, 40);
    assert.equal(tl.marker, 14000);
    assert.deepEqual(picks, [14000]);
    assert.equal(tl.hover, null);
    assert.equal(tl.tip.hidden, true);
});

test("a tap within a long event keeps the visible time, a point snaps to its timestamp", () => {
    const { tl, picks, send } = setup();
    const item = { t0: 0, t1: 20000 };
    tl.rows = [{ kind: "lane", y: 90, h: 20, lane: { items: [item] } }];
    send("pointerdown", 1, 228);
    send("pointerup", 1, 228);
    item.t0 = item.t1 = 14050;
    send("pointerdown", 2, 228);
    send("pointerup", 2, 228);
    assert.deepEqual(picks, [14000, 14050]);
});

test("a finger pans time or scrolls tall panes, without accidentally pinning", () => {
    const { tl, picks, send, view } = setup();
    send("pointerdown", 1, 228);
    send("pointermove", 1, 164, 104);
    send("pointerup", 1, 164, 104);
    assert.deepEqual(view(), [12000, 20000]);
    send("pointerdown", 2, 200);
    send("pointermove", 2, 203, 75);
    send("pointermove", 2, 212, 30);
    send("pointerup", 2, 212, 30);
    assert.equal(tl.host.scrollTop, 70);
    assert.deepEqual(view(), [12000, 20000]);
    assert.deepEqual(picks, []);
});

test("pinch follows a moving off-centre midpoint, then continues as a pan without a tap", () => {
    const { tl, picks, send, view } = setup();
    send("pointerdown", 1, 132);
    send("pointerdown", 2, 196);
    const anchor = tl.tAt(164);
    send("pointermove", 1, 100);
    send("pointermove", 2, 228);
    assert.deepEqual(view(), [11000, 15000]);
    assert.equal(tl.tAt(164), anchor);
    send("pointermove", 1, 132);
    send("pointermove", 2, 260);
    assert.equal(tl.tAt(196), anchor);
    send("pointerup", 1, 132);
    send("lostpointercapture", 1, 132);
    send("pointermove", 2, 228);
    send("pointerup", 2, 228);
    send("dblclick", 2, 228);
    assert.deepEqual(view(), [11000, 15000]);
    assert.deepEqual(picks, []);
});

test("pinch clamps at two seconds and permits zooming back out", () => {
    const { tl, send, view } = setup();
    send("pointerdown", 1, 212);
    send("pointerdown", 2, 244);
    send("pointermove", 1, 100);
    send("pointermove", 2, 356);
    assert.deepEqual(view(), [13000, 15000]);
    send("pointermove", 1, 220);
    send("pointermove", 2, 236);
    assert.equal(tl.t1 - tl.t0, 16000);
    assert.equal(tl.tAt(228), 14000);
});

test("interrupting a pinch or losing capture cannot synthesize a tap", () => {
    const { picks, send } = setup();
    send("pointerdown", 1, 132);
    send("pointerdown", 2, 196);
    send("pointercancel", 2, 196);
    send("pointerup", 1, 132);
    send("pointerdown", 3, 228);
    send("lostpointercapture", 3, 228);
    send("pointerup", 3, 228);
    assert.deepEqual(picks, []);
    send("pointerdown", 4, 228);
    send("pointerup", 4, 228);
    assert.deepEqual(picks, [14000]);
});

test("mouse shift-drag still zooms and double click still fits, even on a narrow viewport", () => {
    const { picks, send, view } = setup();
    const mouse = { pointerType: "mouse", shiftKey: true };
    send("pointerdown", 1, 100, 100, mouse);
    send("pointermove", 1, 228, 100, mouse);
    send("pointerup", 1, 228, 100, mouse);
    assert.deepEqual(view(), [10000, 14000]);
    send("dblclick", 1, 228, 100, mouse);
    assert.deepEqual(view(), [0, 40000]);
    assert.deepEqual(picks, []);
});
