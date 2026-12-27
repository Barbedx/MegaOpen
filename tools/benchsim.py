#!/usr/bin/env python3
"""benchsim.py - drive the bench emulator (env:benchsim, docs/design/benchsim.md).

The emulator is a SECOND T-2CAN that plays the car (CAN A) and the AFFA3 panel
(CAN B) toward a MegaOpen board on the desk. This script talks to it over its
USB console (the S3's USB-Serial-JTAG, VID 303A PID 1001) or over WiFi
(/cmd, /log), streams a capture into it, flashes it, and runs a smoke test.

    benchsim.py ports                               every USB serial port, which board it is
    benchsim.py flash --ota IP [--bin F]            OTA benchsim onto a board (MegaOpen's /ota or benchsim's /update)
    benchsim.py flash --port COMx [--bin F]         USB (pio upload); refused for a protected board
    benchsim.py restore --ota IP --bin MEGAOPEN.bin back to MegaOpen through benchsim's /update
    benchsim.py cmd  (--port COMx | --ip IP) "stats"
    benchsim.py watch (--port COMx | --ip IP)       print the emulator's lines until ^C
    benchsim.py replay (--port COMx | --ip IP) FILE... [--speed 1.0] [--bus 0] [--loop]
    benchsim.py test (--port COMx | --ip IP) [--dut http://IP] [--quick]

PROTECTED BOARDS (default: mo-4580, the owner's car board; add more with
--protect mo-XXXX or BENCHSIM_PROTECT=mo-AAAA,mo-BBBB) are never flashed, reset
or written to: a USB port is identified by its USB serial number (the chip's
MAC, from which MegaOpen names a board mo-XXXX: the MAC's first two bytes,
swapped), a WiFi board by its /api/status. A board this script cannot identify
is refused too.

FILE for replay: a MegaOpen capture (/cap/NNNN.bin, MOCAP1 or MOCAP2, read
with tools/can_dump.py; --bus picks the car's bus 0) or candump text
("(ts) can0 181#0011..." or "181#0011..."). Frames are paced by their own
timestamps (--speed 2 = twice as fast) and sent as `f <id> <hex>` lines after
`mode replay`.

`test` prints one PASS/FAIL line per check and exits 1 on any FAIL. With
--dut it also reads the MegaOpen board's /api/health and /api/diag (GETs only).
"""
import argparse
import hashlib
import json
import os
import queue
import re
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
DEFAULT_PROTECT = {"mo-4580"}


def protected():
    s = set(DEFAULT_PROTECT)
    for n in os.environ.get("BENCHSIM_PROTECT", "").split(","):
        if n.strip():
            s.add(n.strip().lower())
    return {x.lower() for x in s}


# ---- which board is which ------------------------------------------------------------

def name_from_usb_serial(sn):
    """MegaOpen's mo-XXXX from a USB serial number: TinyUSB gives the MAC as
    12 hex digits, the ROM's USB-Serial-JTAG as aa:bb:cc:dd:ee:ff. The name is
    (efuse MAC & 0xFFFF) printed %04X, i.e. MAC byte 1 then byte 0."""
    if not sn:
        return None
    h = re.sub(r"[^0-9A-Fa-f]", "", sn)
    if len(h) != 12:
        return None
    mac = bytes.fromhex(h)
    return "mo-%02X%02X" % (mac[1], mac[0])


def list_ports():
    from serial.tools import list_ports as lp
    out = []
    for p in lp.comports():
        if p.vid != 0x303A:
            continue
        kind = {0x1001: "usb-serial-jtag (benchsim, or a board in download mode)",
                0x80C3: "MegaOpen (TinyUSB)"}.get(p.pid, "pid %04X" % (p.pid or 0))
        out.append((p.device, p.pid, p.serial_number, name_from_usb_serial(p.serial_number), kind))
    return out


def cmd_ports(a):
    prot = protected()
    for dev, pid, sn, name, kind in list_ports():
        mark = "PROTECTED - never flashed" if name and name.lower() in prot else ""
        print("%-6s %s serial=%s name=%s %s" % (dev, kind, sn, name, mark))


