import test from "node:test";
import assert from "node:assert/strict";
import { inventory, readBoot, build, clockOffset, loadUnit } from "../js/model.js";
import { parseFilter, pivotRows, pivotCsv, lowerBound } from "../js/table.js";
import { table, v1File, drive } from "./helpers.mjs";

const WALL = Date.UTC(2026, 11, 16, 15, 20, 0) / 1000;

test("the repository's layout, 2.0 and 1.x", () => {
    const inv = inventory([
        "README.md", "mo-4580/LATEST.md", "mo-4580/device.json", "mo-4580/config/car.json",
        "mo-4580/boot-02155/can-000001.bin", "mo-4580/boot-02155/can-000000.bin", "mo-4580/boot-02155/log-000000.txt", "mo-4580/boot-02155/log-end.txt",
        "mo-4580/boot-00364/flash-00.log", "mo-4580/boot-00364/0001.log", "mo-4580/boot-00364/status-0000.json", "mo-4580/boot-00364/coredump.bin",
        "mo-4580/cap/4639/r4640.bin", "mo-4580/cap/4639/r4639.bin", "mo-4580/cap/0260/0261-00.bin",
        "mo-4580/bb/000008-eng551-boot02151.bin", "mo-4580/trips/2026-12/trip-1/README.md",
        "hu-851907/2026-12-16/run-20261216-160353/log-001.txt", "hu-851907/2026-12-16/run-20261216-160353/log-000.txt",
        "hu-851907/2026-12-16/run-20261216-160353/gps-000.csv",
    ].map(path => ({ path, size: 10 })));
    assert.equal(inv.boards.length, 1);
    const b = inv.boards[0];
    assert.deepEqual(b.boots.map(x => [x.no, x.can.length, x.log.length, x.bb.length]), [[364, 0, 2, 0], [2151, 0, 0, 1], [2155, 2, 2, 0]]);
    assert.deepEqual(b.boots[2].can.map(f => f.path.slice(-10)), ["000000.bin", "000001.bin"]);
    assert.deepEqual(b.units.map(u => u.id), ["cap:260", "cap:4639", "boot:2151", "boot:2155"]);   // the blackbox's boot 2151 too
    assert.deepEqual(b.caps[1].can.map(f => f.path.slice(-9)), ["r4639.bin", "r4640.bin"]);
    assert.deepEqual(inv.hus[0].runs.map(r => [r.day, r.run, r.log.length, r.gps.length]), [["2026-12-16", "run-20261216-160353", 2, 1]]);
});

test("the boot's clock: whole seconds in the headers, the largest offset that agrees", () => {
    assert.equal(clockOffset([{ up: 1000, wall: 5000000 }, { up: 61400, wall: 5061000 }, { up: 120999, wall: 5120000 }]), 4999600);
    // the clock was set again mid-boot: the newest wins
    assert.equal(clockOffset([{ up: 1000, wall: 900000000 }, { up: 60000, wall: 5060000 }]), 5000000);
});

function madeUpBoot() {
    const can = v1File(drive(), { boot: 9, wallSec: WALL, wallAtMs: 0 });
    const log = "0 I [boot] build=abc@2026-12-16T01:27 fw=9.9.9 reason=poweron boots=9\n" +
        "10000 I [hb] up=00:00:10 heap=200000 min=190000\n70000 I [hb] up=00:01:10 heap=199000 min=180000\n" +
        "30000 I [drive] 20.00 km/h 2000 rpm ratio 91 gear 2 clutch 0\n" +
        "41000 W [diag] engine flag ON: 0x551 b3 bit2 with the engine running\n" +
        "45000 I [app] 12-16 16:20:45 poll: blk_engine codes 1: 0300 DF123 MISFIRE\n" +
        "46000 I [app] 12-16 16:20:46 misfire: cylinder 2 (1 this trip, 1 in the last minute)\n";
    return readBoot(9, { can: [can], log: [log] });
}

