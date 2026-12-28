#!/usr/bin/env python3
"""A pretend board on the bench bridge's TCP port, for Companion in the
emulator without a board (docs/design/bench-avd.md).

    py -3 tools/fake_board.py                  # 127.0.0.1:7780, as tools/link_bridge.py
    py -3 tools/fake_board.py --alert 20       # an alert EVENT every 20 s

It speaks link protocol 3 (docs/design/mo-protocol-2.0.md) far enough for the
app to bring its session up: HELLO -> HELLO_ACK (a main image, caps `http
leds sig knob`) and LAST_WORDS, PING -> PONG, HTTP_REQ -> a small JSON reply
(/api/status, /api/obd with the arm, else 404), LEDS / SIG_SET -> RESULT ok, DIAG_REQ -> the
engine (0x7E0) with two fault codes, the UPC's front fogs (0x74D `30 83`) and nobody else,
FOG_TEST -> a test of 20 s (--no-fog: a board without it), CAN_START -> the UCH's 0x60D and
the UPC's 0x625 ten times a second, any other request -> RESULT no_cap. It adds the USB filler byte after a frame of 64*k bytes, as
the board does, and drops the session after 3 s without a frame from the app
after its HELLO (the board's "app gone"). Every frame in and out is logged.
"""
import argparse
import json
import socket
import struct
import sys
import threading
import time

HELLO, PING, REBOOT = 0x01, 0x02, 0x03
HTTP_REQ, HTTP_CLOSE = 0x10, 0x11
LEDS, SIG_SET = 0x76, 0x74
CAN_START, CAN_STOP, CAN_FRAMES = 0x60, 0x61, 0xE0
FOG_TEST, FOG_STAT = 0x77, 0xF7
HELLO_ACK, PONG, LAST_WORDS, RESULT = 0x81, 0x82, 0x84, 0x8F
HTTP_RESP, EVENT = 0x90, 0xA0
FIN = 1
DIAG_RESP = 0xF0
OK, NO_CAP = 0, 3
PROTO = 3
NAMES = {HELLO: "HELLO", PING: "PING", REBOOT: "REBOOT", HTTP_REQ: "HTTP_REQ", HTTP_CLOSE: "HTTP_CLOSE",
         0x20: "BEAT", LEDS: "LEDS", SIG_SET: "SIG_SET", 0x60: "CAN_START", 0x61: "CAN_STOP", 0x62: "RING_STAT",
         0x65: "BB_LIST", 0x70: "DIAG_REQ", 0x71: "ELM_OPEN", 0x72: "ELM_IN", 0x73: "ELM_CLOSE",
         FOG_TEST: "FOG_TEST"}


def crc16(data, crc=0xFFFF):
    for b in data:
        crc ^= b << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021) & 0xFFFF if crc & 0x8000 else (crc << 1) & 0xFFFF
    return crc


def encode(t, flags, chan, payload=b""):
    body = struct.pack("<BBHH", t, flags, chan, len(payload)) + payload
    f = b"MO" + body + struct.pack("<H", crc16(body))
    # The board's USB filler: a read ends on a short packet (src/link/LinkFrame.h usbFiller).
    return f + b"\x00" if len(f) % 64 == 0 else f


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