def check_port(port):
    """The name of the board on a USB port, or exit if it is protected or unknown."""
    for dev, pid, sn, name, kind in list_ports():
        if dev.upper() == port.upper():
            if not name:
                sys.exit("REFUSED: %s has no MAC serial number; cannot tell which board it is" % port)
            if name.lower() in protected():
                sys.exit("REFUSED: %s is %s, a protected board" % (port, name))
            return name
    sys.exit("REFUSED: %s is not an Espressif USB port (VID 303A) on this PC" % port)


def http_json(url, timeout=5, tries=3):
    for i in range(tries):
        try:
            with urllib.request.urlopen(url, timeout=timeout) as r:
                return json.loads(r.read().decode("utf-8", "replace"))
        except Exception:
            if i == tries - 1:
                raise
            time.sleep(1)


def board_at(ip):
    """(kind, name) of the board at ip: ("megaopen", "mo-XXXX") or ("benchsim", "mo-XXXX")."""
    st = http_json("http://%s/api/status" % ip)
    if st.get("app") == "benchsim":
        return "benchsim", st.get("name", "").lower()
    ap = st.get("apName", "")
    m = re.match(r"MegaOpen-([0-9A-Fa-f]{4})$", ap)
    if not m:
        sys.exit("REFUSED: %s answered /api/status without a board name (apName=%r)" % (ip, ap))
    return "megaopen", "mo-" + m.group(1).lower()


# ---- flashing ------------------------------------------------------------------------

def default_bin():
    return os.path.join(ROOT, ".pio", "build", "benchsim", "firmware.bin")


def multipart(field, filename, blob):
    boundary = "----benchsim%d" % int(time.time() * 1000)
    head = ("--%s\r\nContent-Disposition: form-data; name=\"%s\"; filename=\"%s\"\r\n"
            "Content-Type: application/octet-stream\r\n\r\n" % (boundary, field, filename)).encode()
    tail = ("\r\n--%s--\r\n" % boundary).encode()
    return "multipart/form-data; boundary=" + boundary, head + blob + tail


def post(url, ctype, body, headers=None, timeout=180):
    req = urllib.request.Request(url, data=body, method="POST")
    req.add_header("Content-Type", ctype)
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.status, r.read().decode("utf-8", "replace")


def ota(ip, path, expect=None):
    kind, name = board_at(ip)
    print("board at %s: %s %s" % (ip, kind, name))
    if name in protected():
        sys.exit("REFUSED: %s is %s, a protected board" % (ip, name))
    if expect and name != expect.lower():
        sys.exit("REFUSED: %s is %s, not the expected %s" % (ip, name, expect))
    blob = open(path, "rb").read()
    if kind == "megaopen":
        md5 = hashlib.md5(blob).hexdigest()
        req = urllib.request.Request("http://%s/ota/start?mode=fr&hash=%s" % (ip, md5))
        req.add_header("X-MegaOpen", "1")
        with urllib.request.urlopen(req, timeout=15) as r:
            if r.status != 200:
                sys.exit("ota/start answered %d" % r.status)
        ctype, body = multipart("file", "firmware.bin", blob)
        st, txt = post("http://%s/ota/upload" % ip, ctype, body, {"X-MegaOpen": "1"})
    else:
        ctype, body = multipart("firmware", "firmware.bin", blob)
        st, txt = post("http://%s/update" % ip, ctype, body)
    print("upload: HTTP %d %s" % (st, txt.strip()[:200]))
    if st != 200:
        sys.exit(1)


def cmd_flash(a):
    path = a.bin or default_bin()
    if not os.path.exists(path):
        sys.exit("no image at %s (pio run -e benchsim)" % path)
    if a.ota:
        ota(a.ota, path, a.expect)
        return
    name = check_port(a.port)
    if a.expect and name.lower() != a.expect.lower():
        sys.exit("REFUSED: %s is %s, not the expected %s" % (a.port, name, a.expect))
    print("USB flash of %s (%s) with pio upload" % (a.port, name))
    pio = os.path.expanduser("~/.platformio/penv/Scripts/pio.exe")
    if not os.path.exists(pio):
        pio = "pio"
    sys.exit(subprocess.call([pio, "run", "-e", "benchsim", "-t", "upload", "--upload-port", a.port], cwd=ROOT))


