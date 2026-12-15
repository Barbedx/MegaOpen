# Handoff 334 — AffaDisplay 2.x in the board, the screens, 1.20.x (2026-12-12)

## Released (GitHub, latest = v1.20.3)

| tag | commit | what |
| --- | --- | --- |
| AffaDisplay v2.1.0 | 7a2fba2 (main) | showTextBesidePicture (21 05 picture box + 21 0B type 10), showNavStreet(prefix, ≤63) |
| v1.20.0-rc2 / rc3 | 1d6321c / 636c0db | pre-releases (box screens, probes) |
| v1.20.1 | 5c59d00 | update mode (App::OtaMode), no climate read before confirm, /api/status `ota`, app shows why a board went back |
| v1.20.2 | 3061b5d | screens are ONE list (Cfg::ScreenMode incl. `street`, `box*`), knob held+turned steps it, schema v11 |
| v1.20.3 | d83f45a | door window switch (always/auto/off, real visibility), box rows 15 cells |

All published from local builds (CI release runs cancelled or failed fast); files in
`MegaOpen-wt/dist-1.20.x/`. release/1.20 = d83f45a (pushed); master untouched.
APK builds: gradle 8.9 `C:\Users\Andru\Android\gradle-8.9`, `-PmegaopenAssets=C:\Users\Andru\source\repos\megaopen-assets`,
key `~/.megaopen/voice-release.p12` (+ .pass), a `python3` on PATH (scratch venv
`%TEMP%\claude\py3venv\Scripts`). Check the APK holds `megane_cc.glb` and `owner.json`.

## Branches / worktrees

- `MegaOpen-wt/rel18` = release/1.20 (the architect's worktree; I committed there).
- `MegaOpen-wt/door` = feat/door-switch (= d83f45a, merged).
- `MegaOpen-wt/vis`, `pictext`, `probe-switch`, `affa2`: merged history, safe to remove.
- `AffaDisplay-pin` = detached 7a2fba2 (local pin checkout); `AffaDisplay-oem` is the
  reverse agent's live tree: never symlink a build to it.

## The stand

- Bench board `megaopen.local` / 192.168.100.110 (T-2CAN, mo-8428): **1.20.3**, OTA'd
  from the PC, CONFIRMED, settings migrated v5 → v11.
- Emulator emulator-5574 (`D:\Android\start-emulator.cmd`): Companion **1.20.3-dev**
  (debug: the release APK is ARM-only, Filament crashes under translation on x86_64).
  Its data was cleared (the old 127.0.0.1:18080 address); it finds the board on WiFi.
- Car board (mo-4580): went to 1.20.1 via the app (boot 361 CONFIRMED); 1.20.2/1.20.3
  not seen in its logs yet.

## Open

1. **Visualizer error** on the DUDU: no text yet. Ask the owner for a screenshot of
   «Перевірка Visualizer» («Відмова: …»); since 1.20.2 the refusal also goes into the
   board's log (`[app] visualizer: refused: …`).
2. **Preview (task 338)**: hook the web preview to the screen model — a screen as data
   (zones, cells, widths, picture), see docs/design/screens.md «Next». Not started.
3. **On glass, not yet confirmed**: the knob (held+turned steps the screen list; held
   and let go = menu, on the release), the `street` screen (2 rows + picture + the
   panel's clock row, our text in the right cell), box rows at 15 cells, probe P3
   (does the box stay under a picture alone: B vs A, `boxPicOnly`), the door window
   modes on the DUDU (PiP stashed / launcher slot).
4. **SPI lock in the car task** (coredump boot 356): mitigated (car task paused during
   updates), the holder of the SPI lock unexplained — BACKLOG «Findings».
5. Wiki/BACKLOG: the catalog preview draws Info at 8 wide (Catalog.cpp colsFor).
