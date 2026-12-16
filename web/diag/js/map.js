// The GPS track of the view, when the logs carry one (Companion's gps-NNN.csv,
// docs/design/gps-track.md), over OpenStreetMap's standard tiles (owner, 2026-12-16, form #422).
// The cursor's place is the dot; the track's colour is the speed; the pins are what happened.
//
// The tiles follow https://operations.osmfoundation.org/policies/tiles/: the exact URL, only
// the tiles of the map on screen (no look-ahead, no cache bypass: the browser's own cache
// keeps them), a Referer that names this page's origin only, the attribution always on the map.
// What OSM learns: which tiles were asked, so roughly where the drive was. «Без підкладки»
// asks for nothing.

import { clock } from "./chart.js";

export const TILE_URL = "https://tile.openstreetmap.org/{z}/{x}/{y}.png";
const TILE = 256, Z_MAX = 19, TILES_MAX = 96, KEPT_MAX = 400, KEY = "mo-diag-map";

/** Web Mercator, the world as 0..1 both ways. */
export const mercX = lon => (lon + 180) / 360;
export const mercY = lat => { const s = Math.sin(lat * Math.PI / 180); return 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI); };

/**
 * The view that holds the bounds [x0, x1] x [y0, y1] (mercator 0..1) in w x h with a margin:
 * {z: the tile zoom, scale: a tile's size on screen / 256 (0.5..1], px: screen px per world unit, cx, cy}.
 */
export function fit(x0, x1, y0, y1, w, h, pad = 28) {
    const dx = Math.max(x1 - x0, 1e-7), dy = Math.max(y1 - y0, 1e-7);
    const zf = Math.min(Z_MAX, Math.log2(Math.min(Math.max(50, w - 2 * pad) / dx, Math.max(50, h - 2 * pad) / dy) / TILE));
    const z = Math.max(0, Math.min(Z_MAX, Math.ceil(zf)));
    return { z, scale: 2 ** (zf - z), px: TILE * 2 ** zf, cx: (x0 + x1) / 2, cy: (y0 + y1) / 2 };
}

/** The tiles a view covers: [{z, x, y, sx, sy, size}] (screen place and size), none past the world's edge. */
export function tilesOf(v, w, h) {
    const n = 2 ** v.z, size = TILE * v.scale;
    const left = v.cx * n - w / 2 / size, top = v.cy * n - h / 2 / size;
    const out = [];
    for (let ty = Math.floor(top); ty * size < (top * size) + h; ty++) {
        if (ty < 0 || ty >= n) continue;
        for (let tx = Math.floor(left); tx * size < (left * size) + w; tx++) {
            if (tx < 0 || tx >= n) continue;
            out.push({ z: v.z, x: tx, y: ty, sx: (tx - left) * size, sy: (ty - top) * size, size });
        }
    }
    return out;
}

export class TrackMap {
    constructor(host, cb) {
        this.host = host; this.cb = cb; this.track = []; this.pins = []; this.t0 = 0; this.t1 = 0; this.marker = null;
        this.kept = new Map();
        let saved = null;
        try { saved = localStorage.getItem(KEY); } catch (e) { /* no storage: the default */ }
        this.tiles = saved !== "none";
        this.empty = document.createElement("div"); this.empty.className = "empty";
        this.empty.innerHTML = "<b>GPS у цих логах немає.</b><br>Карта з'явиться сама, щойно в репозиторії логів будуть файли "
            + "<code>hu-XXXXXX/&lt;день&gt;/&lt;запуск&gt;/gps-NNN.csv</code> (Companion із записом GPS). "
            + "Трек буде на тій самій осі часу, що й графіки: курсор на графіку покаже місце на дорозі.";
        this.canvas = document.createElement("canvas");
        this.pick = document.createElement("select"); this.pick.className = "mappick"; this.pick.title = "Підкладка карти";
        this.pick.append(new Option("OpenStreetMap", "osm"), new Option("Без підкладки", "none"));
        this.pick.value = this.tiles ? "osm" : "none";
        this.pick.onchange = () => {
            this.tiles = this.pick.value === "osm";
            try { localStorage.setItem(KEY, this.pick.value); } catch (e) { /* not kept */ }
            this.draw();
        };
        // always on the map while its tiles are: never under a toggle or another element
        this.credit = document.createElement("div"); this.credit.className = "mapcredit";
        const a = document.createElement("a");
        a.href = "https://www.openstreetmap.org/copyright"; a.target = "_blank"; a.rel = "noopener"; a.textContent = "OpenStreetMap";
        const fix = document.createElement("a");
        fix.href = "https://www.openstreetmap.org/fixthemap"; fix.target = "_blank"; fix.rel = "noopener"; fix.textContent = "помилка на карті?";
        this.credit.append("© ", a, " contributors · ", fix);
        host.append(this.empty, this.canvas, this.pick, this.credit);
        new ResizeObserver(() => this.draw()).observe(host);
        this.canvas.addEventListener("pointermove", e => this._pick(e, false));
        this.canvas.addEventListener("click", e => this._pick(e, true));
    }
    set(track, pins = []) { this.track = track; this.pins = pins; this.draw(); }
    setView(t0, t1) { this.t0 = t0; this.t1 = t1; this.draw(); }
    setMarker(t) { this.marker = t; this.draw(); }

