# The bench emulator (env:benchsim)

A **second** LilyGO T-2CAN that plays the car and the AFFA3 panel toward the
MegaOpen board under test (the DUT), so MegaOpen can be exercised on the desk.
It is not MegaOpen: its own env (`pio run -e benchsim`), its own sources
(`src/benchsim/`), and it **transmits on both buses**. Never put it on a board
in a car; `tools/benchsim.py` refuses the car's board (mo-4580, more with
`--protect` / `BENCHSIM_PROTECT`).

## Wiring

| this board | | the DUT | role |
| --- | --- | --- | --- |
| CAN A (MCP2518FD) H, L | ↔ | CAN A H, L | the car: broadcast and ECUs |
| CAN B (TWAI) H, L | ↔ | CAN B H, L | the panel |

Two separate pairs, H to H and L to L, and each pair terminated (about 60 Ω
between H and L with both boards off; the T-2CAN's ports are isolated, so tie
the port's GND too if its terminal has one). The wiring does not have to be
straight: at start the emulator probes it (below) and plays the car on
whichever port faces the DUT's CAN A.

**The probe** (`WIRING` lines, `wiring` re-runs it): each port sends the
panel's wake-up `3CF 61 11 01` once (no retransmission) and watches:
the DUT's CAN B (TWAI, always normal mode) ACKs it and AffaDisplay answers on
0x3AF; the DUT's CAN A (MCP2518FD) is listen-only and does neither. Verdict:
the port that heard 0x3AF is the panel side, else the one that was ACKed,
else straight is assumed (`certain=0`). A probe heard on our *other* port
means this board's own CAN A and CAN B share one wire (`verdict=joined`):
fix the wiring. At run time, one 0x3AF heard on the car port (or one of the
DUT's 0x7E0/744/745 on the panel port) swaps the roles; while the verdict is
not certain the car port also gets the panel's wake-up every 2 s, so a DUT
whose panel side is there answers at once. A 0x3AF on the panel port confirms
the wiring. (The owner's bench, 2026-12-14 late: "straight on the photo", most
likely crossed in board terms; the DUT is silent until it is re-flashed, so
the probe says `straight certain=0` and the swap waits for its first frame.)

**Transmitting where nobody ACKs.** The DUT's CAN A is listen-only, so the
car's frames get no ACK. On the MCP2518FD the car role sends each frame once
(retransmission off): after 16 unacknowledged frames the controller is error
passive, and from then on each frame leaves once with a recessive error flag
that keeps it valid for a listening node. On the TWAI the car role runs in
NO_ACK (self-test) mode. Both still receive and ACK the DUT's requests when it
switches to normal mode for a diagnostic read.

**When the wire itself is in doubt** (nothing heard either way, `nobody
ACKs`, TEC climbing on both boards): the wire probe. `wire flood
both|twai|mcp` sends `5E1` from this board's TWAI and `5E2` from its
MCP2518FD (one shot, NO_ACK on the TWAI); `wire listen` samples GPIO6 and puts
the MCP in ListenOnly in turns and names the ids heard (`5D1` = the DUT's
TWAI, `5D2` = the DUT's MCP, sent by the DUT's probe image
`env:t2can_canprobe`); `wire cap` prints this side's capture, `wire
contention`, `wire self`, `wire echo`, `wire mcpinfo`, `wire mcplisten`, `wire
off`. `tools/canprobe/drive.py` (MegaOpen's repo, `feat/2.0-impl`) runs both
sides and prints `ok` / `inverted signal` / `no edges` per port;
`tools/canprobe/README.md` reads the result, with the bench's own swapped
CANH/CANL of 2026-12-15 as the example.

## What is emulated

* **Car broadcast** (`mode drive`): the ids of `src/vehicle/decode_defaults.inc`
  at close to the car's periods (~560 frames/s), built by *inverting MegaOpen's
  own decode rows*, so a value set here reads back the same on the DUT and a new
  row is emulated with no change. A 90 s loop: key on, cranking (0x551 run
  state 3), idle, five gears to 90 km/h, cruise, brake to a stop with the left
  indicator, park with the handbrake and the driver's door open. Coolant warms
  20 → 90 °C, fuel and odometer count. `checkinj on` sets 0x181 b5 bit7 and
  0x551 b3 bit2 (CarDiag's limp flags), the MIL, and P0300/P0301 in `17 FF 00`.
* **Replay** (`mode replay`): `tools/benchsim.py replay` streams a MegaOpen
  capture (MOCAP1/2, bus 0) or candump text as `f <id> <hex>` lines, paced by
  the capture's own timestamps (`--speed`, `--loop`).
* **ECUs** on the car bus, ISO-TP with the tester's flow control honoured
  (BS, STmin, wait, overflow; 1 s FC timeout):
  climate 0x744→0x764 (`10 C0`/`10 81`/`3E`, `21 C1`, `21 90` only in the
  10 C0 session, else `7F 21 80`; `21 80/C0/C2/A0`; the session lapses after 5 s
  idle), UCH 0x745→0x765 (`10 C0`/`10 81`, `21 14` with `uch fault
  left|right|both|none`, `21 15`), engine 0x7E0→0x7E8 (`10 C0`/`10 81`/`3E`;
  `17 FF 00` and every `21 xx` of `src/benchsim/core/S3000.h` at DDT's length,
  both only in the 10 C0 session as the car's S3000, else `7F xx 80`; rpm /
  coolant / battery / speed filled by DDT field name). Per ECU `ecu <clim|uch|eng|all>
  ok|pending|timeout|negative`: pending answers `7F sid 78` then the reply
  1.5 s later; negative `7F sid 22`; timeout nothing.
* **The panel** (AFFA3 Carminat) on the panel bus: `61 11 01` every 100 ms
  until the radio's B0 hello, then the panel's own `1C1 70`, `69` pings every
  500 ms, `74` to each `70` probe on 0x151/0x1F1; a transfer gets `30 01 00`
  after every frame but the last and `74` at the end. What the DUT draws is
  printed (`PANEL text "..."`, `PANEL screen 151 mode=.. "row|row"`, `popup`,
  `info`, `clock`, `power`, `highlight`), each distinct drawing once.
  `key <load|srcnext|srcprev|volup|voldown|pause|rollup|rolldown> [hold]` sends
  `1C1 03 89 HH LL` (hold: low byte | 0xC0); the DUT's `5C1 74` is counted.
  No 3AF for 5 s sends the panel back to waking.

## The page (http://192.168.100.110/, or 192.168.4.1 on its AP)

`web/benchsim/index.html` + `affa3.js` (the screen editor's glass renderer,
copied verbatim from `feat/screen-editor:web/preview/affa3.js`), inlined and
gzipped into the image by `tools/benchsim_page.py` (~17 kB; no CDN, works on a
phone). One request, `GET /api/poll?g=<glass seq>&l=<log seq>` every 0.6 s,
brings the status, the car's controls, the glass when it changed and the new
log lines.

* **The glass.** `Glass` (src/benchsim/core) rebuilds the screen from every
  transfer the DUT sends (layouts in its header: 77 text with the radio-code
  cursor B0..B9, 74/54 popup over the screen, 21 01 list with selection,
  glyph, thumb and arrows, 29 highlight / select / row rewrite / box button /
  speller cursor, 21 05 fullscreen and message box with buttons, the box
  beside the 1F1 picture, 21 03 speller, 76 info rows, B3 street, 56 clock,
  52 power) and gives affa3.js its screen description; day/night themes. The
  panel's keys under it: tap = click, hold 0.6 s = long press (no hold on the
  wheel).
* **The car.** drive / manual / replay / silent; every control is a
  `set <name> <value>` (CarSim::setControl) and drives the decode rows'
  frames: key off/acc/on, engine, Check Injection, gear P/R/N/D (reverse and
  neutral bits), speed (and the four wheel counts), rpm, pedal, steering,
  doors, boot, locks, handbrake, brake, clutch, belts, passenger, airbag fault,
  sidelights, dipped, main, fogs, indicators L/R and hazard (blinking at 1.5 Hz
  in 0x60D), rear defrost, AC request, coolant, outside, intake, fuel, battery,
  dash light, wipers, oil level, odometer. Touching a control while driving
  switches to manual from the loop's values. `peek <id>` prints the frame now.
* **ECUs.** mode per ECU, UCH faults, and the climate panel the 0x744
  responder returns (`clim set|blower|ac|recirc|dist|clear|cabin`: 21 90 in
  the session, the cabin in 21 C1).
* **Replay.** A candump text file from the browser, paced by its timestamps
  and posted in batches (`POST /api/frames`); MOCAP captures and long ones
  through `tools/benchsim.py replay` over USB.
* **Log.** Every line the emulator writes (REQ/RSP/FC: the DUT's ISO-TP;
  PANEL: what it drew; HB/STATS; WIRING), coloured, with a regex filter;
  stats / re-probe wiring / selftest / status buttons.

## Control

USB console (the S3's USB-Serial-JTAG, VID 303A PID 1001, 115200; it does not
reset when opened with DTR/RTS low) or WiFi: STA with MegaOpen's own saved
network (NVS `megaopen` ssid/pass, read only), AP `BenchSim-XXXX` / `megaopen`
on 192.168.4.1. `GET /api/status`, `GET /cmd?c=<command>` (the lines it
produced), `GET /log?since=N`. OTA: `/update` (HTTPUpdateServer); back to
MegaOpen with `tools/benchsim.py restore --ota IP --bin firmware.bin` (same
partition table as env:t2can, NVS untouched).

Commands: `mode drive|manual|replay|silent`, `set <control> <value>`,
`clim <field> <value>`, `peek <id>`, `f <id> <hex>`, `checkinj on|off`,
`ecu …`, `uch fault …`, `key …`, `panel on|off`, `trace car|panel on|off`,
`wiring`, `stats`, `status`, `selftest`, `help`. Lines start with a tag the
script asserts on: `WIRING`, `REQ`/`RSP`/`NEG`/`PENDING`/`SILENT`/`FC`/`ISOTP`
(ECUs), `PANEL`, `KEY`, `STATS`, `HB` (every 10 s), `OK`/`ERR`.

`selftest` (only when our two ports share a wire): MegaOpen's own ISO-TP client
(`Diag::IsoTp`) on the panel port asks the emulated ECUs on the car port, so
the replies cross the real bus between the two controllers.

## tools/benchsim.py

`ports` (each Espressif USB port, its board name from the USB serial number =
MAC, protected boards marked), `flash --ota IP | --port COMx [--expect mo-XXXX]`
(refuses protected or unidentifiable boards; OTA through MegaOpen's `/ota` or
benchsim's `/update`), `restore`, `cmd`, `watch`, `replay`, and `test
[--dut URL] [--quick]`: one PASS/FAIL line per check (emulator answers, wiring
certain, broadcast leaves, panel registered, the DUT draws, a key is ACKed,
Check Injection draws `10 C0` and `17 FF 00`, the ECU answers, flow control; the board
asks nothing else by itself, so close Companion first), exit 1
on a FAIL. `--dut` reads the DUT's `/api/health` and `/api/diag` (GETs only).

## Code

`src/benchsim/core/` is pure and host-tested (`test/test_benchsim`): `CarSim`
(the broadcast), `Ecu` (+ `IsoTpServer`), `PanelSim`, `Wiring` (the verdict),
`Hub` (the command line). The tests run each half against MegaOpen's own other
half: the frames through `Vehicle::CanDecode`, the ECUs through `Diag::IsoTp`
and the `ClimRef`/`S3000` decoders (src/benchsim/core/, the bench copies of 1.23.x's), the panel against a real AffaDisplay
`CarminatDisplay` (session opened, text, menu, clock, keys decoded and ACKed).
`src/benchsim/main.cpp` is the controllers, a CAN task (priority 5, core 1),
the console task (the only one that writes Serial: a USB-Serial-JTAG write
blocks while the PC has the port closed), WiFi and OTA.
`tools/check_rules.py` exempts `src/benchsim/` from the CAN A transmit rule
and in exchange fails any MegaOpen env whose source filter would compile it.

## Gaps

* Requests from the tester are single frames only (every read MegaOpen sends
  is); a multi-frame request (the OBD adapter's writes) is logged `ISOTP
  unexpected` and not answered. No functional 0x7DF, no OBD mode 01/03/09.
* The Blocks' other ECUs (cluster, ABS, airbag, …) are not emulated: their
  requests time out, as an absent ECU's would.
* The panel's hold is one frame with the hold bits; the real panel's
  repetition while held is not known. No panel-initiated `05 63 "0037"` /
  `02 64 0F` traffic on 0x1C1. The nav pane (0x1F1) payloads are ACKed and
  shown as `PANEL draw 1F1`, not decoded.
* Drive values are plausible, not a real trip; the page's manual mode sets
  the rest. The bonnet has no row in decode_defaults.inc (SIG_BONNET is
  never decoded), so there is nothing to drive; PRND is the reverse and
  neutral bits (a manual gearbox), MegaOpen derives the gear itself.
* The glass: affa3.js is a reconstruction (its own notes say which layouts
  are measured); the list's check-box glyphs (B8 B9 / A7 A8) show as "??",
  the nav pane's text field only as the box's value. Web Serial/WebUSB not done.
* `wiring` from a straight setup cannot tell "nothing connected" from "both
  listen-only": with no 0x3AF and no ACK it assumes straight, `certain=0`.
