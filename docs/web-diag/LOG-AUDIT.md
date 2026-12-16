# The logs as data: audit (2026-12-16)

Owner: "the logs need a proper audit too: no needless repeats, and a drive
must be rebuildable offline from the values alone." Measured on mo-4580,
boots 2151–2157 (2.0.1 / 2.0.2) and the 1.23.x folders; the numbers come from
`web/diag/tools/inspect.mjs` and the files themselves.

## What is written today

| file | writer | holds | clock |
| --- | --- | --- | --- |
| `mo-X/boot-N/can-NNNNNN.bin` | board, CAN ring (4 MB, change-only, keyframe 5 s, stats 1 s) | every changed frame of bus A, the head unit's UART (bus 2), markers | uptime ms; the wall clock in each segment's header, whole seconds |
| `mo-X/boot-N/log-NNNNNN.txt` | board, log ring (512 kB) | `<uptime ms> <L> [tag] text` | uptime; one `[time] ... UTC` line when the app connects |
| `mo-X/boot-N/log-end.txt`, `can-end.txt` | Companion | "the board restarted before the app took its ring from segment N on" | none |
| `mo-X/bb/NNNNNN-<why>-bootN.bin` | board, blackbox (`MOBB1`) | the rings around an event | its own |
| `mo-X/journal/<yyyy-MM>/*.json` | Companion | refuel entries | ISO with zone |
| `mo-X/config/*.json`, `device.json` | board / Companion | settings, the car file (the decode rows in use), the app's file | none |
| `mo-X/LATEST.md`, `trips/` | `tools/latest_from_logs.py`, later Companion | pages made from the rings | — |
| `hu-X/<day>/<run>/log-NNN.txt` | Companion | `yyyy-MM-dd HH:mm:ss.SSS+zzzz text` | the tablet's, with zone |
| `hu-X/<day>/<run>/gps-NNN.csv` | Companion (feat/companion-gps, not released) | GPS rows | unix ms |
| 1.x: `mo-X/cap/<session>/*.bin`, `boot-N/NNNN.log`, `flash-NN.log`, `status-NNNN.json`, `coredump.bin` | board over WiFi | the same data in the older layout | header / none |

## Repeats

| # | what | measured | cost |
| --- | --- | --- | --- |
| R1 | Companion's lines are written twice: in its own log and, through the link, as `[app]` lines in the board's log | 88 of 118 distinct app lines of 16.12 are in both; 251 `[app]` lines in boots 2155+2157; the board's copy is cut (no line there is longer than 216 characters) and stamped to the second | 6–12 % of the board's log; the cut copy lost the end of the fault-code list of 16:09:37 (`...THROTTLE UNI`), Companion's own has it whole |
| R2 | the tablet's settings dump (`[app] settings global/...`, `tablet:`, `tablet apps:`, `tablet fingerprint:`) on every connection | 6.3 % of boot 2151's log | none of it changes within a boot |
| R3 | `[hu] R <hex>`: the head unit's UART bytes as text | 5.7–7.6 % of the log | the same bytes are on the CAN ring as bus 2 |
| R4 | `[drive]` every 60 s: speed, rpm, lights, handbrake, odometer, fuel as text | 2.6–4 % | all of them are decoded from the ring; only gear and ratio are new |
| R5 | `[diag] engine a -> b (0x551 b5=..)` | a few lines a drive | the ring has 0x551 itself; the page reads the state from the frame |
| R6 | two frame counters for one bus: `[car] fps/frames` and `[can2] fps/frames`, and `[hb] canrx` | 3 lines per 10 s | one number three times |
| R7 | `[task]` stack and busy line every 10 s | 11–12 % of the log, the largest tag | useful only when something is wrong |
| R8 | `[gear] steady ratios seen ...` every 10 s, the same text for minutes | 2.7–3.2 % | a table that changes a few times a drive |
| R9 | the journal's only entry is a 5 L "refuel" (50 → 55 L, parked 23 s), marked `"noise": true` | 1 of 1 entries | the ±5 L slosh written as an event (the rule is fixed in f75a3897, not released) |
| R10 | `LATEST.md`, `trips/*`: 5 commits a run | derived | fine as pages; nothing should read them as data |

Not repeats (checked): the ring's segments are sent once (0 repeated `seq` in
3 boots, 163 segments); 1.x `flash-NN.log` and `NNNN.log` share no line
(boot 366: 70 and 1065 distinct lines, 0 common); exact repeated lines in a
boot's log: 0–2.

## What is missing to rebuild a drive offline

