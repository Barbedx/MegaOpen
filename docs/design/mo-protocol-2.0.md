# MO link protocol 3 (MegaOpen 2.0): the contract

Status: contract, 2026-12-14, for the parallel implementation of the board
(`src/link/*`) and Companion (`android/.../companion/link/*`). Both sides
implement exactly this file; a change to it is a change to both, in one
commit. Background: `megaopen-2.0.md` §2.3, §13, §14 (decisions 1-10 win).

## 1. What stays

- **The frame**, byte for byte as `src/link/LinkFrame.*` and `Frames.kt`:

  | off | size | field |
  | --- | --- | --- |
  | 0 | 2 | magic `4D 4F` ("MO") |
  | 2 | 1 | type; bit 7 set = board to app |
  | 3 | 1 | flags; bit 0 `FIN` (last frame of a message); others 0 |
  | 4 | 2 | chan, u16 LE |
  | 6 | 2 | len, u16 LE, 0..1024 |
  | 8 | len | payload |
  | 8+len | 2 | CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF) over bytes 2..8+len-1, LE |

  The USB filler (one `0x00` after a board frame whose length is a multiple
  of 64) and the parsers' resync stay as they are.
- **Unchanged types**: `HELLO 01`, `PING 02`, `HTTP_REQ 10`, `HTTP_CLOSE 11`,
  `BEAT 20`, `HELLO_ACK 81`, `PONG 82`, `HTTP_RESP 90`, `HTTP_FAIL 91`,
  `EVENT A0`. HTTP over the link to the board's `127.0.0.1:80` stays for now
  (settings, §12; the board's only interface is lwIP's loopback, no WiFi).
- **Retired** (2.0 F2, the board's GitHub client removed): `NET_HEAD 40`,
  `NET_DATA 41`, `NET_FAIL 42`, `NET_REQ C0`, `NET_BODY C1`, `NET_ACK C2`,
  `NET_CANCEL C3`. Never reused; the board ignores them as unknown, and
  HELLO's `net` key means nothing to it.
- **Times**: the app PINGs every 1 s; no frame from the board for 5 s ends
  the session (app); no frame from the app for 3 s = "app gone" (board).

## 2. Conventions for every new type

- All integers little-endian, no padding. `u8/u16/u32/u64`, `i8/i32` signed.
  Text is UTF-8 / ASCII, never NUL-terminated inside a payload.
- **Request number**: every app-to-board request carries a `chan` the app
  picks (1..65535, incremented, wrapping past 0); the board echoes it on the
  reply. Board-initiated messages use `chan` 0 unless said otherwise.
- **RESULT** (`8F`, board to app) is the one generic reply for commands that
  return no data, and the refusal of any new request the board cannot serve:

  | off | size | field |
  | --- | --- | --- |
  | 0 | 1 | type of the request answered |
  | 1 | 1 | code (§15) |
  | 2 | 2 | 0 |
  | 4 | 4 | arg, u32 (per request; 0 if not said) |

  `chan` = the request's. Flags `FIN`.
- Payload shorter than the layout says, or a field out of range: `RESULT`
  `bad` (1). Bytes after the layout's end are ignored (none are sent).
- A type the board does not know: ignored, as today (cannot happen between
  matching protocol numbers). A type this image does not serve (recovery vs
  main, §5): `RESULT no_cap`.
- **On link down or a new HELLO** the board drops everything per-session: the
  live CAN stream stops, the ELM session closes, ring/blackbox pulls are
  cancelled, an OTA in progress is aborted (§6), a diagnostic request in
  flight finishes on the bus but its reply is dropped. Ring and blackbox
  acks already given stay.

### Type table

| type | name | dir | reply |
| --- | --- | --- | --- |
| `03` | REBOOT | app→board | RESULT, then the reset |
| `04` | FACTORY | app→board | RESULT, then the settings wiped and the reset |
| `84` | LAST_WORDS | board→app | — (after HELLO_ACK) |
| `8F` | RESULT | board→app | — |
| `50` | OTA_BEGIN | app→board | RESULT |
| `51` | OTA_CHUNK | app→board | RESULT |
| `52` | OTA_END | app→board | RESULT, then the reset |
| `53` | OTA_ABORT | app→board | RESULT |
| `60` | CAN_START | app→board | RESULT |
| `61` | CAN_STOP | app→board | RESULT |
| `E0` | CAN_FRAMES | board→app | — |
| `62` | RING_STAT | app→board | RING_INFO |
| `E2` | RING_INFO | board→app | — |
| `63` | RING_PULL | app→board | RING_DATA… or RESULT |
| `E3` | RING_DATA | board→app | — |
| `64` | RING_ACK | app→board | RESULT |
| `65` | BB_LIST | app→board | BB_INFO |
| `E5` | BB_INFO | board→app | — |
| `66` | BB_PULL | app→board | BB_DATA… or RESULT |
| `E6` | BB_DATA | board→app | — |
| `67` | BB_ACK | app→board | RESULT |
| `68` | BB_SAVE | app→board | RESULT |
| `70` | DIAG_REQ | app→board | DIAG_RESP |
| `F0` | DIAG_RESP | board→app | — |
| `71` | ELM_OPEN | app→board | RESULT |
| `72` | ELM_IN | app→board | — |
| `F2` | ELM_OUT | board→app | — |
| `73` | ELM_CLOSE | app→board | RESULT |
| `74` | SIG_SET | app→board | RESULT |
| `F5` | KNOB | board→app | — |
| `76` | LEDS | app→board | RESULT |
| `77` | FOG_TEST | app→board | FOG_STAT |
| `F7` | FOG_STAT | board→app | — |

## 3. HELLO (protocol 3)

`Link::PROTO` and `Frames.PROTO` become **3**. The app's HELLO is unchanged
(JSON: `app`, `net`, `proto`, `time`). The board's `HELLO_ACK` (JSON, `FIN`,
must fit 1024 bytes) keeps `proto fw build name chans upMs via` and adds:

