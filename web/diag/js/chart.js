// The timeline: a time axis, the event lanes and the chart panes on one canvas, one shared
// view [t0, t1], a hover line and a pinned cursor. No library: the data is change points
// (decode.js Series), drawn as they are, thinned to a min/max per pixel column when dense.

import { labelOf, origin, displayValue, lastReading, sampleIndex } from "./signals.js";

const GUTTER = 166, RIGHT = 18, AXIS = 32, LANE = 20, DROW = 21, PANE_MIN = 108, PANE_GAP = 8;
const MIN_SPAN = 2000, TOUCH_SLOP = 6;
const STEPS = [1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400].map(s => s * 1000);
const p2 = n => String(n).padStart(2, "0");

export function phoneLayout() {
    return matchMedia("(max-width: 980px), (max-height: 540px) and (pointer: coarse)");
}

export function clock(t, ms = false) {
    const d = new Date(t);
    return `${p2(d.getHours())}:${p2(d.getMinutes())}:${p2(d.getSeconds())}` + (ms ? "." + String(d.getMilliseconds()).padStart(3, "0") : "");
}
export function day(t) { const d = new Date(t); return `${d.getFullYear()}-${p2(d.getMonth() + 1)}-${p2(d.getDate())}`; }

export function fmt(v, meta) {
    if (v === null || v === undefined || Number.isNaN(v)) return "—";
    if (meta?.bool) return v ? "так" : "ні";
    if (meta?.states && meta.states[v] !== undefined) return `${v} · ${meta.states[v]}`;
    const d = meta?.dec ?? (Number.isInteger(v) ? 0 : 2);
    return v.toFixed(d);
}
export function unitOf(meta) {
    const u = meta?.unit || "";
    if (u === "C") return "°C";
    if (u === "raw" || /^-?\d+(-|\.\.)\d+$/.test(u)) return "";
    return u;
}
const isDigital = m => !!m && (m.bool || !!m.states);
const isStep = m => !!m && (m.source === "log" || /^-?\d+(-|\.\.)\d+$/.test(m.unit || "") || m.unit === "raw" || m.unit === "");

/**
 * The least and the greatest value a series shows in the window [a, b]: the value held at the
 * left edge and every point inside. Not the first point past the right edge: the line is drawn to
 * it (drawSpan), but a far value there must not stretch the axis. [lo, hi] or null.
 */
export function visibleRange(s, a, b) {
    if ((!s.samples && s.end < a) || s.start > b) return null;
    const held = lastReading(s, a);
    let lo = held?.v ?? Infinity, hi = held?.v ?? -Infinity;
    const i0 = Math.max(0, s.index(a) + (s.samples ? 1 : 0)), i1 = Math.min(s.t.length - 1, s.index(b));
    for (let i = i0; i <= i1; i++) { const v = s.v[i]; if (v < lo) lo = v; if (v > hi) hi = v; }
    return lo <= hi ? [lo, hi] : null;
}

/** The points a line needs in the window [a, b]: from the one at or before a to the first past b, so the line runs off both edges. */
export function drawSpan(s, a, b) {
    return [Math.max(0, s.index(a)), Math.min(s.t.length - 1, s.index(b) + 1)];
}

function nice(lo, hi, n) {
    if (!(hi > lo)) { const p = Math.abs(lo) > 1 ? Math.abs(lo) * 0.05 : 1; lo -= p; hi += p; }
    const raw = (hi - lo) / n, mag = 10 ** Math.floor(Math.log10(raw));
    const step = [1, 2, 2.5, 5, 10].map(k => k * mag).find(s => s >= raw) || raw;
    return { lo: Math.floor(lo / step) * step, hi: Math.ceil(hi / step) * step, step };
}

function fitText(g, text, width) {
    if (g.measureText(text).width <= width) return text;
    let lo = 0, hi = text.length;
    while (lo < hi) {
        const mid = Math.ceil((lo + hi) / 2);
        if (g.measureText(text.slice(0, mid) + "…").width <= width) lo = mid;
        else hi = mid - 1;
    }
    return text.slice(0, lo) + "…";
}

