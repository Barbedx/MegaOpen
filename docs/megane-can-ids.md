# Mégane II CAN — hypothesis table

> **Superseded in part.** `raise-protocol.md` §6 now carries a researched version of
> this table, split into confirmed / probable / not-transferable / refuted, with the
> vehicle each source actually covers. Read that first; this file is kept for the
> extraction convention below and because it is what the firmware's decode table will
> be shaped like.

**Status: unverified hypotheses, not measurements.** These IDs and layouts come from
the Clio III decode published at `x0r.fr/blog/39` (same platform generation) and were
carried into the previous project's decode table without ever being confirmed against
a running car. Treat every row as a candidate to check, not as fact.

Since Step 5 (2026-10-15) these rows ARE compiled in, as `src/vehicle/decode_defaults.inc`,
every one flagged `DF_HYPOTHESIS`; the car task decodes them into `Vehicle::State`, and the
Raise emitter stays off until they are confirmed on the car. A change here means a change
there. The table still exists so that the sniff/diff workflow starts with somewhere to look
instead of 200 unknown IDs.

Extraction convention: `raw = big-endian(numBytes at startByte)`, then
`field = (raw >> shift) & ((1 << bits) - 1)`, then `value = field * mul / div + add`.

| CAN ID | Byte(s) | Signal | Encoding | Confidence |
| --- | --- | --- | --- | --- |
| `0x0C2` | 0-1 | steering angle | `raw - 0x7FFF`, 0.1°/LSB (X84 matrix: offset -3276.7; x0r had 0x8000) | medium |
| `0x181` | 0-1 | engine rpm | `raw / 8` | medium |
| `0x181` | 5 bit0 | brake pedal | 0/1 | low |
| `0x1F9` | 0 bit4 | starter cranking | 0/1 | Racelogic's file; in the captures it rises only at 0 rpm |
| `0x284` | 0-1, 2-3 | front wheels, right then left | the ABS's raw count, about 203 a km/h; big-endian | seen in the car's capture (2026-11-30); the sides by Racelogic's file, not checked in a turn |
| `0x284` | 4-5 | road speed | km/h ×100; equals `0x354` | seen |
| `0x285` | 0-1, 2-3 | rear wheels, right then left | as the front | seen; the sides as above |
| `0x354` | 0-1 | road speed | km/h ×100 | medium |
| `0x551` | 0 | coolant temperature | `raw - 40` °C | medium |
| `0x551` | 3 bits 6-5 | the ECU's MIL («Voyant défaut dépollution», X84 matrix v84.05): 0 off, 1 on, 2 **blinking** (a misfire bad enough for the catalyst), 3 lamp test | `(b >> 5) & 3` | high: matrix + mo-4580 2026-12-16 (lamp test 2 s after each start; blinking 16:25:16 and 16:26:29 with P0300/P0301 stored) |
| `0x551` | 3 bit 2 / bit 1 | «Défaut injection gravité 1» / «gravité 2» (matrix); bit 2 is the stop-frame's flag | bit | high: matrix; bit 2 seen with Check Injection on 2026-12-15 |
| `0x715` | 3 bits 7-6 | the cluster's MIL state («Etat témoin MIL», matrix): same values as 0x551's | `(b >> 6) & 3` | matrix (SIG_MIL's row) |

**Misfires by cylinder (not broadcast).** The S3000's diagnostic read `21 A6`
(only in its `10 C0` session) carries «Détection Misfire cylindre 1..4» in
byte 4, bit offsets 0..3 from the MSB (0x80 = cylinder 1 .. 0x10 = cylinder 4;
DDT S3000_A791; byte 27 offsets 1..4 are the same on LPG). Source: DDT only;
on the car the byte was 0x00 in all 29 reads of 2026-12-16 16:10 (no misfire
then), and the frame's other flags decode sensibly only MSB-first (byte 7
offset 6 «autorisation diag misfire» = AUTORISE, byte 5 offset 6 «Requête
diag misfire» = OUI). No set bit has been recorded yet. **It is a flag, not a
counter**: the app (`diag/poll/MisfireWatch.kt`) counts a flag that rises
between two reads of `21 A6` (every third 250 ms cycle of the engine watch, ~0.75 s;
every cycle, ~0.25 s, for a minute after one; ~0.5 s in the start window), so
misfires faster than that count once and a flag up and down between two reads
is missed: the count is a lower bound.
| `0x5C5` | 0 bit2 | handbrake | 0/1 — x0r said bit3; the X84 matrix says bit2 (settled 2026-10-20) | medium |
| `0x5FD` | 0-2 | odometer | km | medium |
| `0x60D` | 0-2 | status bit field | see below | medium |
| `0x60D` | 4 | **outdoor temperature** | `raw - 40` °C | medium |
| `0x60D` | 6 bit4 | reverse gear | 0/1 | low |
| `0x645` | 1 | **instrument illumination** | 0x00-0xFE, 0xFF = off | medium |

`0x60D` bits, numbered inside the 24-bit big-endian word of bytes 0-2:

| Bit | Signal | Bit | Signal |
| --- | --- | --- | --- |
| 23 | boot | 13 | indicator left |
| 22 | door rear right | 11 | main beam |
| 21 | door rear left | 10 | key on |
| 20 | door front right | 9 | key ACC |
| 19 | door front left | 8 | front fog |
| 18 | position lights | 2 | rear fog |
| 17 | dipped beam | | |
| 14 | indicator right | | |

## Why this matters for the wiring decision

Two of these rows overlap with signals otherwise available as physical wires on the
display connector (ARCHITECTURE.md §7.2):

- **outdoor temperature** — `0x60D` byte 4. If it confirms, the NTC wire is
  unnecessary, which is the recommendation already recorded.
- **illumination** — `0x645` byte 1. If it confirms, the dimmer wire and its RC
  filter are unnecessary too. This is a *maybe*, not a plan: it is the row most
  worth checking early, because it decides whether that input is ever built.

Indicators need a latch when decoded (they arrive as blink pulses, so a naive
decode toggles the head unit's arrow at 1.5 Hz). The previous implementation used a
500 ms re-armed timestamp latch; the same approach applies here.
