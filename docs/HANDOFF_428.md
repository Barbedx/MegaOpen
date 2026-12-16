# HANDOFF #428: USB losses on Windows under load

Goal (owner via the orchestrator, 2026-12-16): find the cause of the USB
losses on a loaded Windows PC and fix them in `tools/usb_link.py` and/or the
firmware, so that "quick power-on + OTA from main" rounds pass **with no
retry**, also with the PC loaded. No release without the orchestrator: fix on
a branch, report.

Branch: `fix/usb-windows-losses` from 784b7693 (= v2.0.2 = master), worktree
`D:/mo-wt/c202`. Bench: mo-8428 (T-2CAN, USB serial `28848525E028`, its CDC
console COM7, ROM loader COM3), normally on BenchSim; the bench is ours.

## What is seen

On rounds of `quickcycle.py 1` + `usb_link.py ota` (main -> REBOOT 1 ->
recovery -> OTA_BEGIN/CHUNK x8 window/END -> new main):

1. **REBOOT's RESULT missing** at the tool (`no RESULT for request N`), the
   board restarts into recovery all the same. Most common: 7 of 26 rounds on
   431951a0. On 2.0.2 the board restarts only once the RESULT has left
   (`Link::rebootDue`, `[link] usb: restarting N ms after the answer (it
   left)`): "it left" means the IN transfer completed (the host controller
   ACKed it), yet the tool did not get it.
2. **`[Errno 32] Pipe error`** on a bulk OUT write of a chunk (30 %, 80 %).
   Windows then shows the COM port as "A device attached to the system is
   not functioning"; the recovery restarts itself 10-30 s later (deaf-link /
   OTA timeout, `wdt` in HELLO).
3. (fixed in 2.0.2) a restart mid-enumeration left "Unknown USB Device
   (Device Descriptor Request Failed)" for good: now the board detaches 50 ms
   before every restart and at link start (`UsbPipe.cpp`, `detachOnRestart`).

All failures came with slow transfers (17-89 kB/s against ~108 on a quiet
PC). A full-CPU burn (`D:/mo-build/fix201/burn.py 600`, one busy process per
core) brought 1. back in 2 of 5 rounds. A quiet PC ran 26 clean rounds.

## Hypotheses, not checked

- **The tool's reader loses data on cancel.** `Link._read` (usb_link.py)
  loops `ep_in.read(16384, timeout=200)`; on a timeout libusb cancels the
  WinUSB read. A packet the host controller took into a read that is being
  cancelled may be dropped (WinUSB/libusb race). Under load the thread runs
  late and the race window grows. Test: a reader with a long or no timeout
  (stop by closing), or several reads queued (libusb async), then the same
  rounds under burn. If 1. disappears, that was it.
- **Pipe error = a STALL or a transaction error seen by WinUSB**, after
  which WinUSB/usbccgp reset the port. Unknown whether the board sends a
  STALL (TinyUSB stalls on errors?) or stops answering. Check the board side
  with the console open is hard (the console being open changed the odds);
  a USB analyser is not available. Look at libusb's Windows backend error
  mapping (ERROR_GEN_FAILURE -> LIBUSB_ERROR_PIPE) and at whether a
  cancelled write (timeout 2000 ms in `Link.send`) precedes the error.
- WinUSB pipe policies (RAW_IO, AUTO_CLEAR_STALL, PIPE_TRANSFER_TIMEOUT) are
  defaults; libusb sets some. RAW_IO with queued reads is the documented way
  to not lose IN data.

## Logs and tools (D:/mo-build/fix201/)

- `ota-q20-*.log`, `ota-q6-*.log`: the 431951a0 rounds (retries: `grep -E
  "RETRY|checking what" ota-*.log`). `keep-q6.log`: main's console for q6
  (`restarting N ms after the answer`).