class Session:
    def __init__(self, c, args, boot):
        self.c = c
        self.args = args
        self.boot = boot
        self.wlock = threading.Lock()
        self.last = time.time()
        self.up = False
        self.alive = True
        self.http = {}
        self.seq = 0
        self.t0 = time.time()
        self.armed_until = 0
        self.test_until = 0
        self.learned = True
        # --engine 10250 (a diesel): the injectors' codes `21 AD` and two records a repair resets
        self.engine = {0xAD: bytearray(b"\xFFABCDEFBCDEFGCDEFGHDEFGHI"), 0xAE: bytearray([0x11]) * 40, 0xAC: bytearray([0x11]) * 80}
        self.obd_until = 0
        self.upc_until = 0             # the UPC's own output test: the fogs on
        self.fog = None                # the board's 0x60D test: start time
        self.fog_why = 0
        self.can = 0                   # the stream's number: a new one ends the last
        ident = lambda b: bytearray(5) + bytearray([b]) + bytearray(16)
        roof = ident(0x04)
        roof[6:9], roof[14:18] = b"330", b"\x00\x05\x00\x01"      # DDT's UCT_E84_SERIE_3
        vin = bytearray(b"VF1EM1G0H00000000\x00\x00")
        self.cells = {0x74B: {0x80: roof, 0x81: bytearray(vin), 0x0D: bytearray(b"\xFF\xFF\xFF")},      # the roof
                      0x752: {0x80: ident(0x04), 0x81: bytearray(vin), 0x08: bytearray(20), 0x02: bytearray(20)}}  # the airbag

    def send(self, t, chan=0, payload=b"", flags=FIN, quiet=False):
        with self.wlock:
            self.c.sendall(encode(t, flags, chan, payload))
        if not quiet:
            log("  -> %02X chan %d %d B %s" % (t, chan, len(payload), payload[:80]))

    def result(self, req, chan, code, arg=0):
        self.send(RESULT, chan, struct.pack("<BBHI", req, code, 0, arg))

    def hello(self):
        lw = self.args.last_words.encode()
        ack = {"proto": PROTO, "fw": "2.0.0-fake", "build": "fake", "name": self.args.name, "chans": 2,
               "upMs": int((time.time() - self.t0) * 1000), "via": "usb", "boot": self.boot, "reset": "poweron",
               "image": "main", "crashes": 0, "caps": ["http", "leds", "sig", "knob"] + ([] if self.args.no_fog else ["fog"]), "rings": [],
               "bb": {"slots": 3, "dumped": 0}, "lw": len(lw)}
        self.send(HELLO_ACK, 0, json.dumps(ack, separators=(",", ":")).encode())
        for i in range(0, len(lw), 1024):
            self.send(LAST_WORDS, 0, lw[i:i + 1024], FIN if i + 1024 >= len(lw) else 0)
        self.up = True

    def http_req(self, chan, data):
        head = data.split(b"\r\n", 1)[0].decode("latin-1")
        parts = head.split(" ")
        path = parts[1] if len(parts) > 1 else "/"
        method = parts[0]
        text = None
        if path.startswith("/api/obd"):
            # the adapter's state and the arm (WebUiMap.cpp): --moving refuses the arm as the board does
            if method == "POST" and b'"arm":true' in data.replace(b" ", b""):
                if self.args.moving:
                    code, text = 403, "obd_moving"
                else:
                    self.armed_until = time.time() + 600
            left = max(0, int(self.armed_until - time.time()))
            if text is None:
                code, body = 200, ({"ok": True} if method == "POST" else
                                   {"on": True, "armed": left > 0, "armLeftS": left, "standing": not self.args.moving, "state": "idle"})
        elif path.startswith("/api/live") and self.args.live:
            # --live: the signals asked for that it names
            have = dict(x.split("=", 1) for x in self.args.live.split(","))
            code, body = 200, {"t": 1, "v": {n: [float(have[n]), 10] for n in path.split("names=", 1)[-1].split(",") if n in have}}
        elif path.startswith("/api/status"):
            code, body = 200, {"fw": "2.0.0-fake", "boots": self.boot, "uptimeMs": int((time.time() - self.t0) * 1000),
                               "heap": 100000, "name": self.args.name, "fake": True}
        else:
            code, body = 404, {"err": "fake board: %s" % path}
        b = text.encode() if text is not None else json.dumps(body).encode()
        resp = ("HTTP/1.1 %d %s\r\nContent-Type: %s\r\nContent-Length: %d\r\n\r\n"
                % (code, "OK" if code == 200 else "Refused", "text/plain" if text is not None else "application/json", len(b))).encode() + b
        for i in range(0, len(resp), 1024):
            self.send(HTTP_RESP, chan, resp[i:i + 1024], 0)   # keep-alive: no FIN, as the board's server

    def diag_req(self, chan, p):
        """DIAG_REQ (mo-protocol-2.0.md §10): the engine (0x7E0) answers its session, its ident and
        `17 FF 00` with --codes (0235, 0300); any other ECU is silent (status 2, timeout)."""
        tx, _rx, _timeout, n = struct.unpack("<IIHH", p[:12])
        req = p[12:12 + n]
        reply = None
        if tx == 0x7E0:
            if req == b"\x17\xFF\x00":
                reply = bytes.fromhex(self.args.codes)
            elif req[:1] == b"\x10":
                reply = bytes([0x50]) + req[1:2]
            elif req == b"\x21\xA0" and self.args.a0:
                reply = bytes.fromhex(self.args.a0)
            elif req == b"\x21\x80":
                reply = bytearray(b"\x61\x80" + bytes(22))
                reply[7], reply[17], reply[18] = {"10016": (0x44, 0xA7, 0), "10250": (0x50, 0xC1, 0)}.get(
                    self.args.engine, (0x44, 0xA7, 0x80))   # pyren's 10088: S3000 A7
                reply = bytes(reply)
            elif req in (b"\x11\xFF", b"\x14\xFF\x00"):
                # the engine's resets, armed only: what it learned (RZ005), the fault memory (RZ001)
                if time.time() > self.armed_until:
                    self.send(DIAG_RESP, chan, struct.pack("<BBHHHI", 3, 9, 0, 0, 0, 0))
                    return
                if req[0] == 0x11:
                    self.learned = False
                    reply = b"\x51\x00"
                else:
                    reply = b"\x54\xFF\x00"
            elif req[:1] in (b"\x31", b"\x3B") and self.args.engine != "10088":
                # 10016: `31 08 00 0x` starts an OBD test of 8 s; 10250: `3B id data` is kept
                if time.time() > self.armed_until:
                    self.send(DIAG_RESP, chan, struct.pack("<BBHHHI", 3, 9, 0, 0, 0, 0))
                    return
                if req[0] == 0x31:
                    self.obd_until = time.time() + 8
                    reply = b"\x71\x08\x01"
                else:
                    self.engine[req[1]] = bytearray(req[2:])
                    reply = b"\x7B" + req[1:2]
            elif req == b"\x21\xA6" and self.args.engine == "10016":
                r = bytearray(b"\x61\xA6" + bytes(40))
                r[2], r[8] = 0xA0, 1                               # both tests allowed, the flywheel learned
                r[5] = 0 if time.time() < self.obd_until else 0xFF
                r[6] = 0x80
                r[25] = r[27] = 0 if time.time() < self.obd_until or not self.obd_until else 2
                reply = bytes(r)
            elif req[:1] == b"\x21" and self.args.engine == "10250" and req[1] in self.engine:
                reply = b"\x61" + req[1:2] + bytes(self.engine[req[1]])
            elif req in (b"\x21\xA2", b"\x21\xA3", b"\x21\xA6", b"\x21\xA7"):
                # the learned values, zeros after the reset
                reply = b"\x61" + req[1:] + bytes([0x40 if self.learned else 0]) * 40
            elif req[:1] == b"\x30" and len(req) == 4:
                # an actuator test (pyren 10088): started by 30 xx 00 nn, then asked by 30 xx 01 00
                # until it is finished (02); armed only, as the board's modify tier
                if time.time() > self.armed_until:
                    self.send(DIAG_RESP, chan, struct.pack("<BBHHHI", 3, 9, 0, 0, 0, 0))
                    return
                if req[2] == 0:
                    self.test_until = time.time() + 5
                running = time.time() < self.test_until
                reply = bytes.fromhex(self.args.test_refuse) if self.args.test_refuse else bytes([0x70, req[1], 1 if running else 2])
        elif tx == 0x74D:
            # the UPC: `30 83 00 TT` the front fogs on for TT x 0.64 s, `30 83 11` off
            if req[:1] in (b"\x10", b"\x3E"):
                reply = bytes([req[0] + 0x40]) + req[1:2]
            elif req[:2] == b"\x30\x83" and req[2] == 0x11:
                self.upc_until = 0
                reply = b"\x70\x83\x11"
            elif req[:2] == b"\x30\x83" and len(req) == 4:
                if time.time() > self.armed_until:
                    self.send(DIAG_RESP, chan, struct.pack("<BBHHHI", 3, 9, 0, 0, 0, 0))
                    return
                self.upc_until = time.time() + req[3] * 0.64
                reply = b"\x70" + req[1:]
        elif tx in self.cells:
            # a block with a memory: `3B id data` is kept (armed only), `21 id` gives it back
            sid, cell, cells = req[:1], req[1:2], self.cells[tx]
            if sid == b"\x10":
                reply = b"\x50" + req[1:2]
            elif sid in (b"\x3B", b"\x14", b"\x31", b"\x30"):
                if time.time() > self.armed_until:
                    self.send(DIAG_RESP, chan, struct.pack("<BBHHHI", 3, 9, 0, 0, 0, 0))
                    return
                if self.args.write_refuse and sid == b"\x3B":
                    reply = bytes.fromhex(self.args.write_refuse)
                elif sid == b"\x3B":
                    if tx == 0x752 and cell == b"\x02":     # the airbag: `3B 02 90 nn v` is a bit of `21 08`
                        bits = {1: (2, 0x01), 2: (2, 0x02), 5: (2, 0x10), 6: (2, 0x20), 7: (2, 0x40), 8: (2, 0x80)}
                        i, m = bits.get(req[3], (3, 0x01))
                        cells[8][i - 2] = cells[8][i - 2] | m if req[4] else cells[8][i - 2] & ~m
                    else:
                        cells[cell[0]] = bytearray(req[2:])
                    reply = b"\x7B" + cell
                else:
                    reply = bytes([sid[0] + 0x40]) + req[1:]
            elif sid == b"\x17":
                reply = b"\x57\x00"
            elif sid == b"\x21" and req[1:].hex().upper() == self.args.mute.upper():
                reply = b"\x7F\x21\x22"
            elif sid == b"\x21":
                reply = b"\x61" + cell + bytes(cells[cell[0]]) if cell[0] in cells else b"\x7F\x21\x12"
        if reply is None:
            self.send(DIAG_RESP, chan, struct.pack("<BBHHHI", 2, 0, 0, 0, 0, 0))
        else:
            self.send(DIAG_RESP, chan, struct.pack("<BBHHHI", 0, 0, len(reply), 0, 0, tx + 8) + reply)

    def fog_left(self):
        left = 20 - (time.time() - self.fog) if self.fog else 0
        if self.fog and left <= 0:
            self.fog, self.fog_why, left = None, 1, 0
        return left

    def fog_test(self, chan, op):
        """FOG_TEST (§14b): 0 stop, 1 start, 2 still here; the answer is how it stands."""
        if op == 1 and not self.fog:
            self.fog, self.fog_why = time.time(), 0
        elif op == 0 and self.fog:
            self.fog, self.fog_why = None, 2
        left = self.fog_left()
        ran = 20 - left if self.fog else 0
        self.send(FOG_STAT, chan, struct.pack("<BBBBBBHIHHHH", 1 if self.fog else 0, self.fog_why, 10 if self.fog else 0, 0, 0, 0,
                                              int(left * 1000), int(ran * 90), int(ran * 10), int(ran * 10), int(ran * 10), 0), quiet=op == 2)

    def can_stream(self, n):
        seq, t0 = 0, time.time()
        while self.alive and self.can == n:
            on = self.fog_left() > 0
            lit = on or time.time() < self.upc_until
            recs = [(0x60D, 0, bytes.fromhex("00060000287a0f00")), (0x625, 0, bytes([0x82, 0x68 if lit else 0x60, 0xD6, 0x11]))]
            if on:
                recs += [(0x60D, 1, bytes.fromhex("04070000287a0f00"))] * 9
            body = b"".join(struct.pack("<IIBB", i * 10000, cid, len(d), tx) + d.ljust(8, b"\0") for i, (cid, tx, d) in enumerate(recs))
            try:
                self.send(CAN_FRAMES, seq, struct.pack("<QIHH", int((time.time() - t0) * 1e6), 0, len(recs), 0) + body, quiet=True)
            except OSError:
                return
            seq = seq + 1 & 0xFFFF
            time.sleep(0.1)

    def frame(self, t, flags, chan, p):
        self.last = time.time()
        if t != PING:
            log("<-  %02X %s chan %d %d B %s" % (t, NAMES.get(t, "?"), chan, len(p), p[:80]))
        if t == HELLO:
            log("    app HELLO: %s" % p.decode("utf-8", "replace"))
            self.hello()
        elif not self.up:
            return
        elif t == PING:
            self.send(PONG, chan, p, quiet=True)
        elif t == HTTP_REQ:
            self.http.setdefault(chan, bytearray()).extend(p)
            if flags & FIN:
                self.http_req(chan, bytes(self.http.pop(chan)))
        elif t in (HTTP_CLOSE, 0x20, 0x72):   # no reply: a socket closed, the beat, ELM text
            pass
        elif t == 0x70:
            self.diag_req(chan, p)
        elif t == FOG_TEST and not self.args.no_fog:
            self.fog_test(chan, p[0])
        elif t == CAN_START:
            self.can += 1
            threading.Thread(target=self.can_stream, args=(self.can,), daemon=True).start()
            self.result(t, chan, OK)
        elif t == CAN_STOP:
            self.can += 1
            self.result(t, chan, OK)
        elif t in (LEDS, SIG_SET):
            self.result(t, chan, OK)
        else:
            self.result(t, chan, NO_CAP)

    def watchdog(self):
        while self.alive:
            time.sleep(0.5)
            # As the board: its "app gone" holds a session, which starts at HELLO
            # (an app slow to say HELLO after the connect is not gone).
            if self.up and time.time() - self.last > 3:
                log("app gone (3 s without a frame)")
                self.alive = False
                try:
                    self.c.close()
                except OSError:
                    pass
            elif self.up and self.args.alert and time.time() - self.t0 > (self.seq + 1) * self.args.alert:
                self.seq += 1
                ev = {"t": "alert", "seq": self.seq, "sig": "fuel_low", "value": 1, "text": "fake alert %d" % self.seq,
                      "agoMs": 0, "upMs": int((time.time() - self.t0) * 1000)}
                try:
                    self.send(EVENT, 0, json.dumps(ev).encode())
                except OSError:
                    pass

    def run(self):
        threading.Thread(target=self.watchdog, daemon=True).start()
        buf = b""
        pings = 0
        while self.alive:
            try:
                d = self.c.recv(16384)
            except OSError:
                break
            if not d:
                break
            buf += d
            while True:
                i = buf.find(b"MO")
                if i < 0:
                    buf = buf[-1:]
                    break
                buf = buf[i:]
                if len(buf) < 8:
                    break
                t, flags, chan, n = struct.unpack("<BBHH", buf[2:8])
                if n > 1024:
                    buf = buf[1:]
                    continue
                if len(buf) < 10 + n:
                    break
                if crc16(buf[2:8 + n]) != struct.unpack("<H", buf[8 + n:10 + n])[0]:
                    log("bad CRC")
                    buf = buf[1:]
                    continue
                p, buf = buf[8:8 + n], buf[10 + n:]
                if t == PING:
                    pings += 1
                    if pings % 10 == 0:
                        log("    %d PINGs" % pings)
                self.frame(t, flags, chan, p)
        self.alive = False
        log("session over")


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=7780)
    ap.add_argument("--name", default="MegaOpen-FAKE")
    ap.add_argument("--last-words", default="fake board: the run before ended cleanly")
    ap.add_argument("--moving", action="store_true", help="the car moves: /api/obd says standing false and refuses the arm")
    ap.add_argument("--alert", type=float, default=0, help="an alert EVENT every N s (0: none)")
    ap.add_argument("--write-refuse", default="", metavar="HEX", help="what the roof and the airbag answer to 3B xx, e.g. 7F3B33")
    ap.add_argument("--mute", default="", metavar="ID", help="the record the roof and the airbag refuse to give (7F 21 22), e.g. 0D")
    ap.add_argument("--engine", default="10088", choices=["10088", "10016", "10250"], help="pyren's block at 0x7E0 (the scenarios: 10016 the OBD tests, 10250 the injectors and the repairs)")
    ap.add_argument("--test-refuse", default="", help="the engine's reply to an actuator test (30 xx), hex (7F3022: conditions not met)")
    ap.add_argument("--codes", default="5702023520030060", help="the engine's reply to 17 FF 00, hex (570125024E: 2502 stored)")
    ap.add_argument("--live", default="", help="what /api/live answers: speed=50,ac_request=1,... (none: 404)")
    ap.add_argument("--a0", default="", help="the engine's reply to 21 A0, hex")
    ap.add_argument("--no-fog", action="store_true", help="a board without the 0x60D test (2.0.15): no `fog` cap, FOG_TEST no_cap")
    args = ap.parse_args()
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind((args.host, args.port))
    srv.listen(1)
    log("fake board on %s:%d (the emulator: 10.0.2.2:%d)" % (args.host, args.port, args.port))
    boot = 1
    try:
        while True:
            c, peer = srv.accept()
            c.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            log("client %s:%d" % peer)
            Session(c, args, boot).run()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    sys.exit(main())
