#!/usr/bin/env python3
"""Talk to the board over its USB link from a PC (docs/design/usb-link.md).

    pip install pyusb libusb-package
    python tools/usb_link.py hello
    python tools/usb_link.py get /api/status
    python tools/usb_link.py save DIR /api/status=status.json /api/health=health.json ...
                                              # several GETs in one session, each body whole into DIR
    python tools/usb_link.py bench            # time small requests and a ping
    python tools/usb_link.py events           # print alert events until ^C
    python tools/usb_link.py test fuel_low    # POST /api/alerts/test, then wait for the event
    python tools/usb_link.py cable [seconds]  # test a USB cable: echoes checked byte for byte, a verdict
    python tools/usb_link.py reboot [normal|recovery|main]   # MO REBOOT (protocol 3, mo-protocol-2.0.md §4)
    python tools/usb_link.py ota firmware.bin  # the main image through the recovery image (§5, §6)
    python tools/usb_link.py crash [prefix]   # the last boot's last words and /api/coredump into files

`ota` is what Companion does to update the board (MegaOpen 2.0): REBOOT
recovery when the main image answers, wait for the recovery image's HELLO_ACK
(`image: recovery`), OTA_BEGIN with the file's size and SHA-256, OTA_CHUNKs of
1020 bytes with up to 8 unanswered, OTA_END; the recovery image checks the
image, boots it, and the main image's HELLO_ACK is waited for and its build
printed. A refused chunk (`ota_offset`) resumes at the offset the board names.

`cable` sends PINGs of every size up to 1024 bytes, random bytes with a
sequence number, a few in flight, and checks every PONG against what was sent.
It counts lost and wrong echoes, CRC-bad frames, and drops of the device (each
one reconnected), and prints the throughput, the latency and one line: GOOD or
BAD and why. A frame the cable corrupts on the way in is dropped by the board's
CRC check and shows as lost; one corrupted on the way back fails the CRC here.
No HTTP during the test, and the firmware is not changed for it. It cannot measure the cable's voltage drop: a cable that browns the
board out shows as drops. Run one test per process: a process that exits
while the board is still answering leaves the board waiting 3 s (`cut`).

On Windows the t2can build's WinUSB descriptor (WebUSB on) binds the vendor
interface with no driver install; t2can_usbhid has none (Zadig, or a phone).
The same frames as the app (android/.../link/Frames.kt, UsbLink.kt). Under Git Bash
set MSYS_NO_PATHCONV=1, or /api/... arrives as a Windows path.
"""
import atexit
import errno
import json
import os
import queue
import random
import struct
import sys
import threading
import time

import usb.core
import usb.util

try:
    import libusb_package
    BACKEND = libusb_package.get_libusb1_backend()
except ImportError:
    BACKEND = None

VID = 0x303A
# The S3's ROM / USB-Serial-JTAG device (download mode, or a board whose image has
# no TinyUSB): same VID, no vendor interface, and Windows will not open it.
PID_JTAG = 0x1001


def find_board():
    """The first VID 303A device that is not the USB-Serial-JTAG one; MO_USB_SERIAL
    (the USB serial number, e.g. 80456B2CDAF8) picks one of several boards."""
    want = os.environ.get("MO_USB_SERIAL", "").strip().upper()
    for dev in usb.core.find(find_all=True, idVendor=VID, backend=BACKEND):
        if dev.idProduct == PID_JTAG:
            continue
        if want:
            try:
                sn = (usb.util.get_string(dev, dev.iSerialNumber) or "").upper()
            except (usb.core.USBError, ValueError):
                continue
            if sn != want:
                continue
        return dev
    return None


HELLO, PING, HTTP_REQ, HTTP_CLOSE = 0x01, 0x02, 0x10, 0x11
HELLO_ACK, PONG, HTTP_RESP, HTTP_FAIL, EVENT = 0x81, 0x82, 0x90, 0x91, 0xA0
REBOOT, LAST_WORDS, RESULT = 0x03, 0x84, 0x8F
OTA_BEGIN, OTA_CHUNK, OTA_END, OTA_ABORT = 0x50, 0x51, 0x52, 0x53
# RESULT codes (mo-protocol-2.0.md §15).
RESULT_NAMES = ["ok", "bad", "busy", "no_cap", "range", "gone", "state", "ota_offset", "ota_size",
                "ota_sha", "ota_image", "ota_short", "flash", "sig_unknown", "no_main", "no_slot"]