export class Timeline {
    constructor(host, cb = {}) {
        this.host = host; this.cb = cb;
        this.canvas = document.createElement("canvas");
        this.tip = document.createElement("div");
        this.tip.className = "tip"; this.tip.hidden = true;
        host.append(this.canvas, this.tip);
        this.ds = null; this.panes = []; this.t0 = 0; this.t1 = 1; this.hover = null; this.marker = null;
        this.showEvents = true; this.sel = null; this.rows = [];
        new ResizeObserver(() => this.draw()).observe(host);
        this._bind();
    }
    setData(ds) { this.ds = ds; this.draw(); }
    /** panes: [{kind: "analog"|"overlay"|"digital", signals: [{name, color}]}] */
    setPanes(panes) { this.panes = panes; this.draw(); }
    setView(t0, t1, quiet = false) {
        if (!this.ds) return;
        const lo = this.ds.t0, hi = this.ds.t1, pad = Math.max(1000, (hi - lo) * 0.02);
        const span = Math.max(MIN_SPAN, Math.min(t1 - t0, hi - lo + 2 * pad));
        if (t0 < lo - pad) t0 = lo - pad;
        if (t0 + span > hi + pad) t0 = Math.max(lo - pad, hi + pad - span);
        this.t0 = t0; this.t1 = t0 + span;
        this.draw();
        if (!quiet) this.cb.onView?.(this.t0, this.t1);
    }
    setMarker(t) { this.marker = t; this.draw(); }
    x(t) { return this.gutter + (t - this.t0) / (this.t1 - this.t0) * this.pw; }
    tAt(x) { return this.t0 + (x - this.gutter) / this.pw * (this.t1 - this.t0); }

    _css(name) { return getComputedStyle(this.host).getPropertyValue(name).trim(); }

    draw() {
        if (this._raf) return;
        this._raf = requestAnimationFrame(() => { this._raf = 0; this._draw(); });
    }

    _layout() {
        const lanes = this.showEvents ? this.ds.lanes : [];
        const rows = [];
        let y = AXIS;
        for (const l of lanes) { rows.push({ kind: "lane", lane: l, y, h: LANE }); y += LANE; }
        y += 6;
        const analog = this.panes.filter(p => p.kind !== "digital"), digital = this.panes.filter(p => p.kind === "digital");
        let dh = 0;
        for (const p of digital) dh += p.signals.length * DROW + 10;
        const free = this.host.clientHeight - y - dh - 4;
        const ph = analog.length ? Math.max(PANE_MIN, Math.floor(free / analog.length) - PANE_GAP) : 0;
        for (const p of this.panes) {
            if (p.kind === "digital") {
                rows.push({ kind: "digital", pane: p, y, h: p.signals.length * DROW });
                y += p.signals.length * DROW + 10;
            } else {
                const h = Math.max(ph, p.signals.length * 16 + 52);
                rows.push({ kind: "pane", pane: p, y, h }); y += h + PANE_GAP;
            }
        }
        return { rows, height: y + 4 };
    }

