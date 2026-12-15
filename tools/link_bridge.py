#!/usr/bin/env python3
"""The board's USB link on a TCP port, for Companion in the Android emulator
(docs/design/bench-avd.md).

    pip install pyusb libusb-package
    py -3 tools/link_bridge.py                 # 127.0.0.1:7780, board 303A:80C3
    py -3 tools/link_bridge.py --port 7781 --pid 0x80C3

The emulator cannot reach a USB device on Windows, so this script opens the
board's MO vendor interface (as tools/usb_link.py does, WinUSB, no driver
install) and passes its bytes both ways, unchanged, to one TCP client: the
debug app's TcpPipe at 10.0.2.2:<port>. A new client replaces the one before
(the app reconnecting after its socket died). The port listens only while
the board is open: with the board off USB a connect is refused, as the head
unit finds no device. When it leaves USB (a reset, a flash) the client is
dropped, as an unplug drops the head unit's session, and the board is opened
(and the port listens) again once it is back.

It never parses or alters the stream: the frame counts in its log lines come
from a copy (and include the board's filler byte as nothing). Bytes the board
sends while no client is there are read and dropped, so its IN endpoint never
stalls; the board's session ends by its own 3 s "app gone".
"""
import argparse
import socket
import struct
import sys
import threading
import time

import usb.core
import usb.util

from usb_link import BACKEND, VID, crc16   # the same libusb backend and CRC as the PC's link tool


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


class Counter:
    """Counts whole, CRC-good MO frames in a copy of one direction's bytes (the log only)."""

    def __init__(self):
        self.buf = b""
        self.frames = 0
        self.bytes = 0
        self.types = {}

    def feed(self, data):
        self.bytes += len(data)
        buf = self.buf + data
        while True:
            i = buf.find(b"MO")
            if i < 0:
                buf = buf[-1:]
                break
            buf = buf[i:]
            if len(buf) < 8:
                break
            t, _, _, n = struct.unpack("<BBHH", buf[2:8])
            if n > 1024:
                buf = buf[1:]
                continue
            if len(buf) < 10 + n:
                break
            if crc16(buf[2:8 + n]) != struct.unpack("<H", buf[8 + n:10 + n])[0]:
                buf = buf[1:]
                continue
            self.frames += 1
            self.types[t] = self.types.get(t, 0) + 1
            buf = buf[10 + n:]
        self.buf = buf[-(10 + 1024):]

    def reset(self):
        self.buf = b""


class Board:
    """The vendor interface's two bulk endpoints (usb_link.py's Link, without the frames)."""

    def __init__(self, vid, pid):
        dev = usb.core.find(idVendor=vid, idProduct=pid, backend=BACKEND)
        if dev is None:
            raise LookupError("no board on USB (%04X:%04X)" % (vid, pid))
        cfg = dev.get_active_configuration()
        itf = usb.util.find_descriptor(cfg, bInterfaceClass=0xFF)
        if itf is None:
            raise LookupError("the board has no vendor interface (an old build?)")
        usb.util.claim_interface(dev, itf.bInterfaceNumber)
        out_ = lambda e: usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_OUT
        self.dev = dev
        self.ep_out = usb.util.find_descriptor(itf, custom_match=out_)
        self.ep_in = usb.util.find_descriptor(itf, custom_match=lambda e: not out_(e))
        self.wlock = threading.Lock()

    def read(self):
        """Bytes from the board, b"" on a quiet 200 ms; USBError when it left."""
        try:
            return bytes(self.ep_in.read(16384, timeout=200))
        except usb.core.USBTimeoutError:
            return b""

    def write(self, data):
        with self.wlock:
            at = 0
            while at < len(data):
                at += self.ep_out.write(data[at:], timeout=2000)

    def close(self):
        try:
            usb.util.dispose_resources(self.dev)
        except Exception:
            pass


