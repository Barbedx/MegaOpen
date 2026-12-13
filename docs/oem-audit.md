# OEM audit: what is proven, and how to verify the Carminat 8000 / cluster work

2026-12-13. Read-only audit. Nothing was sent to a board or a bus, no working
branch was changed. This file is the only output.

## How it was done

A workflow of 21 agents: nine independent auditors (session, text `21 05`,
picture `21 0B`, menus, a blind inventory of the captures, a blind re-check of
the image, the library and probes, the 8000 research, ClusterDisplay), one
adversarial verifier per auditor, two independent 8000 plans and a safety
critic.

Evidence classes used below:

| class | meaning |
| --- | --- |
| **image** | located in `RENAULT_SH1_6.0.4.img` or its decompilation (`re\ghidra`) |
| **capture** | seen in one of the 24 OEM CSVs (`re\captures`) |
| **both** | image and capture |
| **hypothesis** | forum, photo, analogy, or our own transmit on a bench or glass |

Our own transmit is not OEM evidence, whatever the glass showed.

**Limits of this audit.** The verifiers gave 287 verdicts: 168 confirmed, 4
downgraded, 0 refuted, **115 not re-checked** (the verifier did not open that
evidence). The capture-side findings were re-checked almost fully. Not
independently re-checked: most raw SH-2 disassembly claims, and the whole probe
list in section 4. Row numbers are CSV line numbers with the header as line 1.
The radio-MCU firmware and the panel firmware are not available, so nothing
about what the panel *draws* can be OEM-proven.

## 1. What held up

**Session, capture only (12 openings in 11 files, 12/12 unless noted).** The
session is not in the nav image at all: no hello, no ids, no `A3` fill. The
image hands frames to the ICB link, the radio MCU does the rest. So no session
byte can ever be image-proven from this image.

- `3AF BA 00..`, panel `3CF 61 11 00 A3..`, then `3AF B0 14 11 00 1F 00 00 00`
  three times, 31 ms after the `61 11` and 31 ms apart.
- Panel `1C1 70 A3..` 0.8 to 4.0 ms after the first `B0`; radio `5C1 74 00..`.
- `151 70` and `1F1 70` right after the third `B0`, both before either ACK,
  then `551 74`, `5F1 74`.
- 400 ms later `151 03 52 09` or `03 52 00`, panel `1C1 02 64 0F`, then
  `54 01`, `54 03`, panel `1C1 05 63 <HHMM>`.
- Alive: `3AF B9 00` every 500 ms, `3CF 69 00` every 504 ms, independent
  timers.
- Transport: SF, FF, CF `21..2F` wrapping to `20`, `30 01 00` flow control,
  `74` ACK. Radio pads `00`, panel pads `A3`.

**Text and boxes, image and capture.** `21 05 <sel|FF> <flag> <count> 49`,
length `0x69 + 6` per button, 6-byte labels at byte 32, a body of exactly three
rows centred in 22 and each ended by `0D`. Button select `29 05 <index>`. Clock
`05 56 H H M M`. Capture only (radio MCU): `77` with 8 space-padded cells, info
rows `76 60 41/44/48`.

**Menus, image and capture.** Two-row list `21 01 <7E|7F> 80 ..`, N-item list
`21 01 <idx> <glyph> <thumb> ..` (seen with 4 and 6 items), highlight
`07 29 01 <7E|7F> 80 00 00 00`, thumb formula, the sliding window.

**Picture, image and capture.** The 302-byte `21 0B` transfer, 48x48, the
empty street `B3 52 00..`, the start sequence. The image identity is confirmed
(md5, SuperH big-endian, base `0x09008000`, command table at `0x090F50D4`).

## 2. What contradicts

High severity first. "Wire" says whether a wrong byte actually leaves the
library, or only a doc is wrong.