OTA_CHUNK_MAX = 1020
OTA_WINDOW = 8
FIN = 1
CRLF = bytes([13, 10])


def crc16(data, crc=0xFFFF):
    for b in data:
        crc ^= b << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021) & 0xFFFF if crc & 0x8000 else (crc << 1) & 0xFFFF
    return crc


def encode(t, flags, chan, payload=b""):
    body = struct.pack("<BBHH", t, flags, chan, len(payload)) + payload
    return b"MO" + body + struct.pack("<H", crc16(body))


def complete(resp):
    """True once resp holds a whole HTTP response (Content-Length or chunked)."""
    head, sep, body = resp.partition(CRLF + CRLF)
    if not sep:
        return False
    hdr = {}
    for line in head.decode("latin-1").split(CRLF.decode())[1:]:
        k, _, v = line.partition(":")
        hdr[k.strip().lower()] = v.strip()
    if hdr.get("transfer-encoding", "").lower() == "chunked":
        rest = body
        while True:
            size, sep, rest = rest.partition(CRLF)
            if not sep:
                return False
            n = int(size.split(b";")[0] or b"0", 16)
            if n == 0:
                return rest.startswith(CRLF) or (CRLF + CRLF) in rest
            if len(rest) < n + 2:
                return False
            rest = rest[n + 2:]
    if "content-length" in hdr:
        return len(body) >= int(hdr["content-length"])
    return False


def split(resp):
    head, _, body = resp.partition(CRLF + CRLF)
    lines = head.decode("latin-1").split(CRLF.decode())
    hdr = {k.strip().lower(): v.strip() for k, _, v in (l.partition(":") for l in lines[1:])}
    if hdr.get("transfer-encoding", "").lower() == "chunked":
        out, rest = b"", body
        while rest:
            size, _, rest = rest.partition(CRLF)
            n = int(size.split(b";")[0] or b"0", 16)
            if n == 0:
                break
            out += rest[:n]
            rest = rest[n + 2:]
        body = out
    return lines[0], hdr, body


# Links not closed yet: closed at exit. A `sys.exit` on a refusal (OTA_END
# refused, chunk refused) left the reader in a libusb read while Python
# tore down, and the process died with a segfault (exit 139/127, 6 of 20
# runs on the bench, 2026-12-16).
_OPEN = set()


