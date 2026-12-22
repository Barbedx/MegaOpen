import test from "node:test";
import assert from "node:assert/strict";
import { parseBoardLog, parseHuLog, parseGps, counters, driveLine, classify, appLine } from "../js/logs.js";

test("the board's log, 2.0: uptime ms, the clock line, repeats dropped", () => {
    const a = "516 I [boot] build=784b7693@2026-12-16T01:27 fw=2.0.2 board=lilygo-t2can-s3 reason=sw boots=2155\n" +
              "15353 I [time] 2026-12-16 15:00:59 UTC from the app (usb)\n" +
              "20000 W [obd] clear / write ARMED for 10 min (standing)\n";
    const b = "20000 W [obd] clear / write ARMED for 10 min (standing)\n" +                // the same line, sent again
              "The board restarted (boot 2157, reset poweron) before the app took its log ring\n" +
              "30000 E [x] bad\r\n";
    const r = parseBoardLog([a, b]);
    assert.equal(r.lines.length, 5);
    assert.equal(r.offset, Date.UTC(2026, 11, 16, 15, 0, 59) - 15353);
    assert.deepEqual([r.boot.fw, r.boot.reason, r.boot.boots, r.boot.build], ["2.0.2", "sw", "2155", "784b7693@2026-12-16T01:27"]);
    assert.deepEqual(r.lines.map(l => l.lvl + l.tag), ["Iboot", "Itime", "Wobd", "I", "Ex"]);
    assert.equal(r.loose, 1);
    assert.equal(r.lines[4].text, "bad");
});

test("the board's log, 1.x: seconds with a fraction, the oldest with no level", () => {
    const r = parseBoardLog(["8.441 I [boot] build=d026255@2026-12-14T15:37 fw=1.23.4 reason=task_wdt boots=372\n" +
                             "1.065 [cap] ready: ring 1024 kB\n10.526 I [time] 2026-12-12 15:24:43 UTC from the app (usb)\n"]);
    assert.deepEqual(r.lines.map(l => [l.up, l.lvl, l.tag]), [[1065, "I", "cap"], [8441, "I", "boot"], [10526, "I", "time"]]);
    assert.equal(r.offset, Date.UTC(2026, 11, 12, 15, 24, 43) - 10526);
    assert.equal(r.boot.fw, "1.23.4");
});

test("no clock line: no offset", () => {
    assert.equal(parseBoardLog(["5 I [hb] up=00:00:10 heap=1\n"]).offset, null);
});

test("counters of a periodic line", () => {
    assert.deepEqual(counters("up=00:13:50 heap=203900 min=186404 canrx=672740 keys=0 tx=0/16259 logq drops=0"),
        [["heap", 203900, ""], ["min", 186404, ""], ["canrx", 672740, ""], ["keys", 0, ""], ["tx", 0, ""], ["drops", 0, ""]]);
    assert.deepEqual(counters("fps=815 busyMax=1720us flags=0x00 bdiag1=0x0000E724 src can2=688284/0 big=64kB"),
        [["fps", 815, ""], ["busyMax", 1720, "us"], ["can2", 688284, ""], ["big", 64, "kB"]]);
    assert.deepEqual(driveLine("0.00 km/h 893 rpm ratio 91 gear 2 clutch 0 N 1"), { ratio: 91, gear: 2 });
    assert.equal(driveLine("nothing"), null);
});

