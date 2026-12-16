// node web/diag/tools/make_demo.mjs OUT: a made-up drive in the layout of megaopen-logs (a board's
// boot with a CAN ring and a log, the head unit's run with its log and GPS rows). Nothing of a
// real car: for trying the page (tools/webdiag_serve.py OUT) and its map before real GPS exists.
import fs from "node:fs";
import path from "node:path";
import { v1File, put, idOfSignal } from "../test/helpers.mjs";

const out = process.argv[2];
if (!out) { console.error("usage: make_demo.mjs OUT"); process.exit(1); }
const WALL = Math.floor(Date.UTC(2026, 0, 10, 9, 0, 0) / 1000), N = 900;        // 15 minutes
const run = s => s >= 20 && s < 800;
const speed = s => (s < 40 || s >= 780 ? 0 : Math.max(0, 55 + 45 * Math.sin(s / 60) + 15 * Math.sin(s / 7)));
const rpm = s => (!run(s) ? 0 : speed(s) < 3 ? 780 + 30 * Math.sin(s) : 1200 + speed(s) * 22 + 300 * Math.sin(s / 3));
const blink = s => (s >= 400 && s < 418) || (s >= 470 && s < 486);
const recs = [];
for (let t = 0; t <= N * 1000; t += 100) {
    const s = t / 1000;
    const a = new Array(8).fill(0);
    put(a, "rpm", Math.round(rpm(s)));
    a[3] = Math.round(16 + Math.max(0, speed(s + 2) - speed(s)) * 12);          // the pedal
    recs.push({ t, id: 0x181, data: a });
    const e = new Array(8).fill(0);
    e[0] = Math.round(40 + Math.min(50, s / 8) + 40);                             // coolant, raw - 40
    e[5] = run(s) ? 2 : s >= 19 && s < 20 ? 3 : 0;
    e[3] = (blink(s) ? 2 : s >= 17 && s < 19 ? 3 : 0) << 5 | (blink(s) ? 4 : 0);
    recs.push({ t, id: 0x551, data: e });
    if (t % 200 === 0) { const d = new Array(8).fill(0); put(d, "speed", Math.round(speed(s) * 100) / 100); recs.push({ t, id: idOfSignal("speed"), data: d }); }
    if (t % 500 === 0) {
        const v = new Array(8).fill(0);
        put(v, "batt_v", s >= 19 && s < 20 ? 9.4 : run(s) ? 14.0 + 0.1 * Math.sin(s) : 12.4);
        recs.push({ t, id: idOfSignal("batt_v"), data: v });
        const f = new Array(8).fill(0);
        put(f, "fuel_level", 42 + Math.round(4 * Math.sin(s / 3)));
        recs.push({ t, id: idOfSignal("fuel_level"), data: f });
    }
}
const boot = path.join(out, "mo-demo", "boot-00001"), hu = path.join(out, "hu-demo", "2026-01-10", "run-20260110-100000");
fs.mkdirSync(boot, { recursive: true }); fs.mkdirSync(hu, { recursive: true });
fs.writeFileSync(path.join(boot, "can-000000.bin"), v1File(recs, { boot: 1, wallSec: WALL, wallAtMs: 0, build: "demo" }));
let log = "400 I [boot] build=demo@2026-01-10T00:00 fw=0.0.0 board=demo reason=poweron boots=1\n";
for (let s = 10; s <= N; s += 60) log += `${s * 1000} I [hb] up=00:00:00 heap=${200000 - s * 7} min=${190000 - s * 9} canrx=${s * 800} keys=0\n`;
log += "400500 W [diag] engine flag ON: 0x551 b3 bit2 with the engine running\n401200 I [diag] engine stop-frame (flag 551): made-up\n";
fs.writeFileSync(path.join(boot, "log-000000.txt"), log);
const z = n => String(n).padStart(2, "0");
const stamp = s => `2026-01-10 10:${z(Math.floor(s / 60))}:${z(s % 60)}.000+0100`;
fs.writeFileSync(path.join(hu, "log-000.txt"), `${stamp(5)} companion 0.0.0 (code 0) started: log hu-demo/run-20260110-100000\n${stamp(8)} usb link: up, HELLO MegaOpen-demo fw 0.0.0\n` +
    `${stamp(405)} misfire: cylinder 3 (1 this trip, 1 in the last minute)\n${stamp(412)} misfire: cylinder 3 (2 this trip, 2 in the last minute)\n` +
    `${stamp(475)} misfire: cylinder 3 (3 this trip, 1 in the last minute)\n${stamp(520)} poll: blk_engine codes 1: 0303 DF000 MADE-UP MISFIRE CYLINDER 3\n`);
let gps = "t,lat,lon,acc,spd,brg,alt,gdt\n", lat = 50.4501, lon = 30.5234, brg = 40;
for (let s = 30; s <= 800; s++) {
    const v = speed(s) / 3.6;
    brg += 1.6 * Math.sin(s / 45) + 0.9;
    lat += v * Math.cos(brg * Math.PI / 180) / 111320;
    lon += v * Math.sin(brg * Math.PI / 180) / (111320 * Math.cos(lat * Math.PI / 180));
    if (v > 1 || s % 15 === 0) gps += `${(WALL + s) * 1000},${lat.toFixed(6)},${lon.toFixed(6)},4.0,${v.toFixed(1)},${Math.round(((brg % 360) + 360) % 360)},170,0\n`;
}
fs.writeFileSync(path.join(hu, "gps-000.csv"), gps);
console.log("made-up logs in", out);