class Link:
    def __init__(self):
        dev = find_board()
        if dev is None:
            sys.exit("no MegaOpen board on USB (VID 303A)")
        cfg = dev.get_active_configuration()
        itf = usb.util.find_descriptor(cfg, bInterfaceClass=0xFF)
        if itf is None:
            sys.exit("the board has no vendor interface (an old build?)")
        usb.util.claim_interface(dev, itf.bInterfaceNumber)
        self.dev = dev
        out_ = lambda e: usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_OUT
        self.ep_out = usb.util.find_descriptor(itf, custom_match=out_)
        self.ep_in = usb.util.find_descriptor(itf, custom_match=lambda e: not out_(e))
        self.wlock = threading.Lock()
        self.ctl = queue.Queue()
        self.events = queue.Queue()
        self.chans = {}
        self.results = queue.Queue()   # (chan, request type, code, arg)
        # Protocol 2: a request's number rides above the channel in `chan`. It
        # starts anywhere, so a new process does not take the last one's frames.
        self.reqn = random.randint(1, 4095)
        self.bad = 0
        self.lastwords = bytearray()   # LAST_WORDS frames after HELLO_ACK
        self.stopping = threading.Event()
        self.halts = 0        # pipes WinUSB halted and we cleared
        self.died = ""        # why the reader stopped ("" running)
        self.t0 = time.time()
        self.reader = threading.Thread(target=self._read, daemon=True)
        self.reader.start()
        _OPEN.add(self)

    def send(self, t, flags=FIN, chan=0, payload=b""):
        f = encode(t, flags, chan, payload)
        with self.wlock:
            try:
                self.ep_out.write(f, timeout=2000)
            except usb.core.USBError as e:
                # WinUSB halts a pipe on a transaction error and leaves it
                # halted (no AUTO_CLEAR_STALL): every later write fails with
                # `Pipe error` until it is cleared. Clear it once, send again.
                if e.errno != errno.EPIPE and e.backend_error_code != -9:
                    raise
                self.halts += 1
                print("[usb_link] OUT pipe halted (%s): cleared, frame sent again" % e, file=sys.stderr)
                self.dev.clear_halt(self.ep_out)
                self.ep_out.write(f, timeout=2000)

    def _read(self):
        buf = b""
        while not self.stopping.is_set():
            try:
                buf += bytes(self.ep_in.read(16384, timeout=200))
            except usb.core.USBTimeoutError:
                continue
            except usb.core.USBError as e:
                if (e.errno == errno.EPIPE or e.backend_error_code == -9) and not self.stopping.is_set():
                    # The same for IN: cleared, reading goes on.
                    self.halts += 1
                    print("[usb_link] IN pipe halted (%s): cleared" % e, file=sys.stderr)
                    try:
                        # Not while a write is in flight (a clear of IN in
                        # the middle of a chunk's write left OUT deaf; bench
                        # 2026-12-16).
                        with self.wlock:
                            self.dev.clear_halt(self.ep_in)
                        continue
                    except usb.core.USBError as e2:
                        e = e2
                # Said where it matters (no RESULT, no answer): a reader that
                # stopped quietly looked like a board that did not answer.
                self.died = "%s (errno %s, libusb %s) at %.1f s" % (e, e.errno, e.backend_error_code,
                                                                     time.time() - self.t0)
                return
            while True:
                # Skips the board's filler 0x00 after a frame of 64*k bytes
                # (a USB read ends on a short packet; LinkFrame.h usbFiller).
                i = buf.find(b"MO")
                if i < 0:
                    buf = buf[-1:]
                    break
                buf = buf[i:]
                if len(buf) < 8:
                    break
                t, flags, chan, n = struct.unpack("<BBHH", buf[2:8])
                if n > 1024:
                    buf = buf[1:]; self.bad += 1; continue
                if len(buf) < 10 + n:
                    break
                (crc,) = struct.unpack("<H", buf[8 + n:10 + n])
                if crc16(buf[2:8 + n]) != crc:
                    buf = buf[1:]; self.bad += 1; continue
                p = buf[8:8 + n]
                buf = buf[10 + n:]
                self._frame(t, flags, chan, p)

    def _frame(self, t, flags, chan, p):
        if t in (HTTP_RESP, HTTP_FAIL):
            self.chans.setdefault(chan & 0x0F, queue.Queue()).put((chan, t, flags, p))
        elif t == EVENT:
            self.events.put(p)
        elif t == LAST_WORDS:
            self.lastwords.extend(p)
        elif t in (HELLO_ACK, PONG):
            self.ctl.put((t, p))
        elif t == RESULT and len(p) >= 8:
            rt, code, _, arg = struct.unpack("<BBHI", p[:8])
            self.results.put((chan, rt, code, arg))

    # ---- control and HTTP ----------------------------------------------------
    def hello(self):
        p = {"app": "usb_link.py"}
        self.send(HELLO, payload=json.dumps(p).encode())
        try:
            t, p = self.ctl.get(timeout=3)
        except queue.Empty:
            # The reader first (close()): exiting with its libusb read in
            # flight crashed the process (0xC0000374 / 0xC0000005, bench
            # 2026-12-15), and the next run met a board mid-frame.
            close(self)
            sys.exit("no HELLO reply")
        # The board's name is its own bytes: a bad one must not stop the tool
        # (an old main's HELLO held control characters: strict=False).
        return json.loads(p.decode("utf-8", "replace"), strict=False)

    def request(self, method, path, body=b"", ctype=None, chan=0, timeout_s=10):
        head = "%s %s HTTP/1.1\r\nHost: 127.0.0.1\r\nX-MegaOpen: 1\r\n" % (method, path)
        if body or method == "POST":
            head += "Content-Length: %d\r\n" % len(body)
            if ctype:
                head += "Content-Type: %s\r\n" % ctype
        data = head.encode() + CRLF + body
        q = self.chans.setdefault(chan, queue.Queue())
        self.reqn = self.reqn % 4095 + 1
        tag = chan | self.reqn << 4
        for i in range(0, len(data), 1024):
            self.send(HTTP_REQ, FIN if i + 1024 >= len(data) else 0, tag, data[i:i + 1024])
        out = b""
        end = time.time() + timeout_s
        while time.time() < end:
            try:
                got, t, flags, p = q.get(timeout=0.2)
            except queue.Empty:
                continue
            # Late frames of an earlier request: its answer after a timeout, or
            # the `91 timeout` of a channel the board closed for 15 s of quiet.
            if got != tag:
                continue
            if t == HTTP_FAIL:
                raise RuntimeError("link FAIL: %s" % p.decode("utf-8", "replace"))
            out += p
            # The server keeps the connection: the response ends where its
            # framing says. The channel stays open for the next request.
            if flags & FIN or complete(out):
                return out
        # The board drops the socket, so the next request does not ride it.
        self.send(HTTP_CLOSE, FIN, tag)
        raise RuntimeError("no end of response (%d bytes)" % len(out))

    def get_json(self, path):
        return json.loads(split(self.request("GET", path))[2])

    def post_json(self, path, obj):
        return split(self.request("POST", path, json.dumps(obj).encode(), "application/json"))


