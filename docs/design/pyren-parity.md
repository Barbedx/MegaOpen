# pyren and «Діагностика», point by point (#661)

Compared 2026-12-27 with pyren3 (petrikvs/pyren `ce8f9f4`) and the base in the
APK (Mégane II, X84). Counts are commands summed over every variant of a block in
the base, not over one car. The owner's car, by the tab's scans in the logs (2026-12-16, 2026-12-22): the engine
10088 (S3000), the UCH 10058 (`S_0450_4C`; its DDT file is `UCH_84_J84_05_00`), the UPC 10014, the ABS 10073, the
airbag 10032. The roof answers at 0x74B (10037 is the base's only one).

## What the release changes in a block

**The safe only (the owner, 2026-12-27):** faults cleared, the engine's learned values reset (`11 FF`), the
actuators' tests (`AC`; the airbag has none), the engine's OBD tests (SC006, SC007). A clear is exactly `14 FF 00`, at 0x740 also
`14 40 00`, at 0x752 also `14 FF FF FF`: every clear of the base; its other `14` (0x7E1: `14 00 02`, `14 00 03`, `14 FF 01`...) wipe
what a gearbox has learned. Not tests though `AC`: AC255 / AC256 (the compressor forbidden / allowed), AC099 / AC100 (the electrical
consumers held off). Reading is whole. Everything else that changes a block is written but
**off**: configuration, the VIN, the injectors' codes, cards, the other scenarios, DDT's writes, resets and outputs. Below,
«open» about a write or a scenario means that its code is there. Four doors, each by itself:

1. the page does not list the command; a DDT button is greyed with the reason;
2. `EcuSession.execCommand` and the DDT `send` refuse it;
3. the link refuses by the bytes (`src/diag/release.ts`);
4. the app refuses by the bytes, whatever the page asks (`RenScanHost.changeAllowed`, code `write_off`).

A test's request goes only byte for byte as the base has it (`tests.ts`, `RenScanTests.kt`, written by
`npm run tests:list`): by `30`, `31` and `32` blocks are configured too (the cluster's language, the steering's
angle, the engine's memory). `tests/release.test.ts` walks five blocks and presses every button. What turning
the writes on takes: `docs/BACKLOG.md`, «The writes of «Діагностика»».

**Open** = in the tab. **Missing** = not written.

## What pyren can do

| pyren | here | state |
| --- | --- | --- |
| Scan, identification, states, parameters, fault codes, clear | `scan.ts`, `ecuViews.ts` | open |
| Actuator tests (`AC`) | `ecuViews.ts` `commandView` | open since rc3, every block |
| Resets (`RZ`), every block | the same | open (the engine since rc4, the rest: part 2) |
| Configuration (`CF`), other writes (`VP`), a list or a typed value | the same, `risk.ts` (warnings) | open, part 2 |
| The VIN (scenario `codevin`, every block that has one) | `vinScenario` | open, part 2 |
| Its scripts `calinj1`, `paraminj1`, `sondeO21` | `scenario.ts`, `scenarioViews.ts` | open, part 3 |
| Its scripts `counter2`, `fap5`, `generique2`, `initpente`, `paraminj2`, `paraminj4`, `ssppx91` | none | no block of the X84 base has them |
| A scenario it does not support: its parameters and texts (`SHOW`) | the same, with live values and its commands to open one by one | open, part 3 |
| `scen_auto_config` | none | nothing to run: see «Automatic configuration» |
| DDT screens, a screen of one request, the file by the block's identification | `ddt.ts`, `ddtViews.ts`, `tools/gen_ddt_screens.py` | open, part 4 |
| DDT: CSV log, macros, dumps compared and rolled back, custom screens | none | missing; a write's old values go back by one button |
| Before a write: conditions, current values, yes / no | the same, and the old values are kept and read back after (`before.ts`; pyren keeps none) | open |

## A write: kept, read back, compared

`before.ts`. What is read before a write and after it, by the base alone:

1. the values the command itself names;
2. the read with the same identifier (`3B 81` -> `21 81`, `2E xxxx` -> `22 xxxx`),
   when the base has that request;
3. what the base reads the block's other commands of the same write by: the UCH's
   private configurations (`3B A0`) name no value, its other `3B A0` commands
   are read by `21 10`.

**All of it, or no write** (2.1.0-rc9): one of these reads without an answer stops the write and is named on the screen.
A block that was silent when asked who it is (`21 80`) is not written either: its copy would not be found again.

After it the page says one of three things: the block gives back what was written;
it gives something else; the base has nothing to compare by (then what changed is
listed). It is read back after every write that was not plainly refused: no answer, `7F xx 78` or a lost link is
«Невідомо, чи записано», with what the block has now, never «Не виконано». A command stops at its first write not taken; the
page says how many went and names those that did not. A list value is compared by its name: in 265 of the 276 list commands the
state's texts are the list's. «Повернути, як було» is there where the way back is one: a record as long as its write goes
back whole, a list goes back to the value the block had. A private configuration has no undo in the base: the page says so,
and the kept values say what to set back by the block's own commands.

**One operation, one block** (`modify`, `boardLink.ts`; `hold`, `core.ts`). A write is bound to the block and session it
began with: its requests have that address whatever is opened after, another block is not opened or asked until it ends, a
second write is refused. The screen stays till the result is on it. «Back» stops it: the request on its way ends, no other
write goes, what was started by an actuator test gets its own stop (`30 xx 11`), and the block is read back. «Back» over
the question is «no».

A block that answers `7F xx 33` (35, 36, 37) wants a key the base has not: the page
says so and stops. Nothing sends `27`.

The airbag, the VIN and the configuration have a warning each (`risk.ts`), on the
screen and in the confirmation; no command is hidden for it.

## A write carries only what was read or given

DDT and pyren fill a write's missing values from the base. Here (`fillWrite`, `keepRest`):

- **DDT.** Every value the write replaces is read just before it. What the person did not change goes as the
  block has it now, on the screen or not; so do the bits DDT does not name, when the record `21 xx` is
  laid out as the write. A value not read: no write, and the reason stands beside the button.
- 265 of the 958 writes of the 68 files are off, with the reason beside the button: some value or the record is not read by
  the file (221), DDT names no bits after the first value and the block's record does not give them (26), «Code APV» (10), an
  order without data whose effect cannot be read (7 as `3B 92` «RAZ EEPROM» of the UCH: nothing would say what it erased); a VIN without a
  field (it would be zeros).
- **The VIN**: 17 signs without I, O, Q, and its check bytes counted anew (`vinWithCrc`) whether DDT has a field for them or
  not; they are shown in the question. The way back puts the old record bit for bit.
- A reset (`11 xx`) by a DDT screen says before it goes that there is no way back and no copy.
- The UCH's lists («Ecriture d'un bit»: which one, then its value) are read by the value picked; «on» goes as `FF`,
  as the diagnostic base has it.