class Bridge:
    def __init__(self, args):
        self.args = args
        self.board = None
        self.client = None
        self.lock = threading.Lock()
        self.down = Counter()    # board -> app
        self.up = Counter()      # app -> board
        self.dropped = 0         # board bytes with no client
        self.clients = 0

    # ---- the board -----------------------------------------------------------
    def usb_loop(self):
        said = None
        while True:
            try:
                b = Board(self.args.vid, self.args.pid)
            except Exception as e:
                if str(e) != said:
                    log("usb: %s; trying every second" % e)
                    said = str(e)
                time.sleep(1)
                continue
            said = None
            log("usb: board open (%04X:%04X)" % (self.args.vid, self.args.pid))
            with self.lock:
                self.board = b
            srv = self.listen()
            try:
                while True:
                    data = b.read()
                    if not data:
                        continue
                    c = self.client
                    if c is None:
                        self.dropped += len(data)
                        continue
                    self.down.feed(data)
                    try:
                        c.sendall(data)
                    except OSError:
                        self.drop(c, "client gone on send")
            except usb.core.USBError as e:
                log("usb: the board left (%s)" % e)
            with self.lock:
                self.board = None
            srv.close()
            log("tcp: not listening while the board is off USB")
            b.close()
            # As an unplug on the head unit: the session ends, the app connects again.
            c = self.client
            if c is not None:
                self.drop(c, "the board left USB")

    # ---- the app -------------------------------------------------------------
    def drop(self, c, why):
        with self.lock:
            if self.client is not c:
                return
            self.client = None
        try:
            c.close()
        except OSError:
            pass
        log("tcp: client dropped: %s" % why)

    def client_loop(self, c, peer):
        while True:
            try:
                data = c.recv(16384)
            except OSError:
                data = b""
            if not data:
                self.drop(c, "closed by %s:%d" % peer)
                return
            if self.client is not c:
                return
            b = self.board
            if b is None:
                self.drop(c, "no board")
                return
            self.up.feed(data)
            try:
                b.write(data)
            except usb.core.USBError as e:
                # the USB loop sees the board leave and drops the client
                log("usb: write failed (%s)" % e)

    def listen(self):
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind((self.args.host, self.args.port))
        srv.listen(2)
        log("tcp: listening on %s:%d (the emulator: 10.0.2.2:%d)" % (self.args.host, self.args.port, self.args.port))
        threading.Thread(target=self.accept_loop, args=(srv,), daemon=True).start()
        return srv

    def accept_loop(self, srv):
        while True:
            try:
                c, peer = srv.accept()
            except OSError:
                return    # closed: the board left
            if self.board is None:
                c.close()
                continue
            c.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            old = self.client
            if old is not None:
                self.drop(old, "replaced by a new client")
            with self.lock:
                self.client = c
                self.clients += 1
            self.down.reset()
            self.up.reset()
            log("tcp: client %s:%d" % peer)
            threading.Thread(target=self.client_loop, args=(c, peer), daemon=True).start()

    def serve(self):
        threading.Thread(target=self.stats_loop, daemon=True).start()
        self.usb_loop()

    def stats_loop(self):
        last = None
        while True:
            time.sleep(self.args.stats)
            now = (self.up.frames, self.down.frames, self.dropped)
            if now == last:
                continue
            last = now
            log("[bridge] app->board %d frames %d B | board->app %d frames %d B | dropped %d B | clients %d%s" % (
                self.up.frames, self.up.bytes, self.down.frames, self.down.bytes, self.dropped, self.clients,
                "" if self.client else " (none now)"))


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--host", default="127.0.0.1", help="listen address (default 127.0.0.1: the emulator reaches it as 10.0.2.2)")
    ap.add_argument("--port", type=int, default=7780)
    ap.add_argument("--vid", type=lambda s: int(s, 0), default=VID)
    ap.add_argument("--pid", type=lambda s: int(s, 0), default=0x80C3)
    ap.add_argument("--stats", type=float, default=10.0, help="seconds between the count lines")
    args = ap.parse_args()
    try:
        Bridge(args).serve()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    sys.exit(main())
