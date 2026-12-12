# AFFA3 (Carminat) panel protocol: screens and bytes

One table of every screen and frame the Carminat AFFA3 panel is known to take
or send, with the evidence behind each, and what is still unknown, mainly the
**navigation screen**: two rows of text beside the picture. Research only:
no code changed. Written 2026-12-12.

Sources, in order of weight:

- **OEM captures**: 24 SavvyCAN CSVs of a real Carminat navigation radio
  talking to the panel (Aug 2026). They live in AffaDisplay's unpublished
  branch `archive/bench-notes`, `docs/captures/some more logs from origin/`,
  with `tools/decode_oem_csv.py`. MegaOpen's own `tools/affa_capture.py`
  decodes the same files.
- **Glass records**: AffaDisplay `archive/bench-notes:docs/BENCH-VERIFIED.md`
  (bench panel, Jul–Aug 2026), MegaOpen `docs/glass-sweeps.md` (car, 2026-10-25).
- **Library code**: AffaDisplay v1.4.1 (`src/carminat/CarminatConstants.h`,
  `CarminatDisplay.cpp`, generated `docs/WIRE.md`), plus the history behind it
  (`ebbdda3`: the info menu and the bitmap share one screen).
- **Third-party reference**: `MeganeCAN/notes/archive_mhroczny/affa3.{c,h}`.
  That is the AFFA2/UpdateList driver (ids `0x121`/`0x1B1`/`0x3DF`), useful
  here only for the field layout it shares with Carminat (see §3.3).

Status words used below:

| status | meaning |
| --- | --- |
| **glass** | a person saw it on a real panel |
| **capture** | the OEM radio sent it, byte for byte, in a capture |
| **code** | the library builds it and a host test pins the bytes; nobody looked at the glass |
| **hypothesis** | inferred; not on any wire or glass |

> **An ACK is not evidence.** The panel answers `74` to command bytes it
> cannot know (162 nonsense clock frames, all ACKed, on the AFFA2 side of the
> same universal panel). Every "works" in this file comes from looking at the
> glass or from the OEM sending it.

---

## 1. The link

### 1.1 Identifiers

| id | sender | what |
| --- | --- | --- |
| `0x3AF` | radio (us) | sync: `B9` alive (500 ms free-running), `BA` request, `B0 14 11 00 1F` hello ×3 |
| `0x3CF` | panel | sync reply: `69` ping (~500 ms), `61 11 xx` auth request |
| `0x151` | radio (us) | **every text screen**: text, popup, menu, fullscreen, box, info rows, clock, power, close, highlight, `25`, `B3` |
| `0x1F1` | radio (us) | **navigation**: the 48×48 picture (`21 0B`) |
| `0x1C1` | panel | the panel's own channel: register `70`, keys `03 89 kk kk`, `02 64 0F`, `05 63 HHMM` |
| `id \| 0x400` | the receiver | flow control and ACK: `0x551` for `0x151`, `0x5F1` for `0x1F1`, we send `0x5C1` for `0x1C1` |

Fillers mean nothing on receive: the panel pads `A3`, the OEM radio `00`
(`FF` in places), we pad `00`.

### 1.2 Transport (ISO-TP-like, block size 1)

| frame | bytes | notes |
| --- | --- | --- |
| single | `0N <N bytes>` | N ≤ 7. Clock, power, close, highlight, `25` |
| first | `1L LL <6 bytes>` | 12-bit length: `10 0E` = 14, `11 2E` = 302 |
| consecutive | `2n <7 bytes>` | `21`…`2F`, then wraps to `20` (OEM does it, we do it, panel accepts) |
| flow control | `30 01 00` on `id\|0x400` | after **every** first/consecutive frame: block size 1, STmin 0 |
| done | `74` on `id\|0x400` | the terminal ACK; also answers a single frame |

Timing: one CF per FC, ~1 ms each. A 302-byte picture is 44 frames, 47–54 ms
from us, ~105 ms from the OEM.

### 1.3 Opening, registration, end of session

Measured from 4/4 OEM openings and proven on glass (`DISPLAY-INIT-SPEC.md`,
`BENCH-VERIFIED.md` 2026-08-04):