- **The base's commands.** A write as long as the block's record changes only the command's own bits, the rest is the block's:
  the roof's `CF001`-`CF003` have `FF FF` of the base for its two other settings. A record the block did not
  give: no write. Writes the base holds without values are off (they would put zeros): 10014 `VP002`, `VP031`-`034`, `036`,
  `049`, `059` of the diesels, 10291 `CF009`.
- **Off, with the reason beside the button** (counts over every block of the base; `closed`, `typedSize` in `before.ts`):
  86 commands in 16 blocks whose record the base cannot read (the UCH 10019: `CF002`, `CF003`, `CF005`-`CF007`, `VP003`,
  `VP006`, `VP010`); 100 in 26 blocks whose typed value has a length neither the base nor the block tells (the diesels'
  `3B AD 01`-`04`, `FF`, the UCH's `CF084`); the 81 without values above. A typed value is as long as the block's record
  (a text too: no padding); `3B 81` takes a VIN only.

**What is kept** (`kept.ts`): by the car, the address, the block's own identification (`21 80`, else `22 F1 8C`), the file or command and the
screen. The first copy stays: a second write and «Повернути, як було» do not replace it, «Забути» does. The block's
identification is not its serial number: two blocks of one part number in one car record are not told apart. A car
scanned anew is a new record: what was kept stays with the old one, in the list of cars.
They lie in the app's `kept.json`, synced to the disk (its folder too) before the write goes. The demo has its own, in memory. **One door** (`WriteGate`, `link.ts`):
the link sends a changing request only inside `modify(copy, …)`, which saves the copy first; not saved, nothing goes
and the reason stays on the screen. Every path uses it (commands and configuration, the VIN, the injectors' codes, a
repair, the DDT screens, both ways back), and one that forgets is refused by the link (`tests/writes.test.ts` presses
each on its own screen). What replaces nothing says so (`none`), on the screen too: clearing faults, an actuator test, a reset by DDT. Not in WebView's storage:
after a power cut it was seen (emulator, 2026-12-27) to start empty every time, and the next copy would have been of
changed values.

## The scenarios

A scenario's data is an XML of codes and text numbers; the order of its steps is in
CLIP's program, not in the base. pyren has a script for some, and so do we:

- **`sondeO21`** (the OBD test of the catalyst and of the oxygen sensors; 10016,
  10104): the conditions as the block says them, the start (`31 08 00 0x`), then
  the phase and the result until it is done. The owner's 10088 names AC022 / AC023, which pyren's base
  of this block lacks; its DDT file has them (`S3000_A791_Can_1_X84`, «SRBLID OBDSAV» `31 08 00 02` / `03`), the same bytes as in 10016:
  added by `src/db/ddtCommands.ts` (rc11). AC022 / AC023 are not listed by themselves in any engine (rc12): the engine
  runs in them, and only the scenario says so. Not yet run on the real block.
- **`calinj1`** (the diesels' injector codes): four codes, their length and characters
  by the scenario, one write, each read back and compared.
- **`paraminj1`** (the diesels, after a repair): the buttons this version of the block
  has; the record is read, only the button's cells change, the confirmation shows
  old -> new, the old record is kept and one button writes it back. Where the base's
  cells do not make a whole record (10580 / 10581, buttons 4-6) nothing is written;
  pyren would send a record with a hole.

The rest: the texts, the live values and the commands the scenario names, each opening
the ordinary command screen; the codes the block has not are listed. 42 scenarios of CLIP's own
engine (`scenEngine`) have no data in the base: the page says so with the name.

## Automatic configuration

pyren offers it for a block whose commands name `scen_auto_config`. No block of the X84
base does. The script needs CLIP's equipment list by VIN (`BVMEXTRACTION`), which pyren
does not ship, and it only writes command files. Nothing to port without that data; the
car's page says so.

## DDT screens

`tools/gen_ddt_screens.py` packs the 68 CAN files of `tools/ddt_files.txt` with their
layouts from `../ddt-db/ecu.zip` into `assets/renscan/ddt.rsdb` (1213 screens). The 7
K-line files are left out.

- **The file** is the nearest by `21 80` (pyren's weights: diagversion and supplier 0.35 each, soft
  and version 0.15). Not exact: a warning on every screen and before every write.
  Another file can be picked by hand.
- **The screen** is a list in reading order, not DDT's sheet. Live: only reads with nothing
  to fill in and not marked «by hand». On opening pyren sends a screen's
  requests; here only its reads and the sessions the board allows (`30 18 01`, `30 68 01`,
  `23 ...` are named, not sent).
- **A write** (`3B`, `2E`): see «A write carries only what was read or given».
- **Not sent, and said on the button**: factory sessions `10 86`, `10 FA`, `10 FB`, `10 FD`,
  `10 85`, `10 89`, `10 C4`, services `3D`, `28`, `85`, `29` (the board 2.0.15), and the UCH's requests
  that carry «Code APV» (it would land in the CAN log and the cloud; the rule of `KeySecrets.kt`).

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
the base. SC006 / SC007 (catalyst, oxygen sensors) start by the DDT file's requests.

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
3. **Done:** the scenarios pyren supports and the base has; for the others their texts,
   values and commands.
4. **Done:** DDT screens; `scen_auto_config` has nothing to run.

Checked by tests and against `tools/fake_board.py` in the emulator; on a real block none of it yet.
