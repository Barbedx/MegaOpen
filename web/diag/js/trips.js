// Drives and what happened in them, from the series. The drive's bounds and the refuel rule are
// Companion's (android/.../latest/Trip.kt: TripWatch, EventWatch; f75a3897) and
// tools/latest_from_logs.py's, so a drive here is the same drive as on LATEST.md.

export const SAMPLE_MS = 2000, RPM_ON = 400, SPEED_ON = 3, STILL_MS = 5 * 60000;
export const DIP_V = 11.5, DIP_END_V = 12.0, REFUEL = 8.0, FUEL_WINDOW = 30;

const at = (series, name, t) => { const s = series.get(name); return s ? s.at(t) : null; };

/** The spans [a, b] where any of the series has data (silences longer than `gap` split them). */
export function spans(series, names, gap = 60000) {
    const marks = [];
    for (const n of names) {
        const s = series.get(n);
        if (!s) continue;
        let a = null, last = null;
        for (let i = 0; i < s.t.length; i++) {
            if (Number.isNaN(s.v[i])) { if (a !== null) marks.push([a, last]); a = null; continue; }
            if (a === null) a = s.t[i];
            last = s.t[i];
        }
        if (a !== null) marks.push([a, last]);
    }
    marks.sort((x, y) => x[0] - y[0]);
    const out = [];
    for (const m of marks) {
        const p = out[out.length - 1];
        if (p && m[0] - p[1] <= gap) p[1] = Math.max(p[1], m[1]);
        else out.push([m[0], m[1]]);
    }
    return out;
}

/**
 * Drives: starts when the engine turns or the car moves, ends when it stood with the engine off
 * for STILL_MS or the data stopped. Returns [{start, end, id}].
 */
export function findTrips(series) {
    const out = [];
    for (const [a, b] of spans(series, ["rpm", "speed"])) {
        let on = false, quiet = 0, start = 0, last = 0;
        for (let t = a; t <= b; t += SAMPLE_MS) {
            const busy = (at(series, "rpm", t) ?? 0) >= RPM_ON || (at(series, "speed", t) ?? 0) >= SPEED_ON;
            if (!on) {
                if (busy) { on = true; quiet = 0; start = t; last = t; }
                continue;
            }
            last = t;
            if (busy) { quiet = 0; continue; }
            if (!quiet) quiet = t;
            if (t - quiet >= STILL_MS) { out.push({ start, end: t }); on = false; }
        }
        if (on) out.push({ start, end: last });
    }
    for (const tr of out) tr.id = "trip-" + stampId(tr.start);
    return out;
}