- `ota-r*.log`, `otaB-r1.log`: the first failures (17e92b55 / 3fa9fd1b).
- `ota-burn-*.log`: the full-CPU rounds.
- `rounds2.sh N BIN TAG` (env `PRE=quick` or `soft`): rounds, prints
  retries and speed per round; `reboots.sh BUILD N`: N restarts + HELLO;
  `smoke2.sh BUILD`: the old smoke; `slow_reboot.py DELAY`: REBOOT then no
  read for DELAY s (shows whether the RESULT survives a late reader);
  `quickcycle.py N`; `com4keep.py SECONDS LOG` with `MO_COM=COM7` keeps the
  console (it changes the odds: with it open no failure was seen).
- Flash: 1200-baud touch on COM7 -> ROM on COM3 -> esptool `write_flash 0x0
  <factory-boot> 0xe000 <factory-apps>` (`--before no_reset --after
  watchdog_reset`), NVS kept. Images of 2.0.2: `D:/mo-build/fix201/frel/`.
- A board stuck as "Unknown USB Device": `schtasks /run /tn MO-UsbHeal` from
  PowerShell (log `C:\ProgramData\mo-usb-heal\log.txt`).
- The PC is often loaded by other sessions (e2e, headless Chrome): note the
  kB/s of each round; a slow round is a loaded PC.

## Where the code is

- Host: `tools/usb_link.py` (`Link.__init__`, `_read`, `send`, `ota`,
  `_transfer`, `reconnect`, `close`).
- Board: `src/link/UsbPipe.cpp` (vendor endpoint, FIFO, kick/re-arm,
  detach), `src/link/LinkSession.cpp` (main), `src/recovery/RecoveryLink.cpp`
  (recovery, deaf watch), `src/boot/RecoveryGuard.h`.
- Companion's BoardFlash retries the same way (Android USB host, not WinUSB).

## Session 2 (2026-12-16 afternoon): what was found

Logs and scripts: `D:/mo-build/c428/` (`rounds.sh N BIN TAG` with `PRE=quick`
logs a trace per round, `r-TAG-N.tr`, and the main's LAST_WORDS after the
OTA, `r-TAG-N.tr.lw`: the board's own log of the boot that got REBOOT;
`exp_link.py` = usb_link.py + `MO_TRACE`; `flash.py DIR` flashes a factory
pair; `togg.py`, `race.py`, `rstress.py`). Backlog «Findings» 2026-12-16.

1. **REBOOT's RESULT missing = a firmware bug, fixed.** `rebootDue` read a
   `now` 1 ms older than the REBOOT's stamp as 4294967295 ms. The tool's
   reader loses nothing: 2000 PONGs with a 3 ms read timeout (a cancel every
   3 ms), with and without a full-CPU burn, 0 lost.
2. **`Pipe error` = flash writes during USB traffic.** No flash write in the
   recovery: 0 in 20 OTAs. Erase up front, programs only during the transfer:
   7 of 26. Main's NVS write at 10 s after a quick power-on does it too. The
   board looks fine at that moment (`wdt` diag: mounted, SOFs, OUT armed, no
   STALL bit): the host halted the pipe on transaction errors. Not found
   below that.
3. **What then killed the link: the host's clear.** ClearFeature(HALT) on
   the link wedged EP0 on 2.0.2 (STALL to every request, replug needed).
   Fixed: `__wrap_tud_vendor_control_xfer_cb` resets the toggle. NOT yet
   checked on the board (it wedged on the 2.0.2-based check and waits for a
   replug).

Next, after the replug:
- flash the branch's factory pair (`D:/mo-wt/c202/.pio/build/t2can/`,
  `py -3 D:/mo-build/c428/flash.py <dir>`), `togg.py 100 out|in|both` must
  lose 0 and the board must answer after;
- `D:/mo-build/c428/guardB/` (cache off for a chunk's page programs, no
  write; fix B in): tells ISR latency from the flash chip itself;
- 26 quick rounds of the branch: halts may still show (`[usb_link] ...
  cleared`), but no RETRY and no `checking what comes back`.

## Rule: the board does not answer -> MO-UsbHealForce first