def cable(seconds):
    """Test the cable between this PC and the board; see the docstring above."""
    # Sizes: the 64-byte packet edges (a frame is 10 bytes + payload), and the rest at random.
    edges = [0, 1, 53, 54, 55, 117, 118, 119, 502, 1014, 1024]
    window = 4
    link = Link()
    info = link.hello()
    print("HELLO", info)
    # The recovery image answers frames of at most 512 payload bytes (its
    # queue's slot; a bigger PONG is dropped there and read here as "lost").
    top = 512 if info.get("image") == "recovery" else 1024
    edges = [e for e in edges if e <= top]
    sent = ok = wrong = lost = drops = 0
    crc_bad = 0            # this PC's CRC failures, summed over reconnects
    up = down = 0
    lat = []
    inflight = {}          # seq -> (payload, t0)
    seq = 0
    t_end = time.time() + seconds
    t_start = time.time()
    last_print = t_start

    def reconnect():
        nonlocal link, crc_bad
        crc_bad += link.bad
        usb.util.dispose_resources(link.dev)   # free the claim, or the new Link cannot take it
        for _ in range(40):
            time.sleep(0.5)
            try:
                link = Link()
                link.hello()
                return True
            except (SystemExit, Exception):
                continue
        return False

    while time.time() < t_end or inflight:
        # Fill the window while there is time left.
        while len(inflight) < window and time.time() < t_end:
            n = random.choice(edges) if random.random() < 0.3 else random.randint(4, top)
            n = max(n, 4)
            payload = struct.pack("<I", seq) + os.urandom(n - 4)
            try:
                link.send(PING, payload=payload)
            except usb.core.USBTimeoutError:
                # Still on the bus, but it takes nothing for 2 s: the board's
                # side, not a cut wire (a cable fault drops the device).
                print("BAD: the board stopped taking data (%d sent, %d ok); replug it and run again" % (sent, ok))
                return 1
            except usb.core.USBError:
                drops += 1
                print("  the board dropped off USB; reconnecting ...")
                lost += len(inflight)
                inflight.clear()
                if not reconnect():
                    print("BAD: the board did not come back on USB")
                    return 1
                continue
            inflight[seq] = (payload, time.time())
            sent += 1
            up += len(payload) + 10
            seq += 1
        # One answer, or a timeout for the oldest.
        try:
            t, p = link.ctl.get(timeout=0.5)
        except queue.Empty:
            t = None
        now = time.time()
        if t == PONG and len(p) >= 4:
            (k,) = struct.unpack("<I", p[:4])
            if k in inflight:
                payload, t0 = inflight.pop(k)
                down += len(p) + 10
                if p == payload:
                    ok += 1
                    lat.append((now - t0) * 1000)
                else:
                    wrong += 1
            else:
                wrong += 1     # an echo of nothing sent, or a mangled sequence number
        for k in [k for k, (_, t0) in inflight.items() if now - t0 > 2.0]:
            inflight.pop(k)
            lost += 1
        if now - last_print >= 5:
            last_print = now
            el = now - t_start
            print("  %4.0f s: %d sent, %d ok, %d lost, %d wrong, %.0f kB/s" %
                  (el, sent, ok, lost, wrong, (up + down) / el / 1024))
    el = time.time() - t_start
    crc_bad += link.bad
    lat.sort()
    pct = lambda q: lat[min(len(lat) - 1, int(len(lat) * q))] if lat else 0
    print()
    print("cable test, %.0f s: %d pings of 4..1024 bytes, %.1f MB both ways, %.0f kB/s" %
          (el, sent, (up + down) / 1e6, (up + down) / el / 1024))
    print("  echoes ok       %d" % ok)
    print("  lost            %d" % lost)
    print("  wrong bytes     %d" % wrong)
    print("  CRC-bad frames  %d" % crc_bad)
    print("  USB drops       %d" % drops)
    print("  latency         p50 %.1f ms, p99 %.1f ms, max %.1f ms" % (pct(0.5), pct(0.99), lat[-1] if lat else 0))
    why = []
    if drops: why.append("%d drop(s) off USB" % drops)
    if lost: why.append("%d lost" % lost)
    if wrong: why.append("%d wrong echo(es)" % wrong)
    if crc_bad: why.append("%d CRC error(s)" % crc_bad)
    if not ok: why.append("no echo at all")
    print()
    print("GOOD: every echo came back intact" if not why else "BAD: " + ", ".join(why))
    return 0 if not why else 1


