# pyren and «Діагностика», point by point (#661)

Compared 2026-12-27 with pyren3 (petrikvs/pyren `ce8f9f4`) and the base in the
APK (Mégane II, X84). Counts are commands summed over every variant of a block in
the base, not over one car. Blocks known to be in the owner's car: the engine
10088 (S3000), the UCH 10019, the roof 10037; its other blocks are not in the logs.

**Open** = in the tab. **Missing** = not written.

## What pyren can do

| pyren | here | state |
| --- | --- | --- |
| Scan, identification, states, parameters, fault codes, clear | `scan.ts`, `ecuViews.ts` | open |
| Actuator tests (`AC`) | `ecuViews.ts` `commandView` | open since rc3, every block |
| Resets (`RZ`), every block | the same | open (the engine since rc4, the rest: part 2) |
| Configuration (`CF`), other writes (`VP`), a list or a typed value | the same, `risk.ts` (warnings) | open, part 2 |
| The VIN (scenario `codevin`, every block that has one) | `vinScenario` | open, part 2 |
| Its other ten `scen_ecri_*` / `scen_lect_*` scenarios (`calinj1`, `counter2`, `fap5`, `generique2`, `initpente`, `paraminj1/2/4`, `sondeO21`, `ssppx91`) | none | missing; of these the base has `calinj1`, `paraminj1`, `sondeO21` |
| `scen_auto_config` | none | missing |
| A scenario it does not support: its parameters and texts (`SHOW`) | none | missing |
| DDT screens | none | missing |
| Before a write: conditions, current values, yes / no | the same, and the old values are kept and read back after (`before.ts`; pyren keeps none) | open |

## A write: kept, read back, compared

`before.ts`. What is read before a write and after it, by the base alone:

1. the values the command itself names;
2. the read with the same identifier (`3B 81` -> `21 81`, `2E xxxx` -> `22 xxxx`),
   when the base has that request;
3. what the base reads the block's other commands of the same write by: the UCH's
   private configurations (`3B A0`) name no value, its other `3B A0` commands
   are read by `21 10`.

After it the page says one of three things: the block gives back what was written;
it gives something else; the base has nothing to compare by (then what changed is
listed). A list value is compared by its name: in 265 of the 276 list commands the
state's texts are the list's. A private configuration has no undo in the base: the
kept values say what to set back by the block's own commands.

A block that answers `7F xx 33` (35, 36, 37) wants a key the base has not: the page
says so and stops. Nothing sends `27`.

The airbag, the VIN and the configuration have a warning each (`risk.ts`), on the
screen and in the confirmation; no command is hidden for it.

## By block

| block (address) | AC | RZ | CF | VP | scenarios |
| --- | --- | --- | --- | --- | --- |
| engine (7A) | 413 | 126 | 0 | 621 | 221 |
| UCH (26) | 174 | 6 | 347 | 32 | 70 |
| ABS / ESP (01) | 126 | 25 | 135 | 99 | 45 |
| cluster (51) | 43 | 7 | 127 | 30 | 10 |
| UPC (27) | 37 | 3 | 33 | 4 | 5 |
| airbag (2C) | 0 | 5 | 140 | 19 | 19 |
| steering (04) | 0 | 5 | 16 | 15 | 10 |
| gearbox (6E) | 4 | 4 | 0 | 8 | 2 |
| climate (29) | 7 | 1 | 2 | 1 | 1 |
| roof (1C) | 11 | 1 | 3 | 1 | 1 |
| tyre pressure (07) | 2 | 1 | 4 | 3 | 3 |

## The engine 10088: reset and learning

| code | request | what | state |
| --- | --- | --- | --- |
| RZ001 | `14 FF 00` | the fault memory | open |
| RZ005 | `11 FF` -> `51 00` | the programmed values; DDT S3000_A791: «Reinit des Apprentissages» | open |

The base has **no command that starts learning** on this block: after `11 FF` the
block learns by itself. What it learned is read before and after: ET051 (the
throttle's limits, `21 A7`), PR096 / PR097 (its high / low stop, `21 A2`), PR112
(the released pedal, `21 A2`), PR090 (the idle, `21 A3`), PR144 (the mixture,
`21 A3`), ET089 (the flywheel's target, `21 A6`). They cannot be written back:
neither the base nor pyren has a request for it.
RZ005 is the whole list, not the throttle alone.

Open since part 2: VP013 / VP008 lock and unlock the injectors (`31 01 00`,
`32 01 00`), VP014 / VP015 (`3B 81`, `3B C1`), VP010 (the VIN). SC001 / SC003 have no request in
the base. SC006 / SC007 (catalyst, oxygen sensors) name commands this block has not.

## What the board 2.0.15 does not let out

By `src/diag/ObdGate.cpp`; the page says it in words (`boardLink.ts`, `reach.ts`),
a test holds its address table equal to the board's.

| what | how much of the base |
| --- | --- |
| the block at 0x747 (navigation, 10380) | one block |
| session `10 80` | one command (10628 VP003) |
| `11 40`, `34`-`37`, `28`, `85`, `3D` | no command of the base |
| K-line blocks | the board has no such transceiver: firmware does not help |

## Parts

1. **Done:** the engine's resets, the values before a write, the base's
   conditions, the unfinished test, this list.
2. **Done:** the other blocks' resets, `CF` and `VP`, the VIN, with their own
   warnings for the airbag, configuration and the VIN.
3. The scenarios pyren supports and the base has; for the others their texts.
4. `scen_auto_config`, DDT screens.