    _draw() {
        const w = this.host.clientWidth;
        if (!w || !this.ds) return;
        const lay = this._layout();
        this.rows = lay.rows;
        const h = Math.max(lay.height, this.host.clientHeight - 2);
        const dpr = window.devicePixelRatio || 1;
        const c = this.canvas;
        if (c.width !== Math.round(w * dpr) || c.height !== Math.round(h * dpr)) {
            c.width = Math.round(w * dpr); c.height = Math.round(h * dpr);
            c.style.width = w + "px"; c.style.height = h + "px";
        }
        this.gutter = Math.min(GUTTER, Math.max(92, Math.floor(w * .25)));
        this.pw = Math.max(1, w - this.gutter - RIGHT);
        const g = c.getContext("2d");
        g.setTransform(dpr, 0, 0, dpr, 0, 0);
        const col = { bg: this._css("--bg"), panel: this._css("--plot"), grid: this._css("--grid"), text: this._css("--text"),
                      dim: this._css("--dim"), accent: this._css("--accent") };
        this.col = col;
        g.fillStyle = col.bg; g.fillRect(0, 0, w, h);
        g.font = "12px Consolas, monospace";
        g.textBaseline = "middle";

        // time axis
        const span = this.t1 - this.t0;
        const step = STEPS.find(s => span / s <= this.pw / 90) || STEPS[STEPS.length - 1];
        const tz = new Date(this.t0).getTimezoneOffset() * 60000;
        const ticks = [];
        for (let t = Math.ceil((this.t0 - tz) / step) * step + tz; t <= this.t1; t += step) ticks.push(t);
        g.fillStyle = col.panel; g.fillRect(0, 0, w, AXIS);
        g.fillStyle = col.dim; g.textAlign = "left";
        const date = day(this.t0 + span / 2);
        const dateX = this.host.closest(".fullscreen") ? 50 : 16;
        if (this.gutter - dateX >= 65) g.fillText(this.gutter - dateX < 114 ? date.slice(5) : date, dateX, AXIS / 2);
        g.textAlign = "center";
        for (const t of ticks) {
            const x = Math.min(w - 31, this.x(t));
            if (this.marker !== null && this.marker >= this.t0 && this.marker <= this.t1 &&
                Math.abs(x - Math.max(this.gutter + 42, Math.min(this.x(this.marker), w - RIGHT - 42))) < 72) continue;
            g.fillText(step >= 60000 ? clock(t).slice(0, 5) : clock(t), x, AXIS / 2);
        }
        const grid = (y, hh) => {
            g.strokeStyle = col.grid; g.lineWidth = 1; g.beginPath();
            for (const t of ticks) { const x = Math.round(this.x(t)) + 0.5; g.moveTo(x, y); g.lineTo(x, y + hh); }
            g.stroke();
        };

        g.font = '12px "Segoe UI", sans-serif';
        for (const r of this.rows) {
            g.save();
            if (r.kind === "lane") this._lane(g, r, col);
            else if (r.kind === "digital") { grid(r.y, r.h); this._digital(g, r, col); }
            else { g.fillStyle = col.panel; g.fillRect(this.gutter, r.y, this.pw, r.h); grid(r.y, r.h); this._pane(g, r, col); }
            g.restore();
        }

        if (!this.panes.length && h - lay.height > 50) {
            g.fillStyle = col.dim; g.textAlign = "center";
            g.fillText("Вибери показники для графіка", w / 2, (h + lay.height) / 2);
        }
        // selection, cursors
        const top = AXIS, bottom = h - 2;
        if (this.sel) {
            g.fillStyle = col.accent + "33";
            g.fillRect(Math.min(this.sel.x0, this.sel.x1), top, Math.abs(this.sel.x1 - this.sel.x0), bottom - top);
        }
        const line = (t, color, dash) => {
            if (t === null || t < this.t0 || t > this.t1) return;
            const x = Math.round(this.x(t)) + 0.5;
            g.strokeStyle = color; g.lineWidth = 1; g.setLineDash(dash); g.beginPath(); g.moveTo(x, top); g.lineTo(x, bottom); g.stroke(); g.setLineDash([]);
        };
        line(this.hover, col.dim, [3, 3]);
        line(this.marker, col.accent, []);
        if (this.marker !== null && this.marker >= this.t0 && this.marker <= this.t1) {
            const x = this.x(this.marker), s = clock(this.marker, true);
            g.font = "11px ui-monospace, Consolas, monospace";
            const tw = g.measureText(s).width + 10;
            const bx = Math.max(this.gutter, Math.min(x - tw / 2, w - RIGHT - tw));
            g.fillStyle = col.accent; g.fillRect(bx, 5, tw, 22);
            g.fillStyle = col.bg; g.textAlign = "center"; g.fillText(s, bx + tw / 2, AXIS / 2);
        }
    }

    _label(g, text, y, col, color) {
        g.textAlign = "left"; g.fillStyle = color || col.dim;
        g.fillText(fitText(g, text, this.gutter - 22), 16, y);
    }