def result_name(code):
    return RESULT_NAMES[code] if code < len(RESULT_NAMES) else str(code)


def wait_result(link, chan, timeout=10):
    """The RESULT for request `chan`: (code, arg); exits on silence."""
    end = time.time() + timeout
    while time.time() < end:
        try:
            c, _, code, arg = link.results.get(timeout=0.5)
        except queue.Empty:
            continue
        if c == chan:
            return code, arg
    sys.exit("no RESULT for request %d%s" % (chan, "; the reader stopped: " + link.died if link.died else ""))


def reconnect(wait_s=30):
    """A new Link once the board is back on USB after a restart, and its HELLO_ACK."""
    end = time.time() + wait_s
    time.sleep(1.0)
    while time.time() < end:
        # The board re-enumerates (once or twice after an OTA): a device that
        # goes away under the open or the HELLO is retried, not fatal.
        link = None
        try:
            link = Link()
            return link, link.hello()
        except (SystemExit, usb.core.USBError, ValueError, NotImplementedError):
            if link is not None:
                close(link)
            time.sleep(0.5)
    sys.exit("the board did not come back on USB in %d s" % wait_s)


def close(link):
    """Stop the reader first: libusb freed under a read in flight corrupts the
    heap (an access violation, exit 127, at the next device scan)."""
    _OPEN.discard(link)
    link.stopping.set()
    if link.reader is not threading.current_thread():
        link.reader.join(2)
    try:
        usb.util.dispose_resources(link.dev)
    except usb.core.USBError:
        pass


@atexit.register
def _close_all():
    for link in list(_OPEN):
        close(link)


def reboot(link, to):
    chan = random.randint(1, 65535)
    link.send(REBOOT, chan=chan, payload=bytes([to]))
    code, _ = wait_result(link, chan, 5)
    return code


