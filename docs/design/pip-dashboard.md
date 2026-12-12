# PiP dashboard: the 3D car on the head unit (plan)

Owner's ask, 2026-12-10. A mode of the Companion app (`android/`) for the
DUDU7's picture-in-picture window: a 3D Mégane that shows what the car does,
moving road marks under it, speed and boost. Proof of concept first; nothing
here is implemented yet. UI reference: `C:\Users\Andru\Downloads\Telegram
Desktop\BoardLauncher.apk` (owner's pick, "very close"); look at it before
the screen layout is drawn.

## The reference app (BoardLauncher.apk, looked at 2026-12-10)

Someone else's app (packages `ua.megane.hu`, `ua.board.audio`; not ours, no
licence seen): `assets/car/index.html` + `car.js` (three.js r162) in a
WebView with a JS bridge, `megane.glb` 4.8 MB = the same tonielpro520 Grand
Tour (164.5k tris), split by its author into `body`, doors `FL/FR/RL/RR`,
tailgate `TG`, wheels `wFL..wRR` (front ones steer). Has: body colour +
finish, rims, lamp colours (position/low/fog warm/cold), hazards, a road
with dashed marks in a shader moving with speed, "door open while moving"
warning, orbit. It shows the approach works on a head unit; its code and
its converted model are not ours to ship. MegaOpen does the same on its
own: the split from our CC BY copy in Blender, our own page.

Renderer choice changed: three.js in a WebView (like the reference) is the
first try, Filament only if the WebView is too slow.

## Decisions (owner, 2026-12-10, later the same day)

- In **Companion**. Renderer **Filament** (native), the author's full
  `megane.glb` (165k tris, his permission); meshes to be merged (74 → ~10)
  for draw calls. Not the WebView page.
- Data **from the head unit's canbox** through `com.syu.ms`
  (`car/SyuCanbus.kt`, no root, FYT units); the board only for what the
  canbox lacks (steering, fog, brake, boost, heater, roof). Not USB serial.
- Canbox codes (Raise RAV4, `k0.a3` in com.syu.ms 260929): speed 1031
  (km/h), doors 0 bonnet / 1 FL / 2 FR / 3 RL / 4 RR / 5 boot, lamps 137
  position, 135 dipped, 136 main, 141 left, 140 right; 143/144 free bits of
  `7D 01` (fog later?). Steering has no update code (reversing lines only).
- Step 1 DONE in code (not yet run on the DUDU): `SyuCanbus.kt`,
  `CarFrame.fromSyu/merge`, `CarFeed` (canbox 100 ms, board 500 ms on its
  own coroutine), `CarFrameTest`. Step 2: the Filament view. Step 3: PiP +
  FPS on the DUDU7.

