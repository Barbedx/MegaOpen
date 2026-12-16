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
| WiFi | **replaced by §14 decision 3** (no WiFi in the main image; the AP is the recovery image's, entered by the panel menu, the app, three crashes or three quick power cycles). Was: AP only, only for OTA: (a) a knob's button held at power-up, or (b) no USB host answered within 60 s of boot. One OTA endpoint, no pages. Off as soon as a USB host says HELLO. No station mode | WiFi station, the web UI, safe-mode-only AP of §3 |
| the poller | configurable, in the app (scheduler + DDT watch of `can-architecture.md`), through gs_usb and the board's firewall | CarDiag's polls on the board |
| UART | the board forms every frame as today, decoding the CAN rows its fields need; the field table is built into the image (§8) | — (as decided) |
| knobs and rings | the board samples and decodes the encoders and drives the rings (the low-level brains: KnobSource, the strip, its patterns) and sends the events to the HU; what an event does and which pattern shows is the app's config. With no app: the default keys and volume on the UART (§7.2) | — |
| config | on Android, but the UART config is built into the image (§8); runtime settings (knobs, rings, panel role, CAN rate) are range-checked NVS keys set over USB | the web editors, the board as the config's home |
| panel | **thin client** (owner, the same evening): AFFA3's protocol on the board, the app sends what to show over USB, a fallback screen while no app (§4 as written) | the "as it is" reading of "the rest as is" |
| UART | **unchanged**: everything goes as now; the board forms the frames | — |
| what to send on the UART | the built-in config (§8), changed by a rebuild and a flash from the tablet; which ids the app polls is the app's own config | — |
| rules, popups, the car screen | in the app (they draw on the glass through the thin client) | — |
| first flash | the owner, over USB at home (`-factory.bin`) | variant B as the way to the new partitions (B stays as a later step) |

"Button held at power-up" cannot be BOOT: BOOT is GPIO0, and GPIO0 low at
reset puts the chip in ROM download mode before our code runs (useful, but
it is variant B, not the AP). The trigger is a knob's push button (right
knob), read in the first 100 ms of `app_main`.