def cmd_restore(a):
    if not a.bin:
        sys.exit("--bin: the MegaOpen firmware.bin to put back")
    ota(a.ota, a.bin, a.expect)


# ---- talking to the emulator ---------------------------------------------------------

class SerialLink:
    def __init__(self, port):
        import serial
        check_port(port)
        self.s = serial.Serial()
        self.s.port = port
        self.s.baudrate = 115200
        self.s.timeout = 0.1
        # USB-Serial-JTAG: RTS without DTR resets the chip; open with both low.
        self.s.dtr = False
        self.s.rts = False
        self.s.open()
        # What the board queued while nobody read the port is stale: drop it.
        end = time.time() + 0.6
        while time.time() < end:
            if not self.s.read(65536):
                time.sleep(0.05)
        self.q = queue.Queue()
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        buf = b""
        while True:
            try:
                buf += self.s.read(4096)
            except Exception:
                return
            while b"\n" in buf:
                line, buf = buf.split(b"\n", 1)
                self.q.put(line.decode("utf-8", "replace").rstrip("\r"))

    def send(self, line):
        self.s.write((line + "\n").encode())

    def send_many(self, lines):
        self.s.write(("\n".join(lines) + "\n").encode())


class HttpLink:
    def __init__(self, ip):
        kind, name = board_at(ip)
        if kind != "benchsim":
            sys.exit("%s is %s %s, not the emulator" % (ip, kind, name))
        self.ip = ip
        self.seq = http_json("http://%s/api/status" % ip).get("logSeq", 0)
        self.q = queue.Queue()
        threading.Thread(target=self._poll, daemon=True).start()

    def _poll(self):
        while True:
            try:
                with urllib.request.urlopen("http://%s/log?since=%d" % (self.ip, self.seq), timeout=5) as r:
                    for raw in r.read().decode("utf-8", "replace").splitlines():
                        n, _, text = raw.partition(" ")
                        if n.isdigit():
                            self.seq = max(self.seq, int(n))
                            self.q.put(text)
            except Exception:
                pass
            time.sleep(0.3)

    def send(self, line):
        with urllib.request.urlopen("http://%s/cmd?c=%s" % (self.ip, urllib.parse.quote(line)), timeout=10) as r:
            r.read()

    def send_many(self, lines):
        for l in lines:
            self.send(l)


def link(a):
    if getattr(a, "port", None):
        return SerialLink(a.port)
    if getattr(a, "ip", None):
        return HttpLink(a.ip)
    sys.exit("--port COMx or --ip IP")


class Watch:
    """Lines from the emulator, kept for wait()."""

    def __init__(self, ln, echo=False):
        self.ln, self.echo, self.seen = ln, echo, []

    def pump(self, secs=0.0):
        end = time.time() + secs
        while True:
            try:
                line = self.ln.q.get(timeout=max(0.0, min(0.1, end - time.time())))
                self.seen.append(line)
                if self.echo:
                    print("  | " + line)
            except queue.Empty:
                pass
            if time.time() >= end:
                return

    def wait(self, pattern, secs, since=0):
        rx = re.compile(pattern)
        end = time.time() + secs
        while True:
            for l in self.seen[since:]:
                if rx.search(l):
                    return l
            if time.time() >= end:
                return None
            self.pump(0.2)


def cmd_cmd(a):
    ln = link(a)
    w = Watch(ln)
    n = len(w.seen)
    ln.send(a.command)
    w.pump(1.5)
    for l in w.seen[n:]:
        print(l)


def cmd_watch(a):
    ln = link(a)
    w = Watch(ln, echo=True)
    try:
        while True:
            w.pump(1)
    except KeyboardInterrupt:
        pass


# ---- replay ----------------------------------------------------------------------------