| key | type | what |
| --- | --- | --- |
| `tag` | string | main only: the release tag the image was built for (`v2.0.0-rc2`; an rc's `fw` is its final's version, so only this tells rc1 from rc2); `""` for a local build. The app's update reads it, and its post-flash check compares it |
| `boot` | u32 | boot number (NVS `sys/boots`), +1 every start of either image |
| `reset` | string | why the chip last reset: `poweron`, `brownout`, `panic`, `task_wdt`, `int_wdt`, `wdt` (other WDT), `sw` (esp_restart), `ext`, `deepsleep`, `other` |
| `image` | string | `main` or `recovery` |
| `why` | string | recovery only: `manual` (REBOOT recovery, panel menu) or `crashes` (three crash resets under 60 s, decision 2); absent in main |
| `crashes` | u8 | the RTC crash counter now (0..3) |
| `main` | bool | recovery only: the main slot holds a valid image (`start-main` can work) |
| `caps` | string[] | what this image serves, from: `ota`, `can`, `ring`, `bb`, `diag`, `elm`, `sig`, `knob`, `leds`, `http`, `fog` (§14b). Recovery: `["ota"]`. Main: all but `ota` |
| `rings` | object[] | main only, one per ring: `{"id":0,"name":"can","seg":65536,"size":4194304,"small":false,"oldest":N,"newest":N,"lost":N,"lostFrames":N}`; `id 1 name log` the same keys (`lostFrames` 0). `small`: PSRAM gave 1 MB instead of 4 MB |
| `bb` | object | main only: `{"slots":3,"dumped":n}`; `dumped` = slots holding an event not yet acked (pull them, §9) |
| `lw` | u16 | bytes of last words that follow in LAST_WORDS frames; 0 none |
| `stop` | object | main only, the engine stop-frame (decision 9): `{"on":true,"n":reads this boot,"ev":event of the last (§9 numbers, 0 none),"upMs":its start,"st":"ok"/"negative"/"timeout"/...,"len":reply bytes kept,"dtc":codes (-1 none)}`; the reply also goes first into the flag's blackbox event (§9); `GET /api/diag` shows it too |

Ring segment numbers are u32, from 0 at each boot (the rings start empty).
`oldest` = the oldest segment still in the ring, `newest` = the one being
written; `oldest > newest` never happens; an empty ring has `oldest = newest
= 0` with segment 0 empty.

**LAST_WORDS `84`**, board→app, right after HELLO_ACK in both images: the
RTC no-init log tail (≤ 4096 bytes, `megaopen-2.0.md` §13) of the run before this
boot, text lines `\n`-separated, oldest first. Up to 1024 bytes a frame,
`chan` = the frame's index 0,1,2…, `FIN` on the last. Sent once per HELLO,
the same bytes for every HELLO of this boot. `lw` 0: none sent.

## 4. REBOOT `03`

Payload `u8 to`:

