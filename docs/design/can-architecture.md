# CAN architecture: one scheduler per bus, one ISO-TP, one value registry

**2.0 (F4, 2026-12-14):** the polls this file describes (climate, UCH,
engine watch, the sweep, the other blocks, the DDT watch) left the board for
the app (`megaopen-2.0.md` §14 decisions 4, 9). The scheduler and the one
ISO-TP stay with two clients: the app's one request (DIAG_REQ and the ELM
channel over the MO link, `src/diag/ReqSlot.*`) and the engine stop-frame
(`src/diag/EngStop.*`). The HTTP ticket routes of §2.4 are gone.

Status: design, 2026-12-13, on e3f1e87 (release/1.22: 1.22.1 + the OBD
adapter). No code changed. Owner's decisions 2026-12-14: the plan is
agreed; step 1 ships in 1.22.2; one request in flight; step 5 ships with
the APK; §2.5 (the monitoring and diagnostics menu) and §2.6 (cabin vs
setpoint) added. Findings it answers: `docs/BACKLOG.md` «Findings»
2026-12-13 (a second ISO-TP in `Diag::Obd::Transfer`, a hand-made job
handoff beside `RR::Channel`, `/api/obd` holding httpd up to ~10 s).

What stays as it is: CAN A listen-only except CarDiag's allowlisted reads and
the adapter's gate (CLAUDE.md, `tools/check_rules.py` `TX_CALLERS`); the log
lines (`[diag]`, `[obd]`, `[car]`, `[can2]`), the flash log, the coredump,
the CAN recorder (`Capture::push` in `CarTask::frame`); the OTA-trial gate
(nothing on CAN A until the image is confirmed); the fault latch
(`Mcp2518Source::txFault`). No new FreeRTOS task.

## 1. Today

Two CAN buses and one UART, on three tasks.

```
CAN A (car, MCP2518FD, SPI)                     panel bus (AFFA3, TWAI GPIO7/6)
  INT -> notify car task                          twai_receive() on the loop task
  car task (prio 4, core 0, 6 kB)                 loop task: affa::TwaiLink (library)
   drain 64/wake -> CarTask::frame()               rx: keys -> KeysTask, PanelBusWatch,
     CanDecode -> Vehicle::State  (1 writer)           StockRadio (radio code)
     Derived, learn, odo                          tx: AffaDisplay dispatch ring, TX gate,
     CarDiag::frame()  -> 4 ISO-TP receivers          sync 1 s; renders come from any task
     tap, sniffer, Capture::push                      through PanelOps (policy only)
   runFormulas, Rules
   CarDiag::loop()   -> the transmit side         UART: hu task, Rav4 emitter reads State
```

CAN A transmit, all inside `src/app/CarDiag.cpp` (1529 lines):

| who | receiver | request out | state |
| --- | --- | --- | --- |
| climate poll 21 C1 / 21 90, session 10 C0 + 3E 01, sweep | `Diag::Exchange s_ex` (0x744/764, 64 B) | `loop()` tail | `s_pend`, `s_inSes`, `s_chain90`, `s_sweep*` |
| UCH DF012/DF013 (10 C0, 21 14, 21 15, 10 81) | `Diag::Exchange s_uex` (0x745/765) | `uchLoop` | `s_uStep`, `s_uSes` |
| engine stop-frame + watch (17 FF 00, 21 xx) | `Diag::Exchange s_eex` (0x7E0/7E8) | `engLoop` | `s_eOwn`, `s_eStep`, `s_w*` |
| OBD adapter (ELM over TCP, `/api/obd/elm`, `/api/obd/req`) | `Diag::Obd::Transfer s_otx` (any pair, 4095 B, PSRAM) | `obdLoop` | `s_job` atomics + 2 semaphores |

How they share the bus: `loop()` asks them in a fixed order (sweep, OBD,
engine, UCH, climate) and each returns early while something waits, so one
request is on the bus at a time. Normal mode (`setTransmit`) is decided in
five places (`engHoldsTx`, `obdHoldsTx`, the climate's off/quiet/probe
branches). "The app owns this ECU" is `obdOwns()`, checked by each poller.
The pace: `Obd::Bucket` on the app's frames only; the pollers' own gaps
(`interval`, `PASS_GAP_MS`, `WATCH_SLOT_MS`, `UCH_INTERVAL_MS`).