test("a made-up boot end to end: series, lanes, the drive, the lines", () => {
    const b = madeUpBoot();
    assert.equal(b.clock, "can");
    assert.equal(b.offset, WALL * 1000);
    const hu = { logs: ["2026-12-16 16:20:45.100+0100 poll: blk_engine codes 1: 0300 DF123 MISFIRE\n2026-12-16 16:20:50.000+0100 usb link: up, HELLO x\n"],
                 gps: ["t,lat,lon,acc,spd,brg,alt,gdt\n" + [20, 30, 40].map(s => `${WALL * 1000 + s * 1000},50.45${s},30.52${s},4,10,90,170,0`).join("\n")] };
    const ds = build(table, [b], [hu]);
    const T = s => WALL * 1000 + s * 1000;
    assert.equal(ds.series.get("rpm").at(T(40)), 800 + 1500);
    assert.equal(ds.series.get("eng_state").at(T(9.5)), 3);
    assert.equal(ds.series.get("mil_lamp").at(T(42)), 2);
    assert.ok(Math.abs(ds.series.get("batt_v").at(T(30)) - 14.1) < 0.1);       // the row's own step
    assert.equal(ds.series.get("b.hb.heap").at(T(15)), 200000);
    assert.equal(ds.series.get("b.drive.gear").at(T(31)), 2);
    assert.equal(ds.series.get("gps_speed").at(T(30)), 36);
    assert.equal(ds.track.length, 3);
    assert.deepEqual(ds.trips.map(t => [t.start, t.blinks, Math.round(t.blinkMs / 1000), t.maxRpm]), [[T(10), 1, 6, 2300]]);
    const lane = id => ds.lanes.find(l => l.id === id)?.items || [];
    assert.deepEqual(lane("mil").map(i => [i.t0, i.t1]), [[T(40), T(46)]]);
    assert.equal(lane("eng").length, 2);                                       // cranking, running
    assert.equal(lane("volt").length, 1);
    assert.match(lane("volt")[0].text, /стартер/);
    assert.equal(lane("misfire").length, 1);
    assert.equal(lane("dtc").length, 1, "the app's line is in the board's log and in its own: once");
    assert.equal(lane("diag").length, 1);
    assert.equal(lane("trip").length, 1);
    assert.equal(ds.lines.filter(l => /blk_engine/.test(l.text)).length, 1);
    assert.equal(ds.boots[0].fw, "9.9.9");
    assert.equal(ds.t0, T(0));
});

test("a boot with no clock is named, not shown", () => {
    const b = readBoot(3, { can: [v1File(drive({ seconds: 20 }))], log: ["5 I [hb] heap=1\n"] });
    assert.equal(b.offset, null);
    const ds = build(table, [b]);
    assert.deepEqual(ds.skipped, [3]);
    assert.equal(ds.trips.length, 0);
});

test("a capture session names its boot and takes that boot's log once", async () => {
    const files = { "mo-1/cap/0100/r0100.bin": v1File(drive({ seconds: 30 }), { boot: 9, wallSec: WALL }),
                    "mo-1/boot-00009/0000.log": new TextEncoder().encode("1.000 I [boot] build=x fw=1.23.4 reason=poweron boots=9\n") };
    const src = { read: async f => files[f.path] };
    const inv = inventory(Object.keys(files).map(path => ({ path, size: 1 })));
    const board = inv.boards[0];
    const r = await loadUnit(src, board, board.units[0]);
    assert.deepEqual([r.no, r.unit, r.log.lines.length, r.log.boot.fw], [9, "cap:100", 1, "1.23.4"]);
    const again = await loadUnit(src, board, board.units[0], () => {}, no => no === 9);
    assert.equal(again.log.lines.length, 0);
});

