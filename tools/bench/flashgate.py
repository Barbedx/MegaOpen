#!/usr/bin/env python3
"""The flash waits for a quiet USB link (#456), checked on a bench board in about a minute.

    py -3 tools/bench/flashgate.py [--dump-s 60]

Runs against the board on USB, never the car's (mo-4580 is refused). It keeps
the link busy with PINGs and checks, on the board's own words:
  1. settings: a POST on a quiet link and under traffic answers 200, the busy one
     within the 1 s limit (+ the save itself);
  2. the blackbox: BB_SAVE under traffic ends in `[bb] dumped`, at most 10 s of it
     waiting, and the dump read back has the CRC of its header;
  3. a restart right after a 200: the setting is still there;
  4. `[usbbus]` flashWaits / forced / waitMax, no `[sup] late` line (net_svc and
     the rest beat in time), no panic, no halted pipe.
The setting used (trackSplashMs) and the slot are given back at the end. How
much the dump writes is what the CAN ring holds: with no CAN on the bench it is
one page. A real power cut is the owner's to do: this one is a restart.
"""
import argparse
import json
import os
import re
import struct
import sys
import threading
import time
import zlib

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import usb_link as U

BB_LIST, BB_PULL, BB_ACK, BB_SAVE, BB_INFO, BB_DATA = 0x65, 0x66, 0x67, 0x68, 0xE5, 0xE6
KEY = "trackSplashMs"
CAR = "4580"


class Link(U.Link):
    """usb_link's, with the blackbox's frames."""

    def __init__(self):
        self.info, self.data, self.data_end = None, bytearray(), False
        self.data_at, self.gaps = 0, []
        super().__init__()

    def _frame(self, t, flags, chan, p):
        if t == BB_INFO:
            self.info = p
        elif t == BB_DATA:
            off = struct.unpack("<I", p[4:8])[0]
            if off != self.data_at:
                self.gaps.append((self.data_at, off))
            self.data_at = off + len(p) - 8
            self.data += p[8:]
            self.data_end = bool(flags & U.FIN)
        elif t == U.PONG:
            pass   # the traffic's own answers
        else:
            super()._frame(t, flags, chan, p)

    def slots(self):
        self.info = None
        self.send(BB_LIST, chan=1)
        end = time.time() + 5
        while self.info is None and time.time() < end:
            time.sleep(0.005)
        p = self.info or b"\0\0\0\0"
        names = ("slot", "state", "event", "_", "seq", "boot", "wall", "up", "len", "crc")
        return [dict(zip(names, struct.unpack("<BBBBIIIIII", p[4 + 28 * i:32 + 28 * i]))) for i in range(p[0])]

    def lines(self, since=0):
        out = []
        while True:
            j = json.loads(U.split(self.request("GET", "/api/logs?since=%d" % since))[2])
            out += j.get("lines", [])
            if not j.get("more") or j.get("next", since) == since:
                return out, j.get("next", since)
            since = j["next"]