test("what a line means for the lanes", () => {
    assert.deepEqual(classify("app", "I", "12-16 16:09:37 poll: blk_engine codes 2: 0638 DF079 THROTTLE, 0420 DF110 CAT"),
        { lane: "dtc", kind: "dtc", text: "blk_engine: 0638 DF079 THROTTLE, 0420 DF110 CAT" });
    assert.equal(classify("", "I", "poll: blk_engine codes 0:").kind, "dtc0");
    // the line since 2.0.9 (Poller.kt): "codes N, now M"
    assert.deepEqual(classify("app", "I", "2026-12-21 19:29:40.138+0100 poll: blk_engine codes 2, now 1: 0638 DF079 X (DE C1 CA), 2502 Alternateur (6E)"),
        { lane: "dtc", kind: "dtc", text: "blk_engine: 0638 DF079 X (DE C1 CA), 2502 Alternateur (6E)" });
    assert.equal(classify("", "I", "poll: blk_abs codes 0, now 0").kind, "dtc0");
    // a code's coming and going, any block's
    assert.deepEqual(classify("", "I", "poll: blk_engine code 2502 Alternateur present now (6E)"),
        { lane: "dtc", kind: "on", block: "blk_engine", code: "2502", text: "blk_engine: 2502 Alternateur — несправність є зараз (6E)" });
    assert.deepEqual(classify("", "I", "poll: blk_abs code 5013 gone"),
        { lane: "dtc", kind: "off", block: "blk_abs", code: "5013", text: "blk_abs: 5013 — зник" });
    assert.equal(classify("", "I", "poll: blk_abs code 5013 wheel sensor appeared (E1)").kind, "on");
    // the drive's table
    assert.equal(classify("", "I", "coverage: blk_roof 74B no answer, 3 asked (timeout)").kind, "covbad");
    assert.deepEqual(classify("", "I", "coverage: blk_airbag 752 off"), { lane: "app", kind: "cov", text: "Записано: blk_airbag 752 off" });
    assert.equal(classify("obd", "W", "7E0 <- 14 FF 00 (armed: clear / write / actuator)").kind, "clear");
    assert.deepEqual(classify("app", "I", "misfire: cylinder 3 (4 this trip, 2 in the last minute); trip by cylinder 0/0/4/0"),
        { lane: "misfire", kind: "misfire", cyl: 3, text: "misfire: cylinder 3 (4 this trip, 2 in the last minute); trip by cylinder 0/0/4/0" });
    assert.equal(classify("diag", "W", "engine flag ON: 0x551 b3 bit2 with the engine running").lane, "diag");
    assert.equal(classify("diag", "I", "engine off -> cranking (0x551 b5=03), rpm 0").kind, "state");
    assert.equal(classify("rule", "I", "drive_handbrake").lane, "rule");
    assert.equal(classify("rule", "I", "4 rule(s) running, 0 of them gestures"), null);
    assert.equal(classify("AFFA", "W", "session lost").kind, "warn");
    assert.equal(classify("hb", "I", "up=00:00:10"), null);
    assert.deepEqual(appLine("12-16 16:09:37 poll: x"), { stamp: "12-16 16:09:37", body: "poll: x" });
    assert.deepEqual(appLine("door window: ready"), { stamp: "", body: "door window: ready" });
});

test("Companion's log: its own clock with the zone", () => {
    const r = parseHuLog("2026-12-16 16:03:53.530+0100 companion 2.0.2 (code 20002) started\n  a second line of it\n2026-07-01 09:00:00.000-0230 x\n");
    assert.equal(r.length, 2);
    assert.equal(r[0].t, Date.UTC(2026, 11, 16, 15, 3, 53, 530));
    assert.equal(r[0].stamp, "12-16 16:03:53");
    assert.match(r[0].text, /started\n {2}a second line/);
    assert.equal(r[1].t, Date.UTC(2026, 6, 1, 11, 30, 0, 0));
});

test("GPS rows (docs/design/gps-track.md): empty fields, a later column, a second header", () => {
    const r = parseGps("t,lat,lon,acc,spd,brg,alt,gdt,new\n1765800001000,50.450200,30.523500,4.3,13.9,87,171,120,5\n" +
                       "1765800000000,50.450123,30.523457,,,,,,\nt,lat,lon,acc,spd,brg,alt,gdt,new\nbroken,row\n");
    assert.equal(r.length, 2);
    assert.deepEqual(r[0], { t: 1765800000000, lat: 50.450123, lon: 30.523457, acc: null, spd: null, brg: null, alt: null, gdt: null, new: null });
    assert.equal(r[1].spd, 13.9);
    assert.deepEqual(parseGps("nothing"), []);
});
