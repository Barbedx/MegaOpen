import { table } from "./helpers.mjs";
import test from "node:test";
import assert from "node:assert/strict";
import { Series } from "../js/decode.js";
import { findTrips, fuel, fuelUse, countStep, voltageDips, states, holds, spans, summarize } from "../js/trips.js";

const T0 = Date.UTC(2026, 11, 16, 15, 0, 0);
function series(defs, seconds, stepMs = 1000) {
    const m = new Map();
    for (const [name, f] of Object.entries(defs)) {
        const s = new Series(name, {});
        for (let t = 0; t <= seconds * 1000; t += stepMs) { const v = f(t / 1000); if (v !== null) s.push(T0 + t, v); }
        m.set(name, s.seal());
    }
    return m;
}

test("a drive starts with the engine and ends after five still minutes", () => {
    const m = series({ rpm: s => (s >= 60 && s < 600 ? 900 : 0), speed: s => (s >= 120 && s < 500 ? 40 : 0) }, 1200);
    const trips = findTrips(m);
    assert.equal(trips.length, 1);
    assert.equal(trips[0].start, T0 + 60000);
    assert.equal(trips[0].end, T0 + 600000 + 300000);
    assert.match(trips[0].id, /^trip-\d{8}-\d{6}$/);
    const sum = summarize(trips[0], m);
    assert.deepEqual([sum.maxSpeed, sum.maxRpm, sum.blinks, sum.fuelL], [40, 900, 0, null]);
    assert.ok(Math.abs(sum.km - 40 * 380 / 3600) < 0.1);
});

test("a short stop stays in the drive; data that ends closes it; a silence splits", () => {
    const stop = series({ rpm: s => (s < 100 || (s > 200 && s < 400) ? 900 : 0) }, 420);
    assert.equal(findTrips(stop).length, 1);
    assert.equal(findTrips(stop)[0].end, T0 + 420000);
    const two = series({ rpm: s => (s < 100 ? 900 : s < 400 ? null : 900) }, 500);
    assert.equal(spans(two, ["rpm"]).length, 2);
    assert.deepEqual(findTrips(two).map(t => t.start), [T0, T0 + 400000]);
    assert.equal(findTrips(series({ rpm: () => 0, speed: () => 0 }, 300)).length, 0);
});

test("the tank sloshes +-5 L and that is not a refuel; 20 L standing is", () => {
    const slosh = series({ fuel_level: s => 50 + [0, 5, -4, 3, -5, 2][Math.floor(s / 2) % 6], speed: () => 60 }, 1800);
    assert.equal(fuel(slosh).refuels.length, 0);
    const fill = series({ fuel_level: s => (s < 600 ? 30 : 50) + [0, 2, -2][Math.floor(s / 2) % 3], speed: s => (s > 500 && s < 800 ? 0 : 50) }, 1200);
    const r = fuel(fill).refuels;
    assert.equal(r.length, 1);
    assert.equal(r[0].from, 30);
    assert.ok(r[0].to >= 48 && r[0].to <= 52);
    // the same rise while driving waits for the car to stand; never standing, never a refuel
    const moving = series({ fuel_level: s => (s < 600 ? 30 : 50), speed: () => 50 }, 1200);
    assert.equal(fuel(moving).refuels.length, 0);
    assert.ok(fuel(fill).median.length > 500);
});

test("voltage dips: under 11.5 V until back at 12.0 V", () => {
    const m = series({ batt_v: s => (s >= 10 && s < 13 ? 9.5 : s >= 13 && s < 20 ? 11.8 : s >= 50 && s < 52 ? 11.2 : 12.6) }, 80);
    const d = voltageDips(m.get("batt_v"), table.health.timeline);
    assert.deepEqual(d.map(x => [x.t0 - T0, x.t1 - T0, x.min]), [[10000, 20000, 9.5], [50000, 52000, 11.2]]);
    assert.deepEqual(voltageDips(undefined), []);
});

test("states and holds straight from the points", () => {
    const m = series({ mil: s => (s >= 20 && s < 36 ? 2 : s >= 50 && s < 53 ? 3 : 0), lamp: s => (s >= 5 && s < 9 ? 1 : 0) }, 70);
    assert.deepEqual(states(m.get("mil")).filter(x => x.v).map(x => [x.v, x.t0 - T0, x.t1 - T0]), [[2, 20000, 36000], [3, 50000, 53000]]);
    assert.deepEqual(holds(m.get("lamp"), v => v === 1).map(x => [x.t0 - T0, x.t1 - T0]), [[5000, 9000]]);
});

test("the ECU's fuel counter: wraps at 256, a restart is no fuel, 80 mm3 a count", () => {
    assert.equal(countStep(250, 4), 10);
    assert.equal(countStep(255, 0), 1);
    assert.equal(countStep(146, 0), 0);                                       // the ECU started again
    assert.equal(countStep(7, 7), 0);
    // 4 counts a second for 10 minutes at 36 km/h: 2400 counts = 0.192 L, 1.152 L/h, 3.2 L/100 km
    const m = series({ fuel_counter: s => (s * 4) % 256, speed: () => 36, rpm: () => 2000 }, 600);
    const u = fuelUse(m);
    assert.equal(u.used[u.used.length - 1][1], 0.192);
    const mid = u.rate[Math.floor(u.rate.length / 2)], p = u.per100[Math.floor(u.per100.length / 2)];
    assert.ok(Math.abs(mid[1] - 1.152) < 0.01, String(mid[1]));
    assert.ok(Math.abs(p[1] - 3.2) < 0.05, String(p[1]));
    const tr = findTrips(m)[0], sum = summarize(tr, m);
    assert.equal(sum.fuelL, 0.192);
    assert.equal(sum.km, 6);
    // standing: a rate, no L/100 km
    const idle = fuelUse(series({ fuel_counter: s => (s * 4) % 256, speed: () => 0 }, 60));
    assert.ok(idle.rate.some(r => r[1] > 1));
    assert.ok(idle.per100.every(r => Number.isNaN(r[1])));
    assert.deepEqual(fuelUse(new Map()), { used: [], rate: [], per100: [] });
});