```
radio  3AF BA 00..                    announce (first, when the bus is quiet)
panel  3CF 61 11 00|01                auth request (any 61 11 xx)
radio  3AF B0 14 11 00 1F 00 00 00    x3, ~31 ms apart
panel  1C1 70 A3..                    the panel opens its own channel (between B0 #1 and #2)
radio  5C1 74 00..                    we ACK it within 0.5 ms
radio  151 70 00..  ;  1F1 70 00..    register both functions, right after B0 #3
panel  551 74 ..    ;  5F1 74 ..      registered
radio  151 03 52 09 00                power on (panel answers 1C1 02 64 0F)
radio  151 02 54 01 ; 151 02 54 03    two closes (OEM boot)
panel  1C1 05 63 32 31 31 37          the panel reports ITS clock, "2117"
radio  151 10 0E 77 ...               first text
radio  1F1 11 2E 21 0B 00 25 ...      first picture (the idle globe)
steady 3AF B9 every 500 ms, 3CF 69 every ~500 ms, independent timers
```

| event | wire | status |
| --- | --- | --- |
| registered | `70` on 151 and 1F1, both ACKed `74` | glass |
| power off / on | `151 03 52 00` / `03 52 09` | glass |
| session voided by the panel | any `3CF 61 11 xx` while registered: re-open from the announce | capture + code |
| session lost by silence | no `69` for the peer timeout | code |
| explicit "unregister" frame | **none known**; the radio just stops, or powers the glass off | – |

Panel → radio frames on `0x1C1` (all ACKed `5C1 74`):

| bytes | when | meaning | status |
| --- | --- | --- | --- |
| `70 A3 ..` | opening | registers the panel's channel | capture + glass |
| `03 89 kh kl` | key press | key code, hold = `kl \| 0xC0` | glass |
| `02 64 0F` | right after `52 09` | unknown status/capability byte `0F` | capture |
| `05 63 "HHMM"` | right after the two closes | the panel's free-running clock, ASCII (values `0024`…`2117` match the capture times) | capture; reading = hypothesis |

---

## 2. The screens (all on `0x151` unless said)

Offsets are into the **reassembled payload** (`[0]` = the command byte, PCI
stripped). Lengths are the declared payload length.

### 2.1 Summary

| # | screen (owner's word) | cmd / mode | len | frames | text capacity on glass | picture beside? | status |
| --- | --- | --- | --- | --- | --- | --- | --- |
| T | «звичайний» text | `77` | 14 (`0x0E`) | 3 | **8** cells, big font, one row | **yes** | glass, capture |
| P | popup | `74` | 6+8…16 | 3 | one row (`VOL 28`), over everything | drawn over it | glass, capture |
| I | info menu | `76`, one message per row | 11 (`0x0B`) each | 2 each | **3 rows × 8**, small font, highlight box on row 0, scroll arrows | **yes** | glass (car 2026-10-25, bench 2026-08-05) |
| M | standard menu (list) | `21 01` | 36 + 27·n (2 rows: 90) | 13 (2 rows) | header 26 (small), rows 20 (big), glyph + scrollbar | no (covers it) | glass |
| F | fullscreen text | `21 05`, 0 buttons | 105 (`0x69`) | 16 | 3 rows × 22 | no (covers it) | glass |
| B | message box, 1–2 buttons | `21 05`, count 1/2 | 105 + 6·n | 16–17 | body 73 B, labels 6 | no | capture; transfer seen, buttons never looked at |
| N | navigation picture | `0x1F1` `21 0B` | 302 | 44 | 48×48 px bitmap (OEM draws its text INTO it) | it IS the picture | glass, capture |
| N2 | nav tick | `25 00 0x 00` | 4 | 1 | ? | ? | capture only |
| N3 | nav "B3" | `B3 52` + 16 B | 18 | 3 | ? | ? | **capture only, never studied** |
| C | clock | `56 "HHMM"` | 5 | 1 | the panel's clock box | – | glass |
| X | close window | `54 03` (and `54 01`) | 2 | 1 | – | – | glass (`54 03`), capture (`54 01`) |
| H | highlight | `29 01 <row> 80 00 00` / `29 05 <btn>` | 7 / 3 | 1 | – | – | glass (list), capture (box) |
| W | power | `52 09` / `52 00` | 3 | 1 | – | – | glass |