| # | what | evidence | wire? |
| --- | --- | --- | --- |
| 1 | Two-row list: library sends `[35]=00`, `[62]=01`; the OEM sends `[35]=01`, `[62]=00` with `[2]=7E` | `MENU SAVED DEST MEMORIES 3 ITEMS SWITCH DOWN UP.csv` L12, L20; image `0x090FB49E` | **yes**, `showMenu` |
| 2 | `[35]` is not "first visible item". It is a 0/1 flag: 0 only when the selection is on the last row | image `FUN_090fa19e`; captures agree | **yes**, `showMenuN` default |
| 3 | Popup `74 09 55 FF 60 01` is tagged `[CAP]`. No `74` payload exists in any of the 24 CSVs | grep of `0x151` in all CSVs | **yes**, `showPopupText` |
| 4 | Hello `3AF 70 1A 11 00 00 00 00 01` "present in the OEM capture". It is in no capture and not in the image; it is the AFFA2 hello from our own bench log | 36 hello frames, all `B0 14 11 00 1F` | selectable (`kLegacyHello`), not default |
| 5 | Picture header `[11]` is not a layout. It is a counter `0x10..0x1F`, bumped on each SET_FEMODE; `B3` byte 1 is `0x40 +` it | `eng.txt:7610-7622`, `FUN_090f8ab4` | values `12`/`52` are capture-seen, the naming is wrong |
| 6 | `showNavStreet` general form sends prefix text and streets up to 63 chars. The firmware writes only `3E 00` and cuts at 14/15 | raw image `0x090f730a`, `0x090f731c`; source is a photo of another radio | **yes** |
| 7 | `selectMenuItem` sends `07 29 01 idx glyph 00 00 00`. The firmware's N-list form is `05 29 01 idx glyph thumb` | `frames.txt:2120-2142`, `FUN_090fa13e` | **yes** |
| 8 | Arrow byte `00` (`kScrollNone`) is not an OEM byte; the firmware can emit `03/07/0B/0F` | image; `src/app/PanelMenu.cpp:172` sends it | **yes**, MegaOpen |
| 9 | Box bodies: library sends two rows, left-aligned, space-filled; the OEM always sends three centred `0D` rows | all five `21 05` captures, `FUN_090f76d8` | **yes** |
| 10 | `setText` NUL-pads and sends 14 cells; all 12 OEM `77` frames carry 8 space-padded cells | not re-checked by the verifier | **yes** |
| 11 | Key frames `1C1 03 89 ..`: in no OEM capture, not in the image. The menu captures hold no `1C1` traffic at all | source is a third-party `affa3.c` and our bench | RX decode; `KeySource::Wire` can transmit it |

Doc-only errors (the wire is right):

- **`docs/DISPLAY-INIT-SPEC.md` is stale in six places:** the `70 1A 11` hello,
  1 Hz heartbeat (it is 500/504 ms), lazy registration, sequential `70`/ACK
  order, "`61 11` byte 2 = 01 means restart", and §10 ("keys arrive as
  `02 64 0F`", "the panel never puts 70 on 1C1").
- **"byte 5 = length - 0x20"** (`DISPLAY-INIT-SPEC.md:260`,
  `CarminatDisplay.cpp:630`): false. `0x49` is an immediate at `0x090F77C8`,
  and the 1- and 2-button captures carry it at lengths `0x6F` and `0x75`.
- **`OEM-FIRMWARE.md`:** "69 answers each B9", "`1C1 05 63` after each clock
  set" (neither setTime file has any `1C1` frame), "69 01 = starting", "no
  picture table in the code image" (about 160 RLE records sit at
  `0x09133148..0x091375b5`; two of them reproduce the captured arrow).
- **`[CAP]` has two meanings.** In `OEM-FIRMWARE.md` it is the 24 OEM CSVs. In
  `WIRE.md` and `CarminatConstants.h` it is a MeganeCAN device-monitor log of
  our own transmitter. Under the rule the second kind must not count.
- **Library comments:** "OEM radio pads FF" (it pads `00`), "panel's ~1 s
  patience" (the panel holds a session 4.9 s), `1C1 02 64 0F` "after power on"
  (it answers `52 00` too).
- Smaller: 12 OEM `77` frames, not 13. The file named "1459" sets `1559`.
  `nav-text.md` says the guidance text frame was never captured; `navi
  start.csv` L111 has `B3 52`.

Sequence differences where the bytes are proven but the order is ours: `1F1 70`
waits for the `551` ACK (OEM sends both first), and `B9` is withheld until
registration (the OEM timer free-runs through the opening).

## 3. Hypothesis, despite a stronger label in the docs

- Everything the glass shows: fonts, visible widths 20 and 26, the glyph table
  (`11`, `19`, `26`, `34`), thumb range `10..58`, the info-list highlight.
- `21 05 FF 50 90 49` with rows in 17, `29 0B`, the row rewrite, glyphs
  `B8 B9`/`A7 A8`, the 8+ item split: image only, never captured, so what the
  panel does with them is unknown.
- "Mode gates the text", `>` meaning "current street", icon `0x45`, the `76`
  loc-byte decoding, info rows of 9 to 16 cells, `54 03` as a box dismiss.
