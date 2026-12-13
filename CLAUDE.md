# MegaOpen — agent guide

Firmware for a LilyGO **T-2CAN** (ESP32-S3) in a Renault Mégane II CC. It drives
the OEM AFFA display panel (Carminat), emulates a Raise/RAV4 canbox towards an
Android head unit over UART, talks to an iPhone over BLE, and listens to the
car's CAN. Read `ARCHITECTURE.md` for the block diagram, task table and source
map; this file is the "where do I look" index for a session in the car.

## Rules for a session

- **Diagnose first, report, then ask.** A finding is not a licence to edit
  source. Show the evidence (log lines, `/api/health` codes, file:line) and
  stop unless the owner asks for a fix.
- **CAN A (the car) is listen-only, except CarDiag's reads.** The owner's opt-in
  (2026-10-25, Авто › «Діагностика клімату», off by default): `src/app/CarDiag.*`
  sends `21 C1` to the climate ECU (0x744) through `src/diag/ClimDiag.*`. Its
  allowlist (owner, 2026-10-26) also takes the reads `21 80/C0/C2/90/A0` and
  `10 C0` / `3E 01` / `10 81`, for the one-shot sweep and the opt-in session
  (`diag.session`, off by default). The UCH (owner, 2026-12-13,
  Авто › «Читати поворотники (UCH)», `diag/uch`, off by default): 0x745 ->
  0x765, only `10 C0`, `21 14`, `21 15`, `10 81`, once every 30 s, for the
  indicator faults DF012/DF013. The engine ECU (owner, 2026-12-13, after a
  Check Injection; Авто › «Стоп-кадр двигуна», `diag/eng`, **on** by default):
  the S3000, 0x7E0 -> 0x7E8, only the reads `17 FF 00`, `21 A0`, `21 A2`,
  `21 A6`, in the default session (no `10`, no `3E`): once per boot and when
  the ECU's limp flags rise (at most once a minute, 8 a boot). Flow control
  only in answer to a reply. No other ECU, no functional 0x7DF, no write (3B),
  clear (14), routine, reset or IO control. Never add another transmit path;
  `tools/check_rules.py` fails on one.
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
  the app talks to boards of its own release line only (1.12.x now), the page
  to its own firmware, a file format moves by one migration step and the old
  reader goes. Do not add "if the board is older / the field is missing, do it
  the old way" paths; a shim is a rare exception the owner asks for by name.
  Stored settings still move only through `src/cfg/Migrations.*` (that is a
  format step, not a shim).
- **Never force-push** `master`. Commits use the repo-local identity
  (`www.andruxa@gmail.com`); check `git log -1 --format='%ae %ce'` before a push.
- **Opening the USB serial port can reset the board.** Prefer the web log
  (`/api/logs`) over the COM port.
- **Every image keeps OTA.** Never flash a build without the web server/OTA.
- `src/secrets.h` is gitignored (template: `src/secrets.example.h`). Never
  commit WiFi passwords.

## Reaching the board