def read_frames(paths, bus):
    """[(t_seconds, id, bytes)] from MegaOpen captures or candump text."""
    out = []
    head = open(paths[0], "rb").read(6)
    if head in (b"MOCAP1", b"MOCAP2"):
        sys.path.insert(0, HERE)
        import can_dump
        _, recs, _ = can_dump.read_files(paths)
        for r in can_dump.frames(recs, bus):
            if not r.ext:
                out.append((r.t / 1000.0, r.id, bytes(r.payload())))
        return out
    rx = re.compile(r"(?:\((\d+\.\d+)\)\s+\S+\s+)?([0-9A-Fa-f]{1,8})#([0-9A-Fa-f]*)")
    t = 0.0
    for p in paths:
        for line in open(p, encoding="utf-8", errors="replace"):
            m = rx.search(line)
            if not m:
                continue
            if m.group(1):
                t = float(m.group(1))
            else:
                t += 0.001
            cid = int(m.group(2), 16)
            if cid <= 0x7FF:
                out.append((t, cid, bytes.fromhex(m.group(3))))
    return out


def cmd_replay(a):
    frames = read_frames(a.files, a.bus)
    if not frames:
        sys.exit("no frames in %s" % a.files)
    print("%d frames over %.1f s" % (len(frames), frames[-1][0] - frames[0][0]))
    ln = link(a)
    ln.send("mode replay")
    sent = 0
    try:
        while True:
            t0, w0 = frames[0][0], time.time()
            batch = []
            for t, cid, data in frames:
                due = w0 + (t - t0) / a.speed
                batch.append("f %03X %s" % (cid, data.hex().upper()))
                if due - time.time() > 0.005 or len(batch) >= 64:
                    ln.send_many(batch)
                    sent += len(batch)
                    batch = []
                    d = due - time.time()
                    if d > 0:
                        time.sleep(d)
            if batch:
                ln.send_many(batch)
                sent += len(batch)
            print("replayed %d frames" % sent)
            if not a.loop:
                break
    except KeyboardInterrupt:
        pass


# ---- the scripted test ---------------------------------------------------------------

