// CAN frames into signal series, with the board's factory table (data/signals.json, made by
// tools/gen_webdiag_signals.py from decode_defaults.inc). extract() is CanDecode::extract and
// apply's STATE2 rule, as tools/latest_from_logs.py ported them.

import { BODY_FIELDS, IDLE_MS } from "./body.js";
import { DiagRing, DIAG_GAP_MS } from "./diagring.js";

export const DF_SIGNED = 1, DF_LE = 8, DF_STATE2 = 64, DF_STATE2_INV = 128, DF_HYPOTHESIS = 32;

/** The stored integer of a row for a frame's bytes, or null (short frame, invalid state). */
export function extract(row, data, len) {
    const { start, n, shift, mask, mul, flags } = row;
    if (n < 1 || n > 4 || start + n > len) return null;
    let raw = 0;
    if (flags & DF_LE) for (let i = n - 1; i >= 0; i--) raw = raw * 256 + data[start + i];
    else for (let i = 0; i < n; i++) raw = raw * 256 + data[start + i];
    const field = (Math.floor(raw / 2 ** shift) & mask) >>> 0;      // raw is at most 32 bits
    let v = field;
    if (flags & DF_SIGNED) {
        let top = mask;
        for (const s of [1, 2, 4, 8, 16]) top = (top | top >>> s) >>> 0;
        top = (top >>> 1) + 1;
        if ((field & top) >>> 0) v -= mask + 1;
    }
    const num = v * mul, d = row.div || 1;
    v = Math.trunc(num / d) + row.add;                 // C's integer division: toward zero
    if (flags & DF_STATE2) {
        if (v < 0 || v > 1) return null;
        if (flags & DF_STATE2_INV) v = v ? 0 : 1;
    }
    return v;
}

/**
 * What the page reads from frames besides the board's table: the engine ECU's own bytes the
 * board watches in src/diag/EngStop.cpp and the MIL of tools/latest_from_logs.py.
 */
export const EXTRA = [
    { name: "eng_state", id: 0x551, min: 6, f: d => d[5] & 3, unit: "0-3", group: 9, label: "Стан двигуна (ЕБУ)",
      states: ["зупинений", "зупиняється", "працює", "стартер"] },
    { name: "mil_lamp", id: 0x551, min: 6, f: d => (d[3] >> 5) & 3, unit: "0-3", group: 9, label: "Check Injection (ЕБУ)",
      states: ["вимкнена", "горить", "блимає", "перевірка лампи"] },
    { name: "limp_551", id: 0x551, min: 6, f: d => ((d[5] & 3) === 2 && (d[3] & 4)) ? 1 : 0, unit: "", bool: true, group: 9,
      label: "Прапорець несправності ЕБУ (0x551)" },
    { name: "limp_181", id: 0x181, min: 6, f: d => (d[5] & 0x80) ? 1 : 0, unit: "", bool: true, group: 9,
      label: "Прапорець несправності ЕБУ (0x181)" },
    // The alternator, as the UPC sends it. X84 matrix (ddt-db ecu.zip, v84.05.json), frame 0215 UPC_Fast_Frame:
    // «Borne DF_84» byte 1, 0.390625 % a count; «InfoIRotor_84» byte 3, 0.0472 A a count. 0xFF with the engine
    // stopped is taken as "no value" (seen in the car's logs, not said by the matrix).
    { name: "alt_df", id: 0x215, min: 4, f: d => d[0] === 0xFF ? null : Math.round(d[0] * 39.0625) / 100, unit: "%", dec: 1, group: 9,
      label: "Генератор: клема DF", note: "X84 v84.05, 0x215 UPC_Fast_Frame, Borne DF_84: байт 1, 0.390625 %" },
    { name: "alt_rotor", id: 0x215, min: 4, f: d => d[2] === 0xFF ? null : Math.round(d[2] * 4.72) / 100, unit: "A", dec: 2, group: 9,
      label: "Генератор: струм ротора", note: "X84 v84.05, 0x215 UPC_Fast_Frame, InfoIRotor_84: байт 3, 0.0472 A" },
    ...BODY_FIELDS,                // the key card, the START button, sleep orders (body.js, from the X84 matrix)
];

/**
 * DF_NONE: the row's field of all ones (its mask) is the sender's "no value", not a reading. The
 * board's table says which rows (decode_defaults.inc; CanDecode clears the signal there), and the
 * flag comes with the rows in data/signals.json: the page keeps no list of its own. A series
 * ends at the marker and holds nothing until the next reading.
 */
export const DF_NONE = 256;

/** A row's raw field (before scale and offset), or null on a short frame. */
export function field(row, data, len) {
    if (row.n < 1 || row.n > 4 || row.start + row.n > len) return null;
    let raw = 0;
    if (row.flags & DF_LE) for (let i = row.n - 1; i >= 0; i--) raw = raw * 256 + data[row.start + i];
    else for (let i = 0; i < row.n; i++) raw = raw * 256 + data[row.start + i];
    return (Math.floor(raw / 2 ** row.shift) & row.mask) >>> 0;
}

export const GAP_MS = 12000;      // a keyframe comes every 5 s: longer silence means the bus slept
export const CABIN = "d.climate.21C1.Température intérieure";

/**
 * One signal over time: only the points where the value changed, plus the last moment each value
 * was still seen (so a line between points is the truth), NaN where the bus was silent.
 */
