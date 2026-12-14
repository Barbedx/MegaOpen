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
| knobs and rings | the board samples and decodes the encoders and drives the rings (the low-level brains: KnobSource, the strip, its patterns) and sends the events to the HU; what an event does and which pattern shows is the app's config. With no app: the default keys and volume on the UART (§7.2) | — |
| config | all of it on Android (JSON); the board keeps the last good copy it needs to run without the app, in two slots (§8): UART fields and the CAN rows behind them, knobs, rings, panel role, CAN rate | the web editors, the board as the config's home |
| panel | **thin client** (owner, the same evening): AFFA3's protocol on the board, the app sends what to show over USB, a fallback screen while no app (§4 as written) | the "as it is" reading of "the rest as is" |
| UART | **unchanged**: everything goes as now; the board forms the frames | — |
| what to send on the UART, which ids to read | decided by the app, sent as the config (§8) | — |
| rules, popups, the car screen | in the app (they draw on the glass through the thin client) | — |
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
3. **Safe mode** (§0): the right knob's button held at power-up, or the
   guard's 4th fast crash in a row. The same image with almost nothing
   started: no CAN, no panel, no config applied; only the MO link over USB and
   the WiFi AP (`MegaOpen-XXXX`) with a single OTA endpoint (the request gate
   and `X-MegaOpen` header as today). No web pages. It stays until an image is
   written or the board is restarted. The normal image raises the same AP when
   no USB host says HELLO within 60 s of boot (§0).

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
| cfg | 2 x 64 kB | the config's two slots (§8), raw, no filesystem |
| coredump | 64 kB | |
| littlefs | shrunk, until step 4 | then gone: no captures or log files on the board |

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

## 6. Migration (replaces the plan of the morning)

Each step ships a firmware and an APK that work together in the car; the
board's old way stays until the app's new one is there. Hours: one
engineer, board + app, tests included. Step 0 (variant A: confirm at ~60 s,
3 crashes -> the other slot) is session d20e5047's and comes first.

| # | step | breaks for the user | h |
| --- | --- | --- | --- |
| 1 | **GitHub from Android.** The app holds the token and does all of it: logs (pulled over USB: `/api/logs`, the flash log, coredump), the car file / settings sync, release download and the board's update over USB (`BoardFlash.kt`). The board loses Cloud, LogPush, CfgSync, GhOta, NetJob, the TLS roots and the NET proxy frames | the token is entered once in the app; nothing syncs while the app is not running | 22 |
| 2 | **Safe config** (§8): the `cfg` partition with two slots, schema + version, check before apply, trial and revert; the app sends the config over USB; the car file moves from littlefs into a slot once. New partition table: **the owner's USB flash at home** (`-factory.bin`, captures pulled first) | one USB flash; the config is edited in the app only (the web editors read-only until step 3) | 26 |
| 3 | **WiFi = AP for OTA only** (§0): the knob button at power-up or no USB for 60 s; one OTA endpoint; no station mode, no pages | no web page, no home-WiFi access; dev access over USB (`tools/usb_link.py`) | 12 |
| 4 | **CAN to the app**: gs_usb + the firewall (§2); the app records CAN and keeps the journal; capwr and littlefs leave the board | nothing; captures now live in the app | 40 |
| 5 | **The poller in the app**: scheduler + configurable polls + DDT watch over gs_usb, ELM on the HU's loopback; CarDiag and ObdElm leave the board | climate panel values and the engine stop-frame need the app | 24 |
| 6 | **Thin panel** (§4): render ops over USB, fallback screen; screens, menu, rules and popups move to the app | panel menu and screens need the app; keys and the fallback do not | 40 |
| 7 | **Knob and ring events to the app**, their meaning in the config; the default keys and volume on the UART with no app | nothing | 10 |
| 8 | **HTTP-over-link -> typed MO messages**, httpd gone; memory measured | nothing (same APK line) | 20 |

About 195 h. Step 1 can start now: the app already has the cloud screens,
`BoardFlash.kt` and the link; the board only loses code. Steps 2-3 need the
owner's one USB flash and are best shipped together. Steps 4-8 each remove a
part from the board after the app has taken it.

What only the car shows: the guard against a real WDT loop (bench first, with
a test image that WDTs at minute 2), the HU's boot and sleep against the 60 s
AP rule, AFFA3 at the app's render rate, gs_usb + firewall with pyren on the
tablet.

## 8. The config: safe by construction

The owner: "make it safe, so it does not break the board a third time: I have
to pull it out of the wiring every time". The app owns the config (JSON); the
board keeps the last good copy of what it needs alone (UART fields and the
CAN rows behind them, formulas those fields use, knobs, rings, panel role,
CAN rate). Rules a config must obey on the board:

