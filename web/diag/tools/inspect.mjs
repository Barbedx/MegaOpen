// node web/diag/tools/inspect.mjs LOGS_CHECKOUT [--boots N] [--from NO]: what the page would show,
// as text. For checking the parsers against a real megaopen-logs checkout.
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { inventory, build, loadUnit, loadRun } from "../js/model.js";

export function dirSource(root) {
    const list = [];
    const walk = d => {
        for (const e of fs.readdirSync(path.join(root, d), { withFileTypes: true })) {
            if (e.name === ".git") continue;
            const p = d ? d + "/" + e.name : e.name;
            if (e.isDirectory()) walk(p);
            else list.push({ path: p, size: fs.statSync(path.join(root, p)).size });
        }
    };
    walk("");
    return { list: async () => list, read: async f => new Uint8Array(fs.readFileSync(path.join(root, f.path))) };
}

export async function loadAll(root, { boots = 6, from = 0, device = null } = {}) {
    const here = path.dirname(fileURLToPath(import.meta.url));
    const table = JSON.parse(fs.readFileSync(path.join(here, "..", "data", "signals.json"), "utf8"));
    table.ddt = JSON.parse(fs.readFileSync(path.join(here, "..", "data", "ddt.json"), "utf8"));
    const src = dirSource(root);
    const inv = inventory(await src.list());
    const board = inv.boards.find(b => !device || b.name === device) || inv.boards[0];
    const pick = board.units.filter(u => u.kind === "cap" || u.no >= from).slice(-boots);
    const read = [];
    for (const u of pick) read.push(await loadUnit(src, board, u, () => {}, no => read.some(r => r.no === no)));
    const runs = [];
    for (const h of inv.hus) for (const r of h.runs) runs.push(await loadRun(src, r));
    return { inv, read, ds: build(table, read, runs) };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
    const a = process.argv.slice(2);
    const opt = k => { const i = a.indexOf(k); return i < 0 ? undefined : +a[i + 1]; };
    const t0 = Date.now();
    const { read, ds } = await loadAll(a[0], { boots: opt("--boots") ?? 6, from: opt("--from") ?? 0 });
    const hm = t => new Date(t).toLocaleString("sv");
    for (const b of read) console.log(`boot ${b.no}: ${b.n} frames, ${b.segments} segments, clock ${b.clock}, log ${b.log.lines.length} lines`, b.errors.join("; "));
    console.log("skipped (no clock):", ds.skipped.join(" ") || "-");
    console.log("range", hm(ds.t0), "..", hm(ds.t1), "| series", ds.series.size, "| lines", ds.lines.length, "| track", ds.track.length);
    for (const tr of ds.trips) console.log("trip", tr.id, hm(tr.start), "..", hm(tr.end), "max", tr.maxSpeed, "km/h", tr.maxRpm, "rpm, MIL blinks", tr.blinks, Math.round(tr.blinkMs / 1000) + " s");
    for (const l of ds.lanes) console.log("lane", l.id, l.items.length, "|", l.items.slice(0, 3).map(i => hm(i.t0).slice(11) + " " + i.text.slice(0, 60)).join(" ; "));
    console.log([...ds.series.values()].map(s => `${s.name}:${s.t.length}`).join(" "));
    console.log("ms", Date.now() - t0);
}