    _lane(g, r, col) {
        const y = r.y, mid = y + LANE / 2;
        this._label(g, r.lane.label, mid, col);
        g.strokeStyle = col.grid; g.beginPath(); g.moveTo(this.gutter, y + LANE - 0.5); g.lineTo(this.gutter + this.pw, y + LANE - 0.5); g.stroke();
        g.beginPath(); g.rect(this.gutter, y, this.pw, LANE); g.clip();
        for (const it of r.lane.items) {
            if (it.t1 < this.t0 || it.t0 > this.t1) continue;
            const x0 = this.x(it.t0), x1 = this.x(it.t1);
            g.fillStyle = it.color;
            if (it.t1 > it.t0) {
                g.beginPath(); g.roundRect(x0, y + 5, Math.max(2, x1 - x0), LANE - 10, 2); g.fill();
            } else { g.beginPath(); g.moveTo(x0, mid - 5); g.lineTo(x0 + 4, mid); g.lineTo(x0, mid + 5); g.lineTo(x0 - 4, mid); g.closePath(); g.fill(); }
        }
    }

    _range(s, a, b) { return visibleRange(s, a, b); }

    _pane(g, r, col) {
        const { y, h, pane } = r;
        const list = pane.signals.map(q => ({ ...q, s: this.ds.series.get(q.name) })).filter(q => q.s);
        const overlay = pane.kind === "overlay";
        let shared = null;
        if (!overlay) {
            let lo = Infinity, hi = -Infinity;
            for (const q of list) {
                q.range = this._range(q.s, this.t0, this.t1);
                if (q.range) { lo = Math.min(lo, q.range[0]); hi = Math.max(hi, q.range[1]); }
            }
            if (lo <= hi) shared = nice(lo, hi, Math.max(2, Math.floor(h / 40)));
        }
        g.textAlign = "right"; g.fillStyle = col.dim;
        if (shared) {
            for (let v = shared.lo; v <= shared.hi + 1e-9; v += shared.step) {
                const yy = y + h - (v - shared.lo) / (shared.hi - shared.lo) * h;
                g.fillStyle = col.dim; g.fillText(+v.toFixed(6) + "", this.gutter - 6, Math.max(y + 6, Math.min(y + h - 6, yy)));
                g.strokeStyle = col.grid; g.beginPath(); g.moveTo(this.gutter, Math.round(yy) + 0.5); g.lineTo(this.gutter + this.pw, Math.round(yy) + 0.5); g.stroke();
            }
        } else if (overlay) {
            for (const k of [0, 0.5, 1]) {
                const yy = Math.round(y + h - k * h) + 0.5;
                g.strokeStyle = col.grid; g.beginPath(); g.moveTo(this.gutter, yy); g.lineTo(this.gutter + this.pw, yy); g.stroke();
            }
            g.fillText("у своєму", this.gutter - 6, y + 10); g.fillText("діапазоні", this.gutter - 6, y + 23);
        }
        g.save();
        g.beginPath(); g.rect(this.gutter, y, this.pw, h); g.clip();
        for (const q of list) {
            let sc = shared;
            if (overlay) { const m = this._range(q.s, this.t0, this.t1); sc = m ? { lo: m[0], hi: m[1] > m[0] ? m[1] : m[0] + 1 } : null; q.range = m; }
            if (!sc) continue;
            const pad = overlay ? 6 : 0;
            const fy = v => y + h - pad - (v - sc.lo) / (sc.hi - sc.lo) * (h - 2 * pad);
            if (q.s.samples) this._samples(g, q, fy);
            else this._line(g, q.s, fy, q.color, isStep(q.s.meta));
        }
        g.restore();
        // legend: names, units and the value at the cursor
        const at = this.hover ?? this.marker;
        let ly = y + 11;
        g.textAlign = "left";
        for (const q of list) {
            const point = q.visibleSample && (at === null || at < this.t0 || at > this.t1)
                ? q.visibleSample : lastReading(q.s, at);
            const u = unitOf(q.s.meta), v = displayValue(q.s, at, point);
            const title = q.s.samples && this.pw < 430 ? "Салон" :
                (q.s.meta.source === "diag" ? origin(q.s) + " · " : "") + labelOf(q.s);
            const unit = u ? " " + u : "";
            const value = at === null && !point ? "" : "  " + fmt(v, q.s.meta);
            const limits = overlay && q.range ? `   [${fmt(q.range[0], q.s.meta)} … ${fmt(q.range[1], q.s.meta)}${unit}]` : "";
            const space = this.pw - 30;
            const when = point ? (this.pw < 240 ? " о " : " · вимір о ") + clock(point.t) : "";
            const suffix = value + unit + (when || (g.measureText(title + value + unit + limits).width <= space ? limits : ""));
            const txt = fitText(g, title, space - g.measureText(suffix).width) + suffix;
            const tw = g.measureText(txt).width;
            g.fillStyle = col.panel + "d8"; g.fillRect(this.gutter + 6, ly - 7, tw + 20, 14);
            g.fillStyle = q.color; g.fillRect(this.gutter + 9, ly - 1.5, 10, 3);
            g.fillStyle = col.text; g.fillText(txt, this.gutter + 23, ly);
            ly += 16;
        }
        // dots at the cursor
        if (at !== null && at >= this.t0 && at <= this.t1) {
            for (const q of list) {
                const v = displayValue(q.s, at);
                if (v === null) continue;
                const sc = overlay ? (q.range ? { lo: q.range[0], hi: q.range[1] > q.range[0] ? q.range[1] : q.range[0] + 1 } : null) : shared;
                if (!sc) continue;
                const pad = overlay ? 6 : 0;
                const yy = y + h - pad - (this._interp(q.s, at, v) - sc.lo) / (sc.hi - sc.lo) * (h - 2 * pad);
                g.fillStyle = q.color; g.beginPath(); g.arc(this.x(at), yy, 3, 0, 7);
                if (q.s.samples) { g.strokeStyle = q.color; g.stroke(); } else g.fill();
            }
        }
        const mid = y + h / 2;
        if (!overlay && list.length === 1 && this.gutter >= 150) {
            const { s, color, range } = list[0];
            const val = at === null ? null : displayValue(s, at);
            const readout = at !== null ? fmt(val, s.meta) : !range ? "—" :
                range[0] === range[1] ? fmt(range[0], s.meta) : range.map(v => fmt(v, s.meta)).join("–");
            g.textAlign = "left";
            g.fillStyle = col.dim; g.fillText(origin(s), 16, mid - 21);
            g.font = '600 16px "Segoe UI", sans-serif';
            g.fillStyle = color; g.fillText(readout, 16, mid, this.gutter - 62);
            g.font = '12px "Segoe UI", sans-serif';
            g.fillStyle = col.dim; g.fillText(unitOf(s.meta), 16, mid + 20);
        } else {
            this._label(g, overlay ? "Разом" : unitOf(list[0]?.s.meta) || "—", mid, col);
        }
    }

