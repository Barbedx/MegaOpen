# RenScan in Companion: the «Діагностика» tab

**The page's source is in this repo: `android/renscan/`** (2026-12-16, the
owner: "it is a separate app, it does not belong to the project"). It was
written in `../pyren-web` (branch `feat/companion`, 886e436) on top of the
phone app RenScan and moved here whole; that repo is no longer needed to build
or change the tab. Where the text below says "pyren-web", read
`android/renscan`. How it is built: §2.3.

**2026-12-22 (#441, #443, #444, #445; the owner's form #416): two pages in
Сервіс, the tab cut down to what Companion uses.** What is true now, where the
text below differs:

- «Сервіс › Параметри DDT» is gone (`DiagnosticsPage.kt`, `DdtClient`, the
  `21 80` file pick of `DdtIdent`, `DdtDecode.dtcs`, `ObdReq`'s requests). The
  DDT subset stays as the poller's data (the engine's, the climate's and the
  UCH's reads, the engine's code names), with nothing on a screen.
- «Читати постійно» replaces its «Взяти в спостереження»: a tap on a value of
  the tab (a parameter or a state) offers it. The page describes the value
  (`src/diag/watch.ts`: the request, the first bit, the width, the scale as
  whole numbers, a state's texts), the app checks it and keeps it
  (`MODiag.watch`, `ddt/WatchRow.from`, `ddt-watch.json`, 6 values), the
  poller reads it (`DdtWatchClient`). Only a value of one mnemonic with a
  straight-line formula read by a plain `21 xx` / `22 xx xx` fits; the page
  says why another does not. The app refuses any request that is not `21` or
  `22`. On the shipped base 4233 of 8070 parameters and states fit (the
  S3000: 134 of 178).
- «Сервіс › Фонове читання» is «Моніторинг» renamed and completed: each
  source's switch and pace, its identities' switch (`Settings.ids`; Settings ›
  «Опитування блоків» is gone, form #535), and the values read constantly with
  their pace and «Не читати».
- The bridge is contract 2 (`watch`, `unwatch`, `watched`).
- Contract 3 (`fix/hidden-codes`): `codes(tx, resp)` gives, for each code of a
  block's reply, DDT's name, the status in words and a note (2502 with the
  engine stopped, the UPC's 920F; `diag/FaultWords.kt`); `codesRequest(tx)` the
  request for the codes of a block whose file has none (the UCH). The page
  shows every code the block gave, in its base or not
  (`src/diag/session.ts`, `readFaults`).
- Contract 7: `lockSigns(id)`, the steering lock's eight signs for the UCH's
  faults page (`diag/LockSigns.kt`). The reply they come in (`21 AA`) holds a key
  secret: the app cuts the signs out in `MoDiagPort`, the page gets only them.
- `android/renscan` is the tab only: the ELM link and its ISO-TP, the BLE /
  TCP / Web Serial transports with the Capacitor packages, the terminal, the
  adapter settings, the log upload and the stored copy of the base are
  removed (the phone app stays in `../pyren-web`). The page stops with a
  line of text when it is opened without `window.MODiag`; `npm run dev` has
  a stand-in bridge (`src/dev.ts`, not in the build). The bundle is 75 kB
  (was 110 kB and two Capacitor chunks). Left on purpose: K-line in the scan
  and in `car.json` (pyren's model of the car; the board skips those blocks),
  the commands' code behind `RenScanHost.COMMANDS`, the demo mode.

Status: 2026-12-15. Design accepted (form #382); stages 0-4 are written (this
branch on rc/2.0.2, and `feat/companion` in `../pyren-web`), unit-tested,
built as CI does and run in the emulator with no board; never run against a
car's ECUs (§6): the bench has one board, so "MegaOpen + BenchSim" cannot be
set up there, and the first real check is the car.

**The owner's answers (form #382), which override the text below where they
differ:**

1. The tab may open a session in any block, the engine included, no limits.
2. Texts: English (default), Russian and Ukrainian, as files a person can
   edit; the language is switched on the screen itself, at once.
3. The tab takes the place of «Сервіс › Діагностика» (no fifth section).
4. One scan after install is fine. What a session reads from a block
   (identification, faults) is kept in `car.json`, not lost.
5. The Mégane II base goes into this public repo, beside the DDT subset. No
   private assets repo; split it off only if compliance ever asks.
6. **The actuator tests are in the tab since 2.1.0-rc3** (the owner, 2026-12-27:
   pyren's `AC` commands that drive an output or a
   routine; armed and standing), **the engine's resets since rc4** (`RZ` of the
   block at 7E0: the fault memory `14 FF 00`, what it learned `11 FF`). The owner
   wanted all of pyren there (#661), then **the safe only** (2026-12-27): those
   two and the clearing of faults. The writes are in the code but off, on the
   page and in the app: [`pyren-parity.md`](pyren-parity.md). What follows is
   the history of 2.0.2.
   **For 2.0.2 the tab reads, and clears faults; nothing else** (the owner,
   2026-12-15 late). Commands (actuator tests, resets of adaptations,
   configuration, the VIN write) are not in the tab at all: no menu item, no
   button. Their code stays in RenScan; one switch brings them back
   (`RenScanHost.COMMANDS` in the app; the page asks it, `MODiag.commands`). «Стерти несправності»
   stays, after «Дозволити», standing.

The owner's decision: RenScan (`../pyren-web`, pyren rewritten in TypeScript,
with its database) goes into Companion as the tab «Діагностика», and pyren's
database becomes the source of the block poll and the fault codes in Companion
itself.

## 0. In one page

- **How**: RenScan runs unchanged in a WebView inside Companion, from the APK's
  assets. It does not speak ELM there: a new `DiagLink` in RenScan hands a
  whole request ("to 0x745: 21 14") to Companion over a JS bridge, Companion
  sends it as `DIAG_REQ` (decision 9: ISO-TP on the board). No socket, no
  second ISO-TP, no adapter switch.
- **One model**: RenScan's TypeScript is the only code that reads pyren's
  database. A scan in the tab writes `car.json` (this car's blocks, their
  requests, their fault texts). The Kotlin poller reads only `car.json`.
  `Blocks.ALL`, `DdtIdent` and the DDT fault names go.
- **One tester at a time, and the poller steps aside per ECU**: a new
  `DiagArbiter` in the app in front of `MoDiagPort`.
- **Data**: a Mégane II subset of the database, about 3 MB, from the private
  assets repo (it is Renault's data; MegaOpen is public).
- **Work**: 6 stages, about 48 hours, each checked on the bench before the
  next; the car last.

## 1. What is there today (checked in the code)

| thing | fact | where |
| --- | --- | --- |
| RenScan core | `src/db`, `src/diag`, `src/elm` import no Capacitor; run headless in vitest | `pyren-web/src` |
| RenScan's link | `DiagLink` interface; `ElmLink` (ELM, `ATCAF0`, own ISO-TP) and `BoardLink` (whole requests over the board's HTTP `/api/obd/req`) | `src/diag/link.ts`, `boardLink.ts` |
| `BoardLink` | dead in 2.0: the route `/api/obd/req` is gone from the board | `megaopen-2.0.md` §14 note F2 |
| RenScan UI | plain DOM, 1350 lines, dark, strings in Ukrainian, built bundle 130 kB | `src/app` |
| database | one pack `renscan.rsdb`, 57.5 MB, random access, gzip per entry, 24 languages, no Ukrainian | `src/db/pack.ts` |
| Mégane II in it | 95 candidate ECUs (86 CAN 500k, 1 other CAN, 8 K-line), 1.98 MB gzipped + ~0.8 MB a language | measured on the pack |
| Companion's port | `MoDiagPort.request(DiagReq): DiagReply`, one mutex, no priority | `diag/DiagPort.kt` |
| Companion's poller | `PollScheduler` + clients; the block list is the constant `Blocks.ALL` (11 ids); a block gives only a code count | `diag/poll/` |
| fault names today | DDT's `17 FF 00` enum (`DdtDecode.dtcs`), French, numbers without the letter (`0300`) | `ddt/`, BACKLOG «Fault codes shows 0300» |
| the ELM port | `ElmPipe`, 127.0.0.1:35000, one client, a byte pipe; **the poller is not paused while a client is on** | `diag/ElmPipe.kt` |
| the board | one request in flight for the app, DIAG and ELM together; the firewall and "armed + standing" are the board's | `mo-protocol-2.0.md` §10-11 |
| a WebView in the app | exists: the board's page, assets served by `shouldInterceptRequest`, POSTs through `addJavascriptInterface("MOLink")` | `ui/BoardScreen.kt` |
| «Діагностика» today | a page under «Сервіс», DDT reads, fault codes, watch rows, 282 lines | `ui/service/pages/DiagnosticsPage.kt` |

Agent #419 (`fix/companion-block-poll`, uncommitted) is repairing the poll's
behaviour on the wire: 8-byte padding in the board's ISO-TP, a `10 C0` session
after `7F xx 80`, the engine's codes as a block. That work stays. This plan
replaces only where the poll's data comes from (§3), after #419 is merged.

## 2. How RenScan gets in

| | A. WebView + request bridge | B. WebView + ELM on 35000 | C. Native rewrite |
| --- | --- | --- | --- |
| what | RenScan's bundle in assets; new `CompanionLink implements DiagLink` calls `window.MODiag`; Companion sends `DIAG_REQ` | RenScan's `ElmLink` through a socket shim to `ElmPipe` | port `db`, `diag` and the UI to Kotlin/Compose |
| new code | ~150 lines TS, ~250 lines Kotlin | ~100 lines (a WebSocket shim; a WebView has no raw TCP) | ~4000 lines, plus the tests again |
| ISO-TP | the board's, as decision 9 says | two: RenScan's on top of ElmEngine's raw mode; flow control crosses USB and the WebView | the board's |
| the ELM slot | free for Car Scanner | taken: Car Scanner gets `BUS BUSY`; needs the adapter on | free |
| arbitration | the app sees every request and its ECU | the app sees bytes | the app sees every request |
| RenScan updates | new bundle, nothing else | same | every fix written twice |
| look | a web page inside a Compose app; themed by tokens (§5) | same | native |

**Recommendation: A.** It is the path `BoardLink` already took (whole requests,
the board does the wire), with HTTP polling replaced by one bridge call. B
keeps a second ISO-TP alive for no gain. C doubles a working product; a native
look is not worth two codebases.

### 2.1 The bridge

`window.MODiag`, five calls, strings only (as `MOLink` in `BoardScreen.kt`):

| call | does |
| --- | --- |
| `request(id, tx, hex, timeoutMs)` | queues a `DiagReq` at the arbiter as the tool; the reply comes back as `__moDiag(id, json)`: `ok` + hex, `negative` + nrc, `timeout`, `refused` + `obd_*` name, `lost` |
| `status()` | link up, who holds the bus, speed, standing, armed and seconds left |
| `arm()` | asks the board to arm the modify tier (today's setting, 10 min); the board still checks standing itself |
| `saveCar(json)` | the scan's result, written to `filesDir/car.json` (§3) |
| `log(line)` | into Companion's own log; RenScan's GitHub upload is off in this build |

The WebView loads one fixed local origin, serves only the bundle and the
database from assets, and refuses every other URL. No network.

### 2.2 Changes in pyren-web

As built:

- `BoardLink` stays (retries on NRC 21/23, `78`, the 4 s session re-open,
  `1140` never sent, K-line and 29-bit refused) on a small `BoardPort`
  interface instead of HTTP; `src/transport/companionBridge.ts` is that port
  over `MODiag`. `boardHttp.ts` and the dead `/api/obd/req` path are gone.
- Texts: a pack with no `lang/` entries takes them from `lang/<L>.json`
  beside the page (`lang/index.json` lists them). A button in the header
  steps through the languages, and every screen changes at once, the ones
  under the screen on show too: titles, menu labels and a read fault's texts
  are read when a screen is drawn, and the open block's definition is updated
  in place (pyren-web src/db/graft.ts), so whatever part of it a screen holds is new.
- The saved cars go through `carStore`: the browser's storage, or the host's
  file. A scanned block keeps its identification answers; a fault read keeps
  the list and the time.
- `tools/subset.ts <pack> TCOM_086 <out> GB,RU`: one model's pack and its
  texts as files (§3.3).
- The Capacitor iPhone build stays as it is (in `../pyren-web`; `android/renscan` has none since 2026-12-22).

### 2.3 How the bundle reaches the APK

The page's source is `android/renscan/` (TypeScript, Vite; its tests in
`tests/`). What the APK packs is its build, kept in the repo beside the base
and the texts: `android/app/src/main/assets/renscan/` (`index.html`,
`assets/`; `renscan.rsdb` and `lang/` are data). Gradle needs no Node: it
packs what is there. After a change of the source:

```
cd android/renscan
npm ci                 # once
npm test
npm run assets         # tsc, vite build, the build copied into the app's assets
```

`npm run assets -- --check` only compares (exit 1 when the page in the app's
assets is not this source's build); CI runs the tests and that check (`ci.yml`
job `diag-page`), so a source change without its build does not pass.

**To do after the branch is pushed** (a push needs the owner's word): the
compare step of `diag-page` runs with `continue-on-error` because a build on
Linux has not been seen. After its first green run on GitHub, remove that line
from `ci.yml`; if the run shows a difference instead, the cause is to be
found before the line goes. Both the source and the kept build are LF by name
in `.gitattributes` (the base, `*.rsdb`, is binary).

The move was checked on 2026-12-16, twice. The page released in 2.0.2 and a
build of `android/renscan` after `npm ci` hold **the same code, under other
file names**: Vite puts a hash into each chunk's name, and with the three
names made equal every file is the same text (`index.html` also loses the 19
carriage returns a Windows working copy had put into the released one). The
names differ because 2.0.2's page was built with packages reached through a
directory link into another checkout, and the hash followed that path. Built
with its own `node_modules`, the page comes out byte for byte the same in two
different directories and from a clean checkout; that build is the one kept
in the app's assets now (`index-BKYUj0Ka.js`, `web-B-bwaSGQ.js`,
`web-smkjtJa4.js`, `index-RdxZaYTH.css`).

A new base (rare): `node tools/convert.ts <unpacked pyrendata> full.rsdb`,
then `node tools/subset.ts full.rsdb TCOM_086 <tmp> GB,RU`, and copy
`<tmp>/x84.rsdb` to `renscan.rsdb` and `<tmp>/lang/*.json` to `lang/`
(`UK.json` is translated by hand or machine from those).

One bundle for the iPhone build and for Companion: the page finds
`window.MODiag` at start and then has no adapter screen, no ELM terminal and
no log upload. There is no separate build mode.

## 3. pyren's database as the one source

### 3.1 The model

```
renscan.rsdb (pyren's data)
      |  read only by RenScan's TypeScript (the tab)
      v
   scan of the car  -->  car.json  -->  Kotlin: poller, «Моніторинг», Overview
```

A scan does what pyren does: asks every candidate, keeps one block per family
by its identification, reads the code count. Its result is the car. `car.json`:

```
{ "schema": 1, "model": "MEGANE II", "db": "236", "lang": "GB", "scanned": "2026-12-20T10:12:00Z",
  "blocks": [ { "key": "abs", "name": "ABS/ESP", "tx": "740", "rx": "760",
                "session": "10C0",            // "" : default session
                "dtcReq": "17FF00", "dtcFormat": "A",   // A: 3 bytes a code; B: 4 (UDS, 1902AF)
                "flags": { ... },   // a FAILFLAG block (the UCH): its faults as bits and formulas, src/diag/flags.ts
                "dtc": { "5001": "Wheel speed sensor front left", ... } } ] }
```

- The poller's block clients are built from `blocks` instead of `Blocks.ALL`.
  A block's signal stays `dtc_<key>`; `key` is the family's name from a fixed
  short table in RenScan (abs, dae, cluster, uch, airbag, engine, ...), so the
  board's signal names do not move.
- The count and the codes come from one reply; the names from `dtc`. The
  letter (P/C/B/U) is derived from the code's top two bits in one place.
- Before the first scan there is no block poll. Overview says «Авто не
  скановано» and leads to the tab. The board's own stop-frame (`17 FF 00` on
  the engine's fault flags, decision 9) does not depend on any of this.
- A new scan replaces the file. The file is part of the app file that syncs
  to the cloud.

Kotlin never parses pyren's data, and never identifies an ECU. That is the
whole "no duplication" rule.

### 3.1b As built (stage 3)

- `car.json` is RenScan's saved cars as they are (the newest first), not a
  second format. Each scanned block carries `poll`: its faults request
  (`17FF00`, `1902AF`, or `""` when pyren gives the block no list of
  codes: its FAILFLAG kind, the UCH on this car), the language, and each
  code's name as the dealer's number and text (`DF004 ...`). RenScan fills it
  after a scan and again after a change of language (`fillPoll`), so the
  log's names follow the language on the screen.
- Kotlin: `diag/CarFile.kt` reads it (`CarBlocks`: again whenever the file
  changes). `BlockClient` asks a block only when the car file has it with a
  request, sends that request, counts and names the codes from it
  (`CarReads.dtcCodes`: 3 bytes a code after `57 N`, 4 after `59 02 mask`).
  On the wire since 2026-12-22: the session after `7F xx 80` for every block
  whose DDT file names `10 C0` the plain session, at any speed; no block
  stopped by a refusal or a silence (it is asked again later).
- `Blocks.ALL` stays, as what it really is: the board's signal names by
  request id (`dtc_abs`, `eng_dtc_n`). Which of them exist on the car is the
  car file's word. A block the scan found that has no signal on the board
  (the climate, K-line blocks) is not polled.
- Gone: `EngineDtcNames` with `assets/diag/s3000_dtc.json` and
  `tools/gen_engine_dtc.ts` (#419's stand-in "until RenScan gives car.json"),
  the DDT fault names in the poller, «Коди помилок» on the DDT page and
  `DdtClient.codes`.
- No scan: no block is polled, the engine's codes included; the log says so
  once a session and Overview's line says «Авто не скановано: відкрийте
  Діагностику» (`Attention.Kind.CarNotScanned`, under the board, permission
  and journal lines). The board's own stop-frame does not depend on it.
- **A change in what is read:** the UCH's code count (`dtc_uch`, off by
  default) is no longer polled, because pyren's base says the UCH has no
  `17 FF 00` list (its faults are flags, which the tab shows).

### 3.2 What goes, what stays

| goes (stage 3) | replaced by |
| --- | --- |
| `Blocks.ALL`, `Blocks.ENGINE` (constants) | `car.json` `blocks` |
| `DdtIdent`, `DdtClient.identify/codes`, `DdtDecode.dtcs` | the scan; `car.json` `dtc` |
| the fault and identification parts of `DiagnosticsPage` | the tab |

Stays: #419's `BlockClient` behaviour (sessions, padding, the engine never
stopped by silence), fed by `car.json`. Stays for now: DDT for raw parameter
rows only (`EngineWatchClient`, the DDT watch, and the rest of the old page
renamed «Параметри DDT»). The line between the two databases: pyren says which
blocks the car has, their faults and the dealer's screens; DDT says nothing
but the watch rows' bytes. Moving the watch to pyren's parameters is a later,
separate decision.

### 3.3 The file: format, size, update

As built:

- Format: RenScan's own `RSDB0001` pack, unchanged: `renscan.rsdb`, Mégane
  II only (95 candidate blocks), 2.16 MB, no texts inside. The whole base
  (57.5 MB) is not shipped.
- Texts: `lang/GB.json`, `RU.json`, `UK.json`, 3971 texts each (only those
  the Mégane II blocks use), 0.2-0.4 MB, one text a line sorted by id, so a
  correction is a one-line diff. English and Russian are the base's own;
  **Ukrainian is a machine translation** made 2026-12-15 from both, to be
  corrected by hand in that file. Known rough spots: unit letters are
  sometimes Latin and sometimes Cyrillic, and the base's French leftovers
  (`PARAMETRE PRIVE n`) are left as they are.
- Where: in this repo, `android/app/src/main/assets/renscan/` (the owner's
  answer 5).
- Update: a new pyren data set is rare. `subset.ts` again; a text id the new
  set adds is missing from `UK.json` until translated (the page then shows
  the base's default text for it).

## 4. Who has the bus

The board gives the app one request at a time and cannot tell the app's users
apart, so the order is made in the app. One new class, `DiagArbiter`, in front
of `MoDiagPort`; the poller, the tab and nothing else call it.

| user | what it is | priority |
| --- | --- | --- |
| tester | the tab, or one ELM client on 35000 (Car Scanner, pyren) | first |
| poller | Companion's background reads | in the gaps |

Rules, all pure and unit-tested:

1. **One tester.** The tab with a block open and an ELM client exclude each
   other, first come first served. The ELM client gets `BUS BUSY` while the
   tab works (as a second client does today). The tab, finding an ELM client,
   says «Шину тримає зовнішня програма» with «Відключити її»: the person at
   the screen decides.
2. **The poller skips the tester's ECU.** A poll client whose ECU the tester
   used in the last 10 s is not asked (the board's `APP_HOLD_MS`, same
   number). The others go on: the cabin temperature stays on the HU while the
   engine is read in the tab. The tab's ECU is in its request. The ELM
   client's is its `ATSH` header, read from the piped line by one small pure
   function (no header yet, or 7DF: 0x7E0).
3. **A scan is exclusive.** While the tab scans the car the poller waits
   (can-architecture's "sweep"). About a minute.
4. **The tester's request goes first.** The poller's request in flight
   finishes (at most its timeout), then the tester's whole queue.
5. **Moving.** Every read goes at any speed: values, fault codes, freeze
   frames, the plain diagnostic session `10 C0` a read needs, a scan of the
   car (owner, 2026-12-22: "the check for a standing car is only for a
   write"). Only what changes something waits for a standing car: clear,
   write and commands, armed and standing, checked by the board, which trusts
   only the car's own speed (`src/diag/ObdGate`, the modify tier;
   `test_obd`: `test_reads_go_on_the_move_and_a_clear_does_not`). The
   engineering and supplier sessions (`10 86`, `10 FA`) never go. Do not put
   a speed check on a read again.
6. **Nothing new on the board.** No protocol change, no firmware work.

As built since 2026-12-22: the poller has no speed at all (`PollClient.standing`
of #419 is gone), the tab's Scan is not greyed while moving, and on the move
the engine's reads go on beside the tab (`DiagArbiter.skip`).

What this fixes that is open today: the indicators poll closes the UCH's
session with `10 81` every pass, which would end a tester's session in the UCH;
the 150 ms engine watch shares the engine ECU with Car Scanner.

## 5. The tab on the head unit

«Сервіс › Діагностика» is the tab (the owner's answer 3); the DDT page it
replaced is «Сервіс › Параметри DDT» until stage 3 cuts it down. It is
RenScan's screens with Companion's colours and sizes (stage 4): Companion passes its
palette and dimensions as CSS variables at load, from `Palette.kt` and
`Dimens.kt`, so there is one source.

```
Діагностика                         база 236 · скан 15.12 10:12   [Сканувати]
------------------------------------------------------------------------------
● Двигун (S3000)                                   2 несправності        >
● ABS/ESP                                          0                     >
● Клімат                                           0                     >
○ Подушки                                          не відповідає         >
```

- **Home is the car**: one row a block, a state dot, the code count. Two taps
  from the rail to a fault's text.
- **A block**: Несправності (code, text, present or stored) · Параметри ·
  Ідентифікація · Команди. «Стерти» and commands show the arm's state and ask
  once, in plain words, what will be sent.
- **Rows 64 dp, text 20 sp and up**, no text entry anywhere in the normal
  path, one column of big rows, no tables.
- **While moving** (speed from the car): the open screen keeps updating, the
  fault list and live values stay readable; Scan, Clear, Commands and VIN are
  greyed with «Зупиніться». No dialog appears by itself.
- **States said once at the top**, never as a popup: no board, the bus held
  by an external app, the base missing, the car not scanned.
- **Overview links in**: its attention row "Двигун: 2 несправності" opens the
  tab on that block.
- The old «Сервіс › Діагностика» keeps only DDT parameters and watch rows.

**As built (stage 4):**

- The page takes the app's colours as its CSS variables at start
  (`MODiag.theme`, built in `RenScanPage.kt` from the Material scheme and
  `Palette`; no colour is written twice) and, inside a host, a driver's sizes
  (`body.host`: rows `Dimens.Row` = 64 px, buttons 56 px, text 20 px, nothing
  under 14 px).
- The tab opens on the car's blocks; its home (Scan, settings) is one Back
  away. No car yet: the home.
- While the board says the car moves (`standing` false), Scan, «Стерти
  несправності», a command's «Виконати» and the VIN write are greyed, with
  «Авто рухається: зупиніться» beside Scan and the clear. The board still
  refuses them itself.
- Overview's line «<block>: кодів несправностей N» (`Attention.Kind.Faults`,
  right under "no board"): the first block the poller read codes in, named by
  the car file; a tap opens the tab on that block (`RenScanHost.target`,
  `MODiag.target`).
- Android's Back leads back inside the tab; the status in the header follows
  the board's link.

- The board's arm is a row of the screen that clears, writes or commands:
  what the board wants in words and «Дозволити»; armed, «Запис дозволено ще
  N хв»; moving, «зупиніться». The buttons it guards are off until armed. No
  question pops up for it (what is sent is still confirmed once, for a clear,
  a command and the VIN).
- The block's menu shows names only (Несправності, Параметри системи, ...);
  pyren's screen codes (DE, SP, PRA) are left to the phone build.

Commands, scenarios and DDT screens: `pyren-parity.md` (#661).

Not in the first version: K-line blocks (the board has no K-line; 8 of the 95 candidates), the
ELM terminal.

## 6. Stages

Each stage ends green on its check before the next starts. Bench: the AVD app
on mo-8428 with BenchSim (`bench-avd.md`, `benchsim.md`): climate 0x744, UCH
0x745, engine 0x7E0, `checkinj on` (P0300/P0301), per-ECU `timeout` /
`negative` / `pending`.

| # | what | check | hours |
| --- | --- | --- | --- |
| 0 | pyren-web: `CompanionLink`, the `companion` build, `subset.ts`; `BoardLink` out | vitest: `board.test`'s cases on the new link with a fake `MODiag`; in Chrome with a mock bridge a scan of a recorded dump lists the blocks; the subset pack opens and `db:check` passes on it | 7 |
| 1 | Companion: the section, the WebView host, assets, the bridge straight to `MoDiagPort` | bench: scan finds the three BenchSim blocks; `checkinj on` shows two engine faults with their texts; a parameter screen updates; `ecu timeout` shows "не відповідає", not a hang | 10 |
| 2 | `DiagArbiter`: one tester, the per-ECU skip, the exclusive scan, the moving gate; `ElmPipe` asks it | unit tests of every rule; bench: engine watch at 150 ms + the tab on the engine: «Моніторинг» shows the watch waiting and the climate live; a script as an ELM client on 35000 while the tab has a block open gets `BUS BUSY`, and the reverse; BenchSim replay of a recorded trip (speed > 0): Scan greyed, session polls of the safety blocks not sent (the board's log) | 9 |
| 3 | `car.json`: `saveCar`, the poller built from it, the constants and the DDT fault path removed (after #419 is merged) | unit: a `car.json` made by pyren-web from the pack is read by Kotlin, codes of a canned `57 ...` and `59 02 ...` reply named; bench: after a scan, `poll: blk_engine codes 2: P0300 ...` in the log and the Overview row; no `car.json`: «Авто не скановано», no block request leaves | 9 |
| 4 | the HU look: tokens, sizes, the moving state, the Overview link, the old page cut down | AVD at the DUDU7's resolution: screenshots of the five screens, every target >= 64 dp; replay with speed: the moving state on and off | 7 |
| 5 | the car | standing: scan, the block list against pyren or Car Scanner the same day; one stored code cleared, armed; a 10 minute drive with the engine's parameters open; then Car Scanner on 35000 with the tab closed, the cabin temperature still on the HU | 3 + 3 for what it finds |

**Done and how it was checked (2026-12-15):**

- Stage 0: pyren-web `feat/companion`; `tsc`, 97 vitest tests (the board
  link on its port, the bridge: ids, refusals, a lost link, give-up), the
  bundle built; every block definition of the subset pack loads
  (`tools/ecu-check.ts`, 0 errors).
- Stage 1: `diag/RenScanHost.kt`, `ui/service/pages/RenScanPage.kt`, the
  assets. `RenScanHostTest`. The page with the shipped assets and a stand-in
  bridge in headless Chrome 158: the base opens, a demo scan lists 17 blocks
  and saves the car through the bridge, a block opens, the language button
  changes the texts on the screen (EN, RU, UK), in a nested menu, the menu
  under it and the block's title alike.
- Stage 2: `diag/DiagArbiter.kt` (+ `ElmHeader`), hooks in `PollScheduler`,
  `Poller`, `ElmPipe`. `DiagArbiterTest` (every rule of §4),
  `PollSchedulerTest`, `ElmPipeTest`.
- All of it: `gradle -p android testDebugUnitTest lintRelease assembleRelease`
  green; the release APK carries `assets/renscan/*`; `tools/check_rules.py` ok.

**In the emulator, 2026-12-15 late** (mo_bench, Android 14, WebView 113, the
debug build of this branch on rc/2.0.2; no board on the link): the tab opens,
the base loads, the board's state reads «плату не підключено», a demo scan
lists the blocks and `files/car.json` is written, the language button changes
the list at once. It found two bugs, both fixed: the WebView had no height of
its own (the page was a strip), and the page's home screen froze 3 s after it
opened (a listener that re-registered itself while the list was walked). A
debug build prints the page's log to logcat, tag `MoRenScan`. `adb shell
input tap` does not press the page's buttons; a 120 ms press does. The
headless emulator (`avd_bench.py --headless`) exits about 20 s after the app
starts, with or without this tab; with a window it runs.

**Stage 3 and three fixes, 2026-12-15 night.** Unit tests: `CarFileTest`
and the block tests of `PollClientsTest` run on a car file that RenScan's own
code made from the Mégane II base (`src/test/resources/car-x84.json`: engine
10088, ABS, UCH, one K-line block), and the engine's own `17 FF 00` reply
from the car's log (2026-06-14, six codes) comes out named by it. That is the
only "replay" there is without a board; a recorded trip holds no diagnostic
replies. In the emulator with `tools/fake_board.py`: after a change of
language `car.json` holds `poll` for the 17 blocks with Ukrainian names;
the status says «MegaOpen» only with the link up («немає плати» without);
the page's settings no longer offer to pick or delete the base; Android's
Back leads back inside the tab (`MODiag.nav`, `__moBack`). The emulator
itself exited twice more for no reason this branch gives (no crash record).

**Stage 4, 2026-12-15 night.** Unit tests (`AttentionTest`: a block's
faults and where the line leads; `RenScanHostTest`: the block to open is
given once) and CI's gradle command green. The look was read from the page
itself in desktop Chrome at the tab's size (864x636) with the app's colours
fed through a stand-in bridge: the block list as the first screen, Scan
greyed with its note while "moving", the block's menu by names, the arm's
row before and after «Дозволити» (the clear button off, then on). Not looked
at in the emulator or on the
DUDU7 (the bench was held for the 2.0.2 release).

**In the emulator's WebView, 2026-12-15 23:15** (the debug build, with
`tools/fake_board.py`, which now answers `/api/obd`, the arm, and the
engine's `17 FF 00` with two codes; `--moving` for a car that moves): the
tab in the app's colours with 64-px rows, opening on the car's blocks; the
block's menu by names; the VIN and a command screen with the arm's row, the
button off; «Дозволити» armed through the real bridge («Запис дозволено ще 10
хв», the button on); with the board saying "moving" the row turned to
«зупиніться» by itself and Scan was greyed. «Моніторинг» showed "Engine:
fault codes · live · 2": the poller on the car file, end to end. **Not seen:**
Overview's faults line and its tap to the block. The emulator has no cloud
token, and that line stands above it; the line's logic and the block handed to
the page are unit-tested only.

**No commands in the tab (2.0.2).** `RenScanHostTest`: the app's switch is off and the shipped page asks it.
pyren-web `tests/offer.test.ts`: without the host's yes command-only screens are not listed, a reading screen loses its
command rows, outside a host nothing changes. On the real base, the page as
Companion hosts it was walked in headless Chrome: 17 blocks of a demo scan,
160 lists two levels deep: no actuator-test, VIN, reset or configuration item,
no command row, no red button but the faults screen's «Стерти несправності».
The screens named EZSTEP that remain in three blocks hold values only.

**Still not checked, and why** (the lines below this one were written before
the emulator run): against a board. In the bench window the only board on the
PC's USB was one in USB-serial mode (303A:1001); no MegaOpen board (303A:80C3)
enumerated, so the bridge had nothing to open. Open: a real scan of BenchSim's
blocks, faults with their texts, a silent ECU, the engine watch beside the
tab, the ELM client against the tab, a replayed trip.

**Not checked, and why (before the emulator run):** nothing ran in a WebView on Android, against
BenchSim, or in the car. The bench emulator and mo-8428 were in use by another
session and the PC had no memory for a second emulator. So the bench lines of
stages 1 and 2 in the table above are still to do, first of all: the page in
the emulator's WebView (and the DUDU7's), a real scan of BenchSim's three
blocks, the ELM client against the open tab. The moving gate in the app reads
the car's speed from the app's feed (`speed` >= 1 km/h); the board's own
standing check is unchanged.

About 48 hours. Stages 0-2 add files and touch `Dest.kt`, `AppShell.kt`,
`App.kt` and `ElmPipe.kt` by a few lines each, so they can run beside the
agents now in Companion; stage 3 is the only one that edits `diag/poll`, and
waits for #419.

BenchSim does not emulate the other blocks or multi-frame requests, and a
replayed trip carries the bus's broadcast frames, not diagnostic replies. So
the long block list, ISO-TP requests over 7 bytes and real session behaviour
are first seen in stage 5.

## 7. Risks

| risk | how it shows | answer |
| --- | --- | --- |
| the DUDU7's WebView is old (`DecompressionStream`, modern JS) | a blank tab in stage 1 on the HU | read its version in stage 1 on the real unit; the fallback is a gzip in JS (~10 kB), only if needed |
| Renault's data in a public APK or repo | — | the pack only in `megaopen-assets`; CI's APK has none |
| a session opened in a safety block while driving | ABS or steering in its diagnostic session | rule 5; also holds for #419's new `10 C0` in `BlockClient` |
| RenScan opens `10 C0` in the engine ECU, as pyren does | CLAUDE.md: a session for the engine "only with the owner's word" | question 1 below |
| the read tier of the firewall does not cover something RenScan reads (`19 02 AF`, `22 xx xx`, `1A xx`) | `refused obd_sid` in stage 1 | list the SIDs RenScan sends from the database for Mégane II in stage 0 and compare with `ObdGate`; a gap is a board change, asked for separately |
| the scan is the only way to get blocks | a new install shows nothing until a scan | Overview says so; the scan is one button and a minute |
| two UIs in one app | the tab feels foreign | tokens from the app; if it still does after stage 4, only then weigh native screens for the two top screens |
| the pinned bundle and the app drift | a bridge call that does not exist | the bridge has a version; RenScan shows «Оновіть Companion» on a mismatch, no fallback paths |
| parallel work in Companion (logs, 1.x removal, #419) | merge conflicts | new files first; stage 3 after #419 |

## 8. Questions for the owner (answered: see the top)

1. The tab opens a diagnostic session in any block when the database says so,
   the engine included, as pyren and CLIP do. Is that the owner's word for the
   engine, for the tab only? (The background poll keeps the engine in the
   default session.)
2. Database texts: English (GB) and Russian in the APK, English by default?
3. A fifth rail section, or the tab in place of «Сервіс › Діагностика»? The
   plan assumes the fifth section.
4. Before the first scan the app reads no codes from any block (the board's
   stop-frame still works). Acceptable, or must the engine's codes work with
   no scan (then one built-in block stays in the code)?
