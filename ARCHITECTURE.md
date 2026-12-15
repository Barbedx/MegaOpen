# MegaOpen architecture

This file is an overview. The detailed design notes are
[docs/design/event-tasks.md](docs/design/event-tasks.md) (tasks and concurrency)
and [docs/design/web-ui.md](docs/design/web-ui.md) (the web app and its API).

## Block diagram

```
            ┌──────────── T-2CAN (ESP32-S3) ─────────────┐
 OEM panel ─┤ CAN B  TWAI ── panel task ── AffaDisplay   │
 (Carminat) │         │ keys                ▲ renders    │
            │         ▼                     │            │
 knobs ─I2C─┤ knobs ─► KeyBus ─► keys task ─┤            │── UART 38400 ─► head unit
            │                    │  sinks   ui task      │◄─ media text ── (Raise RAV4)
            │                    ▼                       │
 car ─CAN A─┤ MCP2518FD ─► car task ─► decode ─► RAV4 telemetry (lower priority than keys)
 (500k,     │                 └─► sniffer ──► httpd on loopback ◄─ USB link ─► Companion
  listen)   └────────────────────────────────────────────┘

 The 2.0 main image has no WiFi, Bluetooth, TLS or littlefs: the app over USB
 is the only way in; the recovery image (`factory`) has the WiFi AP and OTA.
```

## Tasks

Priorities, cores and stacks are all in one table, `src/app/TaskPlan.h`. Keys
have the highest priority on core 1, so a key press never waits for a repaint.

| task | prio | core | job |
| --- | --- | --- | --- |
| keys | 7 | 1 | one key dispatcher: KeyBus → router → sinks, macros |
| hu | 6 | 1 | head-unit UART: RX, acks, non-key frames |
| knobs / scan | 6 | 1 | 1 kHz encoder / matrix sampling, posts edges to the KeyBus |
| loop (panel) | 5 | 1 | owns AffaDisplay's `poll()` and the panel's TWAI link |
| car | 4 | 0 | car frames: decode, sniffer, telemetry |
| ui | 2 | 1 | what goes on the glass and when; renders through `PanelOps` |
| httpd, applink | 2 | 0 | the app's routes on loopback; the USB link that pipes to them |
| net_svc, logbus, elm | 1 | 0 | housekeeping, log sinks; the ELM327 (only while the OBD adapter is on) |

The rules behind this layout (the ownership and blocking rules are checked by
`tools/check_rules.py`):

* **One owner per resource.** The panel task owns AffaDisplay's `poll()` and
  the panel's TWAI link (`affa::TwaiLink`); `poll()` from any other task is a
  counted no-op. Any task may render: the library copies a render made off the
  owner into its dispatch ring and admits it inside `poll()`, after the keys.
  `display/PanelOps` is that render surface plus the glass policy (deliberate
  screens, repaints that yield to them).
* **Configs edited over the link are staged.** httpd writes a staged copy, and
  the owner task picks it up (`utils/Staged.h`). Readers get snapshots
  (`utils/Snapshot.h`, `utils/Mirror.h`).
* **UART lanes.** Key frames pre-empt telemetry on the head-unit UART
  (`sinks/UartLanes.h`).
* **Nothing touches flash at run time but NVS.** No file system since 2.0: the
  car file, screens and menu are built into the image (`cfg/CarDefaults.h`,
  `display/ScreenDefaults.inc`), the log lives in a RAM ring the app reads.

## Source map