1. **Checked before it is kept.** A config arrives over USB in chunks with a
   sha256. The board parses it into a staging copy (PSRAM, size capped at
   32 kB), checks the schema number (the firmware knows exactly one; another
   is refused with `cfg_schema`), every limit (rows, fields, ids 11/29-bit,
   expression sizes: today's `Formulas::check`, `DecodeTable` limits), and that
   every name resolves. Any failure: refused with a code and the path
   (`cfg_bad: uart.fields[3].sig`), nothing stored, the running config kept.
2. **Written atomically, two slots.** Raw `cfg` slots A and B, no filesystem.
   A slot: header {magic, schema, seq, length, crc32} + the JSON. The new
   config goes into the slot not in use, is read back and its crc checked,
   and only then becomes current by its higher `seq`. A power cut at any
   moment leaves the old slot whole.
3. **A trial, like OTA.** A new config runs on trial until 60 s of uptime;
   a crash, WDT or brown-out during the trial marks its slot bad at the next
   boot (an RTC no-init flag set before applying, cleared at 60 s), and the
   board starts on the other slot. The app is told (`cfg_reverted`, the seq).
4. **Start never fails on config.** At boot the board reads two headers,
   crc-checks the newer slot (64 kB at most, ~1 ms), parses it; on any error it
   takes the other slot, then the built-in defaults (`decode_defaults.inc`,
   the factory UART fields), and says so in HELLO. The parse is bounded by
   the cap, not by the data.
5. **No heavy work at start.** Nothing at boot depends on how many files or
   how much data there is: no directory scan, no filesystem mount (littlefs
   goes in step 4, and until then it is mounted after the trial, never before
   the first frame), no log replay, no network. Anything that can grow runs
   later, in small steps that yield (the 1.23.5 lesson).
6. **The board reports what it runs.** HELLO carries the schema, the seq and
   the sha of the current config and whether it is on trial; the app shows
   "the board runs config #N" and re-sends when they differ.
7. **Safe mode ignores the config** (§3): a config that slips through all of
   this cannot keep the board from OTA.

The firmware and the config schema move together: a firmware with schema
N+1 converts slot content of N once at boot (a `Migrations`-like step,
host-tested), and the app of the same release writes N+1. No shims (CLAUDE.md).

## 9. Risks

| risk | effect | answer |
| --- | --- | --- |
| The HU boots slowly (20-30 s, longer after an update) | no app at first | the board runs alone: panel fallback, UART data from its own decode, keys and volume, rings; the 60 s AP rule may fire on a slow boot (it goes down on HELLO) |
| Android kills the app (OEM task killers on DUDU, low memory, an update) | the app's features stop: screens, poller, logs, rules | foreground service + battery exemption (CompanionService has both); the board keeps the safe part; the app reconnects on its own and re-sends the config only if the sha differs |
| USB permission after an app reinstall | Android asks again; until a tap on the HU the app has no board | device filter in the manifest (USB_DEVICE_ATTACHED), the dialog's "always" box; a reinstall is a moment the owner is at the HU anyway |
| The HU sleeps (DUDU's sleep mode) while the board, on 12 V, runs | no USB host: the 60 s AP rule raises WiFi in a parked car | the AP rule counts only from boot, once per boot, and the AP turns off after 10 min with no client |
| USB latency / stalls (GC, Doze, a busy HU) | late renders, late poll results | AFFA3 and the UART never wait on the app; the poller is the app's own and tolerant of a late reply |
| The car's USB history (`megaopen-car-usb-findings`: VBUS diode-OR tripping the DUDU port, CarLink grabbing interface 0, boots that never enumerated) | the whole design rests on USB | the data-only cable and the interface order that work since 1.22 stay; HELLO and the link counters in the app's health; the AP is the way in when USB is down |
| The app becomes the product | most work moves to Kotlin; a bug there is a bug in the car | the board keeps the parts that must not stop (panel protocol, UART, keys, firewall); the app's parts ship with tests and the board's health |
| Volume of work (~195 h) | months at evening pace | steps ship one by one, each useful alone; step 1 frees the most risk (TLS, NetJob) for the least work |
| A plain USB-CAN instead of the board | no panel, knobs, rings or UART | stated in §2.2: a future option for CAN only |

## 7. Decided (owner, 2026-12-14)

1. **AFFA3**: the protocol on the board, all UI in the app (a thin client), a fallback screen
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
   the flash is erased with the new partition table (step 2, the owner's USB flash at home).
5. **BOOT in the car**: still open, the owner will check whether it can be
   reached. The safe-mode trigger is the right knob's button (§0); BOOT at
   power-up is ROM download (variant B), also entered by `reboot download` from a
   running image.

Step 0 (variant A on 1.23.x) is another session's (d20e5047).