Owner, 2026-12-16: never ask the owner to replug. A board missing from USB,
"Unknown USB Device", or present but dead (serial string unreadable, no
HELLO: the EP0 STALL of session 2): `schtasks /run /tn MO-UsbHealForce`,
wait 15 s, `usb_link.py hello`. Still dead: one line to the orchestrator;
`MO-UsbHealForceCtl` (restarts the USB controller: the keyboard drops) only
with the owner's word (review of eecb8484). Log
`C:\ProgramData\mo-usb-heal\log.txt`. The tasks come from
`tools/bench/install-usb-heal.ps1` (once, as admin:
`C:\Users\Andru\Downloads\mo-usb-heal-force-install.cmd`).

## Session 3 (2026-12-16 evening): the clear does not save a transfer

- `togg.py 100 out` on the branch: 0 lost, the board answers after (2.0.2:
  the first clear wedged EP0). Fix B works for a clear that reaches the board.
- guardB (the cache off 4 x 0.7 ms a chunk, no flash write): 1 halt in 20
  OTAs. So it is the interrupt latency of a flash operation, not the chip.
- OTA window 1 (nothing in flight while the board writes): still 2 halts in
  11 rounds. Not a fix.
- The real halt is different from the clear test: the board wedges. `wdt`
  diag of every stuck recovery (`r3`): `cl0` (the host's ClearFeature never
  reached it), OUT armed (EPENA, TinyUSB busy), RX FIFO empty, mounted, SOFs;
  the serial string cannot be read (EP0 dead); a new WinUSB handle or a new
  process does not help; only the recovery's own restart 30 s later does.
  `usb_link.py` cannot save it from the PC side (a reopen-and-resume was
  tried and dropped).
- Kept in the tool: the reader clears IN under `wlock` (a clear of IN during
  a chunk's write left OUT deaf).

What could make it lossless (owner's call; the recovery changes only by a
full USB flash, never by OTA):
1. The recovery buffers the whole image in PSRAM and writes flash only after
   OTA_END (no flash operation while data moves: 0 in 20 OTAs, 0 in 60 s of
   PINGs). Main's flash writes during USB stay (the 10 s NVS write after a
   quick power-on hit HELLO/REBOOT once in 52).
2. The board heals itself: transfer open, mounted, no OUT for ~2 s -> USB
   off the bus 50 ms and back, transfer kept, and the app resumes at the
   board's offset (protocol: OTA_BEGIN of the same size+sha answers the
   written offset; Companion too).
3. Find why a late TinyUSB interrupt wedges EP0+OUT (dcd_esp32sx in the
   prebuilt lib; a USB analyser would tell).
Board now: main = branch build (fix A+B), recovery = diagB (diag note, fix B).

## Session 4: option 1 taken (form #409)

`src/recovery/OtaFlash.*`: the chunks into PSRAM, ota_0 erased and written
only in finish() (OTA_END), the loop task's watchdog fed between 4 kB writes.
An unfinished transfer no longer touches ota_0 (the old main stays). Rebased
on master 2.0.3 (5df88c4f). Tests 1150/1150, check_rules ok, t2can /
recovery / t2can_usbhid / direct / benchsim build. The recovery reaches a
board only by a full USB flash (factory), so the bench check flashes the
factory pair. Bench check asked of #440 (the bench's owner).

## Session 5: the bench said 25/26 (6499470f)

Round 20 (`r-fin-20`): halted pipes at 4.2 s of recovery uptime with no
flash write in flight (the recovery writes NVS and starts WiFi only in
setup, before the first HELLO), then the same wedge: the recovery's 30 s
timeout, a transfer begun again. So the trigger is rarer without the flash
writes, not gone, and what the host does after it cannot be fixed from the
PC. Taken now: the board frees the host itself and the transfer survives.
- `RecoveryGuard::WedgeWatch`: a link transfer open and no OUT packet for
  2 s -> `UsbPipe::reattach()` (off the bus 50 ms, as before a restart).
- `OtaSession::begin`: the same size+sha while open goes on; HELLO and a
  link drop no longer close the transfer (the 30 s timeout does).
- The app's next chunk at 0 gets `ota_offset` with what the board has:
  `usb_link.py` and Companion's OtaWindow already go on from there.
A wedge now costs ~2 s + a reconnect, no data sent again; the tool still
prints one `RETRY` line for it.