    _proj(w, h) {
        const pts = this.track.filter(p => p.t >= this.t0 && p.t <= this.t1);
        const use = pts.length >= 2 ? pts : this.track;
        let x0 = 1, x1 = 0, y0 = 1, y1 = 0;
        for (const p of use) { const x = mercX(p.lon), y = mercY(p.lat); x0 = Math.min(x0, x); x1 = Math.max(x1, x); y0 = Math.min(y0, y); y1 = Math.max(y1, y); }
        const v = fit(x0, x1, y0, y1, w, h);
        const lat = use.length ? use[0].lat : 0;
        return { use, v, xy: p => [(mercX(p.lon) - v.cx) * v.px + w / 2, (mercY(p.lat) - v.cy) * v.px + h / 2],
                 metres: 40075017 * Math.cos(lat * Math.PI / 180) / v.px };       // metres per screen px
    }

    _tile(t) {
        const key = `${t.z}/${t.x}/${t.y}`;
        let img = this.kept.get(key);
        if (!img) {
            img = new Image();
            img.referrerPolicy = "strict-origin-when-cross-origin";              // the page's origin, never its address
            img.decoding = "async";
            img.onload = () => this.draw();
            img.src = TILE_URL.replace("{z}", t.z).replace("{x}", t.x).replace("{y}", t.y);
            this.kept.set(key, img);
            if (this.kept.size > KEPT_MAX) this.kept.delete(this.kept.keys().next().value);
        }
        return img.complete && img.naturalWidth ? img : null;
    }

    draw() {
        const has = this.track.length > 0, on = has && this.tiles;
        this.empty.hidden = has; this.canvas.hidden = !has; this.pick.hidden = !has; this.credit.hidden = !on;
        if (!has || !this.host.clientWidth || !this.host.clientHeight) return;
        if (this._raf) return;
        this._raf = requestAnimationFrame(() => { this._raf = 0; this._draw(); });
    }

    _draw() {
        const w = this.host.clientWidth, h = this.host.clientHeight, dpr = window.devicePixelRatio || 1;
        if (!w || !h || !this.track.length) return;
        const c = this.canvas;
        c.width = w * dpr; c.height = h * dpr; c.style.width = w + "px"; c.style.height = h + "px";
        const g = c.getContext("2d");
        g.setTransform(dpr, 0, 0, dpr, 0, 0);
        const css = n => getComputedStyle(this.host).getPropertyValue(n).trim();
        g.fillStyle = css("--panel"); g.fillRect(0, 0, w, h);
        const pr = this._proj(w, h);
        this.pr = pr;
        if (this.tiles) {
            const list = tilesOf(pr.v, w, h);
            if (list.length <= TILES_MAX) for (const t of list) {
                const img = this._tile(t);
                if (img) g.drawImage(img, Math.floor(t.sx), Math.floor(t.sy), Math.ceil(t.size) + 1, Math.ceil(t.size) + 1);
            }
        }
        g.lineCap = "round"; g.lineJoin = "round";
        const seg = (width, color) => {
            g.lineWidth = width;
            for (let i = 1; i < pr.use.length; i++) {
                const p = pr.use[i - 1], q = pr.use[i];
                if (q.t - p.t > 60000) continue;
                const [x0, y0] = pr.xy(p), [x1, y1] = pr.xy(q);
                g.strokeStyle = color || `hsl(${210 - 210 * Math.min(1, (q.spd ?? 0) * 3.6 / 130)} 90% 45%)`;
                g.beginPath(); g.moveTo(x0, y0); g.lineTo(x1, y1); g.stroke();
            }
        };
        seg(6.5, "#10151bcc");                                                   // an edge, so the track reads on any tile
        seg(3.5, null);
        // where it happened: the misfires and the blinking MIL, at the fix nearest in time
        for (const pin of this.pins) {
            const p = this.at(pin.t0);
            if (!p || (pr.use.length && (p.t < pr.use[0].t || p.t > pr.use[pr.use.length - 1].t))) continue;
            const [x, y] = pr.xy(p);
            g.fillStyle = pin.color; g.strokeStyle = "#fff"; g.lineWidth = 1.5;
            g.beginPath(); g.arc(x, y, 5, 0, 7); g.fill(); g.stroke();
        }
        g.font = "12px ui-monospace, Consolas, monospace"; g.textBaseline = "middle"; g.textAlign = "left";
        const label = (text, x, y) => {
            const tw = g.measureText(text).width;
            g.fillStyle = css("--panel") + "e6"; g.fillRect(x - 5, y - 10, tw + 10, 20);
            g.fillStyle = css("--text"); g.fillText(text, x, y);
        };
        if (this.marker !== null) {
            const p = this.at(this.marker);
            if (p) {
                const [x, y] = pr.xy(p);
                g.fillStyle = css("--accent"); g.strokeStyle = "#fff"; g.lineWidth = 2;
                g.beginPath(); g.arc(x, y, 7, 0, 7); g.fill(); g.stroke();
                label(`${clock(p.t)}  ${p.lat.toFixed(5)}, ${p.lon.toFixed(5)}` + (p.spd !== null ? `  ${(p.spd * 3.6).toFixed(0)} km/h` : ""), 12, 18);
            }
        }
        // scale bar
        const m = pr.metres * 100, r = [10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000, 50000].find(x => x >= m) || 100000;
        const bw = r / pr.metres, txt = r >= 1000 ? r / 1000 + " km" : r + " m";
        g.fillStyle = css("--panel") + "e6"; g.fillRect(6, h - 26, bw + g.measureText(txt).width + 26, 20);
        g.fillStyle = css("--text"); g.fillText(txt, 20 + bw, h - 16);
        g.strokeStyle = css("--text"); g.lineWidth = 2; g.beginPath(); g.moveTo(12, h - 12); g.lineTo(12 + bw, h - 12); g.stroke();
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
