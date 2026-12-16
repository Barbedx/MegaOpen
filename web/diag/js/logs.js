// The text logs: the board's log ring (boot-NNNNN/log-*.txt), Companion's own log
// (hu-XXXXXX/<day>/<run>/log-NNN.txt) and its GPS rows (gps-NNN.csv, docs/design/gps-track.md).
// Formats, their repeats and gaps: docs/web-diag/LOG-AUDIT.md.

// 2.0: `<uptime ms> <level> [tag] text`; 1.x: `<s>.<ms> <level> [tag] text`, the oldest with no level
const BOARD = /^(\d+)(?:\.(\d{3}))? (?:([EWIDT]) )?\[([^\]]+)\] ?(.*)$/;
const TIME = /^(\d{4})-(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d) UTC/;
const KV = /([A-Za-z][A-Za-z0-9_.]*)=(-?\d+(?:\.\d+)?)(us|ms|kB|B|s)?(?![\dx:.A-Za-z])/g;
const APP_STAMP = /^(\d\d-\d\d \d\d:\d\d:\d\d) (.*)$/;
const HU = /^(\d{4})-(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})([+-])(\d\d)(\d\d) (.*)$/;

/** The tags whose lines are counters every 10 or 60 s: each `key=number` becomes a series. */
export const PERIODIC = new Set(["hb", "car", "can2", "can", "link", "panel", "key", "usbbus", "ui", "stall", "loop", "win", "hu", "media", "rings", "bb"]);

/**
 * One boot's log files (texts in file order). Returns lines [{up, lvl, tag, text}] without the
 * repeats a re-sent segment makes, the clock the board said ([time] ... UTC) as an offset
 * (wall ms = up + offset) or null, and the boot line's fields.
 */
export function parseBoardLog(texts) {
    const lines = [], seen = new Set();
    let offset = null, boot = null, loose = 0;
    for (const text of texts) {
        for (const raw of text.split("\n")) {
            const line = raw.replace(/\r$/, "");
            if (!line) continue;
            const m = BOARD.exec(line);
            if (!m) {                                    // a line with no uptime (the app's note, a torn line)
                loose++;
                lines.push({ up: lines.length ? lines[lines.length - 1].up : 0, lvl: "I", tag: "", text: line, loose: true });
                continue;
            }
            if (seen.has(line)) continue;
            seen.add(line);
            const e = { up: m[2] === undefined ? +m[1] : +m[1] * 1000 + +m[2], lvl: m[3] || "I", tag: m[4], text: m[5] };
            lines.push(e);
            if (e.tag === "time") {
                const t = TIME.exec(e.text);
                if (t) offset = Date.UTC(+t[1], +t[2] - 1, +t[3], +t[4], +t[5], +t[6]) - e.up;
            } else if (e.tag === "boot" && !boot && e.text.startsWith("build=")) {
                boot = {};
                for (const kv of e.text.matchAll(/([a-z]+)=(\S+)/g)) boot[kv[1]] = kv[2];
            }
        }
    }
    lines.sort((a, b) => a.up - b.up);
    return { lines, offset, boot, loose };
}

/** `key=number` pairs of a periodic line: [[key, value, unit]]. */
export function counters(text) {
    const out = [];
    for (const m of text.matchAll(KV)) out.push([m[1], +m[2], m[3] || ""]);
    return out;
}

/** The [drive] line's gear and ratio (the board's Derived, not in the CAN table). */
export function driveLine(text) {
    const g = /ratio (\d+) gear (\d+)/.exec(text);
    return g ? { ratio: +g[1], gear: +g[2] } : null;
}