- The whole AFFA2 / UpdateList id set (`3DF`, `121`, `1B1`, `0A9`): forum and
  our own bench only.
- Vendor and model: "Harman", "Becker", "Carminat", "AFFA" do not occur in the
  image. `RENAULT_7401` and "RENAULT MEGANE" do.

## 4. Probes against the rule "only OEM-proven bytes"

Reported by the library auditor and **not re-checked by a verifier**; treat it
as a list to confirm before relying on it.

- `MegaOpen-probe` (`wip/probe-extra`, `web/js/89-probe.js`): about 45 of 57
  steps carry a byte, length or id never seen from the OEM. Groups T2-T11, C,
  B (text right after `B3 52`), I (loc `40/20/21/24`), L3, L8, L11-L14 (wide
  pictures, `21 0B` on `0x151`), S3, X1/X3 (mode 1 with number `01`).
- The nav sweep card (`web/js/89-navsweep.js`): every step is off the rule, and
  its picture rows go out without the `11 2E` first-frame PCI.

Which AffaDisplay tag the car build pins was not settled here (one auditor read
`#v1.4.1` in `platformio.ini:35` on `heater-signal`; the audit read 2.1.0,
`7a2fba2`). Items 1, 8 and 9 of section 2 were spot-checked as present in both.

## 5. Carminat 8000 and the cluster: what is known for certain

**Nothing about the cluster is OEM-proven.** The only source is
`re\carminat8000\capture-cluster.txt`: 46 timestamped frames in 1.5 s plus one
undated `3EF` line, typed by a forum poster on 2025-08-13. The car, the cluster
model, the tool and the bitrate are unknown. Sender labels are the poster's;
attribution is by filler byte only (`FF` radio, `84` cluster).

Known from that one log (hypothesis under the rule):

- `3AF 5A 01` (DLC 2), answer `3CF 61 23` once, hello
  `3AF 50 29 00 23 00 00 00 69` three times 30 ms apart.
- `1C1 70 84..` and `5C1 74 FF..`; `121 70` and `1B1 70` in the same
  millisecond; `521 74`, `5B1 74`.
- `1B1 03 52 00 00 FF..` exactly 400 ms later; alive `3AF 59 00` every 501 ms.

Known from the Nav5 2.52 image (real image evidence, but of the **nav**, not of
the cluster):

- Nav computer is OS-9000/MIPS; its CAN node (CSB) is a C166.
- The CSB id tables hold **none** of `1C1 5C1 121 521 1B1 5B1 3CF 3FF`. They do
  hold `3AF` (rx), `3BF`, `3EF` (tx), `2E8` (rx).
- The CSB transmits `3EF A6 hh mm`. The library says the radio does.

Checked numbers:

- "21 of 46 unexplained" is right: `2E8` x15, `3FF` x3, `3BF` x3.
- "7 contradictions" is 6. Item 7 in the library notes is a list of matches.
- `carminat8000.md` is stale: it says the CPU is unknown and that
  ClusterDisplay still has the old token. The branch `fix/cluster-profile`
  (`e4acfa3`) has token `0x23`, DLC 2, 500 ms.

Open, and each can break the work:

1. **Is this dialect on the 8000 multimedia CAN at all?** The nav's own node
   has none of the cluster ids. The cluster may sit on another segment.
2. **`test_cluster_wire` proves only that the code replays the log it was
   written from.** It checks bytes and counts, not timing.
3. **Three companions are not modelled:** `2E8 91 00 00` (100 ms),
   `3FF 92 01` (500 ms), `3BF 49 00` (500 ms). A cluster may need them.
4. **`52 00` is labelled "off"; `kPowerOn 0x02` is a guess** from UpdateList.
5. **The 500 ms request pace has no source.** The log shows 4 requests in
   66 ms. The library would send `5A 01` at 2 Hz for ever.
6. `3BF`: the log shows DLC 2 `49 00`, the image reading gives length 1.
7. The bitrate is stated nowhere.

## 6. Verification plan for the 8000

Two independent plans were merged by a critic. Order is strict; each step gates
the next. No transmit before step 10.

**Before any hardware**

0. Write a transmit policy for CanBridge: a TX-off build for every capture
   session, an id/byte allowlist, the owner's opt-in. A forwarding bridge is a
   transmitter on both ports (it re-sends and ACKs), so the "listen-only" rule
   needs the owner's explicit word on its scope. Start a proven-bytes manifest:
   every ClusterDisplay constant marked GUESS until it has a capture file and
   line from our own car.
1. Close two image questions: the `3BF` length, and the bit-timing bytes at
   `0x18934` as a prior for the bitrate.

