import test from "node:test";
import assert from "node:assert/strict";
import { Decoder, Series } from "../js/decode.js";
import { BODY_FIELDS, NODES, IDLE_MS, bodyEvents, nodeSpans, changes, merge } from "../js/body.js";
import { build, readBoot } from "../js/model.js";
import { table, v1File } from "./helpers.mjs";

const T0 = Date.UTC(2026, 11, 17, 11, 40, 0);
// 0x60D by the X84 matrix (byte N from 1, bit offset from the MSB):
//   b1.0/5 openings (xxxx1 front left = byte 0 bit 3), b2.5 APC = byte 1 bit 2, b2.6 SERV = byte 1 bit 1,
//   b3.3/2 locks = byte 2 bits 4-3 (1x doors, x1 boot), b7.4/4 card = byte 6 low nibble, b8.0/5 display = byte 7 >> 3
const uch = ({ apc = 0, serv = 0, doorFL = 0, boot = 0, lock = 0, card = 15, vsc = 0 } = {}) =>
    [(doorFL << 3) | (boot << 7), (apc << 2) | (serv << 1), lock << 3, 0, 80, 0, card, vsc << 3];
// 0x35D: b1.0/2 start mode = byte 0 >> 6, b2.6/2 sleep order = byte 1 & 3, b7.5 push = byte 6 bit 2
const ctl = ({ mode = 2, push = 0, sleep = 3 } = {}) => [mode << 6, sleep, 0, 0, 0, 0, push << 2, 0];
const ecm = state => [100, 0, 0, 0, 0, state, 0, 0];                       // 0x551 b6.6/2 = byte 5 & 3

/** The end of a drive, as the car sends it: stop, power off, the door, the lock; ESP stops talking first. */
function garage() {
    const f = [];
    const at = (s, id, data) => f.push({ t: s * 1000, id, data });
    for (let i = 0; i <= 400; i++) {
        const t = i / 10;
        const off = t >= 20, served = t < 26, open = t >= 26 && t < 31, locked = t >= 33;
        at(t, 0x60D, uch({ apc: off ? 0 : 1, serv: served ? 1 : 0, doorFL: open ? 1 : 0, lock: locked ? 3 : 0, card: t < 21 ? 1 : 15, vsc: locked ? 28 : 0 }));
        at(t, 0x35D, ctl({ mode: off ? 0 : 2, push: t >= 19.8 && t < 20 ? 1 : 0 }));
        at(t, 0x551, ecm(t < 21 ? 2 : t < 21.1 ? 1 : 0));
        if (t < 26) at(t, 0x284, [0, 0, 0, 0, 0, 0, Math.round(t * 10) & 255, 0]);   // the counter byte changes every frame
        if (t < 26) at(t, 0x2A0, [200, 0x7F, 0xFF, 0x7F, 0xFF, 0, 0, 0]);
        if (t <= 18) { const v = Math.round(Math.max(0, 15 - t) * 100); at(t, 0x354, [v >> 8, v & 255, 0, 0, 0, 0, 0, 0]); }
    }
    return f;
}

test("the matrix's extra fields decode: the card, the START button, the UCH's request", () => {
    const d = new Decoder(table);
    d.frame(1000, 0x60D, uch({ apc: 1, serv: 1, card: 2, vsc: 20 }), 8);
    d.frame(1000, 0x35D, ctl({ mode: 3, push: 1, sleep: 0 }), 8);
    d.frame(1000, 0x625, [0x80, 0, 200, 0x02], 4);
    const at = n => d.series.get(n).seal().at(1000);
    assert.deepEqual([at("card_no"), at("vsc_msg"), at("start_push"), at("uch_start_mode"), at("uch_sleep"), at("upc_sleep")], [2, 20, 1, 3, 0, 2]);
    assert.deepEqual([at("key_on"), at("key_acc")], [1, 1]);                // the table's rows read the same bits the matrix names
    assert.equal(d.series.get("card_no").meta.states[2], "№2");
    assert.equal(d.series.get("vsc_msg").meta.states[28], "екран погашено");
    for (const f of BODY_FIELDS) assert.match(f.note, /матриця X84 v84\.05: \S+ 0x[0-9A-F]{3} b\d\.\d\/\d «/, f.name + " names its source");
});

