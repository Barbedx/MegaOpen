# The board as an OBD adapter (pyren, RenScan, Car Scanner)

Status: **design accepted** (owner, 2026-12-13, form #325: every point of §7
as recommended); packages 1–2 first, then 3–4. Branch `docs/obd-adapter`
from `release/1.22` after 1.22.1 (ef21857, the engine stop-frame and watch:
the gate shares one queue with them).

The idea (owner, 2026-12-13): the T-2CAN already sits on CAN A at 500 kbit/s
and already talks KWP2000 over ISO-TP to three ECUs (`src/diag/ClimDiag.*`:
climate 0x744, UCH 0x745; engine 0x7E0 on `feat/engine-diag`). With Companion
and the board's WiFi it could replace the ELM327 entirely: pyren, RenScan and
Car Scanner talk to the board instead of a dongle.

## 1. What the clients send

### RenScan (`../pyren-web`)

Facts from the source (agent read, 2026-12-13):

- Transports are byte pipes, `Transport { write(bytes); close() }`
  (`src/transport/types.ts:2-15`): raw TCP through `capacitor-tcp-socket`
  (`tcp.ts`, default `192.168.0.10:35000`, host/port in settings,
  `core.ts:52-53`; **never tested on a real adapter**, PLAN.md:25), BLE UART
  (`ble.ts`, tested with an ELM327 v2.3), Web Serial (desktop Chrome). Above
  them `Elm.send(cmd) -> text up to '>'` (`src/elm/elm.ts`), `ElmLink`
  (`src/diag/link.ts`), and the interface that matters here:
  `DiagLink.request(hexReq) -> hexResp` (`link.ts:66-74`).
- CAN setup (`link.ts:186`): `ATWS`, `ATE0`, `ATS0`, `ATH0`, `ATL0`, `ATAL`,
  `ATCAF0`, `ATCFC1`. Per ECU (`link.ts:191-216`): `ATSH <tx>`,
  `ATFCSH <tx>`, `ATFCSD 300000`, `ATFCSM1`, `ATST FF`, `ATAT0`,
  `ATSP 6|8` (11-bit 500k/250k; `7|9` 29-bit; probes 250k with `0210C0`,
  falls back to 500k on `CAN ERROR`), `ATAT1`, `ATCRA <rx>`.
  Long operations: `ATST FA` + `ATAT0`.