def ota(link, info, path):
    """The main image through the recovery image (mo-protocol-2.0.md §5, §6)."""
    import hashlib
    data = open(path, "rb").read()
    sha = hashlib.sha256(data).digest()
    if info.get("image") != "recovery":
        try:
            code = reboot(link, 1)
        except SystemExit as e:
            # A slow host can miss the answer (the board waits up to 5 s for
            # it, Link::REBOOT_MAX_MS): what comes back says whether it went.
            print("%s: checking what comes back" % e)
            code = 0
        if code:
            sys.exit("REBOOT recovery refused: %s" % result_name(code))
        print("restarting into recovery...")
        close(link)
        link, info = reconnect()
        print("HELLO", info)
        if info.get("image") != "recovery":
            sys.exit("the board came back as %s, not recovery" % info.get("image"))
    # A transfer the USB link broke (bench 2026-12-15: `Pipe error` on a
    # chunk with the PC loaded; the recovery restarts itself 10-30 s later)
    # starts again from a new HELLO, OTA_TRIES times in all. Each retry is
    # printed: a run that needed one is not a clean run.
    for attempt in range(1, OTA_TRIES + 1):
        try:
            return _transfer(link, data, sha)
        except (usb.core.USBError, LinkLost) as e:
            if attempt == OTA_TRIES:
                sys.exit("the transfer broke %d times; last: %s" % (attempt, e))
            # The board keeps the transfer (it leaves the bus for a moment when
            # the link wedges): the same OTA_BEGIN goes on where it stopped.
            print("RETRY %d: the link broke (%s); reconnecting, the board goes on from what it has" % (attempt, e))
            close(link)
            link, info = reconnect(120)
            print("HELLO", info)
            if info.get("image") != "recovery":
                sys.exit("the board came back as %s, not recovery" % info.get("image"))


OTA_TRIES = 3


class LinkLost(Exception):
    pass