def cmd_test(a):
    ln = link(a)
    w = Watch(ln, echo=a.verbose)
    fails = []

    def check(name, ok, detail=""):
        print("%s %s%s" % ("PASS" if ok else "FAIL", name, (": " + detail) if detail else ""))
        if not ok:
            fails.append(name)

    def run(c, settle=0.5):
        n = len(w.seen)
        ln.send(c)
        w.pump(settle)
        return n

    n = run("status", 1.0)
    st = w.wait(r"^STATUS ", 3, n)
    check("emulator answers", st is not None, st or "no STATUS line")

    n = run("wiring", 0.5)
    v = w.wait(r"^WIRING verdict=", 8, n)
    check("wiring probed", v is not None, v or "no verdict")
    if v:
        check("wiring certain", "certain=1" in v, v)
        for l in w.seen[n:]:
            if l.startswith("WIRING "):
                print("     " + l)

    if v and "verdict=joined" in v:
        # Our two ports on one wire: no DUT to talk to, but the ECUs can be
        # asked across the real bus by MegaOpen's own ISO-TP client on the board.
        n = run("selftest", 3.0)
        r = w.wait(r"^SELFTEST RESULT", 10, n)
        check("selftest (ISO-TP across our own CAN A <-> CAN B)", bool(r and "PASS" in r), r or "no result")

    run("ecu all ok")
    run("checkinj off")
    run("mode drive")
    n0 = len(w.seen)
    hb = w.wait(r"^HB .*car tx=[1-9]", 15, n0)
    check("car broadcast leaves", hb is not None, hb or "no HB with car tx > 0")

    # Registration and drawing may predate this script: ask for the panel's state.
    reg = drawn = None
    end = time.time() + 25
    while time.time() < end and not (reg and drawn):
        n = run("stats", 1.0)
        s = w.wait(r"^STATS panel=", 3, n)
        if s and s.startswith("STATS panel=registered"):
            reg = s
        if s and " last=PANEL " in s:
            drawn = s.split(" last=", 1)[1]
        if not (reg and drawn):
            w.pump(2)
    check("panel registered with the DUT", reg is not None, "" if reg else "the DUT never acknowledged both 70 probes")
    check("the DUT draws on the panel", drawn is not None, drawn or "nothing drawn")
    if reg:
        n = run("key volup", 0.2)
        k = w.wait(r"^KEY volup click sent", 3, n)
        check("key sent", k is not None)
        n = run("stats", 1.0)
        s = w.wait(r"^STATS panel=.*keyacks=([0-9]+)", 3, n)
        check("key acknowledged by the DUT (5C1 74)", bool(s and int(re.search(r"keyacks=(\d+)", s).group(1)) > 0), s or "")

    # The ECUs. By itself the board asks one thing only, the engine's stop-frame when the fault
    # flags rise (src/diag/EngStop.h): 10 C0, then 17 FF 00. Every other read is Companion's.
    if not a.quick:
        if any(re.match(r"REQ ", l) for l in w.seen):
            print("NOTE an ECU was asked before the flags: Companion polls through the DUT, so the "
                  "stop-frame checks below may see its reads. Close Companion for a sure answer.")
        n = run("checkinj on", 0.5)
        ses = w.wait(r"^REQ eng 10 C0", 90, n)
        check("Check Injection makes the DUT open the engine's session (10 C0)", ses is not None,
              ses or "no 10 C0 within 90 s of the flags (diag/eng off? once a minute, 8 a boot)")
        dtc = w.wait(r"^REQ eng 17 FF 00", 10, n) if ses else None
        check("the stop-frame reads the codes (17 FF 00)", dtc is not None, dtc or "no 17 FF 00")
        if dtc:
            rsp = w.wait(r"^RSP eng 57 ", 5, n)
            check("the engine ECU answered with its codes", rsp is not None, rsp or "no 57 reply")
            fc = w.wait(r"^FC eng 30 ", 30, n)
            check("ISO-TP flow control from the DUT", fc is not None, fc or "")
        run("checkinj off")

    if a.dut:
        try:
            h = http_json(a.dut.rstrip("/") + "/api/health")
            panel = h.get("panel", {})
            check("DUT /api/health panel", panel.get("state") in ("ok", "good", "green"), json.dumps(panel)[:200])
        except Exception as e:
            check("DUT /api/health", False, str(e))
        try:
            d = http_json(a.dut.rstrip("/") + "/api/diag")
            print("     DUT /api/diag eng: " + json.dumps(d.get("eng", {}))[:300])
        except Exception as e:
            print("     DUT /api/diag: %s" % e)

    print("RESULT %s (%d failed)" % ("PASS" if not fails else "FAIL", len(fails)))
    sys.exit(1 if fails else 0)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--protect", action="append", default=[], help="another board never to flash (mo-XXXX)")
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("ports").set_defaults(fn=cmd_ports)

    p = sub.add_parser("flash")
    g = p.add_mutually_exclusive_group(required=True)
    g.add_argument("--port")
    g.add_argument("--ota", metavar="IP")
    p.add_argument("--bin")
    p.add_argument("--expect", metavar="mo-XXXX", help="refuse unless the board is this one")
    p.set_defaults(fn=cmd_flash)

    p = sub.add_parser("restore")
    p.add_argument("--ota", metavar="IP", required=True)
    p.add_argument("--bin", required=True)
    p.add_argument("--expect", metavar="mo-XXXX")
    p.set_defaults(fn=cmd_restore)

    for nm, fn in (("cmd", cmd_cmd), ("watch", cmd_watch), ("replay", cmd_replay), ("test", cmd_test)):
        p = sub.add_parser(nm)
        g = p.add_mutually_exclusive_group(required=True)
        g.add_argument("--port")
        g.add_argument("--ip")
        if nm == "cmd":
            p.add_argument("command")
        if nm == "replay":
            p.add_argument("files", nargs="+")
            p.add_argument("--speed", type=float, default=1.0)
            p.add_argument("--bus", type=int, default=0)
            p.add_argument("--loop", action="store_true")
        if nm == "test":
            p.add_argument("--dut", help="the MegaOpen board's URL, read with GETs only")
            p.add_argument("--quick", action="store_true", help="skip the ECU checks (they wait up to 2 minutes)")
            p.add_argument("-v", "--verbose", action="store_true")
        p.set_defaults(fn=fn)

    a = ap.parse_args()
    for n in a.protect:
        os.environ["BENCHSIM_PROTECT"] = os.environ.get("BENCHSIM_PROTECT", "") + "," + n
    a.fn(a)


if __name__ == "__main__":
    main()