class Traffic:
    """PINGs with no pause of 30 ms between them."""

    def __init__(self, link):
        self.link, self.n, self.stop = link, 0, threading.Event()
        self.th = threading.Thread(target=self.run, daemon=True)

    def run(self):
        while not self.stop.is_set():
            self.link.send(U.PING, payload=b"x" * 200)
            self.n += 1
            time.sleep(0.004)

    def __enter__(self):
        self.th.start()
        return self

    def __exit__(self, *_):
        self.stop.set()
        self.th.join(3)


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--dump-s", type=int, default=60, help="how long to wait for the dump")
    a = a.parse_args()
    bad = []

    def check(ok, text):
        print(("ok   " if ok else "FAIL ") + text, flush=True)
        if not ok:
            bad.append(text)

    link = Link()
    info = link.hello()
    name = info.get("name", "")
    print("board", name, info.get("fw"), info.get("build"), "boot", info.get("boot"))
    if CAR in name or not re.search(r"-[0-9A-Fa-f]{4}$", name):
        sys.exit("refused: %r is the car's board, or not known" % name)

    st = [s["state"] for s in link.slots()]
    if 0 not in st:
        U.close(link)
        sys.exit("no empty blackbox slot (states %s): an acked one is erased a sector a second, up to 17 min; run again then" % st)

    def post(v):
        t = time.time()
        code = link.post_json("/api/settings", {KEY: v})[0].split()[1]
        return code, (time.time() - t) * 1000

    was = link.get_json("/api/settings")[KEY]
    _, at = link.lines()
    first = at
    # 1. settings
    quiet = [post(was + 100 * (1 + i % 2)) for i in range(4)]
    check(all(c == "200" for c, _ in quiet), "settings, quiet link: %s ms" % [round(m) for _, m in quiet])
    with Traffic(link) as tr:
        time.sleep(0.2)
        busy = []
        for i in range(5):
            busy.append(post(was + 100 * (1 + i % 2)))
            time.sleep(0.3)
        check(all(c == "200" for c, _ in busy) and max(m for _, m in busy) < 2000,
              "settings, busy link: %s ms (%d pings)" % ([round(m) for _, m in busy], tr.n))
        # 2. the blackbox
        link.send(BB_SAVE, chan=77)
        code, seq = U.wait_result(link, 77)
        check(code == 0, "BB_SAVE: %s, seq %d" % (U.result_name(code), seq))
        line, end = None, time.time() + a.dump_s
        while code == 0 and line is None and time.time() < end:
            time.sleep(1)
            got, at = link.lines(at)
            line = next((x["msg"] for x in got if "dumped seq %d" % seq in x["msg"]), None)
    m = re.search(r"(\d+) bytes .* in (\d+) ms \((\d+) waiting", line or "")
    check(bool(m) and int(m.group(3)) <= 10100, "dump: %s" % line)
    slot = next((s for s in link.slots() if s["seq"] == seq and s["len"]), None)
    if slot:
        t = time.time()
        link.data, link.data_end = bytearray(), False
        link.send(BB_PULL, chan=78, payload=struct.pack("<BBHIII", slot["slot"], 0, 0, seq, 0, 0))
        while not link.data_end and time.time() - t < 60:
            time.sleep(0.01)
        body = bytes(link.data[64:])
        check(len(body) == slot["len"] and zlib.crc32(body) == slot["crc"],
              "dump read back: %d of %d bytes, CRC %08X (want %08X), gaps %s, bad frames %d" % (
                  len(body), slot["len"], zlib.crc32(body), slot["crc"], link.gaps, link.bad))
        link.send(BB_ACK, chan=79, payload=struct.pack("<BBHI", slot["slot"], 0, 0, seq))
        check(U.wait_result(link, 79)[0] == 0, "slot %d given back" % slot["slot"])
    else:
        check(False, "the slot is listed as dumped")
    # 4. the board's own words so far (a restart empties its log)
    got, _ = link.lines(first)
    end = time.time() + 65
    while not any("flashWaits=" in x["msg"] for x in got if x["tag"] in ("SYS", "usbbus") and x["t"] > 0) and time.time() < end:
        time.sleep(3)
        got, _ = link.lines(first)
    words = [x["msg"] for x in got]
    for w in [w for w in words if "flashWaits=" in w][-1:]:
        print("     " + w)
    check(any("flashWaits=" in w for w in words), "[usbbus] counts the waits")
    late = [x for x in got if "late task=" in x["msg"]]
    check(not late, "no late task" + "".join("\n     " + x["msg"] for x in late))
    for w in [w for w in words if "net_svc" in w][-1:]:
        print("     " + w)
    halts = link.halts
    # 3. a restart right after the 200
    with Traffic(link):
        code, ms = post(was + 300)
        U.reboot(link, 0)
    U.close(link)
    link, info = U.reconnect()
    now = link.get_json("/api/settings")[KEY]
    check(code == "200" and now == was + 300, "restart after a 200 (%d ms): %s = %s, want %d" % (ms, KEY, now, was + 300))
    check(info.get("reset") == "sw" and info.get("crashes") == 0, "the restart: reset %s, crashes %s" % (info.get("reset"), info.get("crashes")))
    link.post_json("/api/settings", {KEY: was})
    check(link.get_json("/api/settings")[KEY] == was, "%s is %d again" % (KEY, was))
    check(halts + link.halts == 0, "halted pipes: %d" % (halts + link.halts))
    U.close(link)
    print("GOOD" if not bad else "BAD: %d" % len(bad))
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