**Bridge alone, then listening**

2. Bench self-test of the bridge, no car: fidelity, latency histogram, frame
   order, behaviour at a wrong bitrate, and **what happens to the bus when the
   bridge reboots or loses power** (a bridge that reboots cuts the bus).
3. Car, bridge listen-only on each side separately, no forwarding: bitrate,
   which ids on which side. **Gate: if `3AF/3CF/1C1/121/1B1` are absent, stop.
   The rest of the plan is moot.**
4. Forwarding on. Cold start three times with and without the bridge; compare
   lamps, cluster behaviour, bus load. Abort on any difference.

**Captures through the bridge** (step 5, everything connected)

| capture | question it answers |
| --- | --- |
| cold start x3 | who speaks first, request pace before `61 xx`, is the token always `23` |
| source change | which frames change, in which direction; meaning of `52 xx` |
| text change (RDS, track, non-ASCII, empty) | text frame bytes, length, charset |
| clock set (12:03, 23:59, 00:00, minute rollover) | who sends `3EF`, when, encoding |
| menu and keys | does a key frame exist on this bus at all |
| sleep and wake | what is sent at power-down, how long the cluster holds a session |
| radio restart, cluster up | who re-opens, does a repeated `61 xx` void a session |

6. Unplug experiments, one at a time, owner present (nav out, radio out): the
   bridge knows the port, not the node, so this is the only way to attribute
   `2E8`, `3FF`, `3BF`, `3EF`. Check lamps after each; unplugging may set a
   fault.

**Passive checks, no transmit**

7. Compare every ClusterDisplay frame with a captured frame byte by byte; build
   timing tolerances from histograms of our captures, not from library
   constants; rebuild `test_cluster_wire` from bridge captures.
8. Shadow run: the library's state machine follows live bridged traffic and
   logs what it *would* send. Pass: 100 % match with the OEM radio for 10 min
   plus one ignition cycle.
9. Bench replay against a bench or software cluster. Passing it is not OEM
   evidence.

**Probes, least risk first** (only after 0-9 pass and the owner opts in)

10. Radio unplugged, single master: request, hello, registrations, then
    `59 00`. Retries capped at about 10, TX kill within 100 ms, no `1B1`.
    Abort: no `61 xx`, a different token, any error frame, any lamp.
11. Each separately, each only as a verbatim replay of a frame captured from
    this car: `03 52 00`, the clock (only if the captures show the radio sends
    `3EF` and the nav is absent), one text frame. Never `52 02`, never an
    invented payload.

Dropped by the critic: an "ACK only" step (it is a transmit), a 7-day full
replacement of the OEM radio, and "the same frame with a different payload".

**Hard guard, missing from the code today:** refuse to transmit when a
`3AF 5A/59` frame from another node is seen.

**CanBridge must add** (its `CLAUDE.md` promises only forward, direction log,
push to GitHub): listen-only per side, a no-forward mode, bitrate search,
microsecond timestamps in and out, error-frame and TEC/REC logging, markers, a
defined failure mode on reset, and a log push that cannot stall forwarding.
`CanBridge\STATUS.md` was not read.

**"Works" means**

- Every byte ClusterDisplay sends has a manifest entry with a capture file and
  line from this car. A mechanical check, like `tools/check_rules.py`.
- Opening succeeds 3/3, then 10/10 cold starts, inside the measured timing
  envelope.
- A 60 min session with zero error frames from us, TEC/REC 0, no bus-off.
- The cluster returns to stock behaviour when our unit is removed, and a
  bridge reset leaves the OEM system working.
- No transmit while the bus is asleep, measured.
- A per-case glass checklist written before the first transmit.

## 7. Top risks

1. **The cluster work rests on one typed forum log** of an unknown car. Token,
   filler and the clock line have one sample each.
2. **Wrong bus.** The 8000 nav node has none of the cluster ids.
3. **The bridge is not passive.** It ACKs and re-times, and a reboot cuts the
   bus.
4. **The 5000 library sends bytes the OEM never sent** (section 2, rows 1-3 and
   6-10). They work on our glass; that is all that is known.
5. **Most probe steps break the project's own rule** (section 4, unverified).

Per-agent results:
`~\.claude\projects\C--Users-Andru-source-repos-MegaOpen\7783d348-2d6a-4f17-a3e2-668dfb14ce6a\subagents\workflows\wf_26cd272a-2da\journal.jsonl`.
Auditors' scratch scripts: `%TEMP%\oem-audit\<area>\`.
