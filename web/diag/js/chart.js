// The timeline: a time axis, the event lanes and the chart panes on one canvas, one shared
// view [t0, t1], a hover line and a pinned cursor. No library: the data is change points
// (decode.js Series), drawn as they are, thinned to a min/max per pixel column when dense.

const GUTTER = 168, RIGHT = 14, AXIS = 26, LANE = 18, DROW = 18, PANE_MIN = 96, PANE_GAP = 8;
const STEPS = [1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400].map(s => s * 1000);
const p2 = n => String(n).padStart(2, "0");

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
    let lo = Infinity, hi = -Infinity;
    const i0 = Math.max(0, s.index(a)), i1 = Math.min(s.t.length - 1, s.index(b));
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

export class Timeline {
    constructor(host, cb = {}) {
        this.host = host; this.cb = cb;
        this.canvas = document.createElement("canvas");
        this.tip = document.createElement("div");
        this.tip.className = "tip"; this.tip.hidden = true;
        host.append(this.canvas, this.tip);
        this.ds = null; this.panes = []; this.t0 = 0; this.t1 = 1; this.hover = null; this.marker = null;
        this.hidden = new Set(); this.sel = null; this.rows = [];
        new ResizeObserver(() => this.draw()).observe(host);
        this._bind();
    }
    setData(ds) { this.ds = ds; this.draw(); }
    /** panes: [{kind: "analog"|"overlay"|"digital", signals: [{name, color}]}] */
    setPanes(panes) { this.panes = panes; this.draw(); }
    setView(t0, t1, quiet = false) {
        if (!this.ds) return;
        const lo = this.ds.t0, hi = this.ds.t1, pad = Math.max(1000, (hi - lo) * 0.02);
        let span = Math.max(2000, Math.min(t1 - t0, hi - lo + 2 * pad));
        if (t0 < lo - pad) t0 = lo - pad;
        if (t0 + span > hi + pad) t0 = Math.max(lo - pad, hi + pad - span);
        this.t0 = t0; this.t1 = t0 + span;
        this.draw();
        if (!quiet) this.cb.onView?.(this.t0, this.t1);
    }
    setMarker(t) { this.marker = t; this.draw(); }
    x(t) { return GUTTER + (t - this.t0) / (this.t1 - this.t0) * this.pw; }
    tAt(x) { return this.t0 + (x - GUTTER) / this.pw * (this.t1 - this.t0); }

    _css(name) { return getComputedStyle(this.host).getPropertyValue(name).trim(); }

    draw() {
        if (this._raf) return;
        this._raf = requestAnimationFrame(() => { this._raf = 0; this._draw(); });
    }

    _layout() {
        const lanes = (this.ds?.lanes || []).filter(l => !this.hidden.has(l.id));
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
            } else { rows.push({ kind: "pane", pane: p, y, h: ph }); y += ph + PANE_GAP; }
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
        this.pw = w - GUTTER - RIGHT;
        const g = c.getContext("2d");
        g.setTransform(dpr, 0, 0, dpr, 0, 0);
        const col = { bg: this._css("--bg"), panel: this._css("--panel"), grid: this._css("--grid"), text: this._css("--text"),
                      dim: this._css("--dim"), accent: this._css("--accent") };
        this.col = col;
        g.fillStyle = col.bg; g.fillRect(0, 0, w, h);
        g.font = "11px ui-monospace, SFMono-Regular, Consolas, monospace";
        g.textBaseline = "middle";

