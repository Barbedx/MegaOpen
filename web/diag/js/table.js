// The tables under the timeline: the pivot (one row a step of time, one column a signal) and the
// log lines. Both draw only the rows on screen.

import { clock, day, fmt, unitOf } from "./chart.js";
import { labelOf, origin, lastReading, displayValue } from "./signals.js";

const DESKTOP_ROW = 22;

/** A scrolling list of n fixed-height rows; render(i) gives the row's element. */
export class VirtualList {
    constructor(host, render, syncHead) {
        this.host = host; this.render = render; this.syncHead = syncHead; this.n = 0;
        this.rowHeight = DESKTOP_ROW;
        this.pad = document.createElement("div"); this.pad.className = "vpad";
        this.body = document.createElement("div"); this.body.className = "vbody";
        this.pad.append(this.body);
        host.append(this.pad);
        host.addEventListener("scroll", () => this.paint());
        new ResizeObserver(() => this.paint()).observe(host);
    }
    set(n) { this.n = n; this.paint(true); }
    show(i) { this.paint(true, i); }
    paint(force, target) {
        if (force) this.pending = target;
        const h = this.host.clientHeight;
        // A hidden tab has no scroll range. Defer both rendering and marker placement.
        if (!h || !this.host.clientWidth) { this.first = -1; return; }
        const row = parseFloat(getComputedStyle(this.host).getPropertyValue("--row-height")) || DESKTOP_ROW;
        const resized = row !== this.rowHeight;
        if (force || resized || this.first === -1) {
            const anchor = this.host.scrollTop / this.rowHeight;
            this.pad.style.height = this.n * row + "px";
            if (resized) this.host.scrollTop = anchor * row;
            this.rowHeight = row;
        }
        if (this.pending !== undefined) {
            const top = this.pending * row;
            if (top < this.host.scrollTop || top > this.host.scrollTop + h - 2 * row)
                this.host.scrollTop = Math.max(0, top - h / 2);
            this.pending = undefined;
        }
        this.syncHead?.(this.host.scrollLeft, row !== DESKTOP_ROW);
        const first = Math.max(0, Math.floor(this.host.scrollTop / row) - 5);
        const last = Math.min(this.n, first + Math.ceil(h / row) + 10);
        if (!force && !resized && first === this.first && last === this.last) return;
        this.first = first; this.last = last;
        this.body.style.transform = `translateY(${first * row}px)`;
        const frag = document.createDocumentFragment();
        for (let i = first; i < last; i++) frag.append(this.render(i));
        this.body.replaceChildren(frag);
    }
}

/**
 * The filter box: conditions joined by commas or "and", each `signal op number`
 * (op: > >= < <= = !=), e.g. `rpm > 3000, throttle < 5`. Returns {tests, errors}.
 */
export function parseFilter(text, series) {
    const tests = [], errors = [];
    for (const part of text.split(/,|&&|\band\b|\bі\b/).map(s => s.trim()).filter(Boolean)) {
        const m = /^([A-Za-z_][\w.]*)\s*(>=|<=|!=|=|==|>|<)\s*(-?\d+(?:[.,]\d+)?)$/.exec(part);
        if (!m) { errors.push(`не розумію «${part}»`); continue; }
        const s = series.get(m[1]);
        if (!s) { errors.push(`немає сигналу «${m[1]}»`); continue; }
        const x = +m[3].replace(",", "."), op = m[2];
        tests.push({ s, f: op === ">" ? v => v > x : op === ">=" ? v => v >= x : op === "<" ? v => v < x : op === "<=" ? v => v <= x
            : op === "!=" ? v => v !== x : v => v === x });
    }
    return { tests, errors };
}

/** The pivot's rows: the times in [t0, t1] every `step` that pass the tests (and, with changesOnly, where a column changed). */
export function pivotRows(t0, t1, step, cols, tests, changesOnly, cap = 400000) {
    const rows = [];
    const a = Math.ceil(t0 / step) * step;
    let prev = null;
    for (let t = a; t <= t1 && rows.length < cap; t += step) {
        let ok = true;
        for (const q of tests) { const v = q.s.at(t); if (v === null || !q.f(v)) { ok = false; break; } }
        if (!ok) { continue; }
        if (changesOnly) {
            const now = cols.map(s => s.at(t));
            const same = prev && now.every((v, i) => v === prev[i]);
            prev = now;
            if (same) continue;
        }
        rows.push(t);
    }
    return rows;
}