function stampId(ms) {
    const d = new Date(ms), p = (n, w = 2) => String(n).padStart(w, "0");
    return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`;
}

/** Spans where f(value) holds: [{t0, t1, min, max}] straight from the series' points. */
export function holds(s, f) {
    const out = [];
    if (!s) return out;
    let cur = null;
    for (let i = 0; i < s.t.length; i++) {
        const v = s.v[i], ok = !Number.isNaN(v) && f(v);
        if (ok) {
            if (!cur) cur = { t0: s.t[i], t1: s.t[i], min: v, max: v, v };
            cur.t1 = s.t[i];
            if (v < cur.min) cur.min = v;
            if (v > cur.max) cur.max = v;
        } else if (cur) {
            if (!Number.isNaN(v)) cur.t1 = s.t[i];       // held until the value that ended it
            out.push(cur); cur = null;
        }
    }
    if (cur) out.push(cur);
    return out;
}

/** Spans of each value of a state series: [{t0, t1, v}]. */
export function states(s) {
    const out = [];
    if (!s) return out;
    let cur = null;
    for (let i = 0; i < s.t.length; i++) {
        const v = s.v[i];
        if (Number.isNaN(v)) { if (cur) { out.push(cur); cur = null; } continue; }
        if (cur && cur.v === v) { cur.t1 = s.t[i]; continue; }
        if (cur) { cur.t1 = s.t[i]; out.push(cur); }
        cur = { t0: s.t[i], t1: s.t[i], v };
    }
    if (cur) out.push(cur);
    return out;
}

/** Voltage dips: under DIP_V until back at DIP_END_V. [{t0, t1, min}] */
export function voltageDips(s) {
    const out = [];
    if (!s) return out;
    let cur = null;
    for (let i = 0; i < s.t.length; i++) {
        const v = s.v[i];
        if (Number.isNaN(v)) { if (cur) { out.push(cur); cur = null; } continue; }
        if (v < DIP_V) {
            if (!cur) cur = { t0: s.t[i], t1: s.t[i], min: v };
            if (v < cur.min) cur.min = v;
            cur.t1 = s.t[i];
        } else if (cur) {
            cur.t1 = s.t[i];
            if (v >= DIP_END_V) { out.push(cur); cur = null; }
        }
    }
    if (cur) out.push(cur);
    return out;
}

/**
 * The tank's minute: the median of the last FUEL_WINDOW samples (the level sloshes +-5 L), and
 * the refuels: the median up REFUEL litres from its lowest with the car standing.
 * Returns {median: [[t, litres]], refuels: [{t, from, to}]}.
 */
export function fuel(series) {
    const median = [], refuels = [];
    for (const [a, b] of spans(series, ["fuel_level"])) {
        const win = [];
        let low = NaN;
        for (let t = a; t <= b; t += SAMPLE_MS) {
            const f = at(series, "fuel_level", t);
            if (f === null) continue;
            win.push(f);
            if (win.length > FUEL_WINDOW) win.shift();
            if (win.length < FUEL_WINDOW) continue;
            const med = [...win].sort((x, y) => x - y)[FUEL_WINDOW >> 1];
            median.push([t, med]);
            if (Number.isNaN(low) || med < low) low = med;
            else if (med - low >= REFUEL && (at(series, "speed", t) ?? 0) < SPEED_ON) {
                refuels.push({ t, from: low, to: med });
                low = med;
            }
        }
    }
    return { median, refuels };
}

export const COUNT_L = 80e-6;      // 0x551 byte 1: 80 mm3 of fuel a count (Derived.cpp; the cluster's own reading agrees)
const COUNT_STEP_MAX = 40;         // more in one frame is the ECU starting again from 0, not fuel
export const RATE_WINDOW_MS = 5000;

/** Counts between two readings of the engine ECU's 8-bit fuel counter: it wraps at 256; a restart is no fuel. */
export function countStep(prev, now) {
    const d = (now - prev + 256) % 256;
    return d > COUNT_STEP_MAX ? 0 : d;
}

/**
 * Fuel from the ECU's counter (fuel_counter): litres used since each span of data began, the rate
 * in L/h over RATE_WINDOW_MS (a count is 0.08 mL, so one second at idle is 3 or 4 counts: too
 * coarse), and L/100 km while the car moves (10 km/h and up).
 * Returns {used: [[t, L]], rate: [[t, L/h]], per100: [[t, L/100km]]}; a silence is [t, NaN].
 */
export function fuelUse(series) {
    const used = [], rate = [], per100 = [];
    const s = series.get("fuel_counter");
    if (!s) return { used, rate, per100 };
    let prev = null, counts = 0, span = [];
    const close = () => {
        if (span.length < 2) { span = []; return; }
        let k = 0;
        const at = t => { while (k + 1 < span.length && span[k + 1][0] <= t) k++; return span[k][1]; };
        const a = span[0][0], b = span[span.length - 1][0];
        for (let t = a + RATE_WINDOW_MS; t <= b; t += 1000) {
            const now = at(t);
            let j = k; while (j > 0 && span[j][0] > t - RATE_WINDOW_MS) j--;
            const lh = (now - span[j][1]) * COUNT_L * 3600000 / RATE_WINDOW_MS;
            rate.push([t, Math.round(lh * 100) / 100]);
            const v = at2(series, "speed", t - RATE_WINDOW_MS / 2);
            per100.push([t, v !== null && v >= 10 ? Math.round(lh / v * 1000) / 10 : NaN]);
        }
        rate.push([b + 1, NaN]); per100.push([b + 1, NaN]);
        span = [];
    };
    for (let i = 0; i < s.t.length; i++) {
        const v = s.v[i];
        if (Number.isNaN(v)) { close(); used.push([s.t[i], NaN]); prev = null; counts = 0; continue; }
        if (prev !== null) counts += countStep(prev, v);
        prev = v;
        used.push([s.t[i], Math.round(counts * COUNT_L * 1e4) / 1e4]);
        span.push([s.t[i], counts]);
    }
    close();
    return { used, rate, per100 };
}
const at2 = (series, name, t) => { const q = series.get(name); return q ? q.at(t) : null; };

/** A drive's numbers for the list: top speed and rpm, MIL blinks, fuel (L) and distance (km). */
export function summarize(tr, series) {
    const top = name => {
        const s = series.get(name);
        if (!s) return null;
        let m = null;
        for (let i = Math.max(0, s.index(tr.start)); i < s.t.length && s.t[i] <= tr.end; i++)
            if (!Number.isNaN(s.v[i]) && (m === null || s.v[i] > m)) m = s.v[i];
        return m;
    };
    const blinks = states(series.get("mil_lamp")).filter(x => x.v === 2 && x.t0 >= tr.start && x.t0 <= tr.end);
    // fuel by the ECU's counter and distance by the speed, for the drive's own L/100 km
    let counts = 0, prev = null, km = 0;
    const fc = series.get("fuel_counter"), sp = series.get("speed");
    if (fc) for (let i = Math.max(0, fc.index(tr.start)); i < fc.t.length && fc.t[i] <= tr.end; i++) {
        const v = fc.v[i];
        if (Number.isNaN(v)) { prev = null; continue; }
        if (prev !== null) counts += countStep(prev, v);
        prev = v;
    }
    if (sp) for (let t = tr.start; t < tr.end; t += 1000) km += (sp.at(t) ?? 0) / 3600;
    return { maxSpeed: top("speed"), maxRpm: top("rpm"), blinks: blinks.length,
             blinkMs: blinks.reduce((a, x) => a + (x.t1 - x.t0), 0),
             fuelL: fc ? Math.round(counts * COUNT_L * 1000) / 1000 : null, km: sp ? Math.round(km * 10) / 10 : null };
}
