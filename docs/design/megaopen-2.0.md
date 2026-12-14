# MegaOpen 2.0: the board as a USB-CAN gateway, the app does the rest

Status: design, 2026-12-14, task #398, on v1.23.4 (d026255). No code changed.

Why: 1.23.5 put the car's board into a boot loop (capwr scanning the CAN
files on littlefs starved IDLE0, task WDT), and there was no way back. The
OTA trial confirms an image a few seconds after boot (`OtaTrial.h`:
"confirmed once every critical task runs"), so a crash that comes later never
rolls back, and the only other way in is a USB cable to a PC. The board is
also out of memory.

The owner (2026-12-14), in short: two encoders, the LED rings and the UART
are wired to the board and stay. The board keeps a minimum of logic: USB to
the head unit, the UART, and WiFi only for OTA when there is no USB. The rings
are driven by the HU, the encoders send to the HU. Everything else is cut
from the board and moves to the app. In theory the board could be replaced by
a USB-CAN adapter.

## 0. The owner's final call (2026-12-14, evening): this overrides the rest

"The whole board moves into the app: all GitHub traffic, updates, reading the
car's ECUs. The ESP is an adapter, plus the brains of the encoders and the
rings, and it repeats the CAN values on the UART to the head unit. All config
lives on Android. Android talks to the internet. The app talks to the board
over USB. OTA is a must: booted with the button held, or simply at start with
no USB, the board raises a WiFi AP, you join it and do OTA. Then every ECU
is read as agreed: a config with a configurable poller. The rest as it is."
The owner re-flashes the board over USB at home himself.

| topic | now decided | replaces |
| --- | --- | --- |
| GitHub | only from Android: logs, CAN captures, the car file / settings, release downloads. The token lives in the app. The board has no TLS, no GitHub client, no NET proxy over the link | the board's Cloud / LogPush / CfgSync / GhOta (today the board holds the token and syncs) |
| board updates | the app over USB (today's `BoardFlash.kt`, later the MO `ota` message) | GhOta on the board |
| WiFi | AP only, only for OTA: (a) a knob's button held at power-up, or (b) no USB host answered within 60 s of boot. One OTA endpoint, no pages. Off as soon as a USB host says HELLO. No station mode | WiFi station, the web UI, safe-mode-only AP of §3 |
| the poller | configurable, in the app (scheduler + DDT watch of `can-architecture.md`), through gs_usb and the board's firewall | CarDiag's polls on the board |
| UART | the board forms every frame as today, decoding the CAN rows its fields need; the field table is a config from the app (§7.3) | — (as decided) |
| knobs and rings | **the brains stay on the board** (KnobService, KnobLights: detents, actions, ring patterns); their config comes from the app; events are also sent to the app | §1's "events → app, colours ← app" |
| config | all of it on Android; the board keeps a copy in NVS of what it needs to run without the app (knobs, rings, UART fields, panel, CAN rate) | the web editors, the board as the config's home |
| the rest (panel and its screens, rules, formulas, the car screen) | **as it is**, on the board, with its config from the app | §4's "all UI moves to the app" and steps 6, 8 of §6: not in this plan |
| first flash | the owner, over USB at home (`-factory.bin`) | variant B as the way to the new partitions (B stays as a later step) |

"Button held at power-up" cannot be BOOT: BOOT is GPIO0, and GPIO0 low at
reset puts the chip in ROM download mode before our code runs (useful, but
it is variant B, not the AP). The trigger is a knob's push button (right
knob), read in the first 100 ms of `app_main`.

With no USB host for 60 s the AP comes up on its own, so in the car it will
also rise when the HU takes long to boot or the app is not running; it goes
down on the first HELLO. The AP keeps today's password and request gate.

## 1. The board's job