    // the drawn value at t: between two points of a smooth signal the line is straight
    _interp(s, t, held) {
        if (s.samples || isStep(s.meta)) return held;
        const i = s.index(t);
        if (i < 0 || i >= s.t.length - 1 || Number.isNaN(s.v[i + 1]) || s.t[i + 1] === s.t[i]) return held;
        return s.v[i] + (s.v[i + 1] - s.v[i]) * (t - s.t[i]) / (s.t[i + 1] - s.t[i]);
    }

    // Dots mark real replies. Never interpolate a temperature through a silence.
    _samples(g, q, fy) {
        const samples = q.s.samples;
        const first = Math.max(0, sampleIndex(samples, this.t0));
        g.save();
        g.strokeStyle = g.fillStyle = q.color;
        g.lineWidth = 1.6;
        g.setLineDash([6, 4]);
        for (let i = first; i < samples.length && samples[i].t <= this.t1; i++) {
            const p = samples[i];
            if (p.v === null || p.end < this.t0) continue;
            q.visibleSample = p;
            const y = fy(p.v);
            if (p.t >= this.t0) { g.beginPath(); g.arc(this.x(p.t), y, 3, 0, 7); g.fill(); }
            g.beginPath();
            g.moveTo(this.x(Math.max(p.t, this.t0)), y);
            g.lineTo(this.x(Math.min(p.end, this.t1)), y);
            g.stroke();
        }
        g.restore();
    }