test("the pivot: rows by step, the filter, changes only, CSV", () => {
    const ds = build(table, [madeUpBoot()]);
    const T = s => WALL * 1000 + s * 1000;
    const cols = [ds.series.get("rpm"), ds.series.get("mil_lamp")];
    assert.equal(pivotRows(T(0), T(80), 1000, cols, [], false).length, 81);
    const f = parseFilter("mil_lamp = 2, rpm > 1000", ds.series);
    assert.deepEqual(f.errors, []);
    assert.deepEqual(pivotRows(T(0), T(80), 1000, cols, f.tests, false), [40, 41, 42, 43, 44, 45].map(T));
    assert.deepEqual(parseFilter("nope > 1, rpm >> 2", ds.series).errors.length, 2);
    const ch = pivotRows(T(0), T(8), 1000, [ds.series.get("eng_state")], [], true);
    assert.deepEqual(ch, [T(0)]);
    const csv = pivotCsv([T(40)], cols).split("\n");
    assert.equal(csv[0], "time,unix_ms,rpm [rpm],mil_lamp");
    assert.match(csv[1], new RegExp(`,${T(40)},2300,2$`));
    assert.equal(lowerBound([10, 20, 30], 25), 1);
});

test("a blackbox dump belongs to its boot: its segments added, a longer copy replaces the ring's", async () => {
    const { mergeDumps, powerEvents } = await import("../js/model.js");
    const inv = inventory(["mo-4580/boot-02179/can-000000.bin", "mo-4580/bb/000011-sleep-boot02179.bin", "mo-4580/bb/000012-sleep-boot02183.bin"]
        .map(path => ({ path, size: 10 })));
    const b = inv.boards[0];
    assert.deepEqual(b.boots.map(x => [x.no, x.can.length, x.bb.length]), [[2179, 1, 1], [2183, 0, 1]]);
    assert.deepEqual(b.units.map(u => u.id), ["boot:2179", "boot:2183"]);           // a boot only in a dump is shown too
    const seg = (seq, n) => { const s = new Uint8Array(n); s.set([77, 79, 67, 65, 80, 50]); new DataView(s.buffer).setUint32(68, n, true); new DataView(s.buffer).setUint32(72, seq, true); return s; };
    const dump = (...segs) => { const h = new Uint8Array(64 + 3); h.set([77, 79, 66, 66, 49]); h[36] = 3; return Uint8Array.from([...h, ...segs.flatMap(s => [...s])]); };
    const can = [seg(30, 200), seg(31, 100)];
    mergeDumps(can, [dump(seg(30, 200), seg(31, 150), seg(32, 90)), Uint8Array.of(1, 2, 3)]);
    assert.deepEqual(can.map(s => [new DataView(s.buffer, s.byteOffset).getUint32(72, true), s.length]), [[30, 200], [31, 150], [32, 90]]);
    // the board's and the head unit's last moments
    const boots = [{ no: 2179, offset: 1000, markers: [{ t: 5, text: "bus quiet" }, { t: 6, text: "lock 3" }],
                     log: { lines: [{ up: 7, tag: "car", text: "asleep (acc and ignition off, the bus quiet): the CAN ring to the blackbox: saving seq 11" },
                                    { up: 8, tag: "bb", text: "slot 0: dumped seq 11: 1989976 bytes" }, { up: 9, tag: "ui", text: "busyMax=1" }] } }];
    const ev = powerEvents(boots, [{ no: 2179 }, { no: 2181, reason: "poweron" }], [{ t: 1010, text: "settings set global airplane_mode_on: 0 -> 1" }]);
    assert.deepEqual(ev.map(e => [e.t, e.text.slice(0, 22)]), [[1005, "Шина CAN затихла (2 с "], [1007, "Плата: машина спить, к"],
        [1008, "Плата: чорну скриньку "], [1009, "Плата: останній рядок "], [1010, "Магнітола засинає (аві"]]);
    assert.match(ev[3].text, /після зникнення живлення/);
});