| to | name | allowed in | does |
| --- | --- | --- | --- |
| 0 | normal | main, recovery | `esp_restart()`; main restarts main; recovery restarts recovery (its `why` kept: `crashes` stays) |
| 1 | recovery | main | marks "manual" in RTC RAM, restarts into recovery (`why` = `manual`) |
| 2 | start-main | recovery | clears the crash counter and the recovery mark, boots the main slot. `no_main` if the slot is not valid |

The board answers `RESULT ok` and resets 200 ms later (the frame goes out
first). Not allowed in this image: `RESULT state`. Anything else: `bad`.

## 4b. FACTORY `04` (main only)

Payload: the ASCII word `factory` (7 bytes), so no stray frame wipes a board;
anything else is `RESULT bad`. The board answers `RESULT ok`, and 200 ms later
(the reply has left) wipes every stored setting of its namespace
(`Cfg::Config::factoryReset`, the recovery hotspot's `apName`/`apPass` too)
and restarts; it comes back with the defaults. The recovery image does not
serve it. Companion: Settings › Board, «Factory reset», after a confirmation.

## 5. Images and who writes what

- **main** never writes a flash image. `OTA_*` in main: `RESULT no_cap`.
- To update: the app sends `REBOOT 1`, waits for the link to come back
  (HELLO_ACK with `image: recovery`), runs §6, and the recovery image writes
  the one main slot and boots it. After the new main's HELLO_ACK the app
  checks `build`.
- **recovery** serves HELLO, PING, REBOOT, OTA_*, LAST_WORDS, RESULT. Every
  other new type: `RESULT no_cap`; HTTP_REQ: `HTTP_FAIL "no_cap"`.

## 6. OTA into recovery (`50`..`53`)

One transfer at a time, one session. Sizes in bytes.

**OTA_BEGIN `50`**: `u32 size`, `u8 sha256[32]` (of the whole image file).
- `ota_size` (arg = the slot's size) if `size` is 0 or over the main slot.
- `busy` if the recovery page's upload is open.
- A transfer of the link's is open: the same `size` and `sha256` go on with
  it (ok; the next chunk at the wrong offset gets `ota_offset` with the bytes
  the board has); another image closes it and starts over.
- ok: arg = the slot's size. The image is kept in RAM until OTA_END; nothing
  touches the flash while it moves (#428).

**OTA_CHUNK `51`**: `u32 offset`, then 1..1020 data bytes.
- `offset` must equal the bytes written so far, else `ota_offset` with arg =
  the expected offset (the app resends from there; nothing written).
- `state` if no transfer is open; `ota_size` if it runs past `size`;
  `flash` (arg = `esp_err_t`) on a write error, the transfer is then closed.
- ok: arg = bytes written so far.
- **Window**: the app may have at most 8 chunks (≤ 8160 bytes) without their
  RESULT. Expect ~100-200 kB/s.

**OTA_END `52`**: no payload. The board checks written == `size`
(`ota_short`, arg = written), the SHA-256 of what it wrote (`ota_sha`), the
2.0 main image's mark (`MegaOpen-2-main` in the custom app descriptor, image
offset 288, src/boot/ImageMark.h: a 1.x asset or the recovery image's own
.bin is refused, `ota_image` arg 1), the image (`esp_ota_end`, `ota_image`
arg 0), sets the main slot to boot, clears the
crash counter and the recovery mark, answers `RESULT ok`, resets 200 ms later
into main. The flash is erased and written here (a few seconds for 1 MB).
Any failure closes the transfer; one while writing leaves the old main half
overwritten, so recovery stays (`main: false` in the next HELLO_ACK).

**OTA_ABORT `53`**: closes a transfer; `ok` even when none was open.

The transfer belongs to whoever opened it: the link's OTA_* or the recovery
page's upload. While the page owns it, the link's OTA_BEGIN / CHUNK / END and
REBOOT answer `busy`, and its HELLO, OTA_ABORT or a link drop leave it alone.

**Timeout**: no OTA frame for 30 s with a transfer open: the board closes it
(logged). A link drop and a new HELLO leave it open for the app that
reconnects. With a transfer open and no packet from the app for 2 s, the
board leaves the bus for 50 ms and comes back (a host that halted the pipes
lets go of them; RecoveryGuard::WedgeWatch).

## 7. CAN live stream (`60`, `61`, `E0`)

**CAN_START `60`**: `u8 buses` (bit 0 CAN A, bit 1 panel bus; other bits 0;
0 is `bad`), `u8 flags` (bit 0: include frames the board itself sent on CAN A,
flagged TX), `u16 batchMs` (5..100; 0 = 20). Every frame (full mode, not
change-only). A START while running replaces the settings and resets
`dropped`. `RESULT ok`.

**CAN_STOP `61`**: no payload; `RESULT ok` (also when not running).

**CAN_FRAMES `E0`**, board→app, `FIN`, `chan` = batch sequence u16 (from 0 at
START, wrapping):

| off | size | field |
| --- | --- | --- |
| 0 | 8 | `u64 baseUs`: uptime µs of the first record |
| 8 | 4 | `u32 dropped`: frames not sent since START (queue full, link slow), cumulative |
| 12 | 2 | `u16 count`: records, 0..56 |
| 14 | 2 | 0 |
| 16 | 18×count | records |

Record (18 bytes): `u32 dtUs` (from `baseUs`), `u32 w` (`id | bus<<29 |
ext<<31`, as `CapFormat.h`; bit 30 = 0), `u8 len` (0..8), `u8 flags` (bit 0
TX: sent by the board; bit 1 RTR), `u8 data[8]` (unused bytes 0).

A batch goes when `batchMs` passed since its first record or it holds 56. An
empty batch is sent once a second while running, so `dropped` and liveness
are seen on a silent bus. Bus 1 (panel) is receive-only by construction:
nothing the app sends reaches it. At ~800 fps: ~16 records / 20 ms batch,
~15 kB/s.

## 8. Rings: CAN and LOG (`62`..`64`, `E2`, `E3`)

| ring id | name | size | segment | content |
| --- | --- | --- | --- | --- |
| 0 | can | 4 MB (1 MB if `small`) | 64 kB | capture v2 segments (`src/capture/CapFormat.h`), self-contained, change-only by default, GAP records where frames were lost |
| 1 | log | 512 kB | 16 kB | text: a 16-byte header (`char[4] "MOLG"`, `u32 seq`, `u32 boot`, `u32 t0Ms`), then log lines as `/api/logs` prints them, `\n`-ended |

A segment, once closed, never changes; the newest one grows. Oldest
segments are overwritten first; one overwritten before its ack adds to
`lost` (and its frames to `lostFrames`).

**RING_STAT `62`**: `u8 ring`. Reply **RING_INFO `E2`** (`chan` echoed,
`FIN`): `u8 ring`, `u8 flags` (bit 0 small), `u16 0`, `u32 oldest`,
`u32 newest`, `u32 newestLen` (bytes in the newest so far), `u32 lost`,
`u32 lostFrames`, `u32 ackedUpTo` (highest acked segment + 1, 0 none).
Unknown ring: `RESULT bad`.

**RING_PULL `63`**: `u8 ring`, `u8 0`, `u16 0`, `u32 seg`, `u32 offset`,
`u32 maxBytes` (0 = to the segment's end). Reply: **RING_DATA `E3`** frames,
`chan` echoed:

| off | size | field |
| --- | --- | --- |
| 0 | 1 | ring |
| 1 | 1 | flags: bit 0 segment closed (else: the newest, still growing) |
| 2 | 2 | 0 |
| 4 | 4 | seg |
| 8 | 4 | offset of these bytes in the segment |
| 12 | ≤1012 | bytes |

`FIN` on the last frame of this pull (segment end reached, `maxBytes` sent, or
the newest segment's current end). Errors instead of data: `gone` (`seg <
oldest`, or overwritten mid-pull: then RESULT after the frames sent so far),
`range` (`seg > newest` or `offset` past its end), `bad`. One pull at a
time; a new RING_PULL (either ring) cancels the current one, whose frames
then stop without `FIN`: the app drops frames whose `chan` is not the latest.

**RING_ACK `64`**: `u8 ring`, `u8 0`, `u16 0`, `u32 seg`: every segment ≤
`seg` is taken. `RESULT ok`, `range` if `seg > newest`. Taken segments stay
until overwritten (a lost ack costs a re-send, never data). Acks are
per-boot: a new `boot` in HELLO_ACK means new rings.

**Pacing**: the app pulls, writes to its storage, acks, pulls the next. The
board sends RING_DATA and BB_DATA last of all (§16), at most 200 kB/s.

## 9. Blackbox (`65`..`68`, `E5`, `E6`), decision 6a

A `blackbox` flash partition of N slots (2 in `partitions_16mb.csv`, 4 MB
each, the CAN ring's size). On an event the CAN ring's content is copied into
an erased slot (its oldest segment left out: the next the ring overwrites).

Slot states: 0 `empty` (erased, ready), 1 `erasing` (erase-ahead running),
2 `writing`, 3 `dumped` (an event, not acked), 4 `taken` (acked, erase-ahead
queued).

Events: 1 `eng181` (0x181 b5 bit 7), 2 `eng551` (0x551 b3 bit 2), 3 `menu`
(panel menu "Save CAN"), 4 `app` (BB_SAVE), 5 `sleep` (`0x60D` accessories and
ignition off, then the bus 2 s quiet: the ring before the board loses its power
with the head unit; once until either comes back, #470).

**BB_LIST `65`**: no payload. Reply **BB_INFO `E5`** (`chan` echoed, `FIN`):
`u8 n`, `u8 0`, `u16 0`, then n × 28 bytes: `u8 slot`, `u8 state`,
`u8 event`, `u8 0`, `u32 seq` (event number, never reused), `u32 boot`,
`u32 wall` (unix s, 0 unknown), `u32 upMs` at the event, `u32 dataLen`,
`u32 crc32` (of the data, IEEE).

Slot layout on flash, which BB_PULL returns from offset 0: a 64-byte header
(`char[8] "MOBB1\0\0\0"`, `u32 seq`, `u8 event`, `u8 slot`, `u16 hdrLen` = 64,
`u32 boot`, `u32 wall`, `u32 upMs`, `u32 dataLen`, `u32 crc32`, `u16 stopLen`,
zeros to 60, `u32 ack` at 60: `FF FF FF FF` until the app acks, then 0), then
the data (`dataLen` bytes, `crc32` of them): `stopLen` bytes of the engine's
`17 FF 00` reply when the board read one for this event (decision 9; 0
none), then capture v2 segments back to back, each with its own `segLen`
(the newest one's header copied with its length at that moment).

How the board keeps it (`src/rings/Blackbox.h`): the header's first 28 bytes
(to `upMs`) are programmed at the event's start, the rest when the data is
on flash, the ack mark at the ack; nothing is erased at an event. Start
reads the headers only: all `FF` = empty (the erase-ahead clears the header's
sector last), the first part only = a dump a power cut stopped (erased
again), whole = dumped or taken (by the mark), anything else = erased. A
`seq` is never reused: past every header's, and kept in NVS (`bb/seq`)
before a header is erased.

**BB_PULL `66`**: `u8 slot`, `u8 0`, `u16 0`, `u32 seq`, `u32 offset`,
`u32 maxBytes` (0 = to the end). Reply **BB_DATA `E6`** frames (`chan`
echoed): `u8 slot`, `u8 0`, `u16 0`, `u32 offset`, ≤1016 bytes; `FIN` on the
last. Errors: `gone` (the slot's seq is not `seq`, or not `dumped`/`taken`),
`range`, `bad`. Shares the one pull with RING_PULL (a new pull of either
kind cancels).

**BB_ACK `67`**: `u8 slot`, `u8 0`, `u16 0`, `u32 seq`. The slot becomes
`taken` and is erased ahead (~1 sector/s). `RESULT ok`; `gone` if `seq` does
not match.

**BB_SAVE `68`**: no payload. Starts an `app` event: `RESULT ok` with arg =
the new `seq`; `no_slot` if no slot is `empty` (nothing overwritten that the
app has not taken); `busy` if a dump is being written; `no_cap` when the
board has no blackbox partition (BB_LIST, BB_PULL and BB_ACK too).

## 10. Diagnostic request (`70`, `F0`), decision 9

One ISO-TP on the board; every request passes `Diag::Obd::check` (the pair
table, the tiers, 0x7DF modes 01/03/07/09 only) and the bus gates before a
frame leaves. The board answers the ECU's flow control and waits out
`7F xx 78` (5 s).

**DIAG_REQ `70`**:

| off | size | field |
| --- | --- | --- |
| 0 | 4 | `u32 tx`: request id (11-bit; 0x7DF functional) |
| 4 | 4 | `u32 rx`: reply id; 0 = from the pair table (0x7DF: the first of 0x7E8..0x7EF that answers). Non-zero and not the table's pair: refused `obd_addr` |
| 8 | 2 | `u16 timeoutMs`: 100..5000; 0 = 1000 |
| 10 | 2 | `u16 n`: request bytes, 1..1012 |
| 12 | n | the request (SID first, no PCI) |

**One request in flight** for the app (DIAG and the ELM session share it;
the board: `Diag::ReqSlot`). An ELM session with the adapter off, a second
request, a length or timeout out of range, `rx` not the pair, no memory:
refused at once (one DIAG_RESP frame). A DIAG_REQ of the read tier to a
physical pair goes with the adapter off (`megaopen-2.0.md` §14, 9b); any other
DIAG_REQ is refused `obd_off` then, when it leaves the queue. The firewall (`Obd::check`, with the arm and the standing
as they are then) runs when the request leaves the queue, right before its
first frame; its refusal comes the same way. A
second while one runs: DIAG_RESP refused `obd_busy`. The board's own reads
(the stop-frame) may delay it; they never refuse it.

**DIAG_RESP `F0`**, `chan` echoed; one or more frames, `FIN` on the last:

| off | size | field |
| --- | --- | --- |
| 0 | 1 | status: 0 `ok`, 1 `negative`, 2 `timeout`, 3 `refused`, 4 `bad` |
| 1 | 1 | code: the NRC for `negative`; the refusal code for `refused`; else 0 |
| 2 | 2 | `u16 total`: reply bytes in all frames |
| 4 | 2 | `u16 offset` of this frame's bytes |
| 6 | 2 | 0 |
| 8 | 4 | `u32 respId`: the id that answered (0 none) |
| 12 | ≤1012 | bytes: `ok` the positive reply (SID+0x40 first); `negative` `7F sid nrc`; others none |

Up to 4095 reply bytes (5 frames). `bad`: the reply made no ISO-TP sense.
`timeout`: no frame for `timeoutMs` (after the last `78`: 5 s).

Refusal codes (the `obd_*` codes of today's `CarDiag.cpp` `CODES`, same
numbers; the app's text is `e.obd_<name>`):

| code | name | when |
| --- | --- | --- |
| 1 | `obd_busy` | a request in flight / the scheduler holds the bus |
| 2 | `obd_quiet` | CAN A silent (no frame within `BUS_QUIET_MS`) |
| 3 | `obd_fault` | a latched bus fault |
| 4 | `obd_tx` | the controller did not take a frame |
| 5 | `obd_trial` | reserved (no OTA trial in 2.0; never sent) |
| 6 | `obd_param` | length/timeout out of range |
| 7 | `obd_addr` | id not in the pair table, or `rx` not its pair |
| 8 | `obd_never` | never sent (34-37, programming sessions, 28, 85, `11 40`, a mode 0x7DF may not carry) |
| 9 | `obd_arm` | modify tier, not armed |
| 10 | `obd_moving` | modify tier, armed, the car not standing |
| 11 | `obd_off` | the adapter is switched off (`diag/obd`) |
| 12 | `obd_mem` | no memory |
| 13 | `obd_key_off` | `0x60D` says accessories and ignition off (both known): nothing goes to the car while it sleeps (#469) |

Plus the token bucket (100 frames/s, burst 200): a request that would exceed
it waits on the board (never refused for it). Rate: the app's poller sends
at most one request per reply; nothing else limits it.

## 11. ELM channel (`71`..`73`, `F2`), the app's TCP 127.0.0.1:35000

The app listens on TCP 35000 and pipes one client to the board's ElmEngine.

- **ELM_OPEN `71`**: no payload. Resets the engine (as `ATZ`), opens the
  session. `RESULT ok`; an open session is reset and reopened (new client);
  `no_cap` when the board has no memory for it. A request of the session
  waits up to 3 s for the one slot (a DIAG_REQ in flight), then prints
  `BUS BUSY`.
- **ELM_IN `72`**: the client's bytes as received (1..1024 a frame, any
  split). The board assembles lines at `\r` (`\n` ignored) and gives each to
  `Elm::Engine::command`; a line over 128 bytes is dropped and answered
  `?\r\r>`. Before OPEN: `RESULT state`.
- **ELM_OUT `F2`**, board→app: the engine's text, bytes as an ELM prints them
  (`\r` line ends, the `>` prompt), up to 1024 a frame; `chan` 0; `FIN` when
  the prompt `>` is in this frame. The app writes them to the client.
- **ELM_CLOSE `73`**: the client went; the board drops the session. `RESULT
  ok`.

Its requests go through the same one-in-flight as DIAG_REQ and the same
firewall; the engine prints refusals as today (`7F sid 22`, `NO DATA`,
`CAN ERROR`, `BUS BUSY`).

## 12. Settings: they stay on HTTP over the link

No settings message in protocol 3. The few NVS settings (knob inversion,
brightness, panel role, `diag/obd`, the arm) stay on `GET/POST /api/settings`
over `HTTP_REQ`, range-checked by `SettingsRegistry` with today's 400 replies.
Reason: it exists, is tested, and the registry is the one place for ranges.
A typed SETTINGS message comes only when the board's httpd goes (a later
protocol number).

## 13. App signals (`74`), decisions 5 and 6

**SIG_SET `74`**: 1..32 entries back to back:

| size | field |
| --- | --- |
| 1 | `u8 nameLen`, 1..31 |
| nameLen | the signal's name (`Vehicle::meta().name`, e.g. `cabin_temp`, `clim_set`, `eng_dtc_n`, a user slot's name) |
| 1 | `u8 op`: 0 set, 1 clear (back to "--" now) |
| 4 | `i32 value`: the scaled integer (`decimals` of the signal: `cabin_temp` 21.5 °C = 215); ignored for clear |

Every entry is applied on its own. `RESULT`: `ok` all taken, else
`sig_unknown` (a name not known), `range` (outside the signal's
`min..max`) or `busy` (the car task's command queue was full; retry); arg = bitmask of the refused entries (bit i = entry i). The
board stores taken values with origin `app` (source letter `a`); a value
not set again for **30 s** is shown as "--" (decision 6). Bus values the
board decodes itself win over the app's for the same signal (the app should
not set those): an entry for a signal that holds a bus or diagnostic value
less than 30 s old, or a pin, is taken but not applied. The live map row's
source letter is `a`; the bus going silent leaves the app's values to their own
30 s clock. Rate: on change, and every 10 s to keep it fresh; at most
20 SIG_SET frames a second.

## 14. Knobs (`F5`) and rings (`76`), decision 10

**KNOB `F5`**, board→app, `chan` 0, `FIN`: 1..16 records of 8 bytes,
oldest first:

| size | field |
| --- | --- |
| 1 | `u8 knob`: 0 right, 1 left |
| 1 | `u8 kind`: 0 turn, 1 press (down), 2 release, 3 click, 4 hold |
| 1 | `i8 detents`: turn: + clockwise, − counter-clockwise; else 0 |
| 1 | `u8 action`: the `Keys::Action` the board's knob map fired for it (it acts with or without the app); 0 none |
| 4 | `u32 tMs`: uptime |

Sent as soon as the knob task has them; turns within 20 ms of one knob merge
into one record. The app's own actions are additions; it never cancels the
board's.

**LEDS `76`**, app→board:

| size | field |
| --- | --- |
| 1 | `u8 knobs`: bit 0 right, bit 1 left |
| 1 | `u8 mode`: 0 hand back now, 1 solid, 2 per-LED, 3 blink, 4 pulse |
| 2 | `u16 durationMs`: 100..60000; then the board's own state returns (ignored for mode 0) |
| 1 | `u8 n`: colours that follow: mode 1/3/4: 1; mode 2: 1..8 (`ZONE_LEDS`, LED 0 first; the rest of the ring off); mode 0: 0 |
| 3×n | `u8 r, g, b` |

`RESULT ok`; `bad` on a wrong `n`/mode. A new LEDS replaces the previous one
for the same ring. Blink and pulse: 2 Hz. Link down: the rings return to
the board's state at once. At most 10 LEDS a second.

## 14b. The fog test (`77`, `F7`), the owner's form #688

**FOG_TEST `77`**, app→board: `u8 op`: 0 stop, 1 start, 2 still here. The
answer is always FOG_STAT (a wrong op: `RESULT bad`). The app sends 2 every
250 ms while the test runs; 3 s without any FOG_TEST, or the link gone, ends
it. There is nothing to choose: the frame, its bits, its rate and the 20 s
are the board's (`src/diag/FogTest.h`).

**FOG_STAT `F7`**, board→app, `FIN`, `chan` = the request's, 20 bytes:

| size | field |
| --- | --- |
| 1 | `u8 state`: 0 not running, 1 running, 2 starting |
| 1 | `u8 why` it ended or did not start: 0 none, 1 time, 2 stopped, 3 link, 4 moving, 5 asleep (no 0x60D), 6 CAN error, 7 the controller did not go to normal mode, 8 busy (a diagnostic request; also the engine's stop-frame in the middle of a test), 9 the fogs are on already, 10 the key off (0x60D: acc and ignition 0) |
| 1 | `u8 period`: ms between our frames now |
| 1 | `u8 tecNow`: the controller's transmit errors, read once a second with or without a test |
| 1+1 | `u8 tec`, `u8 rec`: the largest in this test |
| 2 | `u16 leftMs` |
| 4 | `u32 sent`: our 0x60D |
| 2+2 | `u16 uch`, `u16 upc`: the UCH's 0x60D and the UPC's 0x625 heard |
| 2+2 | `u16 upcOn`: 0x625 with the fogs on; `u16 changes` of that bit |

While it runs every DIAG_REQ and ELM request is refused `obd_busy`.

## 15. Result codes (RESULT byte 1)

| code | name | meaning |
| --- | --- | --- |
| 0 | `ok` | done |
| 1 | `bad` | malformed payload, field out of range |
| 2 | `busy` | one already running |
| 3 | `no_cap` | not served by this image |
| 4 | `range` | segment / offset / value out of range |
| 5 | `gone` | segment or slot overwritten, or not what was named |
| 6 | `state` | not now (no transfer open, ELM not open, REBOOT target not valid here) |
| 7 | `ota_offset` | arg = the expected offset |
| 8 | `ota_size` | arg = the slot's size |
| 9 | `ota_sha` | SHA-256 mismatch |
| 10 | `ota_image` | the image failed verification |
| 11 | `ota_short` | arg = bytes written |
| 12 | `flash` | flash write/erase failed, arg = `esp_err_t` |
| 13 | `sig_unknown` | a signal name not known |
| 14 | `no_main` | start-main: no valid main image |
| 15 | `no_slot` | blackbox: no empty slot |

The app's texts: `e.mo_<name>` in `web/i18n` / the app's strings.

## 16. Priorities and rates on the board's side

Board to app, first to last at every frame boundary:

1. control: HELLO_ACK, PONG, RESULT, HTTP_FAIL, LAST_WORDS,
   DIAG_RESP, KNOB, ELM_OUT, RING_INFO, BB_INFO;
2. CAN_FRAMES (live; frames that do not fit the queue count in `dropped`);
3. data, round-robin as today: HTTP_RESP, EVENT;
4. RING_DATA / BB_DATA: only when 1-3 have nothing, at most 200 kB/s.

App to board: the app keeps at most 8 OTA chunks, one DIAG_REQ, one pull and
its HTTP channels (2) outstanding; ELM_IN and SIG_SET as they come.

## 17. What changes for the app

1. `Frames.PROTO = 3`; new type constants and RESULT codes from this file;
   parse the new HELLO_ACK keys; read LAST_WORDS frames after it and store
   them with `boot` and `reset`.
2. Board update = `REBOOT 1` → wait for `image: recovery` → OTA_BEGIN /
   CHUNK (window 8) / END → wait for `image: main` and check `build`.
   `BoardFlash.kt` (ROM flashing) stays as the floor.
3. Recovery: when HELLO_ACK says `recovery`, show why (`manual`/`crashes`)
   and offer "update" and "start main" (`REBOOT 2`). No HTTP to recovery.
4. Live CAN: `CAN_START` on connect when recording; CAN_FRAMES into the
   capture/journal; show `dropped`.
5. Catch-up: after HELLO, pull CAN and LOG rings from `ackedUpTo` (or
   `oldest`) to `newest`, ack each segment after writing it; record a gap
   when `oldest` > the last segment taken or `boot` changed; BB_LIST, pull
   and ack `dumped` slots; "Save CAN" button = BB_SAVE.
6. Diagnostics: the poller, DDT watch and the ELM bridge send DIAG_REQ / the
   ELM channel instead of `/api/obd/req` and `/api/obd/elm`; one request in
   flight; map refusals to `e.obd_*`.
7. ELM: the app owns TCP 127.0.0.1:35000 and pipes it (ELM_OPEN / IN / OUT /
   CLOSE).
8. Signals it reads (climate, DTC counts, DDT values) go to the board with
   SIG_SET, refreshed every 10 s.
9. KNOB events into the app's own actions (additive); LEDS for alerts, with
   a duration, mode 0 to hand back early.
10. Settings: unchanged, `/api/settings` over HTTP_REQ.

## 18. Test vectors (both sides' host tests decode and encode these)

The full set, one frame for every type's layout, is
`test/fixtures/mo/vectors.txt` (name, hex, what): the board's
`test/test_movectors` encodes the board-to-app frames and parses the
app-to-board ones; the app's `MoVectorsTest` does the reverse. A layout change
changes that file, and both tests, in one commit. The three below are in it.

| what | bytes |
| --- | --- |
| REBOOT recovery, chan 1 | `4d 4f 03 01 01 00 01 00 01 ac e1` |
| RESULT ok for REBOOT, chan 1 | `4d 4f 8f 01 01 00 08 00 03 00 00 00 00 00 00 00 51 a1` |
| SIG_SET `cabin_temp` = 21.5 °C, chan 7 | `4d 4f 74 01 07 00 10 00 0a 63 61 62 69 6e 5f 74 65 6d 70 00 d7 00 00 00 aa 11` |