export class Series {
    constructor(name, meta) {
        this.name = name; this.meta = meta;
        this.t = []; this.v = [];
        this._seenT = NaN; this._last = NaN;
        this.min = Infinity; this.max = -Infinity; this.n = 0;
    }
    push(t, val) {
        this.n++;
        if (this.t.length) {
            if (t < this._seenT) return;                          // a clock that went back: drop
            const gap = t - this._seenT > (this.gapMs || GAP_MS);
            if (!gap && val === this._last) { this._seenT = t; return; }
            if (this._seenT > this.t[this.t.length - 1]) { this.t.push(this._seenT); this.v.push(this._last); }
            if (gap && !Number.isNaN(this._last)) { this.t.push(this._seenT + 1); this.v.push(NaN); }
        }
        this.t.push(t); this.v.push(val);
        this._seenT = t; this._last = val;
        if (val < this.min) this.min = val;
        if (val > this.max) this.max = val;
    }
    /** The sender said "no value" at t: the last value ends there and nothing is held until the next one. */
    none(t) {
        if (!this.t.length || Number.isNaN(this._last) || t < this._seenT) return;
        if (this._seenT > this.t[this.t.length - 1]) { this.t.push(this._seenT); this.v.push(this._last); }
        this.t.push(t); this.v.push(NaN);
        this._seenT = t; this._last = NaN;
    }
    /** Closes the series: the last value is held up to the last frame that carried it. */
    seal() {
        if (this.t.length && this._seenT > this.t[this.t.length - 1] && !Number.isNaN(this._last)) { this.t.push(this._seenT); this.v.push(this._last); }
        this.t = Float64Array.from(this.t); this.v = Float64Array.from(this.v);
        return this;
    }
    /** Index of the last point at or before t, -1 before the first. */
    index(t) {
        const a = this.t;
        let lo = 0, hi = a.length - 1, r = -1;
        while (lo <= hi) { const m = (lo + hi) >> 1; if (a[m] <= t) { r = m; lo = m + 1; } else hi = m - 1; }
        return r;
    }
    /** The value held at t; null before the first, after the last, or in a silence. */
    at(t) {
        const i = this.index(t);
        if (i < 0) return null;
        if (i === this.t.length - 1 && t > this.t[i] + (this.gapMs || GAP_MS)) return null;
        const v = this.v[i];
        return Number.isNaN(v) ? null : v;
    }
    get start() { return this.t.length ? this.t[0] : NaN; }
    get end() { return this.t.length ? this.t[this.t.length - 1] : NaN; }
}

/** Table rows by CAN id, and the series they fill. */
export class Decoder {
    constructor(table) {
        this.table = table;
        this.byId = new Map();
        for (const r of table.rows) {
            const m = table.signals[r.name] || { unit: "", dec: 0, bool: false, group: 0, label: "" };
            const e = { row: r, scale: 10 ** m.dec, bool: m.bool, name: r.name };
            if (!this.byId.has(r.id)) this.byId.set(r.id, []);
            this.byId.get(r.id).push(e);
        }
        this.extraById = new Map();
        for (const x of EXTRA) {
            if (!this.extraById.has(x.id)) this.extraById.set(x.id, []);
            this.extraById.get(x.id).push(x);
        }
        this.series = new Map();
        this.ids = new Map();          // id -> frames seen
        this.seen = new Map();         // id -> [[first, last]]: when its frames came (a silence over IDLE_MS splits)
        this.diag = new DiagRing(table.ddt);   // the ECUs' answers to the app's reads, from the same ring (data/ddt.json)
        this.cabin = []; // Actual replies, including repeats and explicit "no value", before Series compression.
    }
    _s(name, meta) {
        let s = this.series.get(name);
        if (!s) { s = new Series(name, meta); this.series.set(name, s); }
        return s;
    }
    /** One frame of the car's bus (11-bit) at wall time t (ms). */
    frame(t, id, data, len) {
        this.ids.set(id, (this.ids.get(id) || 0) + 1);
        const sp = this.seen.get(id), cur = sp && sp[sp.length - 1];
        if (cur && t >= cur[1] && t - cur[1] <= IDLE_MS) { cur[2] = cur[1]; cur[1] = t; }       // [first, last, the one before last]
        else if (!cur || t > cur[1]) (sp || this.seen.set(id, []).get(id)).push([t, t, t]);
        const rows = this.byId.get(id);
        if (rows) for (const e of rows) {
            if ((e.row.flags & DF_NONE) && field(e.row, data, len) === e.row.mask) { this.series.get(e.name)?.none(t); continue; }
            const v = extract(e.row, data, len);
            if (v === null) continue;
            const m = this.table.signals[e.name];
            this._s(e.name, { ...m, source: "can", id, hypothesis: !!(e.row.flags & DF_HYPOTHESIS), note: e.row.note })
                .push(t, e.bool ? (v ? 1 : 0) : v / e.scale);
        }
        this.diag.frame(t, id, data, len, (name, meta, at, v) => {
            if (name === CABIN && (!this.cabin.length || at >= this.cabin.at(-1).t)) this.cabin.push({ t: at, v });
            if (v === null) { this.series.get(name)?.none(at); return; }
            const s = this._s(name, meta);
            s.gapMs = DIAG_GAP_MS;
            s.push(at, meta.bool ? (v ? 1 : 0) : v);
        });
        const ex = this.extraById.get(id);
        if (ex) for (const x of ex) {
            if (len < x.min) continue;
            const v = x.f(data);
            if (v === null) { this.series.get(x.name)?.none(t); continue; }       // the sender's "no value"
            this._s(x.name, { unit: x.unit, dec: x.dec || 0, bool: !!x.bool, group: x.group, label: x.label, states: x.states, source: "can", id, extra: true, note: x.note })
                .push(t, v);
        }
    }
}