## Renderer, again (owner, 2026-12-10 evening)
**2026-12-12 (1.12.18): the app draws with Filament only (owner, form #265); `CarView`, the engine setting and the page in the APK are gone. The three.js page is the PC viewer now (`tools/ccview`). What follows is the history.**


Filament as built looked poor next to the author's page ("GTA 3"): the owner
asked for the author's look. `CarView` is now BoardLauncher 1.27's three.js
page (`assets/carview/web`, the merged models) in a WebView behind the same
Kotlin API; seen in the emulator: 30 fps, reflections, city, road, beams,
doors and boot. `FilamentCarView` stays, experimental. Open: steering sign
(the page bent the road right for +250, Raise's +left), weak-unit speed
(Quality.LOW = the page's eco; its 2D page `index2d.html` is also there).

## Filament with the author's look (2026-12-10, late)

Owner: the glossy look of the page, but native (Filament), to fly on 2 GB
units. Done, from car.js' own values:
- materials: `tools/glb_author_materials.js` (car.js s_(): paint clearcoat
  1 / 0.03, metal, chrome, glass 0.8, lens 0.3, red, red3 …; one material
  per kind, 11 instead of 24, double-sided);
- the studio room of car.js Wb() (6 glowing panels, walls, floor) ray-cast
  into a cubemap on the device, prefiltered; diffuse = its 3-band SH (Env.kt);
  since 2026-12-12 a photographed studio instead (Poly Haven "Studio Small 08",
  CC0), prefiltered offline by cmgen into `carview/studio_ibl.ktx` (512 px, SH in
  the file, intensity 0.25; recipe in Env.kt): the 64 px room gave soft, plastic
  reflections and its panels clipped the paint's highlights;
- lights: white 1.6 from (3, 7, -5) with shadows, #BFD5FF 0.6 from (-6, 3, 5);
  ACES (ACESLegacy = three.js ACESFilmic), exposure 1.25; camera 30° from
  (4.6, 1.5, -5.4) to (0.1, 0.58, 0);
- glass glow as car.js: lens tint × f × 2.35, red #FF1A10 × (0.72 tail + 3.2 brake);
- the floor's reflection: the car mirrored under a see-through road (not on LOW);
- MSAA 4× on MID and HIGH (the page has none: the owner saw jagged lines).
Settings › «Рушій»: the page or Filament, to compare. Driving scene (owner:
no traffic): from 3 km/h the camera goes behind the car over 1.35 s (car.js
(-8.3, 3.1, 0) → (4.5, 0.6, 0)) and back 1.4 s after stopping; dashed lanes
and solid edges (2 m pieces) bend with the steering; a skyline arc 140 m ahead
(a procedural PNG); the mirror floor hides while driving. Rear halos dropped
(the owner: the glass glow alone looks right); brake glow 1.0 (brighter turns
orange under ACES). Live controls on screen from the start (speed, steering,
auto drive, car data, doors, lamps, indicators); the tune button hides them.
Start race fixed: 30 frames drawn after a new surface (5/5 cold starts drawn).

## Next (owner, 2026-12-10)

1. The Mégane II **CC, phase 1**: full parity with the real car, the roof
   folded and up (animated). References found by Claude (photos, blueprints,
   other models); base: the hatch/estate front, the CC rear and roof modelled.
2. For an experiment: other ready models to choose from (a hatch, a Mégane III).
3. **Number plates**: the owner's own plate text on the model (a texture made
   on the device from the text).

## Built (2026-12-10) — ready for the car test

- `android/carview`: the module (README there). Filament 1.74.0 (the last
  one without the Kotlin 2.4 stdlib; the project is on Kotlin 1.9), only
  `filament-android` + `gltfio-android`. `CarView` + `CarState`, the road
  and lamps from `road.glb` / `megane_lamps.glb`, own orbit (drag, pinch,
  double tap), draws only while something moves, quality LOW/MID/HIGH.
- Companion: `car/CarActivity.kt` (own task and launcher icon «MegaOpen
  3D», PiP 16:10, auto PiP on leaving), `CarFeed` (canbox 100 ms, board
  400 ms, indicator latch 800 ms), `CarPrefs` (colour, finish, rims, lamp
  tints, quality, fps, auto PiP), a button on Home.
- Built locally (Gradle 8.9, SDK 34 in `C:\Users\Andru\Android`): tests,
  lintRelease, assembleRelease pass. Debug build = package
  `ua.megaopen.companion.dev`, installs beside the released app.
- Not seen running yet: no head unit or emulator here. Lighting values
  (sun 95 klx, SH sky 28 klx, exposure 16/125/100) are first guesses.

Without data (the emulator, a parked car): Settings › «Демо: вигадана
поїздка» (CarDemo, a 40 s loop) or the ⚙-row's «Перевірка вручну» panel:
every door, lamp, indicator, hazards, speed and steering sliders; while it
is on the car shows the panel, not the sources. The debug build carries
x86_64 too, for the PC emulator (AVD in `C:\Users\Andru\Android`).

### Car test checklist

1. Install `MegaOpen-Companion-3D-dev.apk`, open «MegaOpen 3D».
2. The car shows; drag turns it, pinch zooms, double tap resets. fps in the
   corner (MID: up to 30).
3. Source line says «канбокс» with the ignition on (else com.syu.ms did not
   take the registration: note what it says).
4. Each door, the boot: opens on the model. Position / dipped / main: the
   lamps light (dipped and main also light the road).
5. Indicators and hazards blink steadily (not doubled, not stuck).
6. Drive: lane marks run with the speed; steering bends them and turns the
   front wheels the right way (else flip the sign in `CarFrame.state`).
7. With the board: fogs, brake, reverse, handbrake chip.
8. PiP: the round PiP button, then Home: the window keeps drawing; fps there.
9. Settings: colours, finish, quality LOW on a weak unit.

## Shared module (owner, 2026-12-10)

The car view becomes an Android library module `carview` (Filament view,
`SyuCanbus`, `CarFrame`), used by Companion and by the author's
BoardLauncher (the owner gets its source from the author). Our own signals
live in it; what the launcher needs is passed to it.

Meshes merged per (part, material name): `tools/glb_merge_parts.js`,
74 → 43 meshes, same triangles and bounds per part (checked in Blender
2026-12-10), node names kept (`body`, `FL`…, `<part>|<material>`), so the
author's `car.js` reads it as before. All four of his models in
`art/pip/merged/`; Companion's `assets/car/megane.glb` is the merged one.

## Step 0: the PoC (first, before anything below)

The question it answers (owner, 2026-12-10): can such an app run on the
DUDU7 at all, smooth, fast and good-looking, with a real car model? Only if
yes does the rest of this plan go ahead; then the CC model is drawn, made
or bought.

- Model: the estate,
  [2006 Renault Mégane Grand Tour](https://sketchfab.com/3d-models/none-0e5443d16a374c349e54f29acdcd7b8f)
  (tonielpro520, Sketchfab, downloadable, CC BY, 165k tris). Optimised in
  Blender: decimate, merge materials, bake textures (KTX2/compressed),
  Draco/meshopt in the `.glb`. Try two levels: ~150k and ~50k tris.
- App: a bare PiP screen in Companion (or a throwaway app): the model,
  orbit by finger, road marks moving with a fake speed, one door clip, the
  indicators blinking. Fake data first; the board's signals after it runs.
- Measure on the DUDU7, in PiP and full screen:
  - FPS steady at 30 (target 60 full screen), no stutter while orbiting;
  - first frame after opening < 2 s;
  - memory (app PSS) and CPU/GPU load; the launcher and navigation beside
    it must not slow down; the head unit's temperature after 30 min;
  - how it looks: lighting (IBL), shadows under the car, anti-aliasing.
- Outcome written here: works / works at N tris / does not, and what
  limits it. Then the owner chooses: draw the CC in Blender, adapt a free
  model, or buy one.

## The 3D model

- PoC: a free Mégane II body from Sketchfab, CC BY (credit the author in
  Про програму). Low poly is fine to start; hatch, sedan or estate will do.
  - [Megane MK2 2002-2009](https://sketchfab.com/3d-models/renault-megane-mk2-2002-2009-02e1c77abd4748cf8b8abe2db51b40b3) (szymonpasterczyk, Ph1, 340k tris: decimate)
  - [Megane MK2 RS 5-door](https://sketchfab.com/3d-models/renault-megane-mk2-rs-5-door-2002-2009-377be20763bc4abc821bcad8bcdf993e) (same author, 57k tris)
  - [Megane 2 Ph2 Privilege](https://sketchfab.com/3d-models/renault-megane-2-phase-2-privilege-rouge-vif-50740e1ed4ff4dfd8a246fccb7729f0f) (azul88007, 470k tris, textured)
- Later: the CC body done in Blender over the hatch (front and cabin kept;
  doors, roof, rear wings, boot lid redone from the
  [CC 2004 blueprints](https://the-blueprints.com/blueprints/cars/renault/9882/view/renault_megane_ii_coupe_cabriolet_2004)).
  The paid Swan3DStudios CC model ($100 on free3d / RenderHub) only if the
  author confirms separate doors/roof with pivots and the refund terms suit.
- Separate objects with pivots on the hinges: 4 doors (2 on the CC), boot,
  bonnet, roof (CC, later). Light parts as own meshes/materials: dipped, main,
  indicators L/R, front fog, rear fog, tail/position, brake, reverse.
- Budget for the DUDU7 GPU: ≤ 100-150k tris, baked textures, one `.glb` with
  named animation clips (`door_fl_open`, `boot_open`, `roof_fold`, ...).

## Features (PoC order)

1. **Lights** on the model: dipped, main, indicators, hazards (both
   indicators together), front/rear fog, position, brake, reverse.
   Signals exist: `SIG_LIGHT_DIPPED/MAIN/POS`, `SIG_IND_LEFT/RIGHT`,
   `SIG_FOG_FRONT/REAR`, `SIG_BRAKE`, `SIG_REVERSE`. Hazards = both
   indicators latched in the same blink; check the latch
   (`docs/megane-can-ids.md`, "Indicators need a latch").
2. **Doors and boot** open/close with the clip: `SIG_DOOR_FL/FR/RL/RR`,
   `SIG_BOOT`, `SIG_BONNET`.
3. **Road marks** at the sides scroll with `SIG_SPEED`; they bend with
   `SIG_STEERING` (0x0C2, 0.1°/LSB). Stop when speed is 0.
4. **Speed** in figures and **boost** as a live graph (last ~30 s).
   Boost has no signal yet: needs a source (MAP from the ECU over diag is
   not on the allowlist; a MAP sensor on the board's ADC or the ESP32 LINK
   is the other way). Open question for the owner.
5. **Touch**: drag to orbit the car, pinch to zoom, double tap resets.
6. **Status icons next to the car**: lights forgotten, handbrake, heater
   (ТЕН), tyre warning, doors.
7. **Roof** (CC): not on CAN. `SIG_ROOF_POS`/`SIG_ROOF_FAULT` exist in the
   table but have no CAN source here; from the ESP32 LINK later. Backlog,
   low priority.
8. **Settings screen**: which features show, units, colours, model choice,
   graph span, PiP size/FPS.

## Data path

Board → Companion over the link it already has (USB / BLE / WiFi,
`docs/design/companion-app.md`): a signals channel at ~10-20 Hz for the
fast ones (speed, steering, boost), on change for the rest. The values are
the board's `State` (the same set the Raise UART feed is built from), not a
second decode of the UART bytes on the head unit.

Renderer: SceneView (Filament) in a `SurfaceView`, 30 FPS cap, low
resolution in PiP; pauses when the window is hidden.

## Signal fixes the dashboard needs (firmware)

- **Handbrake and lights-off warnings fire only when moving**
  (`src/vehicle/Derived.cpp:194` `safety()`, speed bands). Owner: wrong. A
  car with the handbrake up does not move, so wait for the *intent* to move:
  a gear engaged (`SIG_GEAR` / not `SIG_NEUTRAL`) + clutch released
  (`SIG_CLUTCH`) or throttle pressed (`SIG_THROTTLE`), engine running
  (`SIG_RPM`). Lights: warn at once on that intent (and when dark,
  `SIG_SUN_LUX`), not after the car gets up to speed.
- **iTPMS review** (`src/vehicle/Itpms.*`, `SIG_TYRE_*`, `SIG_WHEEL_*`):
  what it can really tell, wheel slip from the wheel-speed spread, tyre
  pressure estimate quality; show it on the dashboard.
- **Heater (ТЕН, PTC) signal**: unknown whether this car has one and when it
  runs. Expected: engine running + blower on (`SIG_CLIM_BLOWER`) + coolant
  (`SIG_ENG_TEMP`) under a threshold; off above it or after a time. Find out
  whether a CAN frame or the climate diag read (`21 Cx` on 0x744, already
  allowed) shows it; until then a derived "probably on" signal.

## Open questions for the owner

- Boost source (see feature 4).
- Which layout parts of BoardLauncher to follow.
- Does the PiP mode live in Companion or as its own small app.