export function pivotCsv(rows, cols) {
    const q = s => /[",;\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
    const out = [["time", "unix_ms", ...cols.map(s => s.name + (unitOf(s.meta) ? " [" + unitOf(s.meta) + "]" : ""))].map(q).join(",")];
    for (const t of rows) out.push([day(t) + " " + clock(t, true), t, ...cols.map(s => { const v = s.at(t); return v === null ? "" : String(v); })].join(","));
    return out.join("\n") + "\n";
}

export class Pivot {
    constructor(host, cb) {
        this.cb = cb; this.rows = []; this.cols = []; this.marker = null;
        this.head = document.createElement("div"); this.head.className = "prow phead";
        this.scroll = document.createElement("div"); this.scroll.className = "vscroll";
        host.append(this.head, this.scroll);
        this.list = new VirtualList(this.scroll, i => this._row(i), (left, pinned) => {
            this.head.style.transform = `translateX(${-left}px)`;
            const time = this.head.firstElementChild;
            if (time) time.style.transform = pinned ? `translateX(${left}px)` : "";
        });
    }
    set(rows, cols) {
        this.rows = rows; this.cols = cols;
        this.head.replaceChildren(cell("Час", "ptime"), ...cols.map(s => {
            const c = cell(labelOf(s), "pcell");
            c.title = labelOf(s) + "\n" + s.name + (unitOf(s.meta) ? ", " + unitOf(s.meta) : "");
            const u = document.createElement("small"); u.textContent = [origin(s), unitOf(s.meta)].filter(Boolean).join(" · ");
            c.append(u);
            return c;
        }));
        const w = `calc(var(--time-width) + ${cols.length} * var(--value-width))`;
        this.head.style.width = this.list.pad.style.width = w;
        this.list.set(rows.length);
    }
    _row(i) {
        const t = this.rows[i], r = document.createElement("div");
        r.className = "prow" + (this.marker !== null && this._near(i) ? " cur" : "");
        r.append(cell(clock(t, this.rows.length > 1 && this.rows[1] - this.rows[0] < 1000), "ptime"));
        for (const s of this.cols) {
            const point = lastReading(s, t);
            const v = displayValue(s, t, point), c = cell(fmt(v, s.meta), "pcell");
            if (point) {
                c.append(cell("о " + clock(point.t), "measured-at"));
                c.title = "Останній вимір о " + clock(point.t, true);
            }
            if (v === null) c.classList.add("nil");
            else if (s.meta.bool && v) c.classList.add("on");
            r.append(c);
        }
        r.onclick = () => this.cb.onPick?.(t);
        return r;
    }
    _near(i) { return this._cur === i; }
    setMarker(t, scroll) {
        this.marker = t;
        this._cur = t === null ? -1 : lowerBound(this.rows, t);
        if (scroll && this._cur >= 0) this.list.show(this._cur); else this.list.paint(true);
    }
}

/** Index of the last element <= t (or 0). */
export function lowerBound(a, t, key = x => x) {
    let lo = 0, hi = a.length - 1, r = a.length ? 0 : -1;
    while (lo <= hi) { const m = (lo + hi) >> 1; if (key(a[m]) <= t) { r = m; lo = m + 1; } else hi = m - 1; }
    return r;
}

function cell(text, cls) { const c = document.createElement("div"); c.className = cls; c.textContent = text; return c; }

export class LogView {
    constructor(host, cb) {
        this.cb = cb; this.lines = []; this._cur = -1;
        this.scroll = document.createElement("div"); this.scroll.className = "vscroll";
        host.append(this.scroll);
        this.list = new VirtualList(this.scroll, i => this._row(i));
    }
    set(lines) { this.lines = lines; this.list.set(lines.length); }
    _row(i) {
        const l = this.lines[i], r = document.createElement("div");
        r.className = "lrow l" + l.lvl + (i === this._cur ? " cur" : "");
        r.append(cell(clock(l.t, true), "ltime"), cell(l.src === "hu" ? "апка" : l.src === "can" ? "CAN" : "плата", "lsrc"),
                 cell(l.src === "hu" ? "" : l.lvl, "llvl"), cell(l.tag && l.src !== "hu" ? "[" + l.tag + "]" : "", "ltag"), cell(l.text, "ltext"));
        r.title = l.text;
        r.onclick = () => this.cb.onPick?.(l.t, l);
        return r;
    }
    setMarker(t, scroll) {
        this._cur = t === null ? -1 : lowerBound(this.lines, t, l => l.t);
        if (scroll && this._cur >= 0) this.list.show(this._cur); else this.list.paint(true);
    }
}