(**Replaced by §14 decision 3**: no AP in the main image; see there for the
ways into the recovery image's AP. Kept as it was planned:) With no USB host
for 60 s the AP comes up on its own, so in the car it will
also rise when the HU takes long to boot or the app is not running; it goes
down on the first HELLO. The AP keeps today's password and request gate.

## 1. The board's job

| part | on the board | from / to |
| --- | --- | --- |
| CAN A (MCP2518FD) | rx stream; tx only through the firewall (§2.3) | gs_usb ↔ app |
| encoders (2) | sampling, decoding, debouncing (`src/input/*`, `KnobSource`) | events → app |
| LED rings | the strip driver only | colours / pattern ← app |
| UART (canbox to the HU's MCU) | the canbox emitter as today (`Rav4Emitter`, framing, periods, ACKs, 0x90 replies, keys and volume), fed by the few CAN rows its fields need; what goes in which field is built into the image (§8) | HU's bytes → app |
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
- the ELM's TCP port `127.0.0.1:35000` on the HU (pyren, RenScan for Android, Car
  Scanner on the HU), a pipe to the board's ElmEngine (§10);
- CAN capture and the car journal (the app records the gs_usb stream);
- logs (kept and pushed by the app), the cloud, settings sync, releases;
- the canbox field editor («Мапа» › Поля on the web page) goes: the UART
  config is built into the image (§8) and the app shows it read-only; the
  frames themselves stay the board's;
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
   no USB host says HELLO within 60 s of boot (§0). (**Replaced by §14
   decision 3**: the normal image has no AP.)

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
onto the board: the owner flashes 2.0 over USB at home (§6, stage 9); B is a later tool.

### Partitions (16 MB, the owner's one USB flash of 2.0)

| name | size | note |
| --- | --- | --- |
| nvs | 20 kB | same offset: settings survive |
| otadata | 8 kB | |
| ota_0, ota_1 | 3 MB each | as now |
| coredump | 64 kB | |
| — | ~9.9 MB free | littlefs goes (stage 4): no captures, log or config files on the board |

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
- the TCP 35000 server (it moves to Companion; ElmEngine stays, §10), CarDiag's polls, the rule engine, the
  sniffer; the decode table shrinks to the rows the UART config names;
- UiTask's screens, PanelMenu, media panes; the emitter stays (§8).

Kept as code but out of the car build: `env:direct` and the resistive / matrix
keys (never delete them).

Expected: ~1-1.5 MB less image (WiFi stays for safe mode only, so lwIP and the
WiFi driver remain linked; httpd, TLS, pages, the engines and the UI go),
100+ kB of DRAM back, ~12 fewer tasks (net, netjob, httpd, elm, logbus, capwr,
applink's loopback, ui, hu, car's engines, ble). Measured after step 8, not
promised.

## 6. Migration: bench stages, one 2.0 into the car

Owner (2026-12-14): no intermediate APKs or releases in the car. "Finish the
app, then we test." Every stage below is checked on the bench only; the car
gets the finished 2.0 (firmware + APK) at once, after the owner's USB flash at
home. Hours: one engineer, board + app, tests included.

| # | stage | done when (on the bench) | h |
| --- | --- | --- | --- |
| 0 | **Boot-loop guard** (`fix/bootloop-guard` aa8cacc, session d20e5047) taken into 2.0 | a test image that WDTs at minute 2 lands on the other slot after 3 crashes; an OTA image that crashes before 60 s rolls back; the knob button at power-up gives the AP + OTA | 2 |
| 1 | **GitHub from Android**: the token in the app; logs, coredump, car journal, captures, release download, the board's update over USB; Cloud, LogPush, CfgSync, GhOta, NetJob, TLS roots, the NET proxy leave the board | the app pushes a log and a coredump of the bench board and updates it over USB from a GitHub release; the image's map file has no mbedTLS / NetJob; a log line written while the app was off arrives once, after HELLO ; the log ring pulled with acks (§13) | 25 |
| 2 | **UART config at build time** (§8): the JSON in the repo, `tools/gen_uartcfg.py` -> `.inc`, host-tested; the car file, decode / formula editors and littlefs `car.json` leave the board | host tests: the config's schema, limits and names; a recorded drive replayed into the emitter gives the same UART bytes as 1.23.4 | 8 |
| 3 | **WiFi = AP for OTA only** (**replaced by §14 decision 3**: the AP lives in the recovery image only; this row is the plan as it was): knob button at power-up or no USB HELLO for 60 s; one OTA endpoint; station mode and the pages go | OTA through the AP from a phone; no AP while the app is connected; AP off after 10 min alone | 12 |
| 4 | **CAN to the app**: gs_usb + the firewall (§2); the app records CAN and keeps the journal; the CAN backlog ring in PSRAM (§13); capwr and littlefs leave the board; the 2.0 partition table | `candump` on a PC through gs_usb; the app's capture of the bench bus matches the board's counters; refused tx come back with their codes (host tests for the firewall); 10 min of bench bus with the app killed arrive after HELLO with no gap and the loss counter 0 | 46 |
| 5 | **The poller in the app** (configurable polls, DDT watch) + **the OBD path** (§10); CarDiag's polls leave the board | the app's polls and pyren on the HU against a bench ECU stand-in (a second board answering 0x744/0x7E0 as recorded), one request in flight | 30 |
| 6 | **Thin panel** (§4): render ops over USB, fallback screen; screens, menu, rules and popups in the app | the bench panel registers and keeps registered with the app killed; the app's car screen, menu and a popup on the glass | 40 |
| 7 | **Knob and ring events to the app**; the default keys and volume on the UART with no app | knobs drive the app; with the app killed they still send volume / keys on the UART | 10 |
| 8 | **HTTP-over-link -> typed MO messages**, httpd gone; heap and image measured | the app works over the MO messages only; heap and image size written into this doc | 20 |
| 9 | **Release 2.0**: full bench run (a day with the panel, knobs, UART logger, CAN replay), the owner's USB flash at home (`-factory.bin`, captures and the flash log pulled first), then the car | the bench day without a reset; the car: `[ota]`-free first boot, panel, UART, knobs, app link | 8 |

About 200 h. Stage 0 and 1 can start now. Order: 1-3 make the board smaller
and safer first (TLS, NetJob, littlefs at boot are what broke it), 4-5 give
the app the bus, 6-8 move the UI and the transport, 9 is the one release.

## 8. The UART config: built in, checked at build time

Owner: "a normal config, it can be at compile time. On an update we upload
files from the tablet to the board anyway; rebuild and flash, no big deal."

**Chosen: the config is compiled into the image.** The JSON (the UART fields,
the CAN rows behind them, the formulas those fields use) lives in the repo;
`tools/gen_uartcfg.py` turns it into a `.inc` as `decode_defaults.inc` is
today; host tests check its schema, limits and names, and replay a recorded
drive through it. Why this one:

- a bad config fails the **build** or a host test, never the board: there is
  no parse at boot, no storage to corrupt, nothing that grows with data;
- it ships and rolls back with the image: the OTA trial and the boot-loop
  guard (stage 0) cover it with no extra code;
- the two-slot store with its own 60 s trial (the previous version of this
  section) would be a second rollback mechanism beside OTA's, ~25 h of code
  and tests for a config that changes a few times a year.

A change of fields = edit the JSON, build, flash from the tablet over USB.
The app shows the config the board runs (its sha in HELLO) and the JSON as
read-only.

If a config without a rebuild is ever wanted, the next simplest safe form
is a file flashed *with* the update (a `cfg` data partition written in the
same OTA session, sha-checked): read at boot within a fixed size, schema
checked, and on any fault the built-in config, with `cfg_bad` in HELLO. Not
in 2.0.

What stays a runtime setting (NVS, today's `SettingsRegistry`, each key
range-checked, set over USB): knob pins and inversion, ring brightness, panel
role, CAN rate. The ids the *app* reads (its poller) are the app's own config,
not the board's.

## 9. Risks

| risk | effect | answer |
| --- | --- | --- |
| The HU boots slowly (20-30 s, longer after an update) | no app at first | the board runs alone: panel fallback, UART data from its own decode, keys and volume, rings; the 60 s AP rule may fire on a slow boot (it goes down on HELLO) |
| Android kills the app (OEM task killers on DUDU, low memory, an update) | the app's features stop: screens, poller, logs, rules, the OBD port | foreground service + battery exemption (CompanionService has both); the board keeps the safe part; the app reconnects on its own |
| USB permission after an app reinstall | Android asks again; until a tap on the HU the app has no board | device filter in the manifest (USB_DEVICE_ATTACHED), the dialog's "always" box |
| The HU sleeps (DUDU's sleep mode) while the board, on 12 V, runs | no USB host: the 60 s AP rule could raise WiFi in a parked car | the AP rule counts only from boot, once per boot; the AP turns off after 10 min with no client |
| USB latency / stalls (GC, Doze, a busy HU) | late renders, late poll results | AFFA3 and the UART never wait on the app; the poller tolerates a late reply |
| The car's USB history (`megaopen-car-usb-findings`: VBUS diode-OR tripping the DUDU port, CarLink grabbing interface 0, boots that never enumerated) | the whole design rests on USB | the data-only cable and the interface order that work since 1.22 stay; the AP is the way in when USB is down |
| One release into the car, no intermediate car tests | car-only faults (timings, the HU's sleep, USB in the car) show up all at once | the bench day of stage 9 with the panel, knobs and a UART logger; recorded drives replayed; 1.23.4's image kept on the tablet for a USB flash back |
| The app becomes the product | most work moves to Kotlin | the board keeps what must not stop (panel protocol, UART, keys, firewall, ELM) |
| Volume of work (~190 h) | months at evening pace | stages are independent on the bench; 0-3 first, they remove what broke the board |

## 10. The OBD adapter: apps on the HU only

Owner: "through the board we go into OBD"; RenScan on the iPhone is dropped
("forget it", 2026-12-14). The clients are the apps on the HU itself (pyren,
RenScan for Android, Car Scanner), over the HU's loopback:

```
pyren / RenScan / Car Scanner on the HU  --TCP 127.0.0.1:35000-->  Companion
Companion  --USB, MO link "elm" channel-->  board: ElmEngine -> firewall -> CAN A
```

- **ElmEngine stays on the board** (292 lines, host-tested). Companion is a
  pipe: TCP bytes in, one ELM line per MO message, the text back. The
  firewall (§2.3) checks every request.
- Companion listens on `127.0.0.1:35000` only, while the adapter is on
  (today's `ElmBridge.kt` path). Nothing listens on the HU's WiFi.
- One diagnostic owner at a time, as today: a second client gets `BUS BUSY`.
- Companion killed = no port: the client sees a closed socket and reconnects
  once the foreground service is back.

## 11. Experiment: canbox data straight into Android (does not block)

Whether Companion can give DUDU's own car screens the canbox data (dashboard,
doors, climate) inside Android, with no UART, so one USB link is left. The
owner runs the research in `dudu7-lab` with a separate agent. If it works, the
UART emitter becomes an option of the app; if not, the board keeps sending
on the UART (§8). The plan above does not wait for it.

## 12. Engineering rules (the brief for whoever builds 2.0)

Owner: "work the code well, current patterns, clean code, KISS, like
professional equipment, not something knocked together on a knee". These
rules hold for every stage of §6; a stage is not done while one is broken.

### 12.1 Shape

- **One module, one job, one owner.** Board: `bus/` (CAN A, panel bus),
  `usb/` (gs_usb, MO link), `gate/` (the firewall, ElmEngine), `panel/`
  (AffaDisplay host: render ops, fallback screen), `uart/` (emitter + its
  built-in config), `knobs/`, `boot/` (guard, safe mode, AP OTA), `log/`.
  App: `link/` (USB, gs_usb, slcan, MO), `car/` (decode, state, rules),
  `diag/` (poller, DDT, ELM pipe), `panel/` (screens), `cloud/` (GitHub),
  `update/`. A module exposes a small interface header / Kotlin interface;
  nothing reaches into another's internals.
- **Logic is pure, hardware is a thin edge.** Every decision (firewall,
  ISO-TP, emitter, knob decoding, config checks, the boot guard's verdict,
  the MO framing) is a plain class with no Arduino / FreeRTOS / Android
  type, driven by its inputs and a clock passed in. The edge (drivers,
  tasks, UsbManager) only moves bytes. The pure part is what the host tests
  run.
- **KISS.** The simplest thing that meets the requirement; no framework, no
  plugin system, no config knob nobody asked for, no abstraction with one
  user. Fewer tasks, fewer queues, fewer states. Deleting code is progress.
- **No global mutable state.** Each task owns its objects; others talk to it
  through its queue or a published snapshot (`Snapshot<T>`, one writer). No
  `static` variables holding state in functions, no singletons beyond the
  hardware drivers, no shared buffers without one named owner. Constants are
  `constexpr`.
- **Nothing blocks a task that others wait on.** No waits in a task that
  owns hardware; timeouts everywhere; every queue bounded, with a drop
  counter.
- **One way to do a thing.** One ISO-TP, one transmit path, one framing,
  one log API, one settings registry. A second copy is a bug
  (`docs/BACKLOG.md` «Findings»).

### 12.2 Determinism

- **Start is fixed and small**: guard, NVS, drivers, tasks, in that order;
  nothing whose time depends on the amount of data (no scans, no mounts, no
  replays). Each step logged with its ms; a start over 500 ms to the first
  CAN frame is a test failure on the bench.
- **Static memory.** Buffers sized at build time; no heap allocation after
  start on the board; PSRAM for the big ones, said where. Stack sizes in one
  table (`TaskPlan.h`), checked by the high-water marks in the log.
- **Watchdogs on**: the task WDT on every task that owns hardware, the IDLE
  tasks watched (1.23.5's starvation is then a log line, not a loop).
- **Errors are values.** Refusals are codes (`e.<code>`), never silent; no
  exceptions on the board; in Kotlin `Result` / sealed types at module edges,
  no swallowed `catch`.

### 12.3 Tests

- **Host tests first** (`pio test -e native`, JUnit in the app) for every
  pure class, written with the code, including the bad inputs: torn frames,
  wrong CRC, a full queue, a lost USB, a refused request.
- **Real data.** Recorded drives (`test/fixtures`, the car journal's
  captures) replayed through the decode and the emitter; the expected UART
  bytes are the output of 1.23.4 on the same drive. AFFA3 sequences from the
  OEM captures.
- **The bench is a car.** A second board plays the car's bus from a
  recording and answers as the climate / UCH / engine ECUs did; the panel and
  knobs are real; a USB-UART logger reads the canbox line. Each stage's "done
  when" (§6) runs there.
- **Every bug gets the test that would have caught it** before the fix.

### 12.4 Static checks, warnings as errors

- Board: `-Wall -Wextra -Werror` on our sources (not the libraries'),
  `clang-tidy` (bugprone, performance, cppcoreguidelines subset) and
  `cppcheck` in CI; `tools/check_rules.py` as today (one transmit path, NVS
  keys, task plan).
- App: Kotlin `allWarningsAsErrors = true`, Android lint `warningsAsErrors`
  with a short, commented disable list, `detekt` + `ktlint` in CI.
- CI fails on any of them; no suppression without a comment saying why.

### 12.5 Style

- **C++17**, as the toolchain allows: `enum class`, `constexpr`,
  `std::array`, `span`-like views (pointer + length), RAII for locks; no raw
  `new` after start, no macros for logic, no `String` (Arduino) on hot paths.
  Names say what a thing is; functions short; comments say *why*, not what.
  `.clang-format` in the repo, applied by CI.
- **Kotlin**: coroutines with structured concurrency (one scope per
  service, no `GlobalScope`), `Flow` for streams, immutable data classes,
  sealed types for states and results, dependency passing by constructor (no
  service locator); UI state hoisted, Compose screens stateless.
- **Docs**: each module's header says what it owns, who calls it, from which
  task; `ARCHITECTURE.md` and `CLAUDE.md` updated in the same commit as the
  code they describe.

## 13. While the app is away: rings in PSRAM, pulled on demand

Owner: "if the app is not connected and takes nothing, does it pile up in
PSRAM and come out bit by bit on request?" Yes, for CAN and for the log.

**Two rings, fixed size, PSRAM** (the N16R8 has 8 MB):

| ring | size | content | allocated |
| --- | --- | --- | --- |
| CAN | 4 MB | CAN A (and the panel bus, flagged) in the capture's v2 format (`src/capture/CapFormat.h`), 64 kB segments | once, first thing after PSRAM init, a build-time constant; if PSRAM cannot give it, 1 MB and a HELLO flag |
| log | 512 kB | log lines and events (boot, reset reason, faults, gate refusals, OTA) | the same way |

- **Change-only by default**, the capture's existing filter: a frame is kept
  when its id is new or its data / length changed, plus a keyframe per id
  every 5 s and a STATS record, so periods and liveness stay visible. Full mode
  (every frame) is a setting the app can switch.
- **How long it holds** at ~800 fps: change-only v2 measured ~6.6 kB/s in the
  car (`stabilisation-1-12.md` E4): 4 MB ≈ **10 min**. Full mode, 18-byte
  records: ~14.4 kB/s, 4 MB ≈ **4.8 min**. The log ring holds hours at the
  normal rate.
- **Oldest goes first.** A segment overwritten before the app took it is
  counted (`lost`, segments and frames) and leaves a GAP record, so the app
  shows the hole with its time.
- **Nothing to flash, nothing scanned at start.** The rings start empty at
  each boot; no files, no mount, no replay. The capture's spill to littlefs
  and its files go (that is what starved IDLE0 in 1.23.5).

**Pull, paced by the app, acked:**

1. HELLO reports each ring's `oldest`, `newest` segment number and `lost`.
2. The app asks `pull(ring, seg, maxBytes)`; the board answers with that
   segment (or its part), on the MO link's lowest priority: after control
   and the live gs_usb stream, at most 200 kB/s (the link measured ~143 kB/s
   both ways on the bench; the live stream needs ~16 kB/s).
3. The app writes it to its own storage, then `ack(ring, seg)`; the board
   marks it taken (it stays in the ring until overwritten, so a lost ack
   costs a re-send, not data).
4. Meanwhile the live stream runs as usual; the ring records it too, and the
   app's ack of the newest segment ends the catch-up. A 10-minute backlog
   comes over in under a minute.

**Power lost**: PSRAM is gone, so is whatever the app had not taken. The next
HELLO has a new boot number and the reset reason; the app knows the last
segment it got and its time, and records the gap ("board lost power: N s not
received"). A crash or WDT (soft reset) also loses the rings (the heap is
rebuilt); what survives it is the coredump partition and the last ~4 kB of
log lines in RTC no-init RAM, sent with the first HELLO. Nothing is written
to flash for this, by design.

**Plan**: the log ring with its pull and ack in stage 1 (+3 h), the CAN ring
in stage 4 (+6 h). Both reuse code already on the board (the log ring, the
capture's RAM ring, v2 format and change-only filter; host-tested), minus the
spill.

## 7. Decided (owner, 2026-12-14)

1. **AFFA3**: the protocol on the board, all UI in the app (a thin client), a fallback screen
   while no app is connected (§4).
2. **Knobs and panel keys with no app** (HU booting, app dead): the board
   sends the keys and the volume on the UART itself, as a canbox does
   (today's RAV4 key codes).
3. **The canbox UART** (owner, 2026-12-14, later the same day: "we send to
   the UART as we did, a config instead of the editor"): the board forms every
   UART frame itself, as now (data, keys, volume), from the CAN rows its fields
   need. Which signal goes to which field, and those rows, are a config built
   into the image (§8, owner: "at compile time is fine"); the web editor goes.
   The UART works with or without the app.
4. **The board's captures and flash log** are pulled to the app first, then
   the flash is erased with the new partition table (stage 9, the owner's USB flash at home).
5. **BOOT in the car**: still open, the owner will check whether it can be
   reached. The safe-mode trigger is the right knob's button (§0); BOOT at
   power-up is ROM download (variant B), also entered by `reboot download` from a
   running image.

Stage 0 (the boot-loop guard, `fix/bootloop-guard` aa8cacc) is session d20e5047's and goes into 2.0. No intermediate releases: bench stages, one 2.0 into the car (§6).

**Note, step F3-rings (2026-12-14, feat/2.0-impl; built, not yet on a board).**
The rings above are on the board (env:t2can, `FEATURE_RINGS`: PSRAM and the
link). `src/app/Rings.*` is the edge: at the top of `setup()` it allocates the
CAN ring (4 MB, 64 kB segments; 1 MB and `small` if PSRAM cannot give it), the
log ring (512 kB, 16 kB segments) and the live queue (1024 records), once,
and copies the previous run's last words out of RTC no-init RAM. The pure
parts are host-tested in `test_rings`: `rings/SegRing` (slots, oldest
overwritten, `lost`/`lostFrames` for unacked segments only, ack, pull ranges),
`rings/CanLog` (the capture's change-only filter and v2 `SegEncoder` into the
ring's slots; a GAP (F_FULL) of the records lost at the start of the next
segment; STATS a second; full mode switchable, `POST /api/rings?mode=full`),
`rings/TextLog` (`MOLG` header, lines `<ms> <line>\n`), `rings/LastWords`
(4 kB tail, whole lines, garbage-proof), `link/MoData` (CAN_START, the
CAN_FRAMES batches, RING_* payloads, the 200 kB/s pacer). Fed by the car task
(CAN A), the loop task's panel tap (bus 1, both ways) and CarDiag's sends
(TX). The link speaks protocol 3 for these: HELLO_ACK `caps`, `rings`, `lw`;
LAST_WORDS after it; CAN_START/STOP and CAN_FRAMES (second after control);
RING_STAT/PULL/ACK with RING_DATA last, paced. The coredump stays on flash
for the app: `GET /api/coredump`, `POST /api/coredump/erase` (HTTP over the
link). Nothing is written to flash, nothing scanned at start. Open: the
blackbox (decision 6a), LAST_WORDS from recovery, the app's side.

## 14. Decisions, one question at a time (owner, 2026-12-14, night)

Owner's starting points: do it once and properly; no rollback to the
previous version; a board that fails is re-flashed from the tablet over USB
or from a phone over WiFi, "as if nothing happened", and that recovery path
is frozen; the heavy work goes to the app. Where this section and the ones
above disagree, this section wins.

1. **Recovery is its own small image, frozen.** Partitions: a `factory`
   recovery image (~0.5 MB) and one main app slot; no A/B, no automatic
   rollback. The recovery image does only: the USB link to the app, a WiFi
   AP that stays on the whole time it runs, and writing a new main image
   (from the app over USB, or OTA from a phone through the AP). No CAN, no
   panel, no encoders, no UART. It is never updated by OTA; only a full USB
   flash changes it.
   **Entry: three restarts.** No button. After three restarts the board
   starts the recovery image instead of the main one (what counts as a
   restart: decision 2).
1b. **Recovery has its own watchdogs (2026-12-15).** A USB OTA into
   mo-4580's recovery broke at 30 % (`[Errno 32] Pipe error` on the PC) and
   the image hung for good: enumerated but deaf on USB, its AP gone, no reset.
   The cause was not found (no log survived: recovery keeps none, and the
   COM port was dead). What is known: the prebuilt SDK already panics on the
   interrupt WDT (both CPUs) and on the task WDT for IDLE0, so neither core
   was frozen and core 0 was not starved; what nobody watched was the loop
   task (the link, the OTA timeout), IDLE1, TinyUSB's `usbd` task (priority
   24, unpinned; it posts every USB event to Arduino's 5-deep event queue
   with `portMAX_DELAY`) and httpd. Now (`src/boot/RecoveryGuard.h`, pure,
   tested in `test_boot`; `src/recovery/RecoveryWatch.cpp`):
   - the task WDT, 5 s, panic, on the loop task, IDLE0 and IDLE1; the loop
     gives IDLE1 a tick every 500 ms (a transfer can keep it busy throughout);
   - a probe every second through `usbd`'s own queue (`usbd_defer_func`) and
     httpd's work queue; `usbd` silent 5 s, or httpd 30 s (excused while the
     page's upload is open), restarts the image; the AP is checked every 5 s
     (the driver in AP mode and answering), lost twice: restart (only an AP
     that came up at start is watched, so a board without one does not loop);
   - a liveness restart waits while a transfer is open: the session's own
     idle timeout (30 s with no data) closes it, and that timeout now also
     restarts the image, so whatever wedged the transfer (the USB controller,
     a lost WiFi client) starts clean;
   - the image goes into PSRAM while it moves and into ota_0 only at
     OTA_END (#428: a flash operation during the transfer wedged the USB
     link on Windows); a transfer that ends unfinished (timeout, abort, a
     refused image) leaves ota_0 as it was; a reset while OTA_END writes
     leaves an image whose hash fails `esp_image_verify`, so `main` is false.
   Every one of these lands in recovery again: otadata still points at
   factory until a verified image is activated, and `onRecoveryStart` keeps
   recovery after `task_wdt`, `panic` or `sw` with the stored `why` (only a
   Manual entry at a power-on or brown-out goes back to main). Main's crash
   counter never sees them (main's RTC record is not touched; main is started
   from recovery by esp_restart(), which clears it). The restart is said in
   the log (`[wdt] ... restarting the recovery image`) and as HELLO `reset`
   (`task_wdt` / `panic` for the WDT, `sw` for a liveness restart).
2. **What counts as a restart: crashes only, plus a manual way from the
   app.** The counter (RTC no-init RAM, no flash writes) counts resets by
   panic, task WDT or interrupt WDT that came before 60 s of uptime; power-on
   and brown-out resets neither count nor clear it (engine cranking must
   never send the board into recovery). 60 s up clears it. Every task that
   matters, IDLE included, is under the task WDT, so a hang becomes a crash.
   The app can also send "restart into recovery" over USB. Recovery never
   returns to the main image by itself (no crash loop): it leaves only after
   a new image is written, or on "start the main image" from the app or the
   OTA page.
3. **No WiFi in the main image at all.** USB is stable; updates go from the
   app over USB. WiFi lives only in the recovery image (the rare "the HU is
   dead" case: OTA from a phone over WiFi in recovery).
   **"Recovery mode" in the panel menu (AFFA3)**: restarts into recovery, so
   it works with no HU and no app; it belongs to the board's own menu, which
   must exist without the app (decision 5).
   **Three quick power cycles** (owner, 2026-12-15, form #379): three
   power-ons of the main image in a row, each cut before 10 s up, start the
   recovery image (its AP `MegaOpen-XXXX`, password `megaopen` unless
   changed) as "Recovery mode" does: the way in with no HU, no app and no knob
   board. Only a power-on counts (not a brown-out from cranking, a crash or a
   soft restart); the count is in NVS (`boot`/`quick`), 10 s up clears it; the
   crash counter (decision 2) is apart. `src/boot/BootLogic.h` `onPowerUp`.
   **Back from an accidental recovery**: the main image is untouched in its
   slot. Recovery remembers why it started: entered by hand (panel menu or
   app), the next power-on or "start the main image" returns to the main
   image; entered after three crashes, it stays until a new image is written
   or "start the main image" is pressed (app or the OTA page), so a broken
   image cannot loop.
   The recovery image keeps a minimal web page on its AP: choose a file,
   upload, "start the main image". Nothing else.
4. **Modules: board or app.** On the board only what must work without the
   app or has hard timings; everything heavy goes to the app.

   | module today | goes to | why |
   | --- | --- | --- |
   | CAN A receive, autobaud (finds the bus rate by listening; nothing is sent until the rate is locked) | board | hardware; the lock is a safety gate |
   | CAN A transmit + firewall (`ObdGate`) | board | only the board decides what reaches the car |
   | decoding the signals the UART needs | board | the UART works without the app |
   | canbox emitter on the UART, keys, volume | board | unchanged |
   | AFFA3 protocol | board | timings |
   | encoders, rings | board | work without the app |
   | ELM327 (`ElmEngine`) | board | small, tested; the app pipes TCP to USB |
   | CAN and log rings in PSRAM | board | hold data while the app is away |
   | formulas, derived values | board only those the UART and the board's own screens need; the rest the app | decision 6 |
   | rules, popups | app | |
   | ECU polls (climate, UCH, engine, DDT) | app | heavy, configurable |
   | CAN capture files, car journal | app | storage |
   | logs, coredump to GitHub, config sync, releases | app | network, TLS |
   | WiFi, web, BT, littlefs in the main image | removed | decision 3 |
   | panel screens and menu | decision 5 | |
   **Autobaud goes** (owner: the bus is always 500k). CAN A runs at a fixed
   500 kbit/s, listen-only at start; transmit stays gated on the bus being
   heard (frames received within `BUS_QUIET_MS`) and no latched fault, which
   is the part of the old "rate locked" gate that still matters.
5. **Panel screens and menu stay on the board, as today; the app adds to
   them.** (Supersedes §4's "all UI in the app".) The UI costs ~10-20 kB of
   RAM (UI task stack 6 kB, small buffers; profiles read from flash); the RAM
   that runs out is WiFi / TLS / NetJob / BT / httpd / capture, removed anyway.
   - The board's screens, pages, menu (with Recovery mode) and popups show
     the last values it decodes from the bus, with or without the app.
   - **The app pushes its own values into the board's state** over USB as
     ordinary signals (cabin temperature, the climate setpoint, engine DTCs,
     DDT values): the board's screens show them like bus values. Origin
     "app" in the state.
   - Animations and the media visualisation come from the app as fullscreen
     render commands, as today; no app, no visualisation, the rest works.
   - Which screen shows what is set in the app and reaches the board with the
     firmware or its config (decision 7).
6a. **CAN to flash: only on an event (owner chose "C").** The PSRAM ring
   (§13, ~10 min change-only) is the normal store; on an event its content is
   copied once into a raw flash partition, no filesystem, so it survives a
   power cut.
   - Events: the engine ECU's fault flags (0x181 b5 bit 7, 0x551 b3 bit 2,
     the triggers the stop-frame uses today), "Save CAN" in the panel menu,
     and the app's command.
   - Store: a `blackbox` data partition of 2-3 slots, each the ring's size
     (4 MB); each slot a header {magic, seq, event, time, length, crc} and the
     v2 segments.
   - **No erase stalls at the event**: a slot is erased ahead, one 4 kB sector
     at a time with gaps (~1 sector/s, about 17 min for 4 MB), as soon as the
     app has taken and acked its previous content. At the event only page
     programs run (256 B, ~1 ms each, paced), never an erase. No slot erased:
     the event is counted and logged, nothing is overwritten that the app has
     not taken.
   - **Start reads only the slot headers** (a fixed handful of reads), never
     the data: time does not depend on how much is stored.
   - The app pulls dumped slots after HELLO, stores them, acks; the slot is
     then erased ahead for the next event.
   - Continuous flash recording (every frame, always) is not done: its erase
     stalls (~45 ms per sector, every ~0.6 s) would hit AFFA3, the UART and
     CAN receive.
6. **Stale values and what survives a power cut.**
   - A value the app pushed (decision 5) is shown for 30 s after its last
     update, then "--". Bus values keep today's rule: a silent bus sets speed
     and rpm to 0 and drops the rest.
   - Only the odometers and the service counter persist in NVS, as today
     (written by a background task about once a minute); everything else
     starts empty and the bus fills it within a second.
7. **The board's config is built into the firmware (owner chose "A").**
   UART fields and the CAN rows behind them, screens, pages and the menu are
   JSON in the repo, turned into `.inc` at build time and checked by host
   tests (schema, limits, signal names); a bad config fails the build, never
   the board. A change (a screen edited in the editor, a UART field) = export
   the JSON, build, flash from the tablet over USB. No config storage on the
   board, nothing parsed at start. The small settings (brightness, panel
   role, knob inversion) stay NVS keys as today, range-checked, set from the
   panel menu or the app.
8. **CAN to the app on the MO link, for now (owner chose "B").** One USB
   interface: CAN frames travel on their own MO channel beside the rest
   (batched, the link's CRC and flow control). gs_usb (§2.1-2.2) moves to
   `docs/BACKLOG.md` (Open › USB link) for after 2.0. Every transmit to CAN A
   still passes the board's firewall (§2.3), whatever sends it.
9. **ISO-TP lives on the board (owner chose "A").** The app sends a whole
   request ("to 0x744: 21 C1") over MO; the board sends the frames, answers
   the ECU's flow control within milliseconds, reassembles the reply and
   returns it. One ISO-TP (`can-architecture.md`'s `IsoTp`) for the app's
   polls and the ELM; the firewall sees the whole request; USB and Android
   latency never touch the flow control. The app owns *what* and *when* (the
   poller, DDT); the board owns *how* on the wire.
   **The engine stop-frame trigger stays on the board** (with the
   recommendation): when the engine ECU raises its fault flags, the board
   reads `17 FF 00` itself and stores the reply with the blackbox event
   (decision 6a), so a Check Injection is caught even with no app; the full
   parameter read is the app's, when it is there.
   **9b (2026-12-15, after the rc1 bench run).** The adapter switch
   (`diag/obd`, off by default) gated every DIAG_REQ, so the app's poller was
   refused (`obd_off`) and nothing it owns reached the car. The app owns what
   and when, so its switches are the opt-ins: a DIAG_REQ of the read tier to a
   physical pair of the X84 table goes with the adapter off
   (`Diag::Obd::appRead`, served by `Diag::AppServe`); the climate, UCH, block
   and DDT-watch polls are off by default in the app, the engine on, as on
   the board before. The adapter switch keeps the rest: ELM sessions (external
   apps), functional 0x7DF, and the modify tier (still armed, 10 min, and
   standing; arming needs the adapter on). The never tier is never, switch or
   not.
10. **The board decides what a knob does, always (owner chose "A").** The
   board's knob map (built-in config + the NVS settings, as today) acts the
   same with or without the app: volume, track, panel-menu navigation, keys
   on the UART. Every event is also sent to the app, which may add its own
   actions (a long hold opens a screen in the app). The rings show the board's
   state as today; the app may recolour them for a while (an alert) and hand
   them back.

**Note, step F2-strip (2026-12-14, feat/2.0-impl; built, not yet on a board).**
Decisions 3, 4 and 7 applied to the main image (env:t2can): out went WiFi
(station and AP; `WifiManager`, Improv, the IP notice), mDNS (already gone in
1.23.3), Bluetooth (`src/ble/`, `BlePipe`, the AMS source, the BLE key sinks,
NimBLE), TLS and the GitHub client (`NetJob`, `LogPush`, `Cloud`, `CfgSync`,
`GhOta`, `GhRelease`, the link's NET proxy, its frame types retired in
`mo-protocol-2.0.md` §1), ElegantOTA and `OtaMode`, littlefs and everything on
it (the flash log `LogFile`, `CanRecorder`, the car file `CarStore`, the screen
file of `ScreenStore`; the `littlefs` partition left the table), the web page
(still built by `gen_pages.py` for the app's copy and CI, filtered out of the
image) and the routes that served the page or edited config (display, affamap,
knobs, res, rules, screens, config, keymap, wifi, cap, cloud, fw, catalog,
car/formulas/expr/hu fields/tyres/gears, can/can2 tools). ObdElm lost its TCP
server; Companion's `/api/obd/elm` bridge and `ElmEngine` stay. The car's
config is built in (`cfg/CarDefaults.h`: the factory decode rows, formulas,
rules, DDT watch rows, the protocol's own field map; the screens from
`ScreenDefaults.inc`, the choice for the run only). **Autobaud is gone**:
CAN A at a fixed 500 kbit/s, listen-only at start, normal mode only through
`bus/TxGate.h` (the controller up, no latched fault, a frame heard within
2 s; host-tested in `test_car`); `check_rules.py` holds `setTransmit()` to it
and keeps "only CarDiag transmits on CAN A". Settings: migration step v14
drops `ssid`, `pass`, `wifiAuto`, `logFlash`, `logPush`, `bleMode`,
`can2Bps`, `can2Det`, erases the namespaces `cfgsync`, `logpush`, `fw`,
`net2`, `cap`, and the flash log's and recorder's keys of `sys` (`boots`
stays); `apName`/`apPass` stay for the recovery AP.

HTTP over the link: lwIP's loopback works with no WiFi driver. The prebuilt
sdkconfig has `CONFIG_LWIP_NETIF_LOOPBACK=1` (8 pbufs), lwIP adds its loopif in
`lwip_init()`, and `setup()` now calls `esp_netif_init()` itself (WiFi did it
before). esp_http_server in IDF 4.4 cannot bind one address (`INADDR_ANY`
only), but with no other netif loopback is the only way to it; the app's
link connects to `127.0.0.1:80` as before. The routes left are the app's
(`/api/status`, `health`, `logs`, `reboot`, `app/info`, `settings`,
`app/media|art|beat`, `can/ids`, `can/sniff`, `messages`, `canbox/last`, `map`,
`alerts`, `live`, `alerts/test`, `diag`, `sources`, `watch`, `obd`, `obd/elm`,
`obd/req`): 30 registrations, `ROUTE_MAX` 128 -> 40.

Measured (PlatformIO's size report, env:t2can):

| | before (63f2ea6) | after F2 | change |
| --- | --- | --- | --- |
| image (`firmware.bin`) | 1,806,704 B | 990,240 B | -816 kB (-45 %) |
| flash used (of the 3 MB ota_0) | 1,806,337 B (57.4 %) | 989,873 B (31.5 %) | |
| static internal RAM (.data + .bss) | 121,212 B (37.0 %) | 86,012 B (26.2 %) | -35.2 kB |

No `esp_wifi_*`, `mbedtls_ssl_*`, `lfs_*`, `esp_bt_*` or NimBLE symbol is
left in the ELF. Free heap at idle is not measured (no board flashed in this
step). Expected `[hb] heap=` at idle: up by the 35 kB of static RAM, plus
what the WiFi driver took when it started (its RX/TX buffers and task, about
40-50 kB of internal heap), plus the netjob stack (12 kB while a job ran) and
the capture writer's (6 kB). The `[hb]` line of the first bench boot is the
number to write here.

**Note, step F4-isotp (2026-12-14, feat/2.0-impl; built, host-tested, not yet
on a board).** Decision 9 on the board. The one ISO-TP (`Diag::IsoTp`) and
the one scheduler were there since 1.23.0; what changed: the app's requests
come over the MO link (DIAG_REQ / DIAG_RESP, the ELM channel; protocol §10,
§11), ONE in flight (`src/diag/ReqSlot.*`, shared by DIAG and the ELM task),
each checked by the firewall (`Diag::Obd::check`) when it leaves the queue,
plus the scheduler's bucket, quiet-bus / fault gates and normal mode as a
lease. The ELM327 engine runs on the board's ELM task, fed lines cut from
ELM_IN on the link task (`Link::ElmLines`), its text back as ELM_OUT. The
HTTP routes `/api/obd/req`, `/api/obd/elm`, `/api/sources`, `/api/watch` and
`/api/diag`'s poll fields went; `/api/obd` (switch, arm, counters) and a
small `/api/diag` (the stop-frame) stay. Every poll of 1.x left the board
(climate, UCH, the engine watch and its DDT table `S3000.*`, the other
blocks, the DDT watch, the sweep, the session): `ClimDiag.*`, `Blocks.*`,
`Sources.*`, `S3000*`, `tools/gen_s3000.py` deleted; their NVS keys go in
migration v15. What stays: the engine stop-frame (`src/diag/EngStop.*`):
`17 FF 00` when 0x181 b5 bit 7 or 0x551 b3 bit 2 rise with the engine
running (once a minute at most, 8 a boot), its reply kept for the blackbox
and shown in HELLO `stop` and `/api/diag` until the blackbox exists (the
boot-time stop-frame and the 21 xx reads after it are the app's now).
`tools/check_rules.py` keeps `TX_CALLERS = {CarDiag.cpp}` and now also checks
that CarDiag's one `send()` goes only to the scheduler and that the
scheduler's ports ask `Obd::check` / `allowed` first.

**Note, step F5-blackbox (2026-12-14, feat/2.0-impl; built, host-tested, not
yet on a board).** Decision 6a. `src/rings/Blackbox.*` (pure: the 64-byte
header, the slot states, the page buffer, CRC-32; `test/test_rings`) and
`src/app/Blackbox.*` (the edge: the `blackbox` partition, 2 x 4 MB, one
spinlock, the `bb` task at priority 1 on core 0 that does every flash write
and erase). An event (the engine flags through CarDiag, with the stop-frame
reply first when it was read, and also when it was not; «Save CAN» under
Service in the panel menu; BB_SAVE) takes an empty slot and copies the CAN
ring's segments oldest+1..newest (the oldest is the next one overwritten;
without it the rest always fits) with one 256-byte page program every 3 ms
(~50 s for 4 MB), never an erase. The header's first part goes at the
start, the rest at the end, so a power cut mid-dump is seen at the next
start and erased again. The app's BB_ACK programs an ack mark in the header,
then the erase-ahead clears the slot one 4 kB sector a second, the header's
sector last: start reads only the two headers (blank = empty). No empty
slot: counted (`[bb] noSlot=`) and logged, nothing overwritten. The seq is
kept in NVS (`bb/seq`) before a header is erased, so it is never reused.
BB_LIST / BB_PULL (the one pull with RING_PULL, paced at 200 kB/s) / BB_ACK /
BB_SAVE in `LinkSession.cpp`; `[bb]` in the heartbeat. The protocol's §9 got
the ack mark (at 60) and the two-part header.
