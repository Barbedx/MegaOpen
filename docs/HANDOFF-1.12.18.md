# Handoff: the 1.12.18 refactor (written 2026-12-12)

Start here in a new session. Rules: CLAUDE.md (note the new **no compatibility
shims** rule). Findings and the plan in full: `docs/BACKLOG.md`, entry
"2026-12-12 — second architecture audit".

## Branches

| branch | state |
| --- | --- |
| `release/1.12.17` (worktree `MegaOpen-wt/rel17`) | **v1.12.17-rc5** (7dfb3a0, pre-release, not Latest; pushed) = rc3 + `feat/screens-330` (screen auto, track splash off/music/always, settings migration **v9**, labels, five menu styles) + `feat/affa3-probe` up to 219e76c (Сервіс › panel probes incl. the reverse-engineered B3 52 ones; the panel bus recorded only while probing). rc4 = da69c42 (without 219e76c). |
| `release/1.12.18` (worktree `MegaOpen-wt/rel18`) | from rc3 b09e93f + the commits below, **with release/1.12.17 (rc5) merged in** (bf8ed6a); **not pushed**; Version.h still says 1.12.17 (bump when an rc is cut). **Run the native tests and a t2can build first**: nothing was run after the rc5 merge. |

Releases are built locally (the same names as release.yml; RELEASE_TAG set;
the APK signed with `~/.megaopen/voice-release.p12` + `.pass`, built with
`-PmegaopenAssets=C:/Users/Andru/source/repos/megaopen-assets`: the paid CC is
allowed in public APKs now). Cancel the release.yml run the tag push starts.
Short links via is.gd.

## Done on release/1.12.18

Phase A (bugs): formula targets restamped from their inputs (panel "--" gone);
verified bits written once; odometers reseeded after a bus silence; the road
style applied at start; the parked door window's Filament loop paused.
Phase C: dead `carview/web/*.glb` (9.3 MB), `CompanionService.stop`, stale
comments; CarActivity adb hooks debug-only; demo doors keep out of the door
window; tyre levels survive a restart (`ItpmsAuto.Saved.levels`).
Decision work already in: `heater-fw` merged (`heater_w`, hypothesis "?");
the app takes the car from the **board alone** (canbox no longer a source; the
CAN screen binds `SyuCanbus` itself); board route **`GET /api/live?names=`**
(`/api/signal` removed); `CarFeed` asks `Sig.FEED` with a 2 s timeout and shows
an answer older than 1.5 s as no data; all app signal names in `Sig.kt`,
`SigTest` checks them against `src/vehicle/Signals.cpp`; the old boards'
`tyre_*` fallback removed; CLAUDE.md "no compatibility shims".
Tests at the last run: native 933/933 (before /api/live, which native does not
cover), app 145/0, carview 15/0, t2can builds, check_rules ok.

## The owner's decisions (form #265, 2026-12-12)

1. Car view: **Filament only**; remove the WebView engine (CarView, view/index.html, three.js, the engine setting).
2. One source: the board. Done (above). Support new boards only.
3. Live data by name: done (`/api/live`).
4. Updates: "one button in the app updates board and app; keep a way without the app". Proposed, **not yet confirmed**: the app is the updater (one release check; flash the board over USB, wait for its new `tag`, then install the APK); the board's own GitHub update (GhOta) stays for setups without the app. Ask the owner via the orchestrator before building it.
5. Only 1.12.x boards; drop old shims (pre-1.6 /api/signal path is gone; still to drop: `NET_WINDOW` for boards ≤1.12.0 in `android/.../link/Frames.kt`, the empty-`tag` path in `ui/MoreScreen.kt`, `BoardScreen` page-by-`fw` equality).
6. Heater merged with "?". Done.
7. Hypothesis rows stay with "?"; confirm in one drive (docs/car-test-can-signals.md).
8. Rule/formula editors stay on the board's page.

## Session 2 (2026-12-12, after rc5 merge) — done, not pushed

Tests after the rc5 merge: native 948/948, t2can builds; nothing to fix.
Owner's form #269: (1) one Update button — the app checks one release, flashes
the board (link or its own address), waits for the board's new `tag`, then
installs its APK; GhOta stays for setups without the app (41e6997). (2) the car
screen's test bar, demo and fps only in developer mode `car_dev` (41e6997);
`[stk]` removed, the stack guard stays (52987f9); `/api/tyres` kept.
B: f10cad1 HU emitter drops values the car stopped sending (FieldView clock,
10 s; diag 3 intervals + 2 s; pinned/board/odometers never); 36a0d9e alerts one
shape + 30 s replay after HELLO + the app's AlertMark; 7cf977d the feed emits on
change (CarFeed.links for the badge).
C: c7ccc90 one fixed-point formatter `utils/Fixed.h`; 12c2dc7 one value/age
writer in WebUiMap (pinned age null everywhere). /api/gears and /api/tyres keep
raw integers (their documented units).
D: 0bfa626 Filament only, the three.js page is the PC viewer `tools/ccview/view`
(PC panel = developer tool, not in the APK); 752cbd4 no old-board paths (net
window 16384, page always the app's copy, page.json gone); 996e133 link
protocol 2 (request number in `chan`, proto check, 5 s watchdog, Frames.Times).
04ca048 `e.bad_request` (check_i18n --strict ok).
Last run: native 949/949, app 152/0, carview 15/0, t2can builds, check_rules ok.

Car checks for the rc: HU fields that blink (a frame slower than 10 s would now
drop out of the HU stream); alerts said once after a USB replug; the Update
button end to end (board on USB, then the APK); the car view on Filament for
everyone (the default was the WebView).

Left in D: one apply path for the car file ("factory" = base + overrides,
`cfg/CarStore.cpp:173-233`); one place per setting (registry row carries NVS key
and default: `Settings.h`, `Config.cpp`, `SettingsRegistry.cpp`).

## Next (in this order)

B (data): per-row staleness on the board so the HU emitter stops sending old values (`proto/canbox/FieldView.h`); alerts one shape over USB/BLE and WiFi with a replay of fresh ones after a reconnect (`link/LinkSession.cpp`, `board/BoardConnection.kt`); the app's 10 Hz frame churn (emit on change; parse already off main).
C leftover: one fixed-point formatter / one State serializer (firmware).
D (structure): drop the WebView engine (decision 1); link proto v2 (request id, PONG watchdog, one timeout table; no proto-1 shim); one apply path for the car file, "factory" as base plus overrides; one place per setting (the registry row carries the NVS key and default); the update scheme once the owner confirms 4.
Deferred: splitting HU fields from `Vehicle::Sig` (242/255 ids used).

## Open questions

- Decision 4 (the update scheme) awaits the owner's yes.
- Things listed for the owner, not removed: `/api/tyres` (the page's «Колеса» card), the `[stk]` log line, the car screen's test controls on by default, the page's PC panel.
- Not measured: the door window's frame cost before/after; whether the verified flicker really flashed the HU climate.