| # | gap | evidence | effect on the page |
| --- | --- | --- | --- |
| M1 | **the end of a drive is lost.** The ring is taken by the app over USB; what the app had not taken when the board restarted is gone | `can-end.txt` / `log-end.txt` in boots 2151 and 2155: "not received from segment 227 / 77 on". The board itself ran on for 200–950 s after the last moving sample of three drives, so it was the taking that stopped, not the recording; which side stopped first (the tablet asleep, the link down) the logs do not say | the last minutes of those boots are not in the repository |
| M2 | the wall clock is whole seconds and comes from the app | header `wallSec` is u32 s: the offsets of one boot's segments spread 726–993 ms; the first clock at 19–23 s of uptime, only once the app connected; a boot the app never reaches would have none (none among the 14 units read) | ±1 s between the CAN, the app's log and GPS; a boot with no app could not be placed in time at all |
| M3 | the decode table of the moment is not in the log | the ring names a build (`784b7693@...`), not the table; `config/car.json` is the newest file, not the one of that boot | an old ring is decoded with today's rows; the owner's own rows and formulas are not applied |
| M4 | derived values exist only inside the board: gear, consumption, range, the 15 formulas, alerts | not table rows, not on the ring; gear only as `[drive]` text once a minute | not chartable (gear: one point a minute) |
| M5 | what the diagnostics read (live `21 xx` values, fault codes, misfire counters) is text for a person | `poll: blk_engine codes 5: ...`, cut in the board's copy; the replies themselves are on the ring as raw 0x7E8 / 0x764 / 0x765 frames (2268 / 11270 / 2306 in four boots) | values the ECU gave are not series |
| M6 | no drive marker: ignition on, engine start, stop, key out | inferred from rpm and speed; `key_on`, `key_acc`, `starter` are hypothesis rows | the bounds are a rule, not a record |
| M7 | units, decimals and names are in the firmware's source only | `Signals.cpp`, the app's words | the page needs a generated copy (`signals.json`) |
| M8 | the ring's own losses are counters in a text line | `[rings] can 0..39 lost=0/0` | a hole in the data is not marked on the time axis |
| M9 | the board's counters are free text | `key=value` pairs, units stuck to the number, some `a/b` | the page parses 130 of them by pattern; a renamed word breaks a series silently |
| M10 | 26 of the 46 CAN ids on the ring have no row | Data tab | shown only as raw bytes |

## A clean format (proposal)

One rule: **a value is written once, by whoever measured it, with its clock;
a person's text and a machine's data do not share a line.**

1. **The ring is the only store of what the bus said.** Drop R3, R4's values,
   R5, two of R6's three counters from the log. Nothing new to write.
2. **A drive record in the ring**: marker records the board writes itself:
   `ign on`, `engine start`, `engine stop`, `ign off`, `clock set <unix ms>`.
   The format already has MARKER records; the page already shows them.
3. **The clock**: the header's wall clock in milliseconds (a new header field,
   `MOCAP3` or a spare field), and a `clock` marker whenever it is set or
   corrected. For a boot with no app: the head unit already tells the board its time over
   the UART (`[hu] clock from head unit: HH:MM`, no date); whether a date can
   be had with no app is an open question for the architect.
4. **The table with the data**: a `table` record at the start of each boot's
   ring: the hash of the decode rows in use; the rows themselves once per hash
   as `config/tables/<hash>.json` (the car file already has this content).
   The page decodes a ring with the rows of its own day.
5. **Derived values as records**: a virtual bus (the format has 2 bits of bus:
   0 the car, 1 the panel, 2 the head unit's UART; 3 if it is free) for the
   board's own values: gear, consumption, range,
   formulas, alerts, one frame per group, change-only like the rest. They
   become ordinary series.
6. **Diagnostic answers as data**: nothing to add on the board (requests and
   replies are on the ring). Companion stops printing them as text beyond one
   line per read; the page reassembles ISO-TP and names the fields from the
   DDT subset (site backlog W8).
7. **The log is for people and for faults**: `<uptime ms> <L> [tag] text`
   stays. Counters move to one structured line per period,
   `[stat] k=v k=v ...` with fixed keys and no units in the value; `[task]`
   only when a stack or a busy time crosses its limit (R7), `[gear]` only when
   the table changes (R8).
8. **Companion's lines live in Companion's log only** (R1, R2). The board keeps
   what it itself needs after a crash: the one `[app]` line naming the app and
   the run (`hu-XXXXXX/run-...`), so the two logs are joined by name.
9. **The end of the drive** (M1): what the app has not taken when the engine
   stops is kept across the restart (the board has minutes; the blackbox
   already keeps rings in its slots) and taken at the next start. First find
   out which side stops the taking (F1).
10. **Losses as records**: a GAP record already exists; write one whenever a
    segment is dropped, so the page greys the hole (M8).

Old logs stay readable: the page reads 1.x and 2.0 as they are, and each
change above adds records or drops text; none changes a record that exists.

## Changes by owner

Firmware and Companion items are in `docs/web-diag/BACKLOG.md` (F1–F9,
C1–C5) for the architect; each goes into a release on its own. The page's
side is W-items there.