Layer rules seen on glass: the **picture is its own layer**: text (T) and the
info rows (I) share the glass with it, a popup (P) draws over both, the menu
and fullscreen cover it and it comes back after them; it can be replaced under
an open popup. Any full-screen-class render replaces the previous one (no close
needed); the popup stays until `54 03`. Owner's observation: text (T) sent
while a popup is open draws both on the popup and under it.

### 2.2 T: text, `77` (and popup `74`, same layout)

```
10 0E | 77 <icon> <bank2> <src> <fmt> <loc> | c0 .. c7
```

| at | field | values | status |
| --- | --- | --- | --- |
| 0 | cmd | `77` text (windowed), `74` popup overlay | capture |
| 1 | icon mask, **inverted** (set bit = icon off) | b0 no-news, b1 news-arrow, b2 no-traffic, b3 traffic-arrow, b4 no-AF/RDS, b5 AF-arrow, b6 no-mode, b7 unknown. `55` = none; OEM `05`/`09` on FM, `15`/`55` on MW/LW/AUX; popup `09` | capture; bit names from the AFFA2 reference |
| 2 | bank2 | `55` in 13/13 OEM frames | capture, meaning unknown |
| 3 | source label | `FF` none, `DF` "MANU", `FD` "PRESET" | capture |
| 4 | format | `60` plain; OEM `31` (FM `"   1056"` shows 105.6), `71` (LW), `60` (MW). AFFA2 builds it as `0x60 \| chan` (chan = the small preset digit) | capture; bit meaning = hypothesis |
| 5 | loc | always `01` from the OEM | capture; see §3.3 |
| 6.. | cells | ASCII. OEM sends exactly 8 (`len 0x0E` = 6 + 8). The panel shows 8. `B0`–`B9` = a blinking digit (the CODE entry screen) | glass |

The owner's "Track¹" (two halves split by a dot, a small digit up at the end)
is the radio-style format: the `fmt` byte picks the dot and the superscript
digit. Which bits do what is not catalogued (the 2026-11 sweep of `fmt`
`0x19..0x3F`/`0x59..0x7F` left no recorded result, §4.3).

### 2.3 I: info rows, `76`

```
10 0B | 76 <fmt> <loc> | c0 .. c7        one message per row
```

OEM settings list: `76 60 41 "AUX  ON "`, `76 60 44 "AF   ON "`, `76 60 48
"SPEED 0 "`, sent back to back. Width 8 at any declared length 9..16 (car,
2026-10-25). The `loc` byte is decoded in §3.3: it is the same field as
AFFA2's `LOCATION(max, idx) | SELECTED`.

### 2.4 M: list menu, `21 01`

```
[0] 21 [1] 01 [2] row tag 7E/7F (2-row) or selected index 00.. (n-row)
[3] glyph index (00-10 blank, 11 book+glass, 19 open book, 26 BT, 30 GPS,
    34 plane, 3D OEM Navigation, 47 OEM Settings; b7 = suppress; 80 = blank)
[4] scrollbar thumb (00 none, 10 top .. 58 bottom)   [5] 00
[6] 80 | item count (82 / 84 / 86)   [7] FF
[8] arrow mask (00 none, 03 both, 0B down only, 07 up only)
[9..34] header, 26 cells small font
[35] first visible item; items from 36, stride 27: 1 tag + 26 text (20 show)
```

Highlight: `07 29 01 7E 80 00 00` / `... 7F ...` (list), `03 29 05 <btn>`
(box). OEM 6-item Navigation menu and 4-item Settings are in the captures.
Status: glass (glyph, thumb, header 26, rows 20).

### 2.5 F / B: fullscreen and message box, `21 05`

```
[0] 21 [1] 05 [2] selected button (FF none) [3] 00 / 01 (see below)
[4] button count 0/1/2  [5] 49  [6..31] 00
[32..] count × 6-byte labels, then the body: rows split by 0D, 73 bytes
declared length = 105 + 6·count
```

Byte `[3]` is `01` in exactly one OEM screen, "The route is / being
calculated" (`navi start`), `00` everywhere else: **unexplained** (a progress
or wait glyph is the obvious guess). Fullscreen rows hold 22 of any glyph
(glass, car).

### 2.6 N: the navigation picture, `0x1F1` `21 0B`

```
11 2E | 21 0B h2 h3 h4..h10 h11 30 30 | 288 bytes bitmap
bitmap: 48×48, 6 bytes/row, MSB first, bit 7 of byte 0 = top-left
```