        // time axis
        const span = this.t1 - this.t0;
        const step = STEPS.find(s => span / s <= this.pw / 90) || STEPS[STEPS.length - 1];
        const tz = new Date(this.t0).getTimezoneOffset() * 60000;
        const ticks = [];
        for (let t = Math.ceil((this.t0 - tz) / step) * step + tz; t <= this.t1; t += step) ticks.push(t);
        g.fillStyle = col.dim; g.textAlign = "left";
        g.fillText(day(this.t0 + span / 2), 10, AXIS / 2);
        g.textAlign = "center";
        for (const t of ticks) g.fillText(step >= 60000 ? clock(t).slice(0, 5) : clock(t), this.x(t), AXIS / 2);
        const grid = (y, hh) => {
            g.strokeStyle = col.grid; g.lineWidth = 1; g.beginPath();
            for (const t of ticks) { const x = Math.round(this.x(t)) + 0.5; g.moveTo(x, y); g.lineTo(x, y + hh); }
            g.stroke();
        };

        for (const r of this.rows) {
            g.save();
            if (r.kind === "lane") this._lane(g, r, col);
            else if (r.kind === "digital") { grid(r.y, r.h); this._digital(g, r, col); }
            else { g.fillStyle = col.panel; g.fillRect(GUTTER, r.y, this.pw, r.h); grid(r.y, r.h); this._pane(g, r, col); }
            g.restore();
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
            const bx = Math.max(GUTTER, Math.min(x - tw / 2, w - RIGHT - tw));
            g.fillStyle = col.accent; g.fillRect(bx, 4, tw, 18);
            g.fillStyle = "#fff"; g.textAlign = "center"; g.fillText(s, bx + tw / 2, 13);
        }
    }

    _label(g, text, y, col, color) {
        g.textAlign = "left"; g.fillStyle = color || col.dim;
        let s = text;
        while (s.length > 3 && g.measureText(s).width > GUTTER - 22) s = s.slice(0, -2);
        g.fillText(s === text ? s : s + "…", 10, y);
    }

    _lane(g, r, col) {
        const y = r.y, mid = y + LANE / 2;
        this._label(g, r.lane.label, mid, col);
        g.strokeStyle = col.grid; g.beginPath(); g.moveTo(GUTTER, y + LANE - 0.5); g.lineTo(GUTTER + this.pw, y + LANE - 0.5); g.stroke();
        g.beginPath(); g.rect(GUTTER, y, this.pw, LANE); g.clip();
        for (const it of r.lane.items) {
            if (it.t1 < this.t0 || it.t0 > this.t1) continue;
            const x0 = this.x(it.t0), x1 = this.x(it.t1);
            g.fillStyle = it.color;
            if (it.t1 > it.t0) g.fillRect(x0, y + 3, Math.max(2, x1 - x0), LANE - 7);
            else { g.beginPath(); g.moveTo(x0, y + 2); g.lineTo(x0 + 4.5, mid); g.lineTo(x0, y + LANE - 3); g.lineTo(x0 - 4.5, mid); g.closePath(); g.fill(); }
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
            for (const q of list) { const m = this._range(q.s, this.t0, this.t1); if (m) { lo = Math.min(lo, m[0]); hi = Math.max(hi, m[1]); } }
            if (lo <= hi) shared = nice(lo, hi, Math.max(2, Math.floor(h / 40)));
        }
        g.textAlign = "right"; g.fillStyle = col.dim;
        if (shared) {
            for (let v = shared.lo; v <= shared.hi + 1e-9; v += shared.step) {
                const yy = y + h - (v - shared.lo) / (shared.hi - shared.lo) * h;
                g.fillStyle = col.dim; g.fillText(+v.toFixed(6) + "", GUTTER - 6, Math.max(y + 6, Math.min(y + h - 6, yy)));
                g.strokeStyle = col.grid; g.beginPath(); g.moveTo(GUTTER, Math.round(yy) + 0.5); g.lineTo(GUTTER + this.pw, Math.round(yy) + 0.5); g.stroke();
            }
        } else if (overlay) {
            for (const k of [0, 0.5, 1]) {
                const yy = Math.round(y + h - k * h) + 0.5;
                g.strokeStyle = col.grid; g.beginPath(); g.moveTo(GUTTER, yy); g.lineTo(GUTTER + this.pw, yy); g.stroke();
            }
            g.fillText("у своєму", GUTTER - 6, y + 10); g.fillText("діапазоні", GUTTER - 6, y + 23);
        }
        g.save();
        g.beginPath(); g.rect(GUTTER, y, this.pw, h); g.clip();
        for (const q of list) {
            let sc = shared;
            if (overlay) { const m = this._range(q.s, this.t0, this.t1); sc = m ? { lo: m[0], hi: m[1] > m[0] ? m[1] : m[0] + 1 } : null; q.range = m; }
            if (!sc) continue;
            const pad = overlay ? 6 : 0;
            const fy = v => y + h - pad - (v - sc.lo) / (sc.hi - sc.lo) * (h - 2 * pad);
            this._line(g, q.s, fy, q.color, isStep(q.s.meta));
        }
        g.restore();
        // legend: names, units and the value at the cursor
        const at = this.hover ?? this.marker;
        let ly = y + 11;
        g.textAlign = "left";
        for (const q of list) {
            const u = unitOf(q.s.meta), v = at === null ? null : q.s.at(at);
            const txt = (q.s.meta.label || q.name) + (v === null ? "" : "  " + fmt(v, q.s.meta) + (u ? " " + u : ""))
                + (overlay && q.range ? `   [${fmt(q.range[0], q.s.meta)} … ${fmt(q.range[1], q.s.meta)}${u ? " " + u : ""}]` : (v === null && u ? ", " + u : ""));
            const tw = g.measureText(txt).width;
            g.fillStyle = col.panel + "d8"; g.fillRect(GUTTER + 6, ly - 7, tw + 20, 14);
            g.fillStyle = q.color; g.fillRect(GUTTER + 9, ly - 1.5, 10, 3);
            g.fillStyle = col.text; g.fillText(txt, GUTTER + 23, ly);
            ly += 15;
        }
        // dots at the cursor
        if (at !== null && at >= this.t0 && at <= this.t1) {
            for (const q of list) {
                const v = q.s.at(at);
                if (v === null) continue;
                const sc = overlay ? (q.range ? { lo: q.range[0], hi: q.range[1] > q.range[0] ? q.range[1] : q.range[0] + 1 } : null) : shared;
                if (!sc) continue;
                const pad = overlay ? 6 : 0;
                const yy = y + h - pad - (this._interp(q.s, at, v) - sc.lo) / (sc.hi - sc.lo) * (h - 2 * pad);
                g.fillStyle = q.color; g.beginPath(); g.arc(this.x(at), yy, 3, 0, 7); g.fill();
            }
        }
        this._label(g, pane.kind === "overlay" ? "Разом" : [...new Set(list.map(q => unitOf(q.s.meta) || "—"))].join(", "), y + h / 2, col);
    }

    // the drawn value at t: between two points of a smooth signal the line is straight
    _interp(s, t, held) {
        if (isStep(s.meta)) return held;
        const i = s.index(t);
        if (i < 0 || i >= s.t.length - 1 || Number.isNaN(s.v[i + 1]) || s.t[i + 1] === s.t[i]) return held;
        return s.v[i] + (s.v[i + 1] - s.v[i]) * (t - s.t[i]) / (s.t[i + 1] - s.t[i]);
    }

    _line(g, s, fy, color, step) {
        const [i0, i1] = drawSpan(s, this.t0, this.t1);
        if (i1 < i0) return;
        g.strokeStyle = color; g.lineWidth = 1.4; g.lineJoin = "round";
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
            this._label(g, s.meta.label || q.name, y + DROW / 2, col, col.text);
            g.fillStyle = col.panel; g.fillRect(GUTTER, y + 2, this.pw, DROW - 4);
            g.save(); g.beginPath(); g.rect(GUTTER, y, this.pw, DROW); g.clip();
            const i0 = Math.max(0, s.index(this.t0)), i1 = Math.min(s.t.length - 1, s.index(this.t1) + 1);
            for (let i = i0; i < i1; i++) {
                const val = s.v[i];
                if (Number.isNaN(val) || val === 0 || Number.isNaN(s.v[i + 1])) continue;
                const x0 = this.x(s.t[i]), x1 = this.x(s.t[i + 1]);
                g.globalAlpha = s.meta.states ? 0.35 + 0.65 * val / (s.meta.states.length - 1) : 1;
                g.fillStyle = q.color; g.fillRect(x0, y + 3, Math.max(1, x1 - x0), DROW - 6);
                g.globalAlpha = 1;
                if (s.meta.states && x1 - x0 > 60) { g.fillStyle = "#fff"; g.textAlign = "left"; g.fillText(s.meta.states[val] || val, Math.max(x0, GUTTER) + 4, y + DROW / 2); }
            }
            g.restore();
            if (v !== null) { g.textAlign = "right"; g.fillStyle = col.dim; g.fillText(fmt(v, s.meta).replace(/^\d · /, ""), GUTTER + this.pw - 4, y + DROW / 2); }
            y += DROW;
        }
    }

    // ---- the mouse ----

    _hit(x, y) {
        const r = this.rows.find(q => y >= q.y && y < q.y + q.h);
        if (!r || r.kind !== "lane" || x < GUTTER) return null;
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
        let drag = null;
        c.addEventListener("wheel", e => {
            if (!this.ds) return;
            e.preventDefault();
            const [x] = pos(e), span = this.t1 - this.t0;
            if (e.shiftKey || Math.abs(e.deltaX) > Math.abs(e.deltaY)) {
                const d = (e.deltaX || e.deltaY) / this.pw * span;
                this.setView(this.t0 + d, this.t1 + d);
            } else {
                const k = Math.exp(e.deltaY * 0.0015), t = this.tAt(Math.max(GUTTER, x));
                this.setView(t - (t - this.t0) * k, t + (this.t1 - t) * k);
            }
        }, { passive: false });
        c.addEventListener("pointerdown", e => {
            const [x, y] = pos(e);
            if (x < GUTTER) return;
            drag = { x, y, t0: this.t0, t1: this.t1, zoom: e.shiftKey || e.button === 2, moved: false };
            c.setPointerCapture(e.pointerId);
        });
        c.addEventListener("pointermove", e => {
            const [x, y] = pos(e);
            if (drag) {
                if (Math.abs(x - drag.x) > 4) drag.moved = true;
                if (!drag.moved) return;
                if (drag.zoom) { this.sel = { x0: drag.x, x1: Math.max(GUTTER, x) }; this.draw(); }
                else { const d = (drag.x - x) / this.pw * (drag.t1 - drag.t0); this.setView(drag.t0 + d, drag.t1 + d); }
                return;
            }
            if (x < GUTTER || !this.ds) { this.hover = null; this.tip.hidden = true; this.draw(); this.cb.onHover?.(null); return; }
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
                this.tip.style.left = Math.min(x + 14, w - 380) + "px";
                this.tip.style.top = (y + 16 - this.host.scrollTop + this.host.scrollTop) + "px";
            } else this.tip.hidden = true;
            c.style.cursor = hit ? "pointer" : "crosshair";
            this.draw();
            this.cb.onHover?.(this.hover);
        });
        c.addEventListener("pointerup", e => {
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
            const hit = this._hit(x, y);
            this.cb.onClick?.(hit ? hit.item.t0 : this.tAt(x), hit);
        });
        c.addEventListener("dblclick", e => {
            const [x, y] = pos(e);
            const hit = this._hit(x, y);
            if (hit && hit.item.t1 > hit.item.t0) { const p = (hit.item.t1 - hit.item.t0) * 0.08 + 2000; this.setView(hit.item.t0 - p, hit.item.t1 + p); }
            else this.cb.onFit?.();
        });
        c.addEventListener("pointerleave", () => { if (drag) return; this.hover = null; this.tip.hidden = true; this.draw(); this.cb.onHover?.(null); });
        c.addEventListener("contextmenu", e => e.preventDefault());
    }
}

export { isDigital, GUTTER };
