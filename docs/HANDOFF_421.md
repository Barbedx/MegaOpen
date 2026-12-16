# Handoff #421 — Companion's compact dashboard (2026-12-16)

The small vertical screen (the DUDU launcher's slot, 441x808 dp at font 1.25; portrait overview).
Start a new session here; nothing below is pushed.

## State

| what | branch | commit | where |
| --- | --- | --- | --- |
| main compact dashboard (fixed slots, grid, CompactFit, StageGate) | fix/companion-small-cards | a31c5c93 | **in 2.0.3** (master 153968ed), released |
| two extra pages, swiped (Мотор; Поїздка й динаміка) | feat/companion-pip-extra | 6fb35e18 (on 153968ed) | worktree D:/mo-wt/pip-extra; ready to merge (for 2.0.4); on the user's emulator-5574 as f5d5eeff |
| night scene / car model hold while the board is late | fix/companion-light-hold | 125da93d | merged into 2.0.2 |
| slot = dashboard, no bottom bar | fix/companion-pip-dash | 298d80d5 | merged into 2.0.2 |

The user approved the main screen («мені подобається»); its look is fixed. The extra pages await
the user's word (the orchestrator forwards it).

## The design (docs/design/companion-architecture.md, «Огляд»)

- Zones: top left the badge, speed, engine speed, boost graph; right column (≥140 dp, measured):
  voice/update, tyres (TyresMini), 2×2 coolant/battery/cabin/outside (Statics); bottom: seven
  telltales in fixed places (Telltales), the action line (one running line, 48 dp slot).
- Nothing comes or goes, «—» in place, tabular figures (TNUM), 12 dp margins, 8 dp gaps.
- CompactFit (OverviewScreen.kt): widths measured by SubcomposeLayout (worst-case samples,
  CompactProbe), cached per width/font/density; narrow windows: right to its need, then no words,
  then all smaller. The car is fitted inside the free rect: CarStage.clear -> ClearTop (carview,
  projection scale + shift; Filament's shift is in viewport units: halved).
- Extra pages: ExtraPages.kt, swipe on the right column or the speed block, dots by the buttons.

## Open

1. Extra pages: the user's verdict; slots are label-over-number (tall) — compact to one row only
   if asked.
2. ANR on a cold start: MITIGATED (StageGate), NOT FIXED. Each 3D build is 0.4–3.3 s on the main
   thread; fix = gltfio AsyncResourceLoader (carview CarScene.load, FilamentCarView.startScene).
   docs/BACKLOG.md Findings; the DUDU's figure comes from the log line
   `stage <name>: scene built in N ms on the main thread` (app's own log, hu-…).
3. Misfires per cylinder (#452) are not on the «Мотор» page yet: a seventh slot when the signals land.
4. #437's PipHud (real PiP) wraps «Наддув: мотор не віддає» at font 1.25 (seen, not ours to fix here).

## Where

- Screenshots: MegaOpen\dist\small-cards (0-…19-, before/after, grid, matrices 441/360/320/240 at
  font 1.0/1.5, PiP), MegaOpen\dist\pip-extra (pages, APK).
- Own emulator for checks: AVD mo_pip (D:/mo-build/pipdash/avd, `-memory 2048`, port 5590; data is
  reset at each boot: install each time). Never touch emulator-5574 without the orchestrator's word.
- Builds: D:/mo-build/smallcards, D:/mo-build/pipextra (gradle init scripts there; gradle at
  C:/Users/Andru/Android/gradle-8.9). Tests under a JVM locale: pipextra/gradle/lang.gradle.
- Car logs read: mo-4580 boots 2151, 2155 (cabin_temp 18.0 °C from 61 C1, out_temp 5 °C from 0x60D);
  Companion's own log hu-851907 (16.12).