| header | boot / idle (5 captures) | in guidance (`navi start`, 2 frames) | what we send (lib `kNavHeader`) |
| --- | --- | --- | --- |
| `[2..3]` | `00 25` | `00 00` | `00 25` |
| `[4..10]` | `41 42 43 44 45 46 00` ("ABCDEF") | `00 ×7` | "ABCDEF" |
| `[11]` | `01` | **`12`** | `01` |
| `[12..13]` | `30 30` (48, 48) | `30 30` | `30 30` |

Bytes 4–10 are **not text** (ASCII there draws nothing, bench). `[2..3]`,
`[11]` were never swept one by one.

What the OEM draws in the picture (rendered from the captures):

- idle: a globe (the "no route" state);
- guidance (`navi start`, 19.75 s): a diagonal arrow in the top two thirds and
  the words **`OFF ROAD`** in a 5-px font on the bottom rows (rows 41–45).
  **The OEM puts its own guidance text into the bitmap as pixels.** The
  bottom 7 rows are a free text strip: 8 characters of 5×5 fit across 48 px.

### 2.7 N2 / N3: the two nav frames nobody has decoded

| frame | where | pattern |
| --- | --- | --- |
| `04 25 00 03 00` / `04 25 00 00 00` | `navi start` after the picture; `nav still` (only thing on the bus besides sync); once after a reconnect | alternates every ~820 ms. The library has it as `navTick(phase)` (AffaDisplay, `AFFA_ENABLE_NAV`), "a blink", unconfirmed |
| `10 12 B3 52 00 ×16` | `navi start` 19.174 s: after the fullscreen "route is being calculated", 100 ms **before** the first guidance picture | the only `B3` in the corpus. 18 bytes: `B3 52` + **16 zero bytes**, i.e. an empty 16-byte field |

Neither is in AffaDisplay's command table; `B3` is in no MegaOpen or library
code or doc (`docs/nav-text.md` lists the `25` pair but missed `B3`).

---

## 3. The navigation screen: known, unknown

### 3.1 What the owner's photo shows (memory, 2026-11-02; `docs/nav-text.md`)

A 2008 Mégane II with Carminat Guidage Informé, in guidance: **two rows of
small-font text** on the left (`>LITOMSKA, ULI` = 14 cells, the rest `CA` on
row 2), the clock and outside-temperature boxes kept, and on the right a
vertical distance bar and the turn arrow. The owner never saw this on their own
car (Carminat 5000 has no navigation).

### 3.2 What the captures prove

1. The arrow (and in off-road, its text) is the `0x1F1` picture. The OEM's
   guidance header is `21 0B 00 00 00×7 12 30 30` (byte 11 = `12`), not the
   boot one we send.
2. The OEM sends `B3 52` + 16 bytes right before guidance starts, then the
   `25` pair every 820 ms while it runs.
3. **No capture holds a street name**: the route is never computed (off
   road), so whatever carries the two rows was empty or never sent.
   `B3 52 00×16` is the only frame shaped like an empty text field.

### 3.3 The `loc` byte: one field the two families share (new reading)

The AFFA2 reference builds every text frame with
`loc = LOCATION(max, idx) | SELECTED (0x01) | FULLSCREEN (0x02)`,
`LOCATION(max, idx) = (max & 7) << 5 | (idx & 7) << 2`. Applied to the OEM
Carminat bytes it fits every value seen:

| OEM byte | decoded | where |
| --- | --- | --- |
| `41` | max 2 (3 rows), idx 0, **selected** | info row 1 (the highlighted one) |
| `44` | max 2, idx 1 | info row 2 |
| `48` | max 2, idx 2 | info row 3 |
| `01` | max 0 (1 row), idx 0, selected | every `77` text frame |

So the info list is "a 3-row text, row 0 selected" and the text screen is "a
1-row text". **Untried on AFFA3**: a `77`/`76` with `max = 1` (two rows: `loc`
`21`/`24`), any row without the selected bit (`40`, `20`, `00`), and the
`FULLSCREEN` bit (`03`). On AFFA2, `FULLSCREEN` gave one 19–20 character line
(bench, ⚠️). This is a hypothesis with a good fit, not a measurement.

### 3.4 What is not known