| dir | what |
| --- | --- |
| `app/` | tasks (`*Task`), the KeyBus, the panel owner, request/reply slots |
| `boot/` | the 2.0 boot decisions (`BootLogic.h`, pure), the main image's crash guard (`CrashGuard`), the recovery mark (NVS `boot/why`), the OTA session and the recovery image's MO side (pure, `test_boot`) |
| `recovery/` | env:recovery only: the recovery image in `factory` (USB link, WiFi AP with one upload page, writing ota_0); frozen |
| `board/` | `BoardProfile.h`, the only file that names a pin |
| `bus/` | the MCP2518FD driver (fixed 500k), its transmit gate (`TxGate.h`, pure), the vehicle-frame sources |
| `display/` | AffaDisplay ports (clock, log, panel factory), `PanelOps`, screen/pane composers, `PanelRole` (emulator / extension) and the bus watch |
| `keys/`, `input/` | key model, map, router, macros; encoders, debounce, matrix |
| `sinks/` | key outputs: Raise UART, resistive ladder, USB HID |
| `media/` | now-playing sources (the app, the head unit) and the router between them |
| `proto/canbox/` | Raise/canbox framing and the RAV4 profile |
| `vehicle/` | CAN decode table, sniffer, signal registry, vehicle state |
| `capture/` | the capture segment format (`CapFormat`, pure; the PSRAM ring and blackbox of §13/6a will use it) |
| `knobs/` | encoders, LED rings, config |
| `net/` | the web server on loopback and the app's routes (`WebUi*.cpp`), the catalog of lists |
| `link/` | the USB link to Companion (MO frames, HTTP piped to `127.0.0.1:80`) |
| `cfg/` | NVS-backed settings, their migrations, the built-in car config (`CarDefaults.h`) |
| `utils/` | LogBus (RAM ring), locks, snapshots |

Flash (16 MB, `partitions_16mb.csv`): nvs (fixed at 0x9000), otadata, `factory`
= the recovery image, one `ota_0` = the main image, (3.4 MB unused, littlefs
until 2.0), `blackbox` (2 x 4 MB raw, not written yet), coredump. The main image never writes a flash
image: an update restarts into recovery (MO `REBOOT 1`), which writes ota_0 and
boots it (`docs/design/mo-protocol-2.0.md` §4-§6). Three crash resets under a
minute start the recovery image by themselves (`boot/CrashGuard.h`).

`main.cpp` is the wiring: the shared objects (settings, the car's State, the
web server) and `setup()` as the order things start in. Each task's work lives
with its owner (`docs/design/main-split.md`): `app/KeyPath` (every key object,
the keys and scan tasks' hooks), `app/HuLink` (the head unit's UART and frame
ring), `app/LoopTask` (the loop: TWAI, the panel's construction, the pass),
`app/Media`, `app/RuleActions`, `app/NetHooks` (net_svc's hooks and heartbeat
lines), `app/LogSetup`, `app/BootLog`.

## Feature flags

The `FEATURE_*` switches in `src/Features.h` are set per env in `platformio.ini`.
Code behind a disabled flag is compiled out, not merely switched off. The TWAI
serves the panel where the build has one, else the car (`env:direct`,
listen-only, the link alone through `<AffaTwai.h>`); either way it runs on
AffaDisplay's `TwaiLink`. Runtime
choices (knobs on or off, key routes, panel role) are NVS settings, set from
the panel menu or over the link (`/api/settings`). `env:direct` (DevKit, no USB
OTG) has no way in since 2.0: flashed over its serial port only.

## Display

Everything about the AFFA protocol (sync, registration, ISO-TP, the ACK state
machine, key decode, screens) lives in
[AffaDisplay](https://github.com/Barbedx/AffaDisplay), pinned in
`platformio.ini`, and so does the panel's CAN link (`affa::TwaiLink`: the TWAI
driver, the TX gate, bus-off recovery). This repository holds only the ports
and the policy for what gets drawn. The registration sequence as this firmware relies on it is written
down in [docs/DISPLAY-INIT-SPEC.md](docs/DISPLAY-INIT-SPEC.md).

## Head unit

The head unit gets Raise/canbox frames in the Toyota RAV4 profile:
[docs/raise-protocol.md](docs/raise-protocol.md). What the head unit's own
decoder (`com.syu.ms`) actually parses is in [docs/hu-decoder.md](docs/hu-decoder.md).

## Car

CAN A runs at a fixed 500 kbit/s, listen-only, enforced in the controller
itself (MCP2518FD ListenOnly mode); normal mode only for the diagnostic reads,
through `bus/TxGate.h` (a heard bus, no latched fault). The decode table maps
CAN ids to RAV4 fields; it is built into the image (`vehicle/decode_defaults.inc`,
`cfg/CarDefaults.h`) and read over the link (`/api/map`).
Known and suspected ids are in [docs/megane-can-ids.md](docs/megane-can-ids.md).