def _transfer(link, data, sha):
    chan = random.randint(1, 30000)
    link.send(OTA_BEGIN, chan=chan, payload=struct.pack("<I", len(data)) + sha)
    code, arg = wait_result(link, chan)
    if code:
        sys.exit("OTA_BEGIN refused: %s (arg %d)" % (result_name(code), arg))
    print("slot %d bytes; sending %d" % (arg, len(data)))
    t0 = time.time()
    off = 0
    out = {}          # chan -> offset of a chunk sent and not answered
    done = 0          # bytes the board confirmed
    shown = 0         # tenths printed
    while done < len(data):
        while off < len(data) and len(out) < OTA_WINDOW:
            chan += 1
            n = min(OTA_CHUNK_MAX, len(data) - off)
            link.send(OTA_CHUNK, chan=chan, payload=struct.pack("<I", off) + data[off:off + n])
            out[chan] = off
            off += n
        try:
            c, _, code, arg = link.results.get(timeout=10)
        except queue.Empty:
            raise LinkLost("no answer to the chunks at %d%s" % (done, "; the reader stopped: " + link.died if link.died else ""))
        if c not in out:
            continue
        del out[c]
        if code == 0:
            done = max(done, arg)
            if done * 10 // len(data) > shown:
                shown = done * 10 // len(data)
                print("  %3d%%  %d kB/s" % (done * 100 // len(data), done / max(time.time() - t0, 0.001) / 1024))
        elif RESULT_NAMES[code] == "ota_offset":
            # Out of order: drop what is in flight and go on from the board's offset.
            for k in list(out):
                try:
                    link.results.get(timeout=5)
                except queue.Empty:
                    pass
                out.pop(k, None)
            off = done = arg
        else:
            sys.exit("chunk refused: %s (arg %d)" % (result_name(code), arg))
    chan += 1
    link.send(OTA_END, chan=chan)
    code, arg = wait_result(link, chan, 30)
    if code:
        sys.exit("OTA_END refused: %s (arg %d); the recovery image stays" % (result_name(code), arg))
    print("written and checked in %.1f s; the main image starts" % (time.time() - t0))
    close(link)
    link, info = reconnect(60)
    print("HELLO", info)
    return link


def main():
    # A board's text on a cp1252 console must not end the run.
    for f in (sys.stdout, sys.stderr):
        try:
            f.reconfigure(errors="backslashreplace")
        except AttributeError:
            pass
    cmd = sys.argv[1] if len(sys.argv) > 1 else "hello"
    if cmd == "cable":
        sys.exit(cable(int(sys.argv[2]) if len(sys.argv) > 2 else 30))
    link = Link()
    info = link.hello()
    print("HELLO", info)
    if cmd == "reboot":
        to = {"normal": 0, "recovery": 1, "main": 2}[sys.argv[2] if len(sys.argv) > 2 else "normal"]
        print("REBOOT:", result_name(reboot(link, to)))
    elif cmd == "ota":
        if len(sys.argv) < 3:
            sys.exit("usage: usb_link.py ota firmware.bin")
        link = ota(link, info, sys.argv[2])
    elif cmd == "crash":
        # The last boot's last words (sent after HELLO_ACK) and the coredump,
        # into <prefix>-lastwords.txt and <prefix>-coredump.bin.
        out = sys.argv[2] if len(sys.argv) > 2 else "crash"
        time.sleep(2)
        open(out + "-lastwords.txt", "wb").write(bytes(link.lastwords))
        print("last words: %d bytes" % len(link.lastwords))
        status, hdr, body = split(link.request("GET", "/api/coredump", timeout_s=60))
        print("coredump:", status, "%d bytes" % len(body))
        if status.split()[1:2] == ["200"]:
            open(out + "-coredump.bin", "wb").write(body)
    elif cmd == "save":
        # GETs in one session (tools/car_report.sh): each body whole into DIR/file,
        # one "path code bytes" line each; the last words into DIR/lastwords.txt.
        # /api/logs: every page of the ring, one JSON page a line.
        out = sys.argv[2]
        os.makedirs(out, exist_ok=True)
        time.sleep(1)
        open(os.path.join(out, "lastwords.txt"), "wb").write(bytes(link.lastwords))
        for spec in sys.argv[3:]:
            path, _, name = spec.rpartition("=") if "=" in spec else (spec, "", "")
            try:
                if path == "/api/logs":
                    # The log ring, 200 lines a page: follow "next" while "more"; one page a line.
                    pages, since = [], 0
                    for _ in range(100):
                        status, hdr, page = split(link.request("GET", "/api/logs?since=%d" % since, timeout_s=20))
                        pages.append(page)
                        j = json.loads(page)
                        if not j.get("more") or j.get("next", since) == since:
                            break
                        since = j["next"]
                    body = b"\n".join(pages) + b"\n"
                else:
                    status, hdr, body = split(link.request("GET", path, timeout_s=20))
            except Exception as e:
                print(path, "000", type(e).__name__)
                continue
            open(os.path.join(out, name or path.strip("/").replace("/", "_")), "wb").write(body)
            print(path, (status.split() + ["000", "000"])[1], len(body))
    elif cmd == "get":
        status, hdr, body = split(link.request("GET", sys.argv[2]))
        print(status)
        print(body.decode("utf-8", "replace")[:4000])
    elif cmd == "bench":
        t0 = time.time()
        for _ in range(20):
            link.request("GET", "/api/status")
        print("small request round trip: %.0f ms" % ((time.time() - t0) / 20 * 1000))
        t0 = time.time()
        link.send(PING, payload=b"x")
        link.ctl.get(timeout=2)
        print("ping: %.1f ms" % ((time.time() - t0) * 1000))
    elif cmd == "test":
        sig = sys.argv[2] if len(sys.argv) > 2 else "drive_no_lights"
        print(link.post_json("/api/alerts/test", {"sig": sig})[0])
        try:
            print("EVENT", link.events.get(timeout=3).decode("utf-8", "replace"))
        except queue.Empty:
            print("EVENT none")
    elif cmd == "events":
        while True:
            link.send(PING, payload=b"")
            try:
                print(time.strftime("%H:%M:%S"), link.events.get(timeout=1).decode("utf-8", "replace"))
            except queue.Empty:
                pass
    elif cmd == "watch":
        # The board's status over the link every 5 s, for N s.
        end = time.time() + (int(sys.argv[2]) if len(sys.argv) > 2 else 60)
        while time.time() < end:
            st = link.get_json("/api/status")
            print(time.strftime("%H:%M:%S"), "heap", st.get("heap"), "up", st.get("uptimeMs"))
            for _ in range(5):
                link.send(PING, payload=b"")
                time.sleep(1)
    print("bad frames:", link.bad, "| halts cleared:", link.halts, "| reader:", link.died or "running")
    close(link)


if __name__ == "__main__":
    main()