    _line(g, s, fy, color, step) {
        const [i0, i1] = drawSpan(s, this.t0, this.t1);
        if (i1 < i0) return;
        g.strokeStyle = color; g.lineWidth = 1.7; g.lineJoin = "round";
        g.beginPath();
        let pen = false;
        if (i1 - i0 > this.pw * 3) {
            // dense: one min/max bar per pixel column, joined
            let cx = null, lo = 0, hi = 0, last = 0;
            const flush = () => {
                if (cx === null) return;
                if (!pen) { g.moveTo(cx, fy(lo)); pen = true; } else g.lineTo(cx, fy(lo));
                g.lineTo(cx, fy(hi)); g.lineTo(cx, fy(last));
            };
            for (let i = i0; i <= i1; i++) {
                const v = s.v[i];
                if (Number.isNaN(v)) { flush(); cx = null; pen = false; continue; }
                const x = Math.round(this.x(s.t[i]));
                if (x !== cx) { flush(); cx = x; lo = hi = v; }
                if (v < lo) lo = v;
                if (v > hi) hi = v;
                last = v;
            }
            flush();
        } else {
            let py = 0;
            for (let i = i0; i <= i1; i++) {
                const v = s.v[i];
                if (Number.isNaN(v)) { pen = false; continue; }
                const x = this.x(s.t[i]), yy = fy(v);
                if (!pen) { g.moveTo(x, yy); pen = true; }
                else { if (step) g.lineTo(x, py); g.lineTo(x, yy); }
                py = yy;
            }
        }
        g.stroke();
    }

    _digital(g, r, col) {
        let y = r.y;
        for (const q of r.pane.signals) {
            const s = this.ds.series.get(q.name);
            if (!s) { y += DROW; continue; }
            const at = this.hover ?? this.marker, v = at === null ? null : s.at(at);
            this._label(g, (s.meta.request ? s.meta.request + " · " : "") + labelOf(s), y + DROW / 2, col, col.text);
            g.fillStyle = col.panel; g.fillRect(this.gutter, y + 2, this.pw, DROW - 4);
            g.save(); g.beginPath(); g.rect(this.gutter, y, this.pw, DROW); g.clip();
            const i0 = Math.max(0, s.index(this.t0)), i1 = Math.min(s.t.length - 1, s.index(this.t1) + 1);
            for (let i = i0; i < i1; i++) {
                const val = s.v[i];
                if (Number.isNaN(val) || val === 0 || Number.isNaN(s.v[i + 1])) continue;
                const x0 = this.x(s.t[i]), x1 = this.x(s.t[i + 1]);
                g.globalAlpha = s.meta.states ? 0.35 + 0.65 * val / (s.meta.states.length - 1) : 1;
                g.fillStyle = q.color; g.fillRect(x0, y + 3, Math.max(1, x1 - x0), DROW - 6);
                g.globalAlpha = 1;
                if (s.meta.states && x1 - x0 > 60) { g.fillStyle = "#fff"; g.textAlign = "left"; g.fillText(s.meta.states[val] || val, Math.max(x0, this.gutter) + 4, y + DROW / 2); }
            }
            g.restore();
            if (v !== null) { g.textAlign = "right"; g.fillStyle = col.dim; g.fillText(fmt(v, s.meta).replace(/^\d · /, ""), this.gutter + this.pw - 4, y + DROW / 2); }
            y += DROW;
        }
    }

    // ---- pointer input ----