Copies and duplicates:

- ISO-TP twice: `Exchange::onFrame` (`src/diag/ClimDiag.cpp:50-100`) and
  `Transfer::onFrame` (`src/diag/ObdGate.cpp:205-270`) are the same SF/FF/CF
  reassembly, FC `30 00 00`, `7F xx 78` pending and NRC; Transfer adds
  multi-frame requests, functional 0x7DF and a caller's buffer.
- Request handoff twice: `RR::Channel` (`src/app/RequestReply.*`, used by the
  hu task) and the `s_job` machine in `CarDiag.cpp:1440-1496`.
- Diagnostic values in two homes: climate goes into `Vehicle::State`
  (`SIG_CABIN_TEMP`, `SIG_CLIM_*`); UCH and engine results live only in
  `CarDiag::View` and `s_live[24]` (raw), read by `/api/diag`.
- A signal's origin is guessed, not recorded: `/api/map` derives `c/k/p/d/
  f/o/h/r` from the bindings (`WebUiMap.cpp:96-113`), `Vehicle::fromDiag()`
  is a hard-coded list.

Blocking:

- `CarDiag::obdCall` blocks its caller up to `timeout + 5 s + 3 s`, and the
  queue wait `vTaskDelay(10)` x 600. From the ELM task that is fine (its own
  client); from httpd (`/api/obd/req`, `/api/obd/elm`) it stops the whole web
  server.
- `RR::Channel::call` blocks httpd up to 2 s (hu task replies). Out of scope
  here, same remedy applies later.

## 2. Target

```
            CAN A (car)                                      panel bus (AFFA3)
 frames -> car task                                  loop task, AffaDisplay (library)
   |-> CanDecode ------------------------\            scheduler + pace = the library's
   |-> Diag::IsoTp rx (by reply id) --\   \           dispatch ring and TX gate;
   |                                  v    v          MegaOpen adds no second one
   |    Diag::Scheduler (pure) ---> Vehicle::State (registry, 1 writer: car task)
   |      clients in priority:           |  value + stamp + origin {bus, kind, id}
   |      sweep(excl) > app > engine     |  changed set, seq
   |      > UCH > climate > DDT watch    |
   |      per-ECU: 1 in flight, session  +--> ui task  -> PanelOps -> panel bus
   |      owner, hold; bus: tx lease,    +--> hu task  -> UART (Rav4)
   |      token bucket, quiet/fault/OTA  +--> httpd    -> /api/map, /api/diag
   v                                     +--> link     -> Companion
 Mcp2518Source::send / setTransmit  (only from CarDiag.cpp, as now)

 httpd --post--> ticket table (RR::Table, no wait) --car task--> result --GET ?id--> httpd
 ELM task (exists): blocking client of its own sessions, TCP and HTTP both
