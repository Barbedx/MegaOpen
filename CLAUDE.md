# MegaOpen — agent guide

Firmware for a LilyGO **T-2CAN** (ESP32-S3) in a Renault Mégane II CC. It drives
the OEM AFFA display panel (Carminat), emulates a Raise/RAV4 canbox towards an
Android head unit over UART, talks to MegaOpen Companion over USB, and listens
to the car's CAN (2.0: no WiFi or BLE in the main image). Read `ARCHITECTURE.md` for the block diagram, task table and source
map; this file is the "where do I look" index for a session in the car.

## Rules for a session

- **Diagnose first, report, then ask.** A finding is not a licence to edit
  source. Show the evidence (log lines, `/api/health` codes, file:line) and
  stop unless the owner asks for a fix.
- **CAN A (the car) is listen-only, except the app's requests and the stop-frame.**
  2.0 (F4, `megaopen-2.0.md` §14 decision 9): every ECU poll of 1.x (climate,
  UCH, the engine watch, the other blocks, the DDT watch, the sweep) is the
  app's now; the board sends only through `src/app/CarDiag.*`, on the one
  scheduler (`src/diag/Scheduler.*`, one ISO-TP `src/diag/IsoTp.*`, one
  request in flight). Two clients:
  **the app's requests** (owner, 2026-12-13, form #325;
  `docs/design/obd-adapter.md`): DIAG_REQ and the ELM channel over the MO
  link (`mo-protocol-2.0.md` §10, §11), one in flight (`src/diag/ReqSlot.*`),
  each checked by `src/diag/ObdGate.*` before a frame leaves: only the X84
  pair table (11-bit, 0x740–0x7E2), functional 0x7DF only for modes
  01/03/07/09; clear / write / actuators / reset / security access only armed
  (10 min) and standing; never 34–37, programming sessions, 28, 85, `11 40`.
  **The app's own polls** (DIAG_REQ: climate, UCH, the engine, the blocks,
  the DDT watch; decision 9b) need no switch on the board for the read tier
  on a pair (`Obd::appRead`): their opt-ins are the app's per-block switches
  (the engine, the climate and the blocks' fault codes on by default, the
  cluster and the airbag off; the engine, the climate and the UCH on their
  intervals all the drive, the other blocks' codes by event: once with the
  ignition on before the start and once after the stop, nothing to them while
  the engine runs (`DriveEvents`);
  `android/.../diag/poll/PollConfig.kt`, `Blocks.Def.scheduled`).
  The UCH's outputs to the cabin heater's relays (`21 12`, once a second while
  the heater can work, for the CAN ring only: `HeaterOutputs.kt`) go with the
  UCH's switch.
  **No read waits for a standing car (owner, 2026-12-22).** Values, fault
  codes, freeze frames and the plain `10 C0` session a read needs go at any
  speed, in the app's poller, in RenScan and on the board; the climate keeps
  its session the whole drive (its cabin temperature is read only inside
  it). A standing car is asked for only by what changes something (clear,
  write, commands: the board's modify tier). Never add a speed check to a
  read: `test_reads_go_on_the_move_and_a_clear_does_not` (`test_obd`) and
  `theClimateKeepsItsSessionThroughTheDriveWithNoStorm` hold it. **The engine's session**
  (owner, 2026-12-16, form #412): the app opens `10 C0` on the S3000 always,
  driving too, keeps it with `3E 01`, and sends it only reads (`21 xx`,
  `17 FF 00`); refusals or silences stop it by themselves with a doubling
  back-off, four rounds, then one probe every 5 min; in the start window
  (ignition to 60 s after the start) only 2 s waits, never a stop; a new
  link session or 30 s of the board's `obd_quiet` (ignition off) starts it
  over (`android/.../diag/poll/EngineSession.kt`).
  This S3000 answers reads only inside `10 C0` (boot 2155). Everything else, functional
  0x7DF, the modify tier (arming needs it) and every ELM session (an external
  app: pyren, Car Scanner) only with **the OBD adapter switch** on
  (`diag/obd`, off by default), else `obd_off`.
  **The engine stop-frame** (owner, 2026-12-13, after a Check Injection;
  `diag/eng`, **on** by default; `src/diag/EngStop.*`): `10 C0` then
  `17 FF 00` to the S3000 (0x7E0 -> 0x7E8), nothing else (the session:
  owner, form #412, 2026-12-16; no `3E`, no `10 81`), when the
  ECU's fault flags rise with the engine running (0x181 b5 bit 7, 0x551 b3
  bit 2; at most once a minute, 8 a boot); the reply goes with the blackbox
  event. Flow control only in answer to a reply. Never add another transmit
  path; `tools/check_rules.py` fails on one.
  **The fog test's 0x60D** (owner's exception, 2026-12-28, form #688: this one
  frame, this one test): on the app's FOG_TEST the board repeats the UCH's last
  0x60D with the position and front fog bits set, nothing else changed; 20 s
  at most, standing and the key on, ended by a CAN error, 300 ms without the UCH,
  3 s without the app, or the engine's stop-frame (`src/diag/FogTest.*`; the link: `mo-protocol-2.0.md` §14b).
  No other id, no other bits, no general "send a frame". For the same test the
  UPC's «fogs off» (`30 83 11` to 0x74D, `Obd::fogStop`) passes the gate always,
  unarmed and on the move.
- **Every finding goes into `docs/BACKLOG.md` → «Findings».** An
  inconsistency, a bug, a suspicion, dead code, a doubt about a doc: one entry
  (date, what, evidence, where), even when it is off the task. Do not fix it on
  the side. The owner asks for a sweep from time to time; only then are entries
  fixed, moved to an Open section or dropped.
- **Log reviews leave a trace.** After reading the board's logs
  (`Barbedx/megaopen-logs`), add or extend an entry in `docs/BACKLOG.md` →
  «Log reviews» (which board, boots, captures, what was not read, where the
  next review starts). The next session starts after it, not from zero.
- **Stored settings change format only through `src/cfg/Migrations.*`.**
  Config reads and writes today's NVS keys only; a renamed, retyped or dropped
  key is a step there (the recipe is in `Migrations.h`). A step removes the
  old key in the same step: nothing is kept "for later". `tools/check_rules.py`
  fails on a key Config reads but never writes.
- **No compatibility shims (owner, 2026-12-12).** A breaking change is OK:
  the app talks to boards of its own release line only (2.x now), a file format moves by one migration step and the old
  reader goes. Do not add "if the board is older / the field is missing, do it
  the old way" paths; a shim is a rare exception the owner asks for by name.
  Stored settings still move only through `src/cfg/Migrations.*` (that is a
  format step, not a shim).
- **A new byte or signal is read from DDT / pyren, not guessed (owner,
  2026-12-17).** Before decoding bytes of a diagnostic reply or a CAN frame,
  check them in DDT / pyren (`megane2-kb/MAP.md`, `megane2-kb/diag/ddt/md`,
  `ddt-db`). **The one DDT source is `../ddt-db/ecu.zip`** (the
  `md/` pages of megane2-kb are only a part of it): say "no DDT file" only after a search in
  it by the block's address (its `db.json`). Byte 1 = the reply's service byte (0x61); DDT counts bits from the
  LSB, pyren from the MSB. The source (DDT file, byte, formula) goes in the
  signal's note.
- **Never force-push** `master`. Commits use the repo-local identity
  (`www.andruxa@gmail.com`); check `git log -1 --format='%ae %ce'` before a push.
- **A board that does not answer on USB is brought back by the agent, never
  by the owner (owner, 2026-12-16).** `schtasks /run /tn MO-UsbHealForce`
  (every VID_303A board restarted, then the hub above it, whatever Windows
  says about them), check (`usb_link.py hello`). Do not ask the owner to
  replug. `MO-UsbHealForceCtl` (the hubs, the root hub and the USB
  controller: the keyboard and everything else on it drop) exists only if
  the owner installed it (`install-usb-heal.ps1 -WithController`), and is
  started only with the owner's word, never on an agent's own call; if MO-UsbHealForce left the
  board dead, say so in one line and ask for that. Log
  `C:\ProgramData\mo-usb-heal\log.txt`; scripts `tools/bench/usb-heal.ps1`,
  installed by `tools/bench/install-usb-heal.ps1`.
- **Opening the USB serial port can reset the board.** Prefer the log
  ring (`/api/logs` over the USB link) over the COM port.
- **Board vanished from USB / «Device Descriptor Request Failed» / error 43:**
  `schtasks /run /tn MO-UsbHeal`, wait 5 s, read
  `C:\ProgramData\mo-usb-heal\log.txt` (`tools/bench/README.md`). No admin needed.
- **Every image keeps OTA.** Never flash a build without a way back: since 2.0
  the recovery image (`factory`, env:recovery) is that way, and a first flash
  carries it (`-t factory`).
- `src/secrets.h` is gitignored (template: `src/secrets.example.h`). Never
  commit WiFi passwords.

## Reaching the board

Since 2.0 (F2) the main image has **no WiFi, Bluetooth, TLS or littlefs**:
Companion over USB is the only way in (its link pipes HTTP to the board's
`127.0.0.1:80`; `tools/usb_link.py` does the same from a PC). The `/api/*`
routes below are the ones the app uses; the page and the config editors are
gone from the board.

| where | address |
| --- | --- |
| car / bench, main image | USB: Companion, or `python tools/usb_link.py` on a PC |
| recovery image (its own AP `MegaOpen-XXXX`, pass `megaopen`, unless the board stores its own `apName` / `apPass`) | `http://192.168.4.1` |

## First look when something is wrong

0. The board on a PC's USB: `tools/car_report.sh [dir]` grabs everything at
   once over the USB link (status, health, settings, map, diag, the log ring,
   the last words; GETs only, `tools/usb_link.py save`). In the car the log
   and CAN rings reach GitHub through Companion.
1. `GET /api/health` — one object per chain with `state` and `code` (Companion's
   Settings › Board shows them with words, `ui/settings/pages/BoardPage.kt`; error
   replies are codes too): `panel`, `media`, `clock`, `keys` (+ `dest` masks), `hu`,
   `knobs`, `lights`, `app` (Companion: USB or none). Start from the `code`.
2. `GET /api/status` — build hash, boot number (`boots`), uptime, heap;
   `usb` — the link in three layers (bus `sof`, `addressed`, `mounted`, the app).
3. `GET /api/logs?since=0` — live log ring (RAM; no flash log since 2.0).
4. Periodic lines tell the story without a debugger (every 60 s by default,
   the setting `logStatus`: 10 / 60 / 300 s; every 10 s for a tag at DBG):

| tag | what |
| --- | --- |
| `[hb]` | uptime, heap, min heap, CAN rx, keys |
| `[can]`, `AFFA-TWAI` | panel bus: state, tec/rec, bus errors, TX gate ("nobody ACKs"), reinstalls |
| `[panel]`, `[disp]`, `AFFA` | registration phase, posted/delivered renders, failStreak |
| `[key]` | key latency p50/p99, drops (tap drops by source) |
| `[hu]` | head-unit UART: acks, replies, desync, drops |
| `[car]`, `[can2]` | car CAN (MCP2518FD, fixed 500k): fps, overflows, normal mode |
| `[ui]`, `[media]` | glass policy, now-playing source |
| `[ota]` | the recovery image only: the transfer, the upload page, refusals (the main image never writes itself) |
| `[usb]` | USB link: host SOFs / addressed / configured (link up), bus reset, suspend |
| `[usbbus]` | the bus counters; `flashWaits` flash writes that waited for a quiet link, `forced` those whose limit ran out, `waitMax` (`src/utils/FlashGate.h`) |
| `[link]` | Companion: HELLO, gone, `app via usb` or `none`; the app's frames |
| `[rings]` | the PSRAM rings: CAN and log segments oldest..newest, lost, acked, the CAN ring's mode, the live stream on/off |
| `[bb]` | the blackbox: each slot's state/seq, dumps, failed, events with no empty slot, sectors erased |
| `[app]` | what the head unit is, said by Companion on each connection: model, Android, the firmware build and its date, the launcher's and the canbox decoder's versions |
| `[rule]` | rules (docs/design/rules.md): each fire, rules switched off, the gestures on the keys task; popups shown / dropped are `ruleStats` in `/api/map?live=1` |
| `[mem]`, `[win]`, `[task]`, `[stall]` | heap, stacks, task ages, loop gaps (`W [stk] low` when a stack runs short) |

Raise the log level through `/api/settings` `{"logLevel":"DBG"}` or the panel
menu (Service): it is saved and survives a reboot, so set it back to `INF`. `TRC` shows panel frames and slows the loop.

## Symptom → where to look

| symptom | API / log | code |
| --- | --- | --- |
| panel blank, never registers | health `panel`, `[disp]`, `AFFA-TWAI` | `src/app/PanelOwner.*`, `src/display/AffaPort.cpp`; protocol in AffaDisplay (`.pio/libdeps/t2can/AffaDisplay`), sequence in `docs/DISPLAY-INIT-SPEC.md` |
| wrong role: two radios fight / nothing shows over the stock radio | health `panel` (`panel_foreign_master`, `panel_no_radio`), `[panel]`, `/api/settings` `panelRole` | `src/display/PanelRole.h` (the two roles), `src/app/PanelOwner.cpp` (applies it), `src/app/StockRadio.*` (extension only: the radio code), `src/display/PanelBusWatch.h` (reports only) |
| panel keys slow / lost | `[key]` p99, drops | `src/keys/AffaKeySource.*`, `src/app/KeysTask.*`, `src/app/KeyPath.*`, `src/keys/KeyRouter.*` |
| wrong text / layout on glass | `[ui]`, `[media]` | `src/app/UiTask.*`, `src/display/PanelOps.*`, `MediaScreen.*`, `MediaPane.*`, `GlassGate.h` |
| panel menu (hold right knob) | — | `src/app/PanelMenu.*`, `src/ui/MenuEngine.*`, `MenuInput.*` |
| car screen (3 signals) | — | `src/ui/SignalText.*`, `src/app/UiTask.*` |
| encoders / LED rings | health `knobs`, `lights` | `src/knobs/*`, `src/input/*` |
| head unit shows nothing / wrong | health `hu`; `/api/canbox/last?in=1`; `/api/messages` | `src/app/HuTask.*`, `src/app/HuLink.*`, `src/proto/canbox/Rav4Emitter.*`, `src/sinks/CanboxUartSink.*`; `docs/raise-protocol.md`, `docs/hu-decoder.md` |
| track title from HU | `[media]` | `src/media/HuMediaSource.*`, `MediaRouter.*` |
| track / cover from the head unit's apps | health `app`, `media` | `src/media/AppMediaSource.*`, routes `/api/app/media`, `/api/app/art`; Companion `android/`; `docs/design/companion-media.md` |
| Companion does not connect (USB) | health `app`; `/api/status` `usb`; `[link]`, `[usb]` | `src/link/AppLink.*`, `LinkSession.*`, `UsbPipe.*`; `docs/design/usb-link.md` |
| app has no CAN / log backlog, live CAN missing, last words empty, no coredump | `/api/rings`, `[rings]`, HELLO_ACK `rings`/`lw`; `/api/coredump` | `src/app/Rings.*` (the edge), `src/rings/*` (pure), `src/link/MoData.*`, `LinkSession.cpp` (protocol 3 types); `docs/design/mo-protocol-2.0.md` §7-8, `megaopen-2.0.md` §13 |
| blackbox: an event not kept, a slot not pulled / not erased, «Save CAN» does nothing | `[bb]` (heartbeat), `[bb] slot N:` lines (event, dumped, taken, erased, power-cut dump), BB_LIST over the link | `src/app/Blackbox.*` (the edge, the `bb` task), `src/rings/Blackbox.*` (pure: header, slot states), `LinkSession.cpp` (BB_*), CarDiag (`blackbox()`, the engine events), `MenuEngine` «Save CAN»; `docs/design/mo-protocol-2.0.md` §9, `megaopen-2.0.md` §14 6a |
| car value wrong / missing | `/api/map?live=1`, `[car]`, `[can2]` | `src/vehicle/decode_defaults.inc` (factory rows), `CanDecode.*`, `Signals.*`, `Derived.*` (gear, consumption, range); ids in `docs/megane-can-ids.md`, `docs/signal-glossary.md`; car checklist `docs/car-test-can-signals.md` |
| new signal not shown | the decode rows are built into the image since 2.0 (no car file): a new factory row is live after a rebuild and flash | `src/vehicle/decode_defaults.inc`, `src/cfg/CarDefaults.h` |
| tyre warning (the app's), wheel speeds missing | the app reads `wheel_*` from `/api/live?names=…` (`CarFeed.kt`) | the check is Companion's `android/.../itpms/ItpmsAuto.kt` (run by `CompanionService`); the board only decodes `0x284`/`0x285` (`decode_defaults.inc`, `SIG_WHEEL_*`) |
| a rule does not fire / popup spam | `[rule]` | `src/vehicle/Rules.*` (engine; the built-in rules, `CarDefaults.h`), `src/app/CarRules.cpp` (popups, fire; the car task runs it, `CarTask.cpp`), `src/app/RuleActions.cpp` |
| car CAN silent | `[can2]` `live`, `fps`, `bps=500000` | `src/bus/Mcp2518Source.*` (fixed 500k, listen-only; normal mode through `TxGate.h`), `src/app/CarTask.*` |
| CAN silent on the bench (DUT against the benchsim emulator: no frames, `nobody ACKs`, TEC climbing) | run the wire probe first: `tools/canprobe/drive.py` (verdicts: ok / inverted signal / no edges; ids 5D1/5D2/5E1/5E2 say which port faces which) | `tools/canprobe/README.md`, `src/canprobe/*` (`env:t2can_canprobe`), the emulator's `wire` commands (`docs/design/benchsim.md`) |
| a setting does not apply / save | `POST /api/settings` answers 400 with key + reason | `src/cfg/SettingsRegistry.cpp` (every setting, its range and apply bit), `Config.cpp` (NVS) |
| Companion's Settings › Board wrong / empty | `GET /api/health`, `/api/settings`, `/api/settings/meta` | the app: `ui/settings/pages/BoardPage.kt`, `BoardSettingsRows.kt`, `board/BoardHealth.kt`, `BoardSettingsMeta.kt`; the board: `src/net/WebUi*.cpp` (the routes), `Catalog.cpp` (`writeSettings`). No web page since 2.0 (`web/` holds only the bench emulator's) |
| boot loop / recovery image / update | `[boot]` (`crash guard`, `RECOVERY image ... why=`), `[ota]`; MO HELLO_ACK `image`, `why`, `crashes`; the recovery page `http://192.168.4.1/` (`/status`) | main: `src/boot/CrashGuard.*` (3 panic/WDT resets under 60 s: otadata to factory, NVS `boot/why`=crashes; power-on and brown-out neither count nor clear; 3 power-ons in a row each under 10 s: recovery too, why=manual; «Recovery mode» in the panel menu, MO `REBOOT 1`, `/api/reboot?mode=recovery`: why=manual), `BootLogic.h` (the decisions, `test_boot`); recovery image: `src/recovery/*` (env:recovery: USB link, AP with one upload page, `OtaFlash` into ota_0), `src/boot/RecoveryProto.*`, `OtaSession.*`; table `partitions_16mb.csv`; `docs/design/mo-protocol-2.0.md` §4-§6 |
| reboots / heap low | `[hb]`, `[mem]`, the coredump | `src/app/Housekeeping.*`, `TaskPlan.h` (priorities, stacks) |
| Check Injection / limp mode, engine faults | `/api/diag` (`state`, `reads`, `event`, `st`, `dtc`, `reply`, `flag181`, `flag551`), HELLO `stop`; `[diag] engine` (flags, start/stop, the stop-frame and its codes) | `src/app/CarDiag.*` (`engLoop`, `stopResult`), `src/diag/EngStop.*` (`Eng::Trigger`, `decodeEngDtc`, `engDtcName`); the full read is the app's (DIAG_REQ) |
| LATEST.md / drive map / journal on GitHub missing or wrong | the app's log `latest:` lines (drive started / ended, files sent); megaopen-logs `mo-XXXX/LATEST.md`, `trips/` | Companion `android/.../latest/` (`LatestPublisher`: when; `Trip`: drive and journal; `Render`, `Geo`: the files); `docs/design/latest-page.md` |
| the car's tilt: «—», a wrong angle or side | the app's log `sensors:`, `sensor:`, `sensor check:` (do readings come), `tilt:` (levelled, the axes learnt, a line a minute) | Companion `android/.../car/Tilt.kt` (the angle, the axes; `TiltTest`), `TiltSensor.kt` (the head unit's accelerometer, the log), `car/stage/TiltRow.kt`; «Тут рівно»: `OverviewSetsPage.kt`; the board has no part in it |
| the head unit's screen too dim / too bright, or its brightness jumps | the app's log `screen:` (the mode, the level, the sensor, the sun's height, the dimmer; `no permission`), `settings set` lines of `screen_brightness` | Companion `android/.../screen/ScreenLevel.kt` (what it should be), `ScreenBrightness.kt` (the writes, the hand), `ui/settings/pages/ScreenPage.kt`; the board only gives `backlight` (0x645) and does nothing else in it |
| a board setting edited on GitHub does not reach the board, or the file is stale | the app's log `cloud: board setting …`, `cloud: board settings sent`; megaopen-logs `mo-XXXX/config/settings.json` | Companion `android/.../cloud/BoardSync.kt` (when, the agreement), `board/BoardFile.kt` (what goes in, the merge); the board: `/api/settings` |
| GPS track missing / where the car was | the app's log `gps:` lines (on, permission, first fix, refused); megaopen-logs `hu-XXXXXX/<day>/<run>/gps-NNN.csv` | Companion `android/.../gps/GpsRecorder.kt` (receiver, permission), `GpsTrack.kt` (rate, CSV, pieces), `service/CompanionService.kt` (`foreground`: the location type); `docs/design/gps-track.md` |
| OBD adapter (pyren / RenScan / Car Scanner through the app's TCP 35000), the app's diagnostic requests | `/api/obd` (`on`, `armed`, `state`, counters, `elm`), `[obd]`; the app sees DIAG_RESP refusals `e.obd_*` | `src/diag/ObdGate.*` (pairs, tiers), `src/diag/ReqSlot.*` (one in flight, refusal codes, `AppServe`), `src/app/CarDiag.cpp` (`appLoop`), `src/diag/ElmEngine.*` (the ELM327 text), `src/app/ObdElm.*` (the ELM task), `src/link/LinkSession.cpp` (`diagReq`, `elmFrame`), `src/link/MoData.*` (DIAG_REQ / DIAG_RESP, `ElmLines`); `docs/design/obd-adapter.md`, `mo-protocol-2.0.md` §10-11 |
| fog test (Service › «Тест протитуманок»): does not start, ends early, the lamps blink | `[fog]` on the board (every second: ours, UCH, UPC, tec); the app's log `fog:` and `fog can, ms:` lines | `src/diag/FogTest.*`, `CarDiag.cpp` (`fogLoop`), `Mcp2518Source` (`once`); `android/.../diag/FogTest.kt`, `ui/service/pages/FogTestPage.kt` |
| who sends on CAN A, in what order; normal mode on/off | `/api/obd`, `/api/diag`, `[diag]`, `[obd]`, `[can2] normal mode` | `src/diag/Scheduler.*` (one request in flight by priority: the stop-frame (urgent: the app's ECU hold does not stop it), then the app; leases; gates; the app's ECU hold), `src/diag/IsoTp.*` (the one ISO-TP), `src/app/CarDiag.cpp` (the glue); `docs/design/can-architecture.md` |

Pins live only in `src/board/BoardProfile.h`. Feature flags: `src/Features.h`
plus per-env `-D` in `platformio.ini`.

## Build, test, flash

PlatformIO may not be on PATH: `~/.platformio/penv/Scripts/pio.exe`.

| what | command |
| --- | --- |
| car build | `pio run -e t2can` → `.pio/build/t2can/firmware.bin` |
| other envs | `recovery` (the recovery image, `factory` partition), `t2can_usbhid` (USB keyboard), `direct` (DevKit, no panel) |
| host tests | `pio test -e native` |
| repo checks | `python tools/check_rules.py` (runs `tools/check_partitions.py`: nvs stays at 0x9000+0x5000) |
| USB flash | `pio run -e t2can -t upload --upload-port COMx` |
| first flash (keeps nvs) | `pio run -e t2can -t factory` (builds env:recovery too) → `esptool.py --chip esp32s3 write_flash 0x0 firmware-factory-boot.bin 0xe000 firmware-factory-apps.bin` (`firmware-factory.json`) |
| update (2.0) | `python tools/usb_link.py ota .pio/build/t2can/firmware.bin` (REBOOT recovery, OTA over the MO link, back to main), or the recovery image's page on its AP. The main image never writes itself |

## Library

AffaDisplay (`github.com/Barbedx/AffaDisplay`, pinned by release tag in
`platformio.ini`) owns the AFFA protocol and the panel's CAN link
(`affa::TwaiLink`, TX gate, bus-off recovery). Library bugs are fixed there and
released as a new tag; MegaOpen then bumps the pin. Never patch
`.pio/libdeps`. Its known gaps are in its `CHANGELOG.md`.

**The library is transport only: every UI behaviour is MegaOpen's.** Its menu
widget (MenuModel: sliding window + `highlightItem`, MeganeCAN's behaviour) was
deleted in AffaDisplay 2.0 (`68a6843`, 2026-08-08), and nothing carried the
behaviour over: the panel menu (2026-10-20) was written from scratch with a `>` marker
and the window riding the cursor, and its tests asserted exactly that (found on
glass 2026-11-24). So, before writing UI on the panel: take the behaviour from
the OEM captures, MeganeCAN (`src/display/Carminat/Menu/Menu.cpp`) or the
deleted widget (`git show 68a6843^:src/widget/MenuModel.cpp` in AffaDisplay),
write it as a test of the *sequence* the glass shows, and use the panel's own
primitives (`highlightItem`, scroll arrows), not characters drawn into rows.
Panel menu now: two-row window, highlight moves inside it, text scrolls only
past an edge (`MenuEngine::follow`, `test_screen_sliding_window`); a screen
drops the highlight, so it is always sent screen → highlight, and Highlight is
FIFO in `PanelOps` (the library's coalescing would let it overtake a newer
screen).

## Releases

Since 2.0 a release goes straight to Latest (`vX.Y.Z`): built locally, updated
on the bench board from the app over USB (the new `fw` in HELLO, a clean `[hb]`),
published only after the owner's yes. The workflow on that tag only checks the
release is there with its `SHA256SUMS`. A `vX.Y.Z-rcN` tag still makes CI build a
pre-release, and `vX.Y.Z` on the same commit republishes those exact files. The tag must match `MEGAOPEN_VERSION`
and `MEGAOPEN_VERSION_WIRE` in `src/Version.h`.
Full procedure and rules: `docs/RELEASING.md`.

## Docs

`docs/BACKLOG.md` (open work, known bugs), `docs/DISPLAY-INIT-SPEC.md`,
`docs/raise-protocol.md`, `docs/hu-decoder.md`, `docs/megane-can-ids.md`,
`docs/signal-glossary.md`, `docs/car-test-can-signals.md`, `docs/knobs.md`,
`docs/wiring-direct.md`, `docs/design/event-tasks.md`, `docs/design/web-ui.md`,
`hardware/` (wiring drawings, prints).