    _hit(x, y) {
        const r = this.rows.find(q => y >= q.y && y < q.y + q.h);
        if (!r || r.kind !== "lane" || x < this.gutter) return null;
        let best = null, bd = 6;
        for (const it of r.lane.items) {
            const x0 = this.x(it.t0), x1 = Math.max(this.x(it.t1), x0 + 2);
            const d = x < x0 ? x0 - x : x > x1 ? x - x1 : 0;
            if (d < bd || (d === 0 && best && it.t1 - it.t0 < best.t1 - best.t0)) { bd = d; best = it; }
        }
        return best ? { item: best, lane: r.lane } : null;
    }

    _bind() {
        const c = this.canvas;
        const pos = e => { const b = c.getBoundingClientRect(); return [e.clientX - b.left, e.clientY - b.top]; };
        const clearHover = () => {
            this.hover = null; this.tip.hidden = true; this.draw(); this.cb.onHover?.(null);
        };
        const pick = (x, y, finger = false) => {
            const hit = this._hit(x, y);
            // A long lane can start well outside a zoomed window. Pin the
            // touched instant inside it, snapping to point events as usual.
            const time = this.tAt(x);
            const inside = finger && hit && time >= hit.item.t0 && time <= hit.item.t1;
            this.cb.onClick?.(hit && !inside ? hit.item.t0 : time, hit);
        };
        let drag = null, lastTouch = false;
        const phone = phoneLayout();
        const fingers = new Map();
        const touch = e => e.pointerType === "touch" && (phone.matches || fingers.size > 0);
        let gesture = null;
        const pinch = () => {
            const [a, b] = fingers.values();
            const mid = (a.clientX + b.clientX) / 2 - c.getBoundingClientRect().left;
            return { x: Math.max(this.gutter, Math.min(mid, this.gutter + this.pw)),
                     distance: Math.max(8, Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY)) };
        };
        // Rebase whenever a finger joins or leaves. A remaining finger can pan but never tap.
        const begin = tap => {
            if (fingers.size === 1) {
                const [p] = fingers.values();
                gesture = { x: p.clientX, y: p.clientY, top: this.host.scrollTop, t0: this.t0, t1: this.t1, tap };
            } else if (fingers.size === 2) {
                const { x, distance } = pinch();
                gesture = { anchor: this.tAt(x), distance, span: this.t1 - this.t0 };
            } else gesture = null;
        };
        const move = e => {
            if (!fingers.has(e.pointerId)) return;
            fingers.set(e.pointerId, e);
            if (!gesture || !this.ds) return;
            if (fingers.size === 2) {
                const { x, distance } = pinch();
                const span = Math.max(MIN_SPAN, gesture.span * gesture.distance / distance);
                const start = gesture.anchor - (x - this.gutter) / this.pw * span;
                this.setView(start, start + span);
                return;
            }
            // Use client coordinates: scrolling the tall canvas changes its bounding rect.
            const dx = e.clientX - gesture.x, dy = e.clientY - gesture.y;
            if (!gesture.axis) {
                if (Math.hypot(dx, dy) < TOUCH_SLOP) return;
                gesture.axis = Math.abs(dx) > Math.abs(dy) ? "time" : "scroll";
            }
            if (gesture.axis === "scroll") this.host.scrollTop = gesture.top - dy;
            else {
                const dt = dx / this.pw * (gesture.t1 - gesture.t0);
                this.setView(gesture.t0 - dt, gesture.t1 - dt);
            }
        };
        const end = e => {
            if (!fingers.delete(e.pointerId)) return;
            const tap = e.type === "pointerup" && gesture?.tap && !gesture.axis &&
                Math.hypot(e.clientX - gesture.x, e.clientY - gesture.y) < TOUCH_SLOP;
            begin(false);
            if (!tap || !this.ds) return;
            const [x, y] = pos(e);
            if (x >= this.gutter && x <= this.gutter + this.pw) pick(x, y, true);
        };
        c.addEventListener("wheel", e => {
            if (!this.ds) return;
            e.preventDefault();
            const [x] = pos(e), span = this.t1 - this.t0;
            if (e.shiftKey || Math.abs(e.deltaX) > Math.abs(e.deltaY)) {
                const d = (e.deltaX || e.deltaY) / this.pw * span;
                this.setView(this.t0 + d, this.t1 + d);
            } else {
                const k = Math.exp(e.deltaY * 0.0015), t = this.tAt(Math.max(this.gutter, x));
                this.setView(t - (t - this.t0) * k, t + (this.t1 - t) * k);
            }
        }, { passive: false });
        c.addEventListener("pointerdown", e => {
            lastTouch = touch(e);
            if (lastTouch) {
                if (!this.ds || !this.pw) return;
                drag = null; this.sel = null;
                clearHover();
                c.setPointerCapture(e.pointerId);
                fingers.set(e.pointerId, e);
                begin(fingers.size === 1);
                return;
            }
            const [x, y] = pos(e);
            if (x < this.gutter) return;
            drag = { x, y, t0: this.t0, t1: this.t1, zoom: e.shiftKey || e.button === 2, moved: false };
            c.setPointerCapture(e.pointerId);
        });
        c.addEventListener("pointermove", e => {
            if (touch(e)) return move(e);
            const [x, y] = pos(e);
            if (drag) {
                if (Math.abs(x - drag.x) > 4) drag.moved = true;
                if (!drag.moved) return;
                if (drag.zoom) { this.sel = { x0: drag.x, x1: Math.max(this.gutter, x) }; this.draw(); }
                else { const d = (drag.x - x) / this.pw * (drag.t1 - drag.t0); this.setView(drag.t0 + d, drag.t1 + d); }
                return;
            }
            if (x < this.gutter || !this.ds) return clearHover();
            this.hover = this.tAt(x);
            const hit = this._hit(x, y);
            if (hit) {
                const it = hit.item;
                this.tip.textContent = "";
                const b = document.createElement("b"); b.textContent = hit.lane.label;
                const tm = document.createElement("span"); tm.className = "dim";
                tm.textContent = " " + clock(it.t0) + (it.t1 > it.t0 ? " – " + clock(it.t1) : "");
                const tx = document.createElement("div"); tx.textContent = it.text;
                this.tip.append(b, tm, tx);
                this.tip.hidden = false;
                const w = this.host.clientWidth;
                this.tip.style.left = Math.max(4, Math.min(x + 14, w - this.tip.offsetWidth - 8)) + "px";
                this.tip.style.top = (y + 16 - this.host.scrollTop + this.host.scrollTop) + "px";
            } else this.tip.hidden = true;
            c.style.cursor = hit ? "pointer" : "crosshair";
            this.draw();
            this.cb.onHover?.(this.hover);
        });
        c.addEventListener("pointerup", e => {
            if (touch(e)) return end(e);
            if (!drag) return;
            const [x, y] = pos(e);
            const d = drag; drag = null;
            if (d.moved && d.zoom && this.sel) {
                const a = this.tAt(Math.min(this.sel.x0, this.sel.x1)), b = this.tAt(Math.max(this.sel.x0, this.sel.x1));
                this.sel = null;
                if (b - a > 500) this.setView(a, b); else this.draw();
                return;
            }
            this.sel = null;
            if (d.moved) return;
            pick(x, y);
        });
        c.addEventListener("dblclick", e => {
            if (lastTouch) return;
            const [x, y] = pos(e);
            const hit = this._hit(x, y);
            if (hit && hit.item.t1 > hit.item.t0) { const p = (hit.item.t1 - hit.item.t0) * 0.08 + 2000; this.setView(hit.item.t0 - p, hit.item.t1 + p); }
            else this.cb.onFit?.();
        });
        c.addEventListener("lostpointercapture", end);
        c.addEventListener("pointercancel", e => {
            if (touch(e)) return end(e);
            drag = null; this.sel = null; clearHover();
        });
        c.addEventListener("pointerleave", () => { if (!drag) clearHover(); });
        c.addEventListener("contextmenu", e => e.preventDefault());
    }
}

export { isDigital, GUTTER };