| where | address |
| --- | --- |
| car (board's own AP `MegaOpen-XXXX`, pass `megaopen`) | `http://192.168.4.1` |
| home WiFi | `http://megaopen.local` (mDNS) or the router's IP |

## First look when something is wrong

0. After a drive, grab everything at once: `tools/car_report.sh http://<board>`
   (status, health, settings, map, both boots' logs, a summary.txt; GETs only).
1. `GET /api/health` — one object per chain with `state` and `code` (the words
   live in `web/i18n/*.json` as `w.<code>`; error replies are codes too, `e.<code>`):
   `panel`, `media`, `clock`, `keys` (+ `dest` masks), `ancs`, `hu`, `knobs`,
   `lights`, `app` (Companion: USB, BLE or none), `phone`. Start from the `code`.
2. `GET /api/status` — build hash, boot number (`boots`), uptime, heap, RSSI;
   `usb` — the link in three layers (bus `sof`, `addressed`, `mounted`, the app).
3. `GET /api/logs?since=0` — live log ring; `GET /api/logs/file` — the flash
   log (survives reboots, written on warnings and before a reboot).
4. Periodic lines every 10 s tell the story without a debugger:

| tag | what |
| --- | --- |
| `[hb]` | uptime, heap, min heap, CAN rx, keys |
| `[can]`, `AFFA-TWAI` | panel bus: state, tec/rec, bus errors, TX gate ("nobody ACKs"), reinstalls |
| `[panel]`, `[disp]`, `AFFA` | registration phase, posted/delivered renders, failStreak |
| `[key]` | key latency p50/p99, drops, source counts |
| `[hu]` | head-unit UART: acks, replies, desync, drops |
| `[car]`, `[can2]` | car CAN (MCP2518FD): fps, autobaud, overflows |
| `[ui]`, `[media]` | glass policy, now-playing source |
| `[ble]` | iPhone link, AMS/HID queues |
| `[ota]` | trial / CONFIRMED / rolling back |
| `[usb]` | USB link: host SOFs / addressed / configured (link up), bus reset, suspend; the app's frames |
| `[link]` | Companion: BLE subscribe, HELLO, gone, `app via usb`, `ble` or `none` |
| `[app]` | what the head unit is, said by Companion on each connection: model, Android, the firmware build and its date, the launcher's and the canbox decoder's versions |
| `[page]` | the web page's own errors, sent by the page: which screen, the text, the request that failed |
| `[push]` | log push to GitHub: file sent, bytes queued, GitHub's refusal |
| `[sync]` | the car file's copy on GitHub: uploaded, taken, which side is newer, a conflict, GitHub's refusal |
| `[rule]` | rules (docs/design/rules.md): each fire, popups shown/dropped, the gestures on the keys task |
| `[mem]`, `[win]`, `[task]`, `[stall]` | heap, stacks, task ages, loop gaps (`W [stk] low` when a stack runs short) |

Raise the log level for one session through `/api/settings` `{"logLevel":"DBG"}`
(volatile; reboot returns to INF). `TRC` shows panel frames and slows the loop.

## Symptom → where to look

| symptom | API / log | code |
| --- | --- | --- |
| panel blank, never registers | health `panel`, `[disp]`, `AFFA-TWAI` | `src/app/PanelOwner.*`, `src/display/AffaPort.cpp`; protocol in AffaDisplay (`.pio/libdeps/t2can/AffaDisplay`), sequence in `docs/DISPLAY-INIT-SPEC.md` |
| wrong role: two radios fight / nothing shows over the stock radio | health `panel` (`panel_foreign_master`, `panel_no_radio`), `[panel]`, `/api/settings` `panelRole` | `src/display/PanelRole.h` (the two roles), `src/app/PanelOwner.cpp` (applies it), `src/app/StockRadio.*` (extension only: the radio code), `src/display/PanelBusWatch.h` (reports only) |
| panel keys slow / lost | `[key]` p99, drops | `src/keys/AffaKeySource.*`, `src/app/KeysTask.*`, `src/app/KeyPath.*`, `src/keys/KeyRouter.*` |
| wrong text / layout on glass | `[ui]`, `[media]` | `src/app/UiTask.*`, `src/display/PanelOps.*`, `MediaScreen.*`, `MediaPane.*`, `GlassGate.h` |
| panel menu (hold right knob) | — | `src/app/PanelMenu.*`, `src/ui/MenuEngine.*`, `MenuInput.*` |
| car screen (3 signals) | — | `src/ui/SignalText.*`, `src/app/UiTask.*` |
| encoders / LED rings | health `knobs`, `lights`; `/api/knobs` | `src/knobs/*`, `src/input/*` |
| head unit shows nothing / wrong | health `hu`; `/api/canbox/last?in=1`; `/api/messages` | `src/app/HuTask.*`, `src/app/HuLink.*`, `src/proto/canbox/Rav4Emitter.*`, `src/sinks/CanboxUartSink.*`; `docs/raise-protocol.md`, `docs/hu-decoder.md` |
| track title from HU | `[media]` | `src/media/HuMediaSource.*`, `MediaRouter.*` |
| track / cover from the head unit's apps | health `app`, `media`; `/api/media` | `src/media/AppMediaSource.*`, routes `/api/app/media`, `/api/app/art`; Companion `android/`; `docs/design/companion-media.md` |
| Companion does not connect (USB / BLE) | health `app`; `/api/status` `usb`, `ble`; `[link]`, `[usb]` | `src/link/AppLink.*`, `LinkSession.*`, `UsbPipe.*`, `BlePipe.*`; `docs/design/usb-link.md` |
| iPhone: no track / clock / notifications | health `phone`, `media`, `clock`, `ancs`; `[ble]` | `src/ble/*` (the hub, HID, the Apple AMS/ANCS and CTS clients, `bluetooth.cpp`), `src/media/AmsMediaSource.*` |
| car value wrong / missing | «Мапа» page `#map` (`/api/map?live=1`), `[car]`, `[can2]` | `src/vehicle/decode_defaults.inc` (factory rows), `CanDecode.*`, `Signals.*`, `Derived.*` (gear, consumption, range); ids in `docs/megane-can-ids.md`, `docs/signal-glossary.md`; car checklist `docs/car-test-can-signals.md` |
| new signal not shown | since 1.12.18 the car file keeps only the owner's differences, so a new factory row is live at once; one the owner bound or switched off stays theirs | «Мапа» › Сигнали; `src/cfg/CarFile.cpp` (`putDecode`/`getDecode`) |
| tyre warning (the app's), wheel speeds missing | `/api/tyres` (`wheels`, `bound`); «Авто» › Колеса: «Додати колеса в мапу»; the app reads `wheel_*` from `/api/map?live=1` | the check is Companion's `android/.../car/ItpmsAuto.kt` (run by `CompanionService`); the board only decodes `0x284`/`0x285` (`decode_defaults.inc`, `SIG_WHEEL_*`); `WebUiMap.cpp` (`/api/tyres`), `web/js/70-car.js` |
| a rule does not fire / popup spam | `[rule]`; `GET /api/rules` (each row's live state) | `src/vehicle/Rules.*` (engine), `src/app/CarRules.cpp` (popups, fire; the car task runs it, `CarTask.cpp`), `src/app/RuleActions.cpp`, `src/net/WebUiRules.cpp` |
| car CAN silent | `[can2]` autobaud, `ab=searching` | `src/bus/Mcp2518Source.*`, `Autobaud.*`, `src/app/CarTask.*` |
| a setting does not apply / save | `POST /api/settings` answers 400 with key + reason | `src/cfg/SettingsRegistry.cpp` (every setting, its range and apply bit), `Config.cpp` (NVS) |
| web page broken | browser console | `web/js/*.js` (built into the image by `tools/gen_pages.py`), `src/net/WebUi*.cpp` |
| OTA rolls back | `[ota]`, flash log `the last update did not stay` | `src/app/OtaTrial.*`, `OtaVerdict.*` (confirmed once every critical task runs, seconds after boot; reverted only if not started within 15 s or a crash before that) |
| reboots / heap low | `[hb]`, `[mem]`, flash log | `src/app/Housekeeping.*`, `TaskPlan.h` (priorities, stacks) |
| WiFi / AP | `/api/wifi` | `src/net/WifiManager.*` |
| web installer / WiFi from USB (Improv) | `[improv]`, `[wifi] improv:` | `installer/`, `tools/stage_installer.py`, `.github/workflows/pages.yml`; `src/net/Improv.*`, `ImprovSerial.*` |
| remote log not arriving | `/api/cloud` (`conn.state`, `conn.err`, `cats` `logs`/`can`), `[push]` | `src/net/Cloud.*` (the facade), `WebUiCloud.cpp` (routes), `src/net/LogPush.*`, `NetJob.*`; the files: `gh api repos/Barbedx/megaopen-logs/contents/mo-XXXX` or clone the repo |
| settings / car config / app file not on GitHub / not taken from it | `/api/cloud` (`cats` `settings`/`car`/`app`: `on`, `state`, `err`, `sha`), `/api/cloud/devices`, `[sync]` | `src/net/Cloud.*`, `WebUiCloud.cpp`, `src/net/CfgSync.*`, `CfgSyncLogic.h` (who is newer), `src/cfg/CarStore.cpp` (`text`, `backup`), `WebUi::carFromText`; design `docs/design/cloud-sync.md` |
| remote log not arriving | `/api/logpush` (`state`, `err`), `[push]` | `src/net/LogPush.*`, `NetJob.*`; the files: `gh api repos/Barbedx/megaopen-logs/contents/mo-XXXX` or clone the repo |
| car config not on GitHub / not taken from it | `/api/cfgsync` (`verdict`, `err`, the three shas), `[sync]` | `src/net/CfgSync.*`, `CfgSyncLogic.h` (who is newer), `src/cfg/CarStore.cpp` (`text`, `backup`), `WebUi::carFromText` |
| indicators (UCH DF012/DF013), belts raw (0x651 b2) | `/api/diag` `uch` (`state`, `r14`, `r15`, sides), `belt` (`raw`, fields); `[diag] uch`, `[diag] belts` | `src/app/CarDiag.*` (`uchLoop`), `src/diag/ClimDiag.*` (`decode2114`, `decode2115`) |
| Check Injection / limp mode, engine faults | `/api/diag` `eng` (`dtc`, `vbat`, `flag181`, `flag551`, `why`); `[diag] engine` (stop-frame replies raw + decoded; start, stop, stall, flags) | `src/app/CarDiag.*` (`engLoop`, `engWatch`), `src/diag/ClimDiag.*` (`decodeEngDtc`, `decode21A0/A2/A6`, `engDtcName`); DDT `../ddt-db/x84/S3000_A791_Can_1_X84.json` |
| climate read (cabin temp) | `/api/diag` (`state`, `last`, `reply`), `[diag]`, `W [can2] diagnostic read stopped` | `src/app/CarDiag.*`, `src/diag/ClimDiag.*`, `src/bus/Mcp2518Source.*` (`setTransmit`, `send`) |

Pins live only in `src/board/BoardProfile.h`. Feature flags: `src/Features.h`
plus per-env `-D` in `platformio.ini`.

## Build, test, flash

PlatformIO may not be on PATH: `~/.platformio/penv/Scripts/pio.exe`.

| what | command |
| --- | --- |
| car build | `pio run -e t2can` → `.pio/build/t2can/firmware.bin` |
| other envs | `t2can_usbhid` (USB keyboard), `direct` (DevKit, no panel) |
| host tests | `pio test -e native` |
| repo checks | `python tools/check_rules.py`, `tools/build_sim.py`, `tools/check_pages.py` |
| USB flash | `pio run -e t2can -t upload --upload-port COMx` |
| OTA | `H=$(md5sum firmware.bin \| cut -d' ' -f1); curl -H "X-MegaOpen: 1" "$B/ota/start?mode=fr&hash=$H"; curl -H "X-MegaOpen: 1" -F "file=@firmware.bin;filename=firmware.bin" "$B/ota/upload"` then wait for `[ota] CONFIRMED`. `$B` must be the IP or `<name>.local` (Host check); every non-GET needs the `X-MegaOpen: 1` header |

## Library

AffaDisplay (`github.com/Barbedx/AffaDisplay`, pinned by release tag, e.g.
`#v1.0.0`, in `platformio.ini`) owns the AFFA protocol and the panel's CAN link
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

Tag `vX.Y.Z-rcN` → CI publishes a prerelease (OTA `.bin`, `-factory.bin` for
the first USB flash, `SHA256SUMS`). The rc's OTA asset is verified on a real
board (`[ota] CONFIRMED`), then `vX.Y.Z` on the same commit republishes those
exact files as latest. The tag must match `MEGAOPEN_VERSION` in `src/Version.h`.
Full procedure and rules: `docs/RELEASING.md`.

## Docs

`docs/BACKLOG.md` (open work, known bugs), `docs/DISPLAY-INIT-SPEC.md`,
`docs/raise-protocol.md`, `docs/hu-decoder.md`, `docs/megane-can-ids.md`,
`docs/signal-glossary.md`, `docs/car-test-can-signals.md`, `docs/knobs.md`,
`docs/wiring-direct.md`, `docs/design/event-tasks.md`, `docs/design/web-ui.md`,
`hardware/` (wiring drawings, prints).