```

### 2.1 One ISO-TP: `Diag::IsoTp`

`Transfer` is the superset, so it becomes the one transport (renamed,
moved to `src/diag/IsoTp.*`), with the policy taken out of it: `start(tx, rx,
req, n, timeout, buf, cap)` sends only after the scheduler checked the
request. The two policies stay where they are and stay pure:
`Diag::allowed(reqId, req, n)` for our reads (unchanged lists) and
`Diag::Obd::check()` for the app's. Both are called by the scheduler on the
whole request before the first frame, in one place.

One `IsoTp` per in-flight request; the pool is small and static (3: app,
one own read, the sweep), each with its buffer: 4095 B in PSRAM for the
app's, 128 B in DRAM for ours (`REPLY_MAX` 64 today; 128 gives the S3000
reads room). `Exchange` goes when its last user moves (step 4).

### 2.2 One scheduler per bus

**CAN A: `Diag::Scheduler`** (`src/diag/Scheduler.*`, pure, host-tested
with a fake send and clock). It runs on the car task from `CarDiag::frame()`
/ `loop()`; `CarDiag.cpp` stays the glue that owns `sendFrame` and
`setTransmit`, so `TX_CALLERS` in `check_rules.py` does not change.

- **Clients** are small state machines with one contract:
  `bool next(now, Req&)` (what I want sent now, or nothing) and
  `void done(const Result&)`. Climate, UCH, engine (stop-frame + watch),
  sweep, app. Each keeps its own timing (interval, gaps, back-off, the
  "three timeouts stop it" rules) and its log lines, word for word.
- **Priority**: sweep (exclusive: no other client while it runs, as today),
  app, engine, UCH, climate (same order as `loop()` today), then the DDT
  watch (§2.5).
- **Per ECU** (a table of the pairs we touch: 0x744, 0x745, 0x7E0, plus the
  app's): one request in flight; who holds a session (ours / the app's /
  none) and until when; the app's hold (`OBD_HOLD_MS`) replaces `obdOwns()`.
  A client whose ECU is held by the app is skipped, not blocked.
- **Bus-wide**: one request in flight (owner, 2026-12-14; today's
  behaviour, the tests pin it). The token bucket (`Obd::Bucket`, 100/s, burst 200) counts
  *all* our frames, not only the app's. Gates in one place, checked before
  every request: OTA trial, rate not locked, `txFault`, quiet bus
  (`BUS_QUIET_MS`).
- **Normal mode is a lease.** A client that sends takes a lease with an
  expiry (climate: its pass; watch: while on; app: `OBD_TX_HOLD_MS` after its
  last request; sessions: until closed). The scheduler calls
  `setTransmit(true)` when the first lease starts and `false` when the last
  one ends. One decision instead of five.
- **Closing a session** (`10 81`) is a request of the session's owner like
  any other, queued at its client's priority, never sent to an ECU the app
  holds.

**Panel bus**: the scheduler is AffaDisplay's dispatch ring, its TX gate and
sync (CLAUDE.md: the library owns the transport); pace on our side is the ui
task's paint floors (`MIN_PAINT_MS`, `TEXT_FLOOR_MS`) and the FIFO
Highlight in `PanelOps`. No ISO-TP on that bus. This design only names it,
so both buses read the same in the docs: who sends, at what pace, who owns
the slot.

### 2.3 One registry: `Vehicle::State`

It already is the registry (one writer, the car task; readers take aligned
words). It gains:

- **origin per signal**, written by `set()`: `{bus: A | M | board, kind:
  frame | diag | formula | pin | const, id}` (frame id, or the ECU's request
  id). 3 bytes a signal. `/api/map?live=1` reports it as recorded
  (`"A 0x354"`, `"A diag 0x744"`), instead of guessing from the bindings;
  `fromDiag()` and the `c/k/p/d/f/o/h/r` derivation go. A value from the panel
  bus (none today; PanelBusWatch and keys are health and input, not values)
  would carry `M`.
- **diagnostic values as signals**: the UCH indicator faults and currents,
  the engine's battery (21 A0) and DTC count go into State through the same
  `set()` as the climate values, so the car screen, rules, the HU and
  Companion see them like any signal. `CarDiag::View` keeps process state
  only (on/off, state word, counters, the last raw reply for the page);
  `s_live[]` raw stays for `/api/diag?live=1`.
- **a change signal for the glass**: the car task already takes the changed
  set for the rules (`takeChanged`). After that, if the set meets the ui
  task's watched set (the car screen's three signals, a `SigSet` the ui task
  publishes), the car task sets a notify bit on the ui task. The ui task
  repaints on that bit within its floors, instead of waiting for its timer.
  Web and Companion keep polling `/api/map?live=1`; a `seq` in the reply lets
  them skip unchanged rows later, not in this work.

Where each output goes, for the docs and `/api/health`: car screen -> panel
bus (ui task, PanelOps); canbox -> HU UART (hu task); `/api/map` -> HTTP;
Companion -> link (USB / BLE / WiFi).

### 2.4 Non-blocking web

- `POST /api/obd/req {tx, data, timeout}` answers at once: `202 {id}`, or a
  refusal code (`obd_off`, `obd_param`, `obd_busy` when all tickets are
  taken, ...). `GET /api/obd/req?id=N` answers `{state: wait}` or the result
  (`st`, `nrc`, `data`, `ms`, `respId`). An uncollected result is freed after
  30 s.
- The ticket table is `RR::Table` with a non-waiting pair added (`post`,
  `poll`): generations, abandon and stale handling are already tested there.
  The request bytes are copied out of the slot when the car task takes the
  job, so a slot reused after an abandon can never be read from mid-send (the
  reason the finding gave for not using RR).
- `POST /api/obd/elm {sid, cmd}` the same way: httpd hands the line to the
  ELM task (its queue, zero wait) and gets an id; the ELM task runs
  `Diag::Elm::Engine` for both TCP and HTTP sessions and is the only place
  that waits on the bus. One session at a time stays.
- Companion's bridge polls the id (`50 ms`, then `200 ms`). Same release line
  for both sides (no shim).

### 2.5 The monitoring and diagnostics menu (Companion)

Owner, 2026-12-14: a menu in Companion to choose what is monitored
(the bus, climate, engine, ...), and a "diagnostics" mode that reads any
parameter by the DDT database. RenScan on the iPhone over TCP 35000 stays
an add-on, low priority (it already works through the ELM, §2.4).

**Sources.** The scheduler's clients are the list; each registers a row:
`{id, name, ecu, switch, intervalS, state, lastAgoMs, signals[]}`.

| source | ecu | switch (NVS, unchanged) | feeds |
| --- | --- | --- | --- |
| broadcast | — (listen-only) | none: passive, always on; shows rate, fps | the decode map's signals |
| climate | 0x744 | `diag` on + interval, `diag/ses` | `cabin_temp`, `clim_sun`, `clim_*` |
| indicators | 0x745 | `diag/uch` | the UCH signals (step 7) |
| engine stop-frame | 0x7E0 | `diag/eng` | DTC count, battery (step 7); the log |
| engine watch | 0x7E0 | `diag/engw` | the same, live |
| DDT watch | any pair in the table | the adapter (`diag/obd`) + the list | user signals (below) |

**The other blocks and each one's pace** (owner, 2026-12-14, 1.23.7): every
row with a request has its own interval (`interval`, `intervalMin`,
`intervalMax` in `GET /api/sources`): climate 2–60 s, indicators 5–600 s
(`diag/uiv`), the engine watch 1–60 s (`diag/ewiv`, A0 every N s), each other
block 10–3600 s. On by default: the engine (stop-frame and watch) and the
climate with its `10 C0` session (`diag/ses`); everything else off. The
other blocks (`src/diag/Blocks.*`): ABS/ESP 0x740, DAE 0x742, cluster 0x743
(off, with the warning `cluster_reboot`: polling it can reboot it), UCH 0x745
(codes; its indicator read stays its own row), roof 0x74B, UPC 0x74D, ESCL
0x751, airbag 0x752, FPA 0x755, gearbox 0x7E1, LPG 0x7E2. A block that is on
is asked `21 80` once a boot and `17 FF 00` (DDT's ReadDTC for each of them)
every interval, through one shared port after the climate's, never while the
starter turns nor in the first 3 s of a start. The code count goes into
`dtc_<key>` (eleven signals taken from the user slots, 64 -> 53), the codes
and the raw replies into `[diag] block`. Three silences in a row or a refused
`17 FF 00` stop a block until it is switched on again. No session, no clear,
no write: `Diag::allowed` takes only those two requests to these pairs.

`GET /api/sources` lists them; `POST /api/sources {id, on, intervalS}` sets one
and goes to the same setters as today (`CarDiag::set`, `setUch`, ...), so the
NVS keys and their meaning do not change and no migration step is needed. The
web page gets the same list (one view, two clients).

**Diagnostics by the database.** The database lives in Companion only; the
board never parses DDT.

- Companion carries the X84 subset of `../ddt-db/ecu.zip` (the 75 files of
  `tools/ddt_files.txt`, 12 MB of JSON), cut to what it needs (request bytes, data items, positions,
  scaling, enums, DTC names) and gzipped: ~1.5-2 MB in the APK, opened one ECU
  at a time.
- **Which ECUs are there**: Companion asks each pair of the table for its
  identification (`21 80`, read tier) through the ticket API (§2.4), one at a
  time, and picks the DDT file by the reply as DDT4all does. Nothing
  board-side but the queue.
- **Read once / codes**: Companion sends the DDT request (`21 xx`, `22 xxxx`,
  `17 FF 00`, `18 ...`) as a ticket, gets the raw reply, decodes it with the
  database, shows values and the DTCs with their DDT names. A session (`10 C0`)
  when the DDT file asks for one, held by the ECU table as the app's.
- **Take a parameter** (monitor it, use it on the glass, in a rule, on the
  HU): Companion sends the board a *watch row* `{tx, req (<= 8 B), intervalMs,
  extract: byte, bit, len, signed, mul, div, add, signal}`, the signal being a
  user slot (`SIG_USER_*`) with the DDT name. A `DdtWatch` client polls the
  rows at its priority (lowest, after climate), cuts the value out of the raw
  reply and writes it into `Vehicle::State` with origin `A diag <tx>`. The car
  screen, rules, formulas, HU and Companion then see it like any signal. The
  rows belong to the car, so they go in the car file (`CarStore`, a new
  `watch` section beside decode/formulas/rules, synced by `CfgSync`), not NVS.
- **Safety**: the watch rides the app's path, so no new transmit path: every
  row is checked by `Diag::Obd::check` with the read tier only (never armed),
  on a pair of the table, needs the adapter switched on, and counts in the
  bucket. A refused or 3x unanswered row is parked (state shown in the menu).
  Limits: 16 rows, interval >= 500 ms.

### 2.6 Cabin temperature vs the climate's setpoint

Two signals, two requests, never one for the other:
`cabin_temp` = the cabin as measured (`21 C1` byte 9, x0.5 - 40 °C, no
session); `clim_set` = the setpoint on the panel (`21 90` byte 3, read only in
a `10 C0` session). They are separate today (`Signals.h`), and stay so:

- the source row lists both, each with its own age, so a missing setpoint
  (session off) does not look like a missing cabin;
- origin (§2.3) shows `A diag 0x744 21 C1` vs `... 21 90`;
- the HU's climate panel takes the setpoint for `ac_temp_drv/pass`
  (`Formulas.cpp:140`), the car screen's CLIMATE box the cabin
  (`BoxPages.cpp:25`). A test pins that neither formula reads the other
  signal.

## 3. Migration

Each step: host tests green (`pio test -e native`, including the behaviour
tests agent 989678d9 adds), `tools/check_rules.py`, `tools/check_pages.py`,
`pio run -e t2can`; one commit; a `[diag]`/`[obd]` log diff on the bench where
it applies. "Car" = only the car can tell (no ECU on the bench).

| # | step | tests | car | size |
| --- | --- | --- | --- | --- |
| 1 | `Diag::IsoTp` = Transfer without the policy; `Transfer` and `Exchange` become thin wrappers over it (APIs unchanged) | test_obd, test_diag unchanged and green; new test_isotp: the union of both suites against IsoTp | climate, UCH, engine reads still answer (one drive, `[diag]` lines as before) | 0.5 d |
| 2 | `Diag::Scheduler` with the per-ECU table, lease, bucket, gates; empty of clients, unit-tested | test_scheduler: priority, one in flight, app hold skips a poller, lease on/off, quiet/fault/OTA gates, bucket counts all frames | — | 1 d |
| 3 | the app (OBD) as the first client; the `s_job` machine replaced by RR tickets; `obdCall` kept blocking for the ELM task only | test_obd, test_elm; RR table tests for post/poll/abandon-while-running | an ELM session (pyren) beside the climate poll | 1 d |
| 4 | climate, UCH, engine, sweep as clients, one per commit; `Exchange` deleted; `loop()` = scheduler tick | test_diag moved to the clients (same assertions: bytes, order, stop rules, chain 21 90, session/tester timing) | each client: a drive with it on; the sweep by hand, bus watched (as now) | 2 d |
| 5 | non-blocking `/api/obd/req` and `/api/obd/elm` (ticket + poll); ELM task runs the HTTP sessions; Companion bridge polls | test_elm (HTTP session through the queue), RR post/poll expiry; web smoke | Companion bridge + RenScan on the tablet | 1 d |
| 6 | origin per signal in State; `/api/map` reports it; `fromDiag()` and the derived letters go; Companion `CanData` reads the new field | test_vehicle (origin written by set/pin/formula), test_fieldmap | — | 0.5 d |
| 7 | UCH and engine values as signals; ui task notify on watched changes; the cabin/setpoint test (§2.6) | test_vehicle, test_formulas (new names, `ac_temp_*` read `clim_set` only), test_screens; check that saved car files reference signals by name before appending ids ahead of `SIG_USER_0` | car screen shows a diag value; indicator fault on the glass | 1 d |
| 8 | the source table (§2.5): each client's row; `GET/POST /api/sources` over today's setters; the web page's list | test_scheduler (rows, switch -> client on/off, state words); test_settings (same NVS keys) | — | 0.5 d |
| 9 | `DdtWatch` client + the car file's `watch` section: rows checked by `Obd::check` (read tier), extract into user signals with origin | test_ddtwatch: extract (bits, sign, scale), refusal parks a row, interval floor, priority below climate; test_carfile (section round trip, CfgSync) | a DDT parameter (e.g. engine 21 A0 field) on the car screen | 1.5 d |
| 10 | Companion: «Моніторинг» (the sources, switches) and «Діагностика» (ECU scan, DDT browse, read once, DTCs with names, "take" -> watch row); the X84 DDT subset as an asset | Kotlin unit tests: DDT subset decode against recorded replies (climate 21 C1/21 90, S3000 21 A0, UCH 21 14), file pick by identification | the scan finds 0x744/0x745/0x7E0; a read matches the board's own decode | 3 d |
| 11 | RenScan on the iPhone over TCP 35000 (low priority): nothing new on the board, a check and a note in the adapter doc | — | RenScan session from the iPhone | 0.2 d |

Step 1 is agent 989678d9's and ships in 1.22.2. Step 5 ships with its APK;
step 10 needs step 5 (tickets) and step 9. About 13 working days in all,
plus the car drives after steps 1, 3, 4, 5, 7, 9, 10.
Steps 1-2 change nothing on the wire and can land alone. Step 5 changes an
HTTP contract: Companion and firmware ship together.

What only the car shows: ECU answers and timings (climate, UCH, S3000),
session behaviour (the cluster reboot the sweep watches for), two
diagnostic users at once (app + polls), the lease's controller restarts in
traffic (frames lost per switch, `[can2]`), TEC under our load.

## 4. Memory

| | today | target | delta |
| --- | --- | --- | --- |
| DRAM, transport | 3 x Exchange (~90 B) + Transfer (~80 B) | 3 x IsoTp (~80 B) + 2 x 128 B own buffers | +0.2 kB |
| DRAM, scheduler | scattered statics in CarDiag | ECU table (6 x 16 B), clients' state (moved, not new), queue of 8 x 24 B | +0.3 kB |
| DRAM, State origin | — | 3 B x SIG_COUNT (<=255) | +0.8 kB |
| DRAM, handoff | `s_job` + 2 semaphores | RR::Table, 4 slots, no semaphores for async | ~0 |
| PSRAM | 2 x 4095 (req + reply) | 1 x 4095 transport + 4 ticket replies x 4095 | +12 kB |
| flash | — | IsoTp shared (-1 kB), job machine gone (-1 kB), scheduler + clients (+3 kB) | +1 kB |
| tasks / stacks | car 6 kB, elm 4 kB | same; no new task | 0 |
| DRAM, sources + DDT watch | — | 6 source rows x 24 B; 16 watch rows x 32 B (request, extract, timing) | +0.7 kB |
| PSRAM, DDT watch | — | last raw reply per row, 16 x 128 B (for the menu) | +2 kB |
| flash, menu + watch | — | `/api/sources`, DdtWatch, car file section | +5 kB |
| car file / NVS | — | `watch` section, 16 rows ~1 kB text; NVS keys unchanged | +1 kB |
| Companion APK | — | X84 DDT subset gzipped + screens | +1.5-2 MB |

The DDT database costs the board nothing: it stays in Companion, the board
gets request bytes and an extract rule per watched parameter.

Car task stack: the clients run in the same call depth as `loop()` today;
`[stk]` checked after step 4.

## 5. For the owner

Decided 2026-12-14: one request in flight; step 5 ships with the APK
(older Companion builds lose `/api/obd/*`).

Open:
1. Step 7 adds built-in signals; their names and whether they go to the HU.
2. DDT watch rows in user slots (64 shared with the formulas): enough, or a
   separate range?
3. The DDT watch needs the adapter switch (`diag/obd`) on. Or its own switch,
   read tier only, so monitoring does not open TCP 35000?

## 6. Progress (for whoever continues)

Branch `refactor/can-steps` (worktree `MegaOpen-wt/can-steps`), from local
`release/1.22` 4addbd3 (1.22.2, not pushed when started; rebase on the pushed
one). Owner 2026-12-14: steps 2-10 in a row, no car drives between; 2-7 must,
8-10 as time allows, 11 not now; decisions: DDT watch its own slot range
(not the formulas' 64), its own read-only switch (does not open TCP 35000),
built-in diag signals named like the others and not sent to the HU by
default. Each step: one commit, `pio test -e native` + `check_rules` green.

How the clients plug in (steps 2-4): a client holds a `Diag::Port`
(`src/diag/Scheduler.h`), which has Exchange's API (start / status / reply /
clear); start() checks the client's policy and queues; `Diag::Scheduler`
sends one request at a time by the order of `add()`, owns the IsoTp, the
bucket (all frames), the gates (trial, fault, quiet, tx refused: the port's
`gate()`), normal mode as leases, and the app's ECU holds. CarDiag's own
logic keeps its code with `s_ex/s_uex/s_eex` as ports.

- [x] 1. `Diag::IsoTp` (cb0e9e1, in 1.22.2)
- [x] 2. `Diag::Scheduler` + `Diag::Port`, no clients yet (test_scheduler)
- [x] 3. the app as the first client; RR tickets with a counted payload (`obdSubmit` / `obdPoll` / `obdDrop`; `obdCall` = submit + poll, for the ELM task)
- [x] 4. climate, UCH, engine, sweep on ports; Exchange and Obd::Transfer deleted; leases (clim, eng, uch, sweep, app) replace the setTransmit calls; `ensureTx` for a pass that needs it now; test_diag / test_obd keep their assertions through a call-shape harness
- [x] 5. non-blocking `/api/obd/req` and `/api/obd/elm` (firmware 227ba3e: POST 202 {id}, GET ?id 202 wait / result / 404 obd_gone); Companion bridge and RenScan poll (clients: separate commit)
- [x] 6. origin per signal (`Vehicle::Origin`, set by every writer; /api/map live rows carry it as a 7th element; `fromDiag()` kept for the catalog only, runtime uses the origin; the src letters stay for the page and Companion)
- [x] 7. UCH / engine values as signals (`ind_fault_l/r`, `ind_cur_l/r`, `eng_dtc_n`, `eng_batt`, origin diag; not on the HU by default); the car task wakes the ui task when a shown signal changed (`Ui::watches`); cabin vs setpoint tests (test_formulas, test_pane)
- [x] 8. sources table (`src/diag/Sources.*`), `GET/POST /api/sources` over the old setters; the DDT watch's own switch `diag/ddtw` (read tier, no TCP 35000); the web page list not done (the diag card keeps its switches)
- [x] 9. DdtWatch (`src/diag/DdtWatch.*`) + the car file's `watch` section (CarFile, CarStore, the settings file, so CfgSync carries it); 6 rows (SIG_DDT_0..5: the ids a byte has left beside the 64 user slots, not 16), read tier only (refused at parse, parked at run), its own port at the lowest priority taking no ECU hold; `GET/POST /api/watch`; bench: rows saved, a clear refused, parked and polling states. Removed from the board 2026-12-27 (`chore/car-editor-leftovers`): the watch is the app's since 2.0
- [x] 10. Companion «Моніторинг» (4dcb539, Service › «Моніторинг»); «Діагностика» (branch feat/companion-ddt: the X84 subset asset by `tools/gen_ddt_subset.py`, `ddt/` Ddt, DdtStore, DdtDecode, DdtIdent, WatchRow, DdtClient; `diag/Ticket` shared with the ELM bridge, `diag/ObdReq`; Service › «Діагностика»: the six ECUs, identify by `21 80`, read once, codes, take an item into the watch). JVM tests only; not yet seen on a head unit or the car
