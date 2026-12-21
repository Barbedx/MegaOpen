# The diagnostic page: backlog

Small tasks, each one change. W = the page (this branch's owner), F =
firmware, C = Companion: F and C go through the architect into releases
(`docs/web-diag/LOG-AUDIT.md` has the evidence for each). Done items move to
the bottom.

## W: the page

| # | task | note |
| --- | --- | --- |
| W2 | read the decode rows of `config/car.json` (the owner's rows, hypotheses confirmed, formulas) over the factory table | today: the factory table only (LOG-AUDIT M3) |
| W3 | a boot's summary (start, end, drives) cached in IndexedDB by its files' shas; the drive list of the whole history without reading every ring | today: the newest 6 units, «Старіші…» reads 6 more |
| W4 | statistics of the window per chosen signal: min, max, mean, time above a threshold | |
| W5 | the board's derived values as series when they are in the logs (gear, consumption, range, formulas) | waits for F5; today gear is one point a minute from `[drive]` |
| W6 | misfire counters by cylinder as series (1/2/3/4), not only marks | waits for the released misfire watch (feat/misfire-watch); the lane already reads its lines |
| W7 | events on the map with their text on hover; the drive replayed (the cursor running in time) | the pins are drawn; needs real GPS to tune |
| W8 | the rest of the ECUs' answers from the ring with the DDT names (`tools/gen_ddt_subset.py`): 0x7E8 (the engine's `21 xx`, fault codes with their status), 0x765 (UCH) | done for the climate's `61 C1` / `61 90` (`diagring.js`); removes the need for C3's text |
| W9 | the blackbox files (`bb/*.bin`, `MOBB1`) | not read today |
| W10 | 1.x `status-NNNN.json` (heap, link) as series; 1.x boots with no capture session placed by their `[time]` line | log-only boots are not offered today |
| W11 | the frame rate per id from the STATS records (a sender that went quiet, a bus that slowed) | the records are parsed and dropped |
| W13 | two cursors: the difference in time and in each value between them | |
| W14 | saved views by name (a set of signals, the mode, the filter) besides the address | |
| W15 | a second drive laid over the first, aligned by engine start | "was it the same last time?" |
| W16 | the map by hand: wheel zoom and drag (today it always fits the track of the window); the tile address as a setting (OSM's policy recommends it can change without a new build; needs the CSP's `img-src` widened) | |
| W17 | the head unit's UART (bus 2 of the ring) as lanes: what the head unit was told | `tools/can_dump.py hu` does it on the PC |
| W18 | the made-up dataset served with the page as "Демо" | `web/diag/tools/make_demo.mjs` makes it |
| W19 | English words (the page is Ukrainian only) | |
| W20 | a light theme switch (today it follows the system) | |
| W21 | the board's settings editable on the page: the form from the board's own registry (`src/cfg/SettingsRegistry.cpp`: a generated `data/board-settings.json` with types, ranges, groups, as `signals.json` is made) | waits for C6: today `config/settings.json` is a copy nobody reads; the page shows it read-only |
| W22 | after a commit, show whether Companion took it: the file's next commit by the app, or its `cloud: app settings taken from GitHub` line in the head unit's log | the page only says it was committed |
| W23 | `car.json` as more than rows: bindings, formulas and rules in their own tables | waits for C7's answer on where the car file lives in 2.0 |

## F: firmware (through the architect)

| # | task | audit |
| --- | --- | --- |
| F1 | find why the app does not get the ring's tail (which side stops first after the engine stops), then keep the untaken tail across the restart | M1 |
| F2 | the wall clock in milliseconds in the segment header; a marker record when the clock is set or corrected | M2 |
| F3 | marker records for the drive: ignition on, engine start, engine stop, ignition off | M6 |
| F4 | a record with the hash of the decode table in use at the start of a boot's ring | M3 |
| F5 | the board's derived values (gear, consumption, range, formulas, alerts) as records on the ring, change-only | M4 |
| F6 | a GAP record whenever a segment is dropped | M8 |
| F7 | counters as one `[stat]` line of fixed `key=value` pairs, no unit in the value; `[task]` only past a limit; `[gear]` only when its table changes | R6, R7, R8, M9 |
| F8 | drop from the log what the ring already has: `[hu] R <hex>`, the values of `[drive]`, `[diag] engine a -> b` | R3, R4, R5 |
| F9 | `key_on`, `key_acc`, `starter` are hypothesis rows: on the rings of 15–16.12 they behave as ignition, accessory (off while cranking) and starter; confirm in the car and clear the flag | M6; the page marks them `?` |
| F10 | `fuel_counter` (0x551 byte 1) is `DF_HYPOTHESIS`: on the rings of 15–16.12 it always wraps at 256 (116 falls: 111 from 249–255 to 0–10; 5 to 0 with the engine off, the ECU starting again), idles at 1.1 L/h warm and gives 9.0 L/100 km over 16.3 km. The 80 mm³ scale is not checked against a pump: compare the page's litres between two full tanks, then clear the flag | the page's `fuel_used`, `fuel_rate`, `fuel_per100` carry the `?` until then |

## C: Companion (through the architect)

| # | task | audit |
| --- | --- | --- |
| C1 | its lines go to its own log only; to the board one line naming the app and the run | R1 |
| C2 | the tablet's settings and app list once per run, in its own log | R2 |
| C3 | a read's result as one short line; the values themselves are on the ring | M5 |
| C4 | upload `config/tables/<hash>.json` once per table hash | M3, with F4 |
| C5 | the refuel rule of f75a3897 released; drop the journal entry `20261216-160414_refuel` (the slosh) | R9 |
| C6 | **the board's settings through GitHub** (owner, task #57: "switch huBright, autoTime at home"): Companion keeps `<board>/config/settings.json` in step with the board's `/api/settings` (over the link's HTTP_REQ), both ways, by AppSync's rule (the last agreed text and sha). Today (2.0.x) nobody does: `AppSync` carries `config/app.json` only, the board has no WiFi and no token, `src/net/CfgSync` is gone; the file in the repository is the board's own last upload (fw 1.23.4, 2026-12-14) | the page's «Плата» file is read-only until then (W21) |
| C7 | say where the car file (`config/car.json`: bindings, formulas, rules) lives in 2.0 and who syncs it; the copy in the repository is from 2026-12-13 | W23 |
| C8 | when GitHub's `app.json` changed and the app's own settings changed too, the app's copy wins and overwrites GitHub's with no word (`AppSync.decide`): log one line naming the keys of GitHub's copy that were dropped | an edit from the page can vanish silently |
| C9 | a check of `app.json` on demand (a button, or when the link comes up), not only at start and every 10 min | a change from the page takes up to 10 min |

## Done

- 2026-12-16: the first version (PLAN.md › What the first version shows), both
  log layouts, 29 tests, checked on mo-4580 12–16.12.
- 2026-12-16: OpenStreetMap under the track; `tools/webdiag_deploy.py` (stage,
  check, `wrangler pages deploy`); 34 tests. Not deployed.
- 2026-12-16: fuel from the ECU's counter: `fuel_used` (L), `fuel_rate` (L/h over 5 s),
  `fuel_per100` (from 10 km/h), litres and L/100 km in the drive list; 35 tests.
- 2026-12-16: «Налаштування»: `config/app.json` as a form by Companion's own rules (types, limits,
  enums), "was -> will be", a commit through the GitHub API; `settings.json` and `car.json`
  read-only with the reason. 42 tests.
- 2026-12-16: W1, the first deploy: https://megaopen-diag.pages.dev serves `0f28a6fe`. The next
  ones: `py -3 tools/webdiag_deploy.py --logs <checkout> --deploy`, with the owner's word.
- 2026-12-17: the cabin temperature («Клімат: температура в салоні») and the climate panel's
  setpoint, from the climate ECU's replies on the ring (ISO-TP, `61 C1` / `61 90`); Companion's
  parameter lines (ParamLog) as series when they come; 48 tests.
- 2026-12-17: "no value" is a break, not a number (was F11): a field of all ones on `eng_temp`,
  `out_temp`, `intake_temp`, `clim_air_set`, `clim_evap` (0xFF), `steering` (0xFFFF), `heater_w` (31)
  and the climate reply's cabin byte ends the line and reads «—» (`decode.js` NO_VALUE). Seen on the
  rings of 12..16.12: 547 + 547 climate frames, 6 of the coolant, 27 of the steering. Kept as
  readings: `backlight` (0xFF = off), `fuel_counter` (255 is a count). The other rows never showed
  all ones (rpm, speed, wheels, accelerations, battery): left as they are. This is the page; the
  board's own table still makes 215 °C of the same byte, which is the architect's to weigh. 50 tests.
- 2026-12-17: review of 85b273b6: the cabin and sun bytes checked against DDT2000's X84 climate files
  (21C1 byte 9 «Température intérieure» x*0.5-40, byte 10 «Sonde d'ensoleillement» x*3; byte 1 = 0x61)
  and written on the signals; tests for the axis range against the drawn span, for the marker without
  the rows' scale, for a marker skipping only its own row. 56 tests.
- 2026-12-17: the marker rows come from the board's table: `DF_NONE` (256) in `signals.json`, as
  `decode_defaults.inc` flags them; the page's own list (`NO_VALUE`) is gone. The same 7 rows today.
- 2026-12-17: the body and the power as moments (`body.js`): a lane «Кузов і живлення» and the
  journal's «CAN» lines: ignition (+APC), accessories (SERV), the engine, the START button, the
  UCH's request, the key card and its display message, each door and the boot, the two locks,
  belts and the passenger's seat, the handbrake, reverse, standing / moving, each ECU going silent
  or appearing (the frames themselves), the data's start and end. Lanes «Двері й багажник»,
  «Замок», «ABS/ESP на шині». Every field from the X84 matrix (`v84.05`), named in the signal's
  note. No frame carries the driver's seat. 66 tests.
- 2026-12-19 (W12) — The mobile chart supports pinch zoom, one-finger pan
  and a shared time cursor. The trip and signal lists open separately.
  The chart, table, log, map and data each get a tab.
