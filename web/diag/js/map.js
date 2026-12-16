// The GPS track of the view, when the logs carry one (Companion's gps-NNN.csv,
// docs/design/gps-track.md). Drawn from the rows alone: no map tiles, so no coordinate leaves
// the browser. The cursor's place is the dot; the track's colour is the speed.

import { clock } from "./chart.js";

export class TrackMap {
    constructor(host, cb) {
        this.host = host; this.cb = cb; this.track = []; this.t0 = 0; this.t1 = 0; this.marker = null;
        this.empty = document.createElement("div"); this.empty.className = "empty";
        this.empty.innerHTML = "<b>GPS у цих логах немає.</b><br>Карта з'явиться сама, щойно в репозиторії логів будуть файли "
            + "<code>hu-XXXXXX/&lt;день&gt;/&lt;запуск&gt;/gps-NNN.csv</code> (Companion із записом GPS). "
            + "Трек буде на тій самій осі часу, що й графіки: курсор на графіку покаже місце на дорозі.";
        this.canvas = document.createElement("canvas");
        host.append(this.empty, this.canvas);
        new ResizeObserver(() => this.draw()).observe(host);
        this.canvas.addEventListener("pointermove", e => this._pick(e, false));
        this.canvas.addEventListener("click", e => this._pick(e, true));
    }
    set(track, pins = []) { this.track = track; this.pins = pins; this.empty.hidden = track.length > 0; this.canvas.hidden = !track.length; this.draw(); }
    setView(t0, t1) { this.t0 = t0; this.t1 = t1; this.draw(); }
    setMarker(t) { this.marker = t; this.draw(); }

    _proj() {
        const pts = this.track.filter(p => p.t >= this.t0 && p.t <= this.t1);
        const use = pts.length >= 2 ? pts : this.track;
        let a = 90, b = -90, c = 180, d = -180;
        for (const p of use) { a = Math.min(a, p.lat); b = Math.max(b, p.lat); c = Math.min(c, p.lon); d = Math.max(d, p.lon); }
        const w = this.host.clientWidth, h = this.host.clientHeight, pad = 24;
        const kx = Math.cos((a + b) / 2 * Math.PI / 180);
        const sx = (d - c) * kx || 1e-5, sy = (b - a) || 1e-5;
        const k = Math.min((w - 2 * pad) / sx, (h - 2 * pad) / sy);
        const ox = (w - sx * k) / 2, oy = (h - sy * k) / 2;
        return { use, xy: p => [ox + (p.lon - c) * kx * k, h - oy - (p.lat - a) * k], metres: 111320 * sy / (h - 2 * oy || 1) };
    }

    draw() {
        if (!this.track.length || !this.host.clientWidth) return;
        const w = this.host.clientWidth, h = this.host.clientHeight, dpr = window.devicePixelRatio || 1;
        const c = this.canvas;
        c.width = w * dpr; c.height = h * dpr; c.style.width = w + "px"; c.style.height = h + "px";
        const g = c.getContext("2d");
        g.setTransform(dpr, 0, 0, dpr, 0, 0);
        const css = n => getComputedStyle(this.host).getPropertyValue(n).trim();
        g.fillStyle = css("--panel"); g.fillRect(0, 0, w, h);
        const pr = this._proj();
        this.pr = pr;
        g.lineWidth = 3; g.lineCap = "round";
        for (let i = 1; i < pr.use.length; i++) {
            const p = pr.use[i - 1], q = pr.use[i];
            if (q.t - p.t > 60000) continue;
            const [x0, y0] = pr.xy(p), [x1, y1] = pr.xy(q);
            const v = Math.min(1, (q.spd ?? 0) * 3.6 / 130);
            g.strokeStyle = `hsl(${210 - 210 * v} 80% 55%)`;
            g.beginPath(); g.moveTo(x0, y0); g.lineTo(x1, y1); g.stroke();
        }
        // where it happened: the misfires and the blinking MIL, at the fix nearest in time
        for (const pin of this.pins || []) {
            const p = this.at(pin.t0);
            if (!p || (pr.use.length && (p.t < pr.use[0].t || p.t > pr.use[pr.use.length - 1].t))) continue;
            const [x, y] = pr.xy(p);
            g.fillStyle = pin.color; g.strokeStyle = css("--panel"); g.lineWidth = 1.5;
            g.beginPath(); g.arc(x, y, 5, 0, 7); g.fill(); g.stroke();
        }
        if (this.marker !== null) {
            const p = this.at(this.marker);
            if (p) {
                const [x, y] = pr.xy(p);
                g.fillStyle = css("--accent"); g.strokeStyle = "#fff"; g.lineWidth = 2;
                g.beginPath(); g.arc(x, y, 6, 0, 7); g.fill(); g.stroke();
                g.fillStyle = css("--text"); g.font = "12px ui-monospace, Consolas, monospace";
                g.fillText(`${clock(p.t)}  ${p.lat.toFixed(5)}, ${p.lon.toFixed(5)}` + (p.spd !== null ? `  ${(p.spd * 3.6).toFixed(0)} km/h` : ""), 10, 16);
            }
        }
        // scale bar
        const m = pr.metres * 100, r = [10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000, 50000].find(x => x >= m) || 100000;
        const bw = r / pr.metres;
        g.strokeStyle = css("--dim"); g.lineWidth = 2; g.beginPath(); g.moveTo(10, h - 12); g.lineTo(10 + bw, h - 12); g.stroke();
        g.fillStyle = css("--dim"); g.font = "11px ui-monospace, Consolas, monospace";
        g.fillText(r >= 1000 ? r / 1000 + " km" : r + " m", 14 + bw, h - 9);
    }

    /** The fix nearest in time to t, within 30 s. */
    at(t) {
        const a = this.track;
        let lo = 0, hi = a.length - 1;
        while (lo < hi) { const m = (lo + hi) >> 1; if (a[m].t < t) lo = m + 1; else hi = m; }
        const c = [a[lo - 1], a[lo]].filter(Boolean).sort((p, q) => Math.abs(p.t - t) - Math.abs(q.t - t))[0];
        return c && Math.abs(c.t - t) <= 30000 ? c : null;
    }

    _pick(e, click) {
        if (!this.pr) return;
        const b = this.canvas.getBoundingClientRect(), x = e.clientX - b.left, y = e.clientY - b.top;
        let best = null, bd = 20 * 20;
        for (const p of this.pr.use) { const [px, py] = this.pr.xy(p); const d = (px - x) ** 2 + (py - y) ** 2; if (d < bd) { bd = d; best = p; } }
        this.canvas.style.cursor = best ? "pointer" : "default";
        if (best && click) this.cb.onPick?.(best.t);
    }
}
