// Made-up captures for the tests: a v1 file is a 64-byte header and 18-byte records.
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

export const here = path.dirname(fileURLToPath(import.meta.url));
export const table = JSON.parse(fs.readFileSync(path.join(here, "..", "data", "signals.json"), "utf8"));
table.health = JSON.parse(fs.readFileSync(path.join(here, "..", "data", "health-rules.json"), "utf8"));
table.ddt = JSON.parse(fs.readFileSync(path.join(here, "..", "data", "ddt.json"), "utf8"));

export function v1File(recs, { boot = 7, wallSec = 0, wallAtMs = 0, build = "test" } = {}) {
    const b = new Uint8Array(64 + recs.length * 18), dv = new DataView(b.buffer);
    b.set([0x4D, 0x4F, 0x43, 0x41, 0x50, 0x31]);
    dv.setUint16(6, 64, true); dv.setUint32(8, 1, true); dv.setUint8(15, 18);
    dv.setUint32(16, 500000, true); dv.setUint32(24, boot, true);
    dv.setUint32(28, wallSec, true); dv.setUint32(32, wallAtMs, true);
    dv.setUint16(36, 5000, true); dv.setUint16(38, 1000, true);
    for (let i = 0; i < build.length; i++) b[40 + i] = build.charCodeAt(i);
    recs.forEach((r, i) => {
        const o = 64 + i * 18;
        dv.setUint32(o, r.t, true); dv.setUint32(o + 4, r.w ?? r.id, true);
        b[o + 8] = r.len ?? r.data.length; b[o + 9] = r.kind ?? 0;
        b.set(r.data.slice(0, 8), o + 10);
    });
    return b;
}

/** The bytes of a frame that carry `value` for a plain unsigned big-endian row of the table. */
export function put(data, name, value) {
    const row = table.rows.find(r => r.name === name), m = table.signals[name];
    let raw = Math.round((value * 10 ** m.dec - row.add) * row.div / row.mul) * 2 ** row.shift;
    for (let i = row.n - 1; i >= 0; i--) { data[row.start + i] |= raw & 0xFF; raw = Math.floor(raw / 256); }
    return data;
}
export const idOfSignal = name => table.rows.find(r => r.name === name).id;

/** A made-up drive: engine start at 10 s, 60 s of driving, a MIL blink, stop. Frames every 100 ms. */
export function drive({ seconds = 80, blinkAt = 40, blinkFor = 6 } = {}) {
    const recs = [];
    for (let t = 0; t <= seconds * 1000; t += 100) {
        const s = t / 1000, run = s >= 10 && s < 70;
        const d181 = new Array(8).fill(0);
        put(d181, "rpm", run ? 800 + Math.round(1500 * Math.sin((s - 10) / 60 * Math.PI)) : 0);
        recs.push({ t, id: 0x181, data: d181 });
        const d551 = new Array(8).fill(0);
        d551[5] = run ? 2 : s >= 9 && s < 10 ? 3 : 0;
        d551[3] = (s >= blinkAt && s < blinkAt + blinkFor ? 2 : 0) << 5;
        recs.push({ t, id: 0x551, data: d551 });
        if (t % 500 === 0) {
            const d = new Array(8).fill(0);
            put(d, "speed", run ? Math.round(50 * Math.sin((s - 10) / 60 * Math.PI)) : 0);
            recs.push({ t, id: idOfSignal("speed"), data: d });
            const v = new Array(8).fill(0);
            put(v, "batt_v", s >= 9 && s < 10 ? 9.5 : run ? 14.1 : 12.4);
            recs.push({ t, id: idOfSignal("batt_v"), data: v });
        }
    }
    return recs;
}
