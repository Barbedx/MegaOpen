#!/usr/bin/env python3
"""Run the CAN wire probe between a MegaOpen board (the DUT) and the bench emulator.

    py -3 tools/canprobe/drive.py ota  [--bin .pio/build/t2can_canprobe/firmware.bin]
    py -3 tools/canprobe/drive.py boot              # the probe image is on the board already: reboot it
    py -3 tools/canprobe/drive.py read              # only pull the DUT's [probe] lines and judge them

Options: --emu http://192.168.100.110 (the emulator, env:benchsim, with its `wire` commands),
--out canprobe-run.txt, --serial 80456B2CDAF8 (MO_USB_SERIAL: which board on USB).

What happens: the emulator floods both its ports (`wire flood both`: 0x5E1 from its TWAI,
0x5E2 from its MCP2518FD) while the DUT boots the probe image (env:t2can_canprobe,
CanProbe::dutSequence, ~35 s): it captures its CAN B RX pin with its own TX recessive, then
dominant (contention), listens on both ports, and from t+16 s floods 0x5D1 (TWAI) and 0x5D2
(MCP) while the emulator listens (`wire listen`). Then the emulator's capture (`wire cap`) and
the DUT's log ring ([can2] [probe] lines, /api/logs over the USB link) are read, written to
--out with this PC's time, and judged per port. tools/canprobe/README.md reads the result.

The probe image TRANSMITS on both of the DUT's ports: bench only. Put the product image back
afterwards: py -3 tools/usb_link.py ota .pio/build/t2can/firmware.bin
"""
import argparse
import json
import os
import re
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(REPO, "tools"))


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("mode", choices=["ota", "boot", "read"])
    ap.add_argument("--emu", default=os.environ.get("BENCHSIM_URL", "http://192.168.100.110"))
    ap.add_argument("--bin", default=os.path.join(REPO, ".pio", "build", "t2can_canprobe", "firmware.bin"))
    ap.add_argument("--out", default="canprobe-run.txt")
    ap.add_argument("--serial", default=os.environ.get("MO_USB_SERIAL", ""))
    ap.add_argument("--listen-at", type=float, default=13.5, help="s after the DUT's boot: the emulator stops flooding and listens")
    ap.add_argument("--settle", type=float, default=42, help="s after the DUT's boot until its sequence is surely done")
    a = ap.parse_args()

    log = open(a.out, "w", encoding="utf-8")
    lock = threading.Lock()

    def P(*x):
        s = time.strftime("%H:%M:%S ") + " ".join(str(v) for v in x)
        with lock:
            print(s, flush=True)
            log.write(s + "\n")
            log.flush()

    def emu(c):
        try:
            return urllib.request.urlopen(a.emu + "/cmd?c=" + urllib.parse.quote(c), timeout=60).read().decode().strip()
        except Exception as e:
            return "ERR %s" % e

    env = dict(os.environ, MSYS_NO_PATHCONV="1", PYTHONUNBUFFERED="1")
    if a.serial:
        env["MO_USB_SERIAL"] = a.serial
        os.environ["MO_USB_SERIAL"] = a.serial

    if a.mode != "read":
        stop = threading.Event()

        def poller():
            try:
                seq = json.load(urllib.request.urlopen(a.emu + "/api/status", timeout=5)).get("logSeq", 0)
            except Exception:
                seq = 0
            while not stop.is_set():
                try:
                    t = urllib.request.urlopen(a.emu + "/log?since=%d" % seq, timeout=10).read().decode("utf-8", "replace")
                    for line in t.splitlines():
                        n = line.split(" ", 1)[0]
                        if n.isdigit():
                            seq = max(seq, int(n))
                        if "PANEL draw" not in line:
                            P("EMU", line)
                except Exception as e:
                    P("EMU poll err", e)
                time.sleep(0.7)

        threading.Thread(target=poller, daemon=True).start()
        P("emu:", emu("wire flood both"))
        tool = os.path.join(REPO, "tools", "usb_link.py")
        args = [sys.executable, "-u", tool] + (["ota", a.bin] if a.mode == "ota" else ["reboot", "normal"])
        p = subprocess.Popen(args, cwd=REPO, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        t_boot = None
        for line in p.stdout:
            P("DUT-LINK", line.rstrip())
            if t_boot is None and ("the main image starts" in line or line.startswith("REBOOT:")):
                t_boot = time.time()
                P("DUT boots now")
        p.wait()
        if t_boot is None:
            P("the DUT did not restart (usb_link exit %d): no run" % p.returncode)
            return 1
        time.sleep(max(0, a.listen_at - (time.time() - t_boot)))
        P("emu -> listen:", emu("wire listen"))
        time.sleep(max(0, a.settle - (time.time() - t_boot)))
        P("emu capture:", emu("wire cap"))
        P("emu:", emu("wire off"))
        time.sleep(1.5)
        stop.set()

    lines = dut_lines()
    for s in lines:
        P("DUT", s)
    with open(a.out, encoding="utf-8") as f:
        text = f.read()
    for v in judge(text):
        P("VERDICT", v)
    return 0


def dut_lines():
    """The DUT's [probe] lines from its log ring over the USB link."""
    import usb_link as U
    link = U.Link()
    link.hello()
    out, since = [], 0
    try:
        while True:
            status, hdr, body = U.split(link.request("GET", "/api/logs?since=%d" % since, timeout_s=20))
            d = json.JSONDecoder(strict=False).raw_decode(body.decode("utf-8", "replace"))[0]
            got = d.get("lines", [])
            if not got:
                break
            for ln in got:
                if "[probe]" in ln.get("msg", ""):
                    out.append(ln["msg"].split("[probe] ", 1)[-1])
            since = got[-1]["n"]
    finally:
        U.close(link)
    return out


def judge(text):
    """Per port, one line: ok / inverted signal / no edges / heard; see README.md."""
    v = []
    m = re.search(r"B rx capture .*?edges=(\d+)", text)
    rx_edges = int(m.group(1)) if m else None
    ok_low = re.search(r"B rx frame @\d+ns dom=0: id=(\w+).*CRC-OK", text)
    ok_high = re.search(r"B rx frame @\d+ns dom=1: id=(\w+).*CRC-OK", text)
    cont = re.search(r"B contention capture .*?time low=([\d.]+)% high=([\d.]+)%", text)
    if rx_edges is None:
        v.append("DUT CAN B (TWAI): no capture line (the probe image did not run?)")
    elif ok_low:
        v.append("DUT CAN B (TWAI): ok: frame %s decoded, dominant = low, CRC good" % ok_low.group(1))
    elif ok_high:
        v.append("DUT CAN B (TWAI): inverted signal: frame %s decodes only with dominant = high (CANH/CANL swapped)" % ok_high.group(1))
    elif rx_edges == 0 and cont and float(cont.group(2)) > 50:
        # A swapped pair: the far node's dominant is a negative differential here, which a
        # transceiver reads as recessive, so its frames make no edge at all; and while we
        # hold TX dominant, its dominant bits cancel ours and RX reads recessive.
        v.append("DUT CAN B (TWAI): inverted signal: no edges with own TX recessive, and with own TX dominant RX"
                 " read recessive %s%% of the time (a foreign dominant fighting ours): CANH/CANL swapped" % cont.group(2))
    elif rx_edges == 0:
        v.append("DUT CAN B (TWAI): no edges: nothing reaches this RX and nothing fights our dominant"
                 " (open pair, wrong pins, or the other side silent)")
    else:
        v.append("DUT CAN B (TWAI): %d edges but no frame with a good CRC (bit time, noise, or termination)" % rx_edges)
    # Which port hears whom: the DUT's listens name the ids they heard.
    for port, pat in (("CAN B (TWAI)", r"TWAI listen-only \d+ ms: rx=(\d+) ids:([^|]*)"),
                      ("CAN A (MCP2518FD)", r"MCP ListenOnly listen \d+ ms: rx=(\d+) ids:(.*)")):
        m = re.search(pat, text)
        if m:
            ids = m.group(2).strip()
            who = []
            if "5E1" in ids.upper():
                who.append("the emulator's TWAI (its CAN B)")
            if "5E2" in ids.upper():
                who.append("the emulator's MCP (its CAN A)")
            v.append("DUT %s heard rx=%s ids [%s]%s" % (port, m.group(1), ids, (": wired to " + " and ".join(who)) if who else ""))
    # And the emulator's side of the DUT's floods.
    for pid, port in (("5D1", "the DUT's TWAI (its CAN B)"), ("5D2", "the DUT's MCP (its CAN A)")):
        hits = re.findall(r"EMU \d+ WIRE .*?(twai|mcp)\w*[^\n]*%s" % pid, text, re.I)
        if hits:
            v.append("emulator heard 0x%s from %s on its %s" % (pid, port, "/".join(sorted(set(h.lower() for h in hits)))))
    m = re.search(r"MCP oscillator: .*?SYSCLK = (\d+) Hz", text)
    if m:
        v.append("DUT MCP2518FD SYSCLK %.3f MHz (40 expected)" % (int(m.group(1)) / 1e6))
    return v


if __name__ == "__main__":
    sys.exit(main())