| part | on the board | from / to |
| --- | --- | --- |
| CAN A (MCP2518FD) | rx stream; tx only through the firewall (§2.3) | gs_usb ↔ app |
| encoders (2) | sampling, decoding, debouncing (`src/input/*`, `KnobSource`) | events → app |
| LED rings | the strip driver only | colours / pattern ← app |
| UART (canbox to the HU's MCU) | the canbox emitter as today (`Rav4Emitter`, framing, periods, ACKs, 0x90 replies, keys and volume), fed by the few CAN rows its fields need; what goes in which field is a config file (§7.3) | config ← app; HU's bytes → app |
| panel bus + AFFA3 | see §4 | |
| WiFi | off, but in safe mode: AP + one OTA endpoint (§3) | |
| OTA, boot-loop guard, safe mode | yes (§3) | |
| RAM log ring, coredump partition | yes, streamed / pulled by the app | |

**Moves to Companion** (much is already there: `ddt/`, `journal/`,
`cloud/`, `diag/ElmBridge.kt`, `update/BoardFlash.kt`, `itpms/`):

- the decode map, `Vehicle::State`, formulas, derived values, rules, alerts;
- the scheduler and every diagnostic poll (climate, UCH, engine, DDT watch),
  `docs/design/can-architecture.md`, now sending through gs_usb and the
  board's firewall;
- the ELM327 emulation on `127.0.0.1:35000` on the HU (pyren, RenScan, Car
  Scanner on the tablet);
- CAN capture and the car journal (the app records the gs_usb stream);
- logs (kept and pushed by the app), the cloud, settings sync, releases;
- the canbox field editor («Мапа» › Поля on the web page): the app edits and
  keeps the UART config and sends it to the board; the frames themselves stay
  the board's (§7.3);
- what the encoders do (volume, menu, track) and what the rings show.

## 2. The USB protocol

### 2.1 Two interfaces

| interface | what | host side |
| --- | --- | --- |
| **gs_usb** (vendor, candleLight-compatible) | CAN: channel 0 = CAN A; channel 1 = panel bus, rx only (if §4 keeps AFFA3 on the board) | Linux `can0/can1` with no driver; Companion's gs_usb driver |
| **MO link** (vendor, today's `LinkFrame`: magic, type, chan, len, CRC-16, host-tested) | everything that is not a CAN frame | Companion |

The CDC console goes: the S3's OTG has 5 IN endpoints counting EP0, and EP0 +
gs_usb + MO link + CDC's data and notify would take all of them. The log goes
over the MO link; "reboot to download" becomes an MO command instead of the
1200-baud touch.

### 2.2 Why gs_usb, and slcan in the app

- **gs_usb** (the candleLight protocol): binary, 20-byte host frames with a
  timestamp, multi-channel, bit timing and mode by control requests, an echo
  of sent frames. In the Linux kernel, so a laptop gets `candump can0` from the
  board with no tool of ours. CANable / candleLight and their clones speak it:
  the app's driver for the board is also the driver for them. Load: ~800 fps x
  20 B = 16 kB/s, nothing for USB full speed.
- **slcan** (Lawicel ASCII over CDC-ACM) is the other common firmware of cheap
  adapters. Companion gets an slcan driver too (~200 lines), so "replace the
  board by a USB-CAN" works with either kind. The board does not speak slcan.
- With a plain adapter the app has CAN A only: no encoders, rings, UART or
  panel.

### 2.3 The CAN A firewall stays on the board

The CLAUDE.md rule stays a board rule: a buggy app, or any other app on the
HU, must not drive the car's bus. Every gs_usb tx frame for channel 0 passes
`Diag::Obd::check` (today's `ObdGate`: the X84 pair table, 0x7DF modes
01/03/07/09 only, the read tier; the modify tier only armed and standing;
never 34-37, programming sessions, 28, 85, `11 40`). The SF or FF carries the
SID and is checked; CFs pass only after an allowed FF to the same id; a flow
control only to a pair with a reply in progress. Plus the token bucket
(100/s, burst 200), the quiet-bus / rate-not-locked / fault gates, and normal
mode as a lease (on with the first allowed tx, off 30 s after the last). A
refused frame comes back as a gs_usb error frame with a reason code. The
firewall is ~3 kB of code and a few hundred bytes of RAM; the gs_usb tx
handler is the only caller of `Mcp2518Source::send` (`check_rules.py`).

### 2.4 The MO link messages

Today the link carries HTTP to the board's own server on `127.0.0.1:80`. With
no web server it carries a few typed messages:

| type | dir | what |
| --- | --- | --- |
| HELLO / status | both | build, boot number, uptime, heap, reset reason, OTA state, safe mode |
| knob | board→app | detent ±n / press / release, which knob, time |
| leds | app→board | the rings' colours, or a pattern id the board runs alone |
| uart | both | bytes to the HU's MCU; bytes from it |
| panel | both | §4 |
| settings | both | the board's few: knob pins/inversion, CAN rate, panel role, firewall arm |
| log | board→app | the RAM ring, streamed; coredump pull |
| ota | app→board | begin / chunk / end with sha256; the board writes the other slot |
| reboot | app→board | normal, safe mode, ROM download |

## 3. Recovery

Two variants, both done; A is what the board does by itself, B is the floor
when the image cannot run at all.

### Variant A: the board protects itself

1. **Confirm late.** An OTA image stays on trial (APP_ROLLBACK, as today) until
   it has run ~60 s with its tasks alive; then it is marked valid. A crash, WDT
   or brown-out before that: the bootloader rolls back to the other slot.
   1.23.5 would have rolled back.
2. **Three crashes → the other slot.** A counter in RTC no-init RAM, the first
   thing in `app_main`: boots that ended under 60 s. At 3 the board marks the
   running slot invalid and boots the other one (`esp_ota_set_boot_partition`),
   with a flash-log line saying so. Cleared after 60 s up. Catches an image
   that was confirmed and loops later.
3. **BOOT 3 s → safe mode.** Held for 3 s while the board runs (not at
   power-up: BOOT, GPIO0, low at reset is the ROM's download mode, variant B),
   the board restarts in safe mode. The guard's 4th fast crash in a row also
   ends there. Safe mode is the same image with almost nothing started: no
   CAN, no panel, no knob task; only the MO link over USB and, when no USB host
   answers within 10 s, WiFi as an AP (`MegaOpen-XXXX`) with a single OTA
   endpoint (the request gate and `X-MegaOpen` header as today). No web pages.
   It stays until an image is written or the board is restarted.

What A does not cover: an image that dies before `app_main` (static
constructors) or before the guard's counter, on a USB-flashed build (never on
trial). Then B.

### Variant B: Companion flashes the board through the ROM

The ESP32-S3's ROM download mode is in mask ROM and cannot be erased. Entered
by an MO `reboot download` from any running image (the RTC force-download
bit, then a reset), or by holding BOOT at power-up. The chip then shows up as
USB-Serial-JTAG, **303A:1001**. Companion opens it (CDC-ACM, a device filter
entry), speaks esptool's SLIP protocol (a Kotlin port of esptool-js, the code
the web installer already runs) and writes the full image: bootloader,
partition table, app. The APK carries the last release's factory image, so no
internet is needed in the car. This is also how the 2.0 partition table gets
onto the board (step 2): the migration is the first real test of B.

### Partitions (16 MB, one full flash through B)

| name | size | note |
| --- | --- | --- |
| nvs | 20 kB | same offset: settings survive |
| otadata | 8 kB | |
| ota_0, ota_1 | 3 MB each | as now |
| coredump | 64 kB | |
| — | ~9.9 MB free | littlefs goes: no captures or log files on the board |

A separate recovery partition is not needed with A + B. Keep it as an option
if A's safe mode ever turns out to depend on too much of the image.

## 4. AFFA3 and the glass: on the board or in the app

The panel bus is a second CAN wired to the board. The question is who runs
the AFFA3 protocol (registration, heartbeat, transfers, key ACKs) and who
decides what the glass shows.

**What the protocol needs** (`docs/DISPLAY-INIT-SPEC.md`, AffaDisplay):

- a heartbeat every 1 s; the panel drops us after `AFFA_PEER_TIMEOUT_MS`;
- registration: every probe ACKed, in sequence;
- a render is a multi-frame transfer with the panel's flow control after
  **every** frame (`30 01 00`, block size 1): one round trip per 8 bytes;
- the panel's key reports must be ACKed.

**What USB to an Android app gives**: a few ms per round trip on a good day,
100-500 ms on a bad one (GC, Doze, a HU busy booting or switching sources),
nothing while the app is not running (HU boot ~20-30 s, app updates, crashes).

| | protocol on the board, UI in the app (**recommended**) | everything in the app (board = 2-channel USB-CAN) |
| --- | --- | --- |
| board memory | AffaDisplay + TwaiLink + PanelOps: ~60-80 kB flash, ~15 kB RAM | none |
| panel stays registered when the app stalls / is absent | yes | no: re-registration after each stall, keys lost |
| a render | one MO message (the op + text), the board does the ~10-30 frame transfer | 10-30 USB round trips, each a chance for a timeout |
| keys | ACKed at once by the board, sent to the app | ACKed after a USB round trip; the panel repeats or drops |
| without the app | a fallback screen (clock, "MegaOpen") | glass blank or stale |
| a plain USB-CAN instead of the board | panel needs the board | works in principle, best-effort |
| what the app sends | PanelOps ops: Text, Menu, Highlight, Popup, Fullscreen, Time, Power..., gets the delivery verdict and the keys | raw frames |

So: **the protocol stays on the board** (AffaDisplay unchanged, the loop task
that polls it, the radio code exchange). **All UI moves to the app**: the
panel menu (`PanelMenu`, `MenuEngine`), the screens and profiles, media
panes, the car screen, popups, the glass policy (`GlassGate`'s "a person's
screen wins"). The board keeps one fallback screen while no app is connected.
UiTask, ScreenStore, the screen profiles in littlefs and the pane renderers
leave the board, which is most of the panel's RAM and flash today.

## 5. What goes from the board

- the web server (PsychicHttp), the pages, the request gate's routes but OTA's;
- WiFi in normal mode, mDNS; WiFi stays linked only for safe mode;
- BLE and the Apple clients (`FEATURE_BLE=0` in the car already; the code
  leaves the car build);
- NetJob, LogPush, Cloud, CfgSync, GhOta, the TLS roots;
- littlefs: the flash log, the CAN recorder (capwr), the screen store;
- ObdElm (TCP 35000), CarDiag's polls, the formula / rule engines, the
  sniffer; the decode table shrinks to the rows the UART config names;
- UiTask's screens, PanelMenu, media panes; the emitter stays (§7.3).

Kept as code but out of the car build: `env:direct` and the resistive / matrix
keys (never delete them).

Expected: ~1-1.5 MB less image (WiFi stays for safe mode only, so lwIP and the
WiFi driver remain linked; httpd, TLS, pages, the engines and the UI go),
100+ kB of DRAM back, ~12 fewer tasks (net, netjob, httpd, elm, logbus, capwr,
applink's loopback, ui, hu, car's engines, ble). Measured after step 8, not
promised.

## 6. Migration

Each step is a release the car runs. Hours: one engineer, board + app, tests
included.

| # | step | breaks for the user | h |
| --- | --- | --- | --- |
| 0 | **Now, on 1.23.x**: variant A (confirm at ~60 s, 3 crashes → other slot, BOOT 3 s → safe mode with USB OTA and the WiFi AP + OTA endpoint); capwr's scan bounded and yielding | nothing | 10 |
| 1 | Variant B: Companion's ROM flasher for 303A:1001, `reboot download`; bench: a factory image from the tablet, no PC | nothing | 16 |
| 2 | 2.0 partition table written by B; littlefs pulled to the app first | one full flash from the app; captures and the flash log off the board | 6 |
| 3 | gs_usb on the board (CAN A rx, tx through the firewall); Companion gs_usb + slcan drivers; the app records CAN | nothing, adds | 40 |
| 4 | The app decodes: decode map, State, formulas, derived, rules in Kotlin, in shadow beside the board's, compared over a week of drives | nothing in shadow | 40 |
| 5 | Diagnostics in the app: scheduler + polls over gs_usb, ELM on the HU's loopback; CarDiag and ObdElm leave the board | climate panel, stop-frame need the app | 24 |
| 6 | Knobs and rings over the MO link: events to the app, colours from it; the app decides the actions while it runs; with no app the board's own key and volume codes on the UART (§7.2) | nothing: keys work with or without the app | 12 |
| 7 | UART config instead of the editor: the board keeps sending as today (emitter, keys, volume); the field table and the CAN rows behind it become one config file the app edits and sends over the MO link (stored in NVS through a `Migrations` step); the web editor goes in step 9 | nothing: DUDU's screens keep working without the app; editing moves to the app | 12 |
| 8 | Panel UI in the app (§4); the board's fallback screen | panel menu and screens need the app | 40 |
| 9 | Remove web, cloud, BLE, littlefs, the engines; MO messages replace HTTP-over-link; WiFi only in safe mode | no web page, no AP in normal use, no phone/laptop over WiFi; dev access over USB | 24 |

About 225 h. Step 0 is urgent and stands alone. Steps 1-2 come before
anything that moves a feature, so every later step lands on a board the
tablet can bring back. Steps 4-8 keep the board's version until the app's
matches it. Step 9 is last: it is where the memory comes back.

What only the car shows: the guard against a real WDT loop (bench first, with
a test image that WDTs at minute 2), AFFA3 at the app's render rate, knobs and
keys during HU boot and sleep, gs_usb + firewall with pyren on the tablet.

## 7. Decided (owner, 2026-12-14)

1. **AFFA3**: the protocol on the board, all UI in the app, a fallback screen
   while no app is connected (§4).
2. **Knobs and panel keys with no app** (HU booting, app dead): the board
   sends the keys and the volume on the UART itself, as a canbox does
   (today's RAV4 key codes).
3. **The canbox UART** (owner, 2026-12-14, later the same day: "we send to
   the UART as we did, a config instead of the editor"): the board forms every
   UART frame itself, as now (data, keys, volume), from the CAN rows its fields
   need. Which signal goes to which field, and those rows, are a config the app
   edits and sends; the web editor goes. The UART works with or without the
   app.
4. **The board's captures and flash log** are pulled to the app first, then
   the flash is erased with the new partition table (step 2).
5. **BOOT in the car**: still open, the owner will check whether it can be
   reached. Until then variant B is entered only by `reboot download` from a
   running image, and safe mode only by the guard.

Step 0 (variant A on 1.23.x) is another session's (d20e5047).