- **ISO-TP is done by the app** (`CAF0`, pyren's `mod_elm.py` way):
  `isoTpFrames` (`link.ts:87-97`) sends each frame as its own command (FF,
  then CFs), the ELM answers a first frame from the ECU with flow control
  (`ATFCSM1`), and the app reassembles the raw lines (`link.ts:103-129`),
  skipping `3x` frames. No explicit `NO DATA` / `CAN ERROR` / `STOPPED`
  handling: non-hex lines are dropped and the result is `''`.
- Negative replies: `7F xx 21|23` retried after 500 ms (3×), `78` re-asked
  once, `11|12` remembered. Session from the database (`startDiagReq`, e.g.
  `10C0`), kept alive by re-sending it after 4 s of silence (no `3E` on CAN).
- K-line: `ATSP 4|5`, `ATSH 81 dst F1`, `ATIIA`, `ATSI`/`ATFI`, `ATWM`
  (`link.ts:219-254`).
- **Writes exist**: database commands (2E, 30, 31, 3B, 14, …) through
  `execCommand` (`session.ts:437`), fault clear, a VIN write scenario, a raw
  terminal. Guards: a confirm dialog with the exact bytes, `1140` hard-blocked
  (`link.ts:299`). No global read-only mode.
- Pacing: a live screen reads each distinct request once per pass, then
  sleeps 100 ms. Strictly one command at a time, so the rate is bounded by
  round trips (guess: 5–20 requests/s on BLE). Requests 2–3 bytes, replies
  often multi-frame (`21 80` ~26 bytes).

### pyren3

Not vendored anywhere locally. RenScan says it follows `mod_elm.py`
(`link.ts:2-4`): the same `CAF0` + own ISO-TP + `ATFCSM1` path, address
table from it (`src/diag/addr.ts`). pyren3 connects to `host:port` (TCP), a
serial/SPP port, or BLE through a bridge. **To verify on the bench before
package 3:** its exact init (it reads `ATI` for the version and may try
OBDLink `ST*` commands) and whether it sends the ELM's trailing
"responses expected" digit.

### Car Scanner

Closed source. Generic ELM327 behaviour: `CAF1` (the ELM does ISO-TP and
prints `0:`/`1:` multi-line replies), functional `0x7DF` for OBD-II modes
01/03/09, many optional AT commands it probes and tolerates `?` on. Its
Renault profiles use physical addressing (`ATSH 7E0`). **To verify with a
captured session** (log its lines on the board) — design for `CAF1`, but
assume nothing until a transcript exists.

## 2. Transports

| | A. ELM over TCP 35000, board WiFi | B. Companion bridge (head unit) | C. USB serial (CDC) | D. BLE ELM | E. Own protocol (HTTP) |
| --- | --- | --- | --- | --- | --- |
| pyren unchanged | yes (`host:35000`) | yes, on the head unit (Termux) | PC only | no (BLE off) | no |
| RenScan unchanged | yes, set host `192.168.4.1` | yes on Android HU (`127.0.0.1`) | no | no | new 30-line `DiagLink` |
| Car Scanner unchanged | yes ("WiFi, custom IP") | yes on the HU | no | no | no |
| iPhone | yes (joins the board's AP) | via the HU's hotspot, if Companion listens on the LAN | no | no | yes |
| latency / request | WiFi RTT 5–20 ms (AP power save may add more) + ECU | USB link ping 1.5 ms, p99 ~50 ms (`docs/design/usb-link.md`) + ECU | ~1 ms | — | one RTT per *request* instead of one per frame |
| board RAM | 1 socket + small task: ~6–8 kB internal | ~2 kB (rides the link) | TinyUSB composite: unknown, risky | ~80 kB (why BLE is off) | ~2 kB (an httpd route) |
| catch | **WiFi goes off when Companion is on USB** (`WifiManager.cpp:93-101`, `wifiAuto`), unless someone is already on the AP | Companion must run; a new frame type or HTTP per line | the board's USB is the head unit's link | heap | our apps only |

Notes:

- **A** is the classic dongle: `192.168.4.1:35000` (AP) or the station IP.
  The WiFi-off policy is the only real conflict: an OBD session needs a
  switch that keeps WiFi on ("OBD over WiFi"), or the rule that a connected
  TCP client keeps it on (today only an AP station does, and only if it
  joined before the 60 s timer).
- **B** keeps the board's WiFi off and its heap untouched. Companion opens a
  `ServerSocket` on `127.0.0.1:35000` (optionally on the LAN for a phone on
  the head unit's hotspot) and carries lines to the board. Simplest carrier:
  the HTTP channels the link already has (`HTTP_REQ` → board's httpd on
  loopback, `src/link/LinkSession.cpp:183`) with `POST /api/obd/elm` per
  line — no link change. Later, if the per-line overhead shows, a stream
  frame type (`OBD_LINE` / `OBD_TEXT`).
- **C** is rejected: the board's only USB port is in the head unit as
  Companion's vendor link; a composite CDC is a TinyUSB risk for a bench-only
  use (a PC can use A).
- **D** is rejected while the heap budget holds (105 kB free without BLE,
  ~26 with).

**One ELM engine in the firmware, many pipes.** The ELM emulation is a pure
class (`ElmEngine`: lines in, text out, a send callback, a clock) that the
TCP server (A) and the HTTP route (B) both feed, one engine per connection
(one at a time: the bus has one diagnostic owner, see 3). Host-tested with
recorded transcripts of RenScan, pyren and Car Scanner, like `test_diag`.

## 3. On the board

### 3.1 The AT set

Minimum for RenScan and pyren (`CAF0` path), answered for real:

| command | behaviour |
| --- | --- |
| `ATZ`, `ATWS`, `ATD` | reset state, print `ELM327 v1.5` (pyren checks the version string; v1.5 is what clones claim) |
| `ATI`, `AT@1` | `ELM327 v1.5`, `MegaOpen <build>` |
| `ATE0/1`, `ATL0/1`, `ATS0/1`, `ATH0/1` | formatting flags |
| `ATAL`, `ATNL` | accepted (we never cut at 7 bytes anyway) |
| `ATSP n`, `ATTP n`, `ATDP`, `ATDPN` | 6 (11-bit 500k) and 0 (auto→6) only; 8 → `OK` but the bus is 500k: answer requests with `CAN ERROR`, so RenScan's 250k probe falls back; 7/9 (29-bit) and 1–5 (J1850/K-line) → `?` |
| `ATSH xxx` | request id; must be in the allowed pairs (3.3), else `?` |
| `ATCRA xxx`, `ATCRA` | the reply id; reset = the pair's own reply id |
| `ATCAF0/1` | raw frames vs. the engine does ISO-TP |
| `ATCFC0/1`, `ATFCSM0/1`, `ATFCSH`, `ATFCSD` | flow control: we send FC only to a first frame from `CRA` while a request waits; the data bytes given by `ATFCSD` (`30 00 00` default) |
| `ATST xx`, `ATAT0/1/2` | reply timeout (`xx`×4 ms) |
| `ATRV` | battery volts from the bus (UCH 21 15 / climate 21 C1 / a broadcast) or `12.0V` |
| `ATPC`, `ATM0`, `ATBI`, `ATCSM`, `ATKW`, `ATV0/1`, `ATPP…` | `OK`, no effect |
| `STI`, `STDI`, other `ST*` | `?` (we are not an OBDLink) |
| anything else | `?` |

Data lines: hex with or without spaces, optional trailing digit "frames
expected".

- **CAF0** (RenScan, pyren): each line is one raw CAN payload (PCI included)
  to `SH`, padded to 8 bytes with 00 (Diag::IsoTp, since 2026-12-15). Replies:
  raw frames from `CRA`, one per line.
- **CAF1** (Car Scanner, generic apps): the engine builds SF/FF/CF itself and
  prints the reassembled reply ELM-style (`01A` / `0:` / `1:` with headers
  off).

**Smarter than an ELM about when a reply ends.** A real ELM in CAF0 cannot
know when the ECU is done, so it waits `ST` after the last frame. Our engine
reads the ISO-TP PCI even in CAF0: a single frame, or an FF and all its CFs,
ends the reply at once and prints `>`. A live screen then costs ECU time +
transport RTT, not ~100–1000 ms of timeout per request. `7F xx 78` (pending)
waits on, as `Exchange` does.

### 3.2 One owner of CAN A's transmit

Today `CarDiag` is the only transmitter (`tools/check_rules.py:389`), through
`Diag::Exchange` and `Mcp2518Source::send/setTransmit`. The ELM must not
become a second path. Design:

- `Diag::Exchange` grows into the one gate: any physical pair (3.3), replies
  up to ISO-TP's 4095 bytes (buffer in PSRAM; `REPLY_MAX` is 64 today),
  multi-frame *requests* (FF, wait FC, CFs with the ECU's STmin/BS), and the
  policy check (3.4) on the whole request before the first frame leaves.
  In CAF0 the gate sees the SF or FF, which carries the SID: the check is
  made there, CFs pass only after an allowed FF.
- **A queue on the car task**, one request on the bus at a time, sources in
  priority: ELM session > engine stop-frame > UCH > climate. All of it runs
  on the car task (frames, ticks), the TCP/HTTP side only posts lines and
  waits on a reply (a FreeRTOS queue + notify, like `RequestReply`).
- **While an ELM session is open on an ECU, CarDiag leaves that ECU alone**
  (no polling, no session of its own: pyren may hold 10 C0 there); other
  ECUs keep their polls between the ELM's requests. The climate poll lasts
  ~2 frames every 5 s: invisible next to pyren's own traffic.
- **Broadcast decoding is untouched.** The ELM never changes the receive
  path: the car task keeps decoding indicators, gear, stop-frame triggers
  and rules from every frame; the ELM only sees frames from its `CRA`.
- Normal mode (`setTransmit(true)`) is held for the session and dropped 30 s
  after the last ELM line; it restarts the controller (a few ms of frames
  lost), so it is not toggled per request.

### 3.3 Addresses

Only 11-bit physical pairs in a table taken from pyren's `mod_elm.py` as
RenScan copies it (`../pyren-web/src/diag/addr.ts`, `DEFAULT_TX/RX`), cut to
X84's ECUs on CAN A: confirmed today 0x7E0/7E8 engine (addr 7A), 0x744/764
climate (29), 0x745/765 UCH (26); the rest (e.g. 0x740/760 addr 01,
0x742/762 addr 04, 0x752/772 addr 2C) to be checked against the DDT X84 list
(`../ddt-db/ecu.zip`) before they go in. `ATSH` outside the table answers `?`.
Never 29-bit. pyren's table also has 11-bit ids under 0x700 (e.g. `60B`,
`622`, `644`) that are broadcast ids on other cars: excluded, the pairs must
be 0x700–0x7EF. `0x7DF` (functional OBD) only if the owner allows
it (decision 3), and then only modes 01, 03, 07, 09 reads.

ECUs on K-line are out of reach (the board has no K-line): `ATSP 4/5`
answers `?`, and pyren says "no adapter support".

### 3.4 What may be sent

Three tiers, checked on the SID (and the sub-function where it matters):

| tier | services | default |
| --- | --- | --- |
| **read** | `10 C0`, `10 81` (sessions; not 10 85/FA/02 — programming), `3E`, `21`, `22`, `17`, `18`, `19`, `1A`, `12`, OBD modes 01–0A over physical id | **on** whenever the OBD adapter is on; the app's own DIAG_REQ to a physical pair also with it off (2.0, `megaopen-2.0.md` §14, 9b) |
| **clear** | `14`, OBD mode 04 | a separate switch, off |
| **write / actuators** | `2E`, `3B`, `30`, `2F`, `31`, `32`, `33`, `27` (security access, needed by some writes), `11` (ECU reset), `23` (read memory by address: any address, RAM and calibration; moved here by the review of 2026-12-13) | a separate switch, off; armed for 10 min from the web page, only with speed 0 (refused while moving, as `e.moving` does for captures), every request logged `W [obd]` with its bytes |
| **never** | `34`–`37` (download/upload = flashing), `10` programming sessions, `28` (communication control), `85` (DTC setting), `1140` (RenScan blocks it too), 29-bit, broadcast ids | — |

A refused request never reaches the bus: in CAF1 the client gets `7F <sid>
22` (conditions not correct) so pyren shows a clean error; in CAF0 the line
answers `NO DATA`. The `[obd]` log counts refusals per SID.

### 3.5 Not swamping the bus

- One request in flight (ISO-TP is half-duplex per pair anyway).
- A token bucket on our own frames: 200 frames/s burst, 100/s sustained
  (~3 % of 500 kbit/s; the car carries ~800 fps). CFs paced by the ECU's
  STmin.
- The existing fault latch stays: TEC past warning, error passive or bus off
  drops to listen-only and latches `txFault()`; the ELM then answers
  `CAN ERROR` until the owner re-arms. Never on a quiet bus (`BUS_QUIET_MS`):
  nobody would ACK — answer `CAN ERROR`.
- The 4 s keep-alive of RenScan re-sends `10 C0`; allowed, rate-limited like
  everything else.

## 4. Own protocol vs. ELM

`POST /api/obd/req {"tx":"7E0","req":"2180"}` → `{"st":"ok","resp":"6180…"}`
(or `negative` + nrc, `timeout`, `refused`). The board does ISO-TP, the
whole request is checked at once, one HTTP round trip per request (ELM in
CAF0: ~10 AT lines per ECU switch, one round trip per frame).

| | own protocol | ELM emulation |
| --- | --- | --- |
| who can use it | RenScan (a `DiagLink` of ~30 lines) and our web page | pyren, RenScan, Car Scanner, Torque, … |
| firmware | ~300 lines over the gate | ~800–1000 lines (parser, two framings, ELM text quirks) + transcripts |
| safety check | trivial (whole request) | on the SF/FF, still sound |
| speed | best | close, thanks to 3.1's early end |
| through Companion | free (the link already tunnels HTTP) | via B |
| iPhone RenScan | HTTP to `192.168.4.1` with `X-MegaOpen: 1` (native HTTP, not WebView fetch: the request gate / CORS) | TCP 35000 |

They are not rivals: the own protocol is the first client of the gate, and
the ELM engine sits on the same gate later.

## 5. Plan

Times are working days for one agent plus one car check each; nothing is
released without the rc path.

| # | package | days | check |
| --- | --- | --- | --- |
| 1 | **The gate**: `Exchange` → any allowed pair, replies to 4095 B (PSRAM), multi-frame requests, tiers 3.4, token bucket, car-task queue with CarDiag as a client; `check_rules.py` keeps the single transmit path; CLAUDE.md rule rewritten (decision 1) | 1.5 | host tests (fake bus: SF/FF/CF both ways, 78, STmin, refusals); bench: climate/UCH polls unchanged |
| 2 | **Own protocol** `POST /api/obd/req` + `/api/obd` status; RenScan `BoardLink` (`DiagLink` over HTTP) | 1 (0.5 fw + 0.5 RenScan) | RenScan on the iPhone reads UCH and engine idents through the board in the car |
| 3 | **ElmEngine** (pure) + TCP 35000 task on WiFi + the WiFi-stays-on rule while a client is connected / switch | 2 | host tests from transcripts; pyren on a laptop and RenScan TCP against the bench board, then the car |
| 4 | **Companion bridge**: `127.0.0.1:35000` (LAN optional) → `POST /api/obd/elm` over the link | 1 | Car Scanner and RenScan on the DUDU7 through USB, board WiFi off |
| 5 | **Car Scanner**: CAF1 output quirks, its probe commands, 0x7DF if allowed | 1 | a recorded Car Scanner session replayed in host tests |
| 6 | **Clear / write tiers**: switches, arming with timeout and speed 0, `W [obd]` audit, web toggle | 1 | refused while moving; one harmless write (e.g. a 3B the owner names) on the bench ECU only |

Total ~7.5 days. 1–2 already give RenScan on the board; 3–4 give pyren and
Car Scanner.

## 6. Recommendation

Build the gate (1) and the own protocol (2) first: the smallest change that
proves the bus side, safety tiers and arbitration in the car, and it makes
RenScan "the app that needs no dongle". Then the ELM engine once, fed by
TCP on the board's WiFi (3) and by Companion's bridge (4), because that is
what makes pyren and Car Scanner work unchanged. Keep BLE and USB-serial
out. Writes stay off until package 6 and the owner's explicit switch.

## 7. The owner's decisions (2026-12-13, form #325)

1. **CAN A's transmit rule is widened**: one gate, any ECU in the pair table
   (3.3), the read tier on whenever the adapter is switched on. CLAUDE.md's
   rule is rewritten in package 1; `check_rules.py` still allows one
   transmit path.
2. **Clear and write behind their own switch**, armed for 10 minutes and only
   standing (speed 0, as the car said it: a CAN A frame or a diag read, never a
   value the app set over SIG_SET, a pin or a formula). Never: ECU flashing (34–37), programming sessions,
   28 / 85, `11 40`.
3. **Functional 0x7DF is allowed** for OBD-II modes 01 / 03 / 07 / 09 only.
4. **The board's WiFi stays on while the adapter is on**, even with
   Companion on USB (the WiFi-off policy skips while the adapter switch is on).