/** What a line means for the lanes: {lane, kind, text} or null. Board and Companion lines alike. */
export function classify(tag, lvl, text) {
    let body = text;
    if (tag === "app") { const s = APP_STAMP.exec(text); if (s) body = s[2]; }
    const mis = /misfire: cylinder (\d)/.exec(body);
    if (mis) return { lane: "misfire", kind: "misfire", cyl: +mis[1], text: body };
    const codes = /poll: (\S+) codes (\d+): ?(.*)$/.exec(body);
    if (codes) return { lane: "dtc", kind: +codes[2] ? "dtc" : "dtc0", text: codes[1] + ": " + (codes[3] || "кодів немає") };
    if (/renscan: стирання/.test(body) || /<- 14 FF 00/.test(body)) return { lane: "dtc", kind: "clear", text: body };
    if (tag === "diag" && /^engine (flag|stop-frame \(flag|17 FF)/.test(body)) return { lane: "diag", kind: lvl === "W" ? "warn" : "info", text: body };
    if (tag === "diag" && /^engine \S+ -> /.test(body)) return { lane: "diag", kind: "state", text: body };
    if (tag === "rule") return /rule\(s\)/.test(body) ? null : { lane: "rule", kind: "rule", text: body };
    if (tag === "boot" && body.startsWith("build=")) return { lane: "log", kind: "boot", text: body };
    if (lvl === "E") return { lane: "log", kind: "err", text: "[" + tag + "] " + body };
    if (lvl === "W") return { lane: "log", kind: "warn", text: "[" + tag + "] " + body };
    return null;
}

const PARAM = /(?:^|[:\s])([a-z][a-z0-9_]*) ([0-9A-Fa-f]{4,6})(?: \(all\))?(?: \d+\/\d+)?: (.+)$/;

/**
 * Companion's parameter lines (diag/poll/ParamLog.kt, feat/misfire-rate): `<ecu> <request>[ (all)]
 * [ n/m]: name=value unit; name=value`, with `;`, `=` and `\` escaped by a backslash.
 * Returns {ecu, req, values: [[name, number, unit]]} (the values that are numbers) or null.
 */
export function paramLine(text) {
    const m = PARAM.exec(text);
    if (!m || !m[3].includes("=")) return null;
    const values = [];
    let part = "", parts = [];
    for (let i = 0; i < m[3].length; i++) {
        const c = m[3][i];
        if (c === "\\" && i + 1 < m[3].length) { part += c + m[3][++i]; continue; }
        if (c === ";") { parts.push(part); part = ""; continue; }
        part += c;
    }
    parts.push(part);
    for (const p of parts) {
        let eq = -1;
        for (let i = 0; i < p.length; i++) { if (p[i] === "\\") { i++; continue; } if (p[i] === "=") { eq = i; break; } }
        if (eq < 1) continue;
        const un = s => s.replace(/\\(.)/g, "$1").trim();
        const name = un(p.slice(0, eq)), v = /^(-?\d+(?:[.,]\d+)?)(?:\s+(.*))?$/.exec(un(p.slice(eq + 1)));
        if (name && v) values.push([name, +v[1].replace(",", "."), v[2] || ""]);
    }
    return values.length ? { ecu: m[1], req: m[2].toUpperCase(), values } : null;
}

/** The text of a board [app] line without its stamp, and the stamp ("MM-dd HH:mm:ss") or "". */
export function appLine(text) {
    const s = APP_STAMP.exec(text);
    return s ? { stamp: s[1], body: s[2] } : { stamp: "", body: text };
}

/** Companion's log: [{t (unix ms), stamp ("MM-dd HH:mm:ss", the tablet's local time), text}]. */
export function parseHuLog(text) {
    const out = [];
    for (const raw of text.split("\n")) {
        const line = raw.replace(/\r$/, "");
        const m = HU.exec(line);
        if (!m) { if (line && out.length) out[out.length - 1].text += "\n" + line; continue; }
        const tz = (m[8] === "-" ? -1 : 1) * (+m[9] * 60 + +m[10]) * 60000;
        const t = Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6], +m[7]) - tz;
        out.push({ t, stamp: `${m[2]}-${m[3]} ${m[4]}:${m[5]}:${m[6]}`, text: m[11] });
    }
    return out;
}

/** GPS rows: [{t, lat, lon, acc, spd (m/s), brg, alt, gdt}], unknown columns kept by name. */
export function parseGps(text) {
    const rows = text.split("\n").map(s => s.trim()).filter(Boolean);
    if (!rows.length) return [];
    const head = rows[0].split(",");
    if (head[0] !== "t") return [];
    const out = [];
    for (let i = 1; i < rows.length; i++) {
        const c = rows[i].split(",");
        if (c[0] === "t") continue;                      // a second piece's header
        const f = {};
        head.forEach((h, k) => { f[h] = c[k] === undefined || c[k] === "" ? null : +c[k]; });
        if (Number.isFinite(f.t) && Number.isFinite(f.lat) && Number.isFinite(f.lon)) out.push(f);
    }
    out.sort((a, b) => a.t - b.t);
    return out;
}