test("the end of a drive in order: stop, START, ignition, engine, card, ESP, door, lock, the data's end", () => {
    const boot = readBoot(1, { can: [v1File(garage(), { wallSec: T0 / 1000 })], log: [] });
    const ds = build(table, [boot]);
    const S = t => Math.round((t - T0) / 100) / 10;
    const got = ds.body.map(e => [S(e.t), e.text]);
    const when = text => { const e = got.find(x => x[1].startsWith(text)); assert.ok(e, text + " is there: " + got.map(x => x[1]).join(" | ")); return e[0]; };
    assert.equal(when("Машина зупинилась"), 15);
    assert.equal(when("Натиснуто кнопку START/STOP"), 19.8);
    assert.equal(when("UCH: запит зупинити двигун"), 20);
    assert.equal(when("Запалювання вимкнено"), 20);
    assert.equal(when("Двигун зупиняється"), 21);
    assert.equal(when("Двигун заглушено"), 21.1);
    assert.equal(when("Картку-ключ більше не видно"), 21);
    assert.equal(when("ABS/ESP: замовк"), 25.9);
    assert.equal(when("Живлення аксесуарів вимкнено"), 26);
    assert.equal(when("Двері водія: відчинено"), 26);
    assert.equal(when("Двері водія: зачинено"), 31);
    assert.equal(when("Двері замкнено"), 33);
    assert.equal(when("Багажник замкнено"), 33);
    assert.equal(when("Напис на щитку: «екран погашено»"), 33);
    assert.equal(when("Початок даних"), 0);
    assert.equal(when("Кінець даних"), 40);
    // in time order, and nothing says the senders that lasted to the end "went silent"
    assert.deepEqual(got.map(x => x[0]), [...got.map(x => x[0])].sort((a, b) => a - b));
    assert.equal(got.some(x => /UCH \(блок кузова\): замовк|ЕБУ двигуна: замовк/.test(x[1])), false);
    assert.equal(got.some(x => /з'явився/.test(x[1])), false, "what was there from the first frame did not appear");
    // the same moments are a lane on the timeline and lines of the journal
    const lane = id => ds.lanes.find(l => l.id === id);
    assert.equal(lane("body").items.length, ds.body.length);
    assert.ok(lane("body").items.every(i => i.t0 === i.t1 && i.color));
    assert.deepEqual(lane("doors").items.map(i => [S(i.t0), S(i.t1)]), [[26, 31]]);
    assert.deepEqual(lane("lock").items.map(i => S(i.t0)), [33]);
    assert.deepEqual(lane("esp").items.map(i => [S(i.t0), S(i.t1)]), [[0, 25.9]]);
    const journal = ds.lines.filter(l => l.src === "can");
    assert.equal(journal.length, ds.body.length);
    assert.ok(journal.every(l => l.tag === "кузов"));
    assert.ok(journal.some(l => l.text === "Двері водія: відчинено" && S(l.t) === 26));
});

test("changes: a value after a silence is where it starts, not a change", () => {
    const s = new Series("x", {});
    s.push(0, 0); s.push(1000, 1); s.push(2000, 1); s.none(3000); s.push(4000, 0); s.push(5000, 1);
    assert.deepEqual(changes(s.seal()), [[1000, 0, 1], [5000, 0, 1]]);
    assert.deepEqual(changes(undefined), []);
});

test("locks: the two bits are two things", () => {
    const d = new Decoder(table);
    [[0, 0], [1, 1], [2, 3], [3, 2], [4, 0]].forEach(([s, lock]) => d.frame(s * 1000, 0x60D, uch({ lock }), 8));
    for (const s of d.series.values()) s.seal();
    const ev = bodyEvents(d.series, new Map(), []).map(e => e.text);
    assert.deepEqual(ev, ["Багажник замкнено", "Двері замкнено", "Багажник відімкнено", "Двері відімкнено"]);
});

test("a sender that stops and comes back; one kept only as 5 s keyframes may have gone on longer", () => {
    const d = new Decoder(table);
    for (let t = 0; t <= 60000; t += 100) {
        d.frame(t, 0x60D, uch({ apc: 1 }), 8);
        if (t <= 20000 || t >= 40000) d.frame(t, 0x284, [0, 0, 0, 0, 0, 0, (t / 100) & 255, 0], 8);
        if (t <= 20000 && t % 5000 === 0) d.frame(t, 0x651, [0, 0], 2);     // a still frame: one record in 5 s
    }
    const nodes = nodeSpans(d.seen);
    const esp = nodes.find(n => n.key === "esp"), bag = nodes.find(n => n.key === "airbag");
    assert.deepEqual(esp.spans, [[0, 20000, 0], [40000, 60000, 0]]);
    assert.deepEqual(bag.spans, [[0, 20000, 5000]]);
    for (const s of d.series.values()) s.seal();
    const ev = bodyEvents(d.series, d.seen, [[0, 60000]]).filter(e => e.kind === "node").map(e => [e.t, e.text]);
    assert.deepEqual(ev, [[20000, "ABS/ESP: замовк (останній кадр)"],
        [20000, "Блок подушок: замовк (останній кадр; кадр без змін пишеться раз на 5 с, тож до 5 с пізніше)"],
        [40000, "ABS/ESP: з'явився на шині"]]);
    assert.ok(IDLE_MS > 5000, "longer than the ring's keyframe period");
});

test("standing still: three seconds at zero is a stop, less is not; data that ends at zero is one", () => {
    const run = pts => {
        const s = new Series("speed", {});
        for (const [t, v] of pts) s.push(t * 1000, v);
        return bodyEvents(new Map([["speed", s.seal()]]), new Map(), []).map(e => [e.t / 1000, e.text]);
    };
    const line = (a, b, v) => { const o = []; for (let t = a; t <= b; t += 0.5) o.push([t, v]); return o; };
    assert.deepEqual(run([...line(0, 5, 30), ...line(5.5, 7, 0), ...line(7.5, 10, 20)]), []);          // a pause under 3 s
    assert.deepEqual(run([...line(0, 5, 30), ...line(5.5, 12, 0), ...line(12.5, 15, 20)]), [[5.5, "Машина зупинилась"], [12.5, "Машина рушила"]]);
    assert.deepEqual(run([...line(0, 5, 30), ...line(5.5, 6.5, 0)]), [[5.5, "Машина зупинилась"]]);     // the frames stopped a second later
    assert.deepEqual(run(line(0, 20, 0)), []);                                                          // never moved
});

test("every sender's ids are the matrix's and no id has two senders", () => {
    const all = NODES.flatMap(n => n.ids);
    assert.equal(new Set(all).size, all.length);
    assert.deepEqual(NODES.find(n => n.key === "esp").ids, [0x284, 0x285, 0x2A0, 0x354, 0x244]);
    assert.deepEqual(merge([[5, 6], [0, 2], [2, 3], [10, 11]], 1), [[0, 3], [5, 6], [10, 11]]);
});
