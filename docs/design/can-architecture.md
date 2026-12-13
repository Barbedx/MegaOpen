# CAN architecture: one scheduler per bus, one ISO-TP, one value registry

Status: design, 2026-12-13, on e3f1e87 (release/1.22: 1.22.1 + the OBD
adapter). No code changed. Findings it answers: `docs/BACKLOG.md` «Findings»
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
   |      > UCH > climate                |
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
  app, engine, UCH, climate. Same order as `loop()` today.
- **Per ECU** (a table of the pairs we touch: 0x744, 0x745, 0x7E0, plus the
  app's): one request in flight; who holds a session (ours / the app's /
  none) and until when; the app's hold (`OBD_HOLD_MS`) replaces `obdOwns()`.
  A client whose ECU is held by the app is skipped, not blocked.
- **Bus-wide**: `MAX_IN_FLIGHT = 1` at first (today's behaviour; the tests
  pin it). Two in flight on different ECUs is a later, car-tested change of
  one constant. The token bucket (`Obd::Bucket`, 100/s, burst 200) counts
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
| 7 | UCH and engine values as signals; ui task notify on watched changes | test_vehicle, test_formulas (new names), test_screens; check that saved car files reference signals by name before appending ids ahead of `SIG_USER_0` | car screen shows a diag value; indicator fault on the glass | 1 d |

About 7 working days, plus the car drives after steps 1, 3, 4, 5, 7.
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

Car task stack: the clients run in the same call depth as `loop()` today;
`[stk]` checked after step 4.

## 5. For the owner

1. Two requests in flight on different ECUs (`MAX_IN_FLIGHT = 2`): faster
   app sessions beside the polls, more bus load. Proposed: stay at 1 until a
   car test says otherwise.
2. Step 5 breaks `/api/obd/req` and `/api/obd/elm` for older Companion builds.
3. Step 7 adds built-in signals; their names and whether they go to the HU.