- what carries the two guidance rows: `B3`, the `77` frame with another `loc`
  or length, the picture header's byte 11, or a combination;
- what `25 00 03 00` toggles;
- header bytes `[2..3]`, `[11]` of the picture; `21 05 [3] = 01`;
- `fmt` bit map, icon bit 7, bank2 `55`;
- `54 01` vs `54 03`;
- `1C1 02 64 0F`;
- the distance bar in the photo: inside the 48×48 picture (most likely, as
  `OFF ROAD` is) or a separate element.

### 3.5 Candidates not yet tried, in the order to run them

The firmware reverse (2026-12-12, S and X rows) came after; they run first. The owner's correction (2026-12-12): the screen to find is **a plain text
mode like the radio's own `77`, only taking long text or two rows**, beside
the picture. Not pixels in the bitmap, not a menu. So the `77` variants go
first. Every row is a button on the probe page (`web/js/89-probe.js`, ids
below), sent with the arrow picture already on the glass. Text on glass:
`ROW1ABCD`, `ROW2EFGH`, so a photo shows which part landed where.

| id | probe (payload, PCI added by the page) | why |
| --- | --- | --- |
| **S1** | guidance picture (`[11] = 12`), then `B3 52 3E 00 00×13 "LITOMSKA, ULIC" 00` | **the exact frame from the Carminat firmware** (docs/affa3-reverse.md §6.5, branch research/affa3-reverse): a 15-byte field (`3E 00` = ">" for the current street), the name, NUL; the panel wraps it to row 2 |
| S2 | S1 with the text typed on the page (≤ 14) | the owner's own text |
| S3 / S4 | 15 characters after ">" / no ">" (field zeroed) | the name's width; the flag |
| S5 | `B3 52` alone, no new picture | does it need the picture just before? |
| X1 / X2 | `29 0B 01 01 "250 M" 00 00` / `29 0B 02 07 …` | the picture's caption/number without the bitmap (firmware) |
| X3 | the picture with `[2] = 1`, `[3] = 1`, `[4..8] = "250 M"` | the same caption in the picture header |
| T1 | `77 55 55 FF 60 01 "ROW1ABCD"` | control: today's one row |
| T2 | same, 16 cells (len 22) | does a longer declared text show more? |
| T3 | 8 + `0D` + 8 | the fullscreen's row separator |
| T4 | 8 + `10` + 8 | AFFA2's text frame splits old/new text with `10` |
| T5 | two messages, `loc 21` / `loc 24` | §3.3: 2 rows, row 0 selected |
| T6 | `loc 20` / `loc 24` | 2 rows, nothing selected |
| T7 | `loc 20` / `loc 25` | 2 rows, row 1 selected |
| T8 | 16 cells, `loc 21` | one message, 2-row layout |
| T9 | 16 cells, `loc 03` | selected + FULLSCREEN bit |
| T10 | 16 cells, `loc 02` | FULLSCREEN bit alone |
| T11 | `loc 23` / `loc 26` | 2 rows with the FULLSCREEN bit |
| C7F…C71 | T2 with the command byte `7F 7E 7D 7C 7B 7A 79 78 75 73 72 71` | neighbouring commands (`7F` = AFFA2's text-with-icons). `74` (popup) and `70` (registration) left out |
| B1 | `B3 52` + 16 cells | the OEM's 16-byte field, with text |
| B2 | guidance-header picture, then B1 | the field may need the guidance layout |
| B3 | B1, then T1 | the field first, then the plain text |
| B4 / B5 | `B3 52` + 14 / + 32 cells | the field's width |
| B6 | B2 and the `25` tick every 820 ms until the verdict | the full OEM guidance sequence |
| I1 | `76 60 40/44/48` | the info list with no row selected |
| I2 / I3 | `76` `loc 20/24`, `21/24` | a 2-row info list |
| N1 / N2 | the arrow with the guidance / boot header | does the header change the text area? |

Already tried, no recorded result (§4.3): `77` declared 20/28/36/48 (A1–A4 of
the old nav-text card), `77` on `0x1F1`, the icon/bank2 bit 7, the `fmt`
sweep. The old card's picture rows (E1–E4, F1–F2) sent the 302 bytes
**without** the `11 2E` first-frame PCI, so the panel could not assemble them:
they never tested anything.

Not on the page, later if all of the above is ✗: header `[11]` swept alone,
header `[2..3]`, `21 05` with `[3] = 01`, the `fmt` byte with a photo.

---

## 4. Safe probes: how

### 4.1 Rules for one probe (what the page does)

1. **Session**: «Почати сесію» arms the panel-bus ring and the capture's bus 1
   for 20 min (renewed by every step), holds the glass for the page (the
   media screen does not repaint text until «Завершити»), puts `PROBE ON` and
   the OEM arrow on the glass.
2. **Baseline**: `Pnn RDY` on the glass (the probe number), 1.5 s.
3. **Probe**: its message(s) via `/api/display/raw` (id 151/1F1, the bytes
   with the first frame's PCI, ≤ 320 B; a 503 `QueueFull` is retried 6 times).
4. **Photo**, then the **verdict** (✓ / ~ / ✗ / ⚡ + a note).
5. **Closer**: `Pnn END` on the glass, 1.5 s, then `registered` is read. END
   shows → the panel is alive and took text after the probe. Not shown /
   not registered → «Відновити зв'язок», ⚡.
6. Every step is a log line `[disp] probe Pnn <id> rdy|send|= <verdict>|end
   alive|lost` and a capture marker; the panel's frames (ours `TX>`, its
   `<RX`) are on the page («Обмін зі щитком») and in the capture as bus 1.

Never: frames on `0x3AF`/`0x3CF` by hand; anything on `0x1C1` (the panel's
channel); `52 00` (powers the glass off); payloads over 320 B. The panel bus
is ours: this is not the car's CAN A, CLAUDE.md's listen-only rule does not
apply here, but the probes go only to the two ids we registered.

### 4.2 What it needs

| need | why | where |
| --- | --- | --- |
| a live panel | the only oracle | the car (ignition on, parked; board at `http://192.168.4.1`) — or a bench panel on 12 V with the home board (`http://megaopen.local`) |
| **a camera on the glass** | the ACK says nothing | phone on a holder, video for the whole run (the probe number is on glass at each step); at the bench, the laptop camera (`py` + OpenCV, device 0, BACKLOG's evidence rule) |
| the probe page | the owner does not type hex | Сервіс (developer mode) › «Проби дисплея (AFFA3)», branch `feat/affa3-probe` |
| a guidance capture (best of all) | settles §3.4 in one go | a Carminat navigation radio on a bench with a computed route; or the author of the OEM CSVs (Telegram, Aug 2026) asked for "guidance on a street" |

### 4.3 The previous run (2026-11-12, mo-4580 boot 242, 1.11.0)

The nav-text card ran once in the car. The log holds verdicts only:
`A1 yes, yes, other` (210–213 s), a resync, then `A1/A2/A3 lost`,
`A3/A2/A1 no` (249–254 s), `F1 yes` then `F1 no` 3 s later, and four
`[disp] raw -> QueueFull` around F1 (the 302-byte picture + text did not get
queued). No notes, no photos. **Inconclusive**: verdicts flip within
seconds, and the F rows were partly never sent. A1 (`77` declaring 14 cells)
showed "something" at least once; worth repeating with a photo.

---

## 5. Machine-readable table

For the CAN viewer's AFFA3 frame tab (agent 7b5a5604). Match on the
**reassembled payload** (PCI stripped) of the given `id`; `match` is a byte
prefix, `null` byte = any. `len` is the declared payload length (`null` =
variable). `status` ∈ `glass | capture | code | hypothesis`.

```json
{
  "version": 1,
  "source": "docs/affa3-protocol.md",
  "transport": {
    "single": "0N + N bytes (N<=7)",
    "first": "1L LL + 6 bytes, 12-bit length",
    "consecutive": "2n, n=1..F then wraps to 0",
    "flowControl": "30 01 00 on id|0x400 after every FF/CF",
    "done": "74 on id|0x400",
    "ackOffset": 1024
  },
  "ids": [
    {"id": "0x3AF", "dir": "radio", "name": "sync"},
    {"id": "0x3CF", "dir": "panel", "name": "sync reply"},
    {"id": "0x151", "dir": "radio", "name": "text/screen", "ack": "0x551"},
    {"id": "0x1F1", "dir": "radio", "name": "navigation picture", "ack": "0x5F1"},
    {"id": "0x1C1", "dir": "panel", "name": "panel channel (keys, status)", "ack": "0x5C1"}
  ],
  "messages": [
    {"id": "0x3AF", "match": ["B9"], "name": "alive", "len": 8, "raw": true, "status": "glass"},
    {"id": "0x3AF", "match": ["BA"], "name": "sync request / announce", "len": 8, "raw": true, "status": "glass"},
    {"id": "0x3AF", "match": ["B0", "14", "11", "00", "1F"], "name": "hello (x3)", "len": 8, "raw": true, "status": "glass"},
    {"id": "0x3AF", "match": ["70", "1A", "11"], "name": "hello, MeganeCAN legacy form", "len": 8, "raw": true, "status": "code"},
    {"id": "0x3CF", "match": ["69"], "name": "panel ping", "raw": true, "status": "glass"},
    {"id": "0x3CF", "match": ["61", "11"], "name": "auth request (voids a live session)", "raw": true, "fields": [{"at": 2, "len": 1, "name": "arg (00/01, any value same meaning)"}], "status": "glass"},

    {"id": "*", "match": ["70"], "name": "register function", "len": 1, "raw": true, "status": "glass"},
    {"id": "*ack", "match": ["74"], "name": "done / ACK (does not validate the command)", "raw": true, "status": "glass"},
    {"id": "*ack", "match": ["30", "01", "00"], "name": "flow control, block size 1", "raw": true, "status": "glass"},

    {"id": "0x151", "match": ["52"], "name": "power", "len": 3, "fields": [{"at": 1, "len": 1, "name": "state", "values": {"09": "on", "00": "off"}}], "status": "glass"},
    {"id": "0x151", "match": ["56"], "name": "set clock", "len": 5, "fields": [{"at": 1, "len": 4, "name": "HHMM ascii"}], "status": "glass"},
    {"id": "0x151", "match": ["54"], "name": "close window/popup", "len": 2, "fields": [{"at": 1, "len": 1, "name": "what", "values": {"03": "close popup/fullscreen (glass)", "01": "unknown, OEM boot sends it before 03 (capture)"}}], "status": "glass"},
    {"id": "0x151", "match": ["29", "01"], "name": "highlight list row", "len": 7, "fields": [{"at": 2, "len": 1, "name": "row tag", "values": {"7E": "top", "7F": "bottom"}}], "status": "glass"},
    {"id": "0x151", "match": ["29", "05"], "name": "select message-box button", "len": 3, "fields": [{"at": 2, "len": 1, "name": "button index"}], "status": "capture"},

    {"id": "0x151", "match": ["77"], "name": "text (one row, 8 cells, picture beside)", "len": 14, "fields": [
      {"at": 1, "len": 1, "name": "icon mask, inverted (55 none)"},
      {"at": 2, "len": 1, "name": "bank2 (55)"},
      {"at": 3, "len": 1, "name": "source label", "values": {"FF": "none", "DF": "MANU", "FD": "PRESET"}},
      {"at": 4, "len": 1, "name": "format (60 plain; 31/71 radio style, dot + preset digit)"},
      {"at": 5, "len": 1, "name": "loc = (max<<5)|(idx<<2)|sel(1)|full(2); 01 seen"},
      {"at": 6, "len": 8, "name": "text ascii (B0-B9 = blinking digit)"}
    ], "status": "glass"},
    {"id": "0x151", "match": ["74"], "name": "popup overlay (one row)", "len": null, "fields": [
      {"at": 1, "len": 1, "name": "left icon (09 = volume)"},
      {"at": 2, "len": 1, "name": "bank2 (55)"},
      {"at": 3, "len": 1, "name": "source label"},
      {"at": 4, "len": 1, "name": "format"},
      {"at": 5, "len": 1, "name": "loc (01)"},
      {"at": 6, "len": null, "name": "text ascii, 8..16, space padded"}
    ], "status": "glass"},
    {"id": "0x151", "match": ["76"], "name": "info menu row (3 rows x 8, picture beside)", "len": 11, "fields": [
      {"at": 1, "len": 1, "name": "format (60)"},
      {"at": 2, "len": 1, "name": "loc", "values": {"41": "row 0 of 3, selected", "44": "row 1 of 3", "48": "row 2 of 3"}},
      {"at": 3, "len": 8, "name": "text ascii, space padded"}
    ], "status": "glass"},
    {"id": "0x151", "match": ["21", "01"], "name": "list menu (header + rows, scrollbar, glyph)", "len": null, "fields": [
      {"at": 2, "len": 1, "name": "row tag 7E/7F (2-row) or selected index"},
      {"at": 3, "len": 1, "name": "glyph index (b7 = none)"},
      {"at": 4, "len": 1, "name": "scrollbar thumb (00 none, 10..58)"},
      {"at": 6, "len": 1, "name": "0x80 | item count"},
      {"at": 8, "len": 1, "name": "arrow mask (00/03/07/0B)"},
      {"at": 9, "len": 26, "name": "header ascii (26 show)"},
      {"at": 35, "len": 1, "name": "first visible item"},
      {"at": 36, "len": 27, "name": "item: tag + 26 text (20 show), repeats every 27"}
    ], "status": "glass"},
    {"id": "0x151", "match": ["21", "05"], "name": "fullscreen text / message box", "len": null, "fields": [
      {"at": 2, "len": 1, "name": "selected button (FF none)"},
      {"at": 3, "len": 1, "name": "unknown (01 only on 'route is being calculated')"},
      {"at": 4, "len": 1, "name": "button count 0..2 (len = 105 + 6*n)"},
      {"at": 5, "len": 1, "name": "49"},
      {"at": 32, "len": null, "name": "n x 6-byte labels, then body rows split by 0D (22 cols x 3)"}
    ], "status": "glass"},
    {"id": "0x151", "match": ["25", "00"], "name": "nav tick (alternates every ~820 ms in guidance)", "len": 4, "fields": [{"at": 2, "len": 1, "name": "phase 00/03"}], "status": "capture"},
    {"id": "0x151", "match": ["B3", "52"], "name": "nav unknown, sent once before guidance (16-byte field, empty)", "len": 18, "fields": [{"at": 2, "len": 16, "name": "unknown, all 00 in the capture (candidate: guidance text)"}], "status": "capture"},

    {"id": "0x1F1", "match": ["21", "0B"], "name": "navigation picture 48x48", "len": 302, "fields": [
      {"at": 2, "len": 2, "name": "unknown (00 25 idle, 00 00 guidance)"},
      {"at": 4, "len": 7, "name": "unknown, not text ('ABCDEF\\0' idle, zeros guidance)"},
      {"at": 11, "len": 1, "name": "unknown (01 idle, 12 guidance)"},
      {"at": 12, "len": 2, "name": "width, height (30 30)"},
      {"at": 14, "len": 288, "name": "bitmap, 6 B/row, MSB first"}
    ], "status": "glass"},

    {"id": "0x1C1", "match": ["03", "89"], "name": "key press", "raw": true, "fields": [{"at": 2, "len": 2, "name": "key code (hold: low | C0)"}], "status": "glass"},
    {"id": "0x1C1", "match": ["02", "64"], "name": "panel status after power-on", "raw": true, "fields": [{"at": 2, "len": 1, "name": "0F seen"}], "status": "capture"},
    {"id": "0x1C1", "match": ["05", "63"], "name": "panel clock report", "raw": true, "fields": [{"at": 2, "len": 4, "name": "HHMM ascii (reading = hypothesis)"}], "status": "capture"}
  ]
}
```

Notes for the parser: entries with `"raw": true` match the CAN frame's
bytes as they are (sync, registration, ACK, keys). `"id": "*"` = any
functional id (151/1F1/1C1); `"*ack"` = any `id|0x400`. All others match the
reassembled payload.

---

## 6. The other family, for reference: AFFA2 / UpdateList

Same universal panel, other radio. Sync `0x3DF` (`7A 01` request, `79 00`
alive, one hello `70 1A 11 00 00 00 00 01`), text `0x121` (`76`/`7F`
flavours, `loc` with `LOCATION`/`SELECTED`/`FULLSCREEN`), control `0x1B1`
(`04 52 02 FF FF` on), keys `0x0A9` (ACK `0x4A9`), filler `81`. No clock
command (162 probes). Opening corroborated by Hackaday "Reverse engineering
the Renault Update List display" parts 1–3. Golden vectors: AffaDisplay
`docs/WIRE.md` § `test_updatelist_wire`.
