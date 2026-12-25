# carview — the 3D car

An Android library: the car, the road with moving lane marks, the lights,
the doors, the windows, the roof and the wheels, drawn by Filament
(`FilamentCarView`) from the bodies of `assets/carview/models.json` and their
.glb files. (The three.js page that once was a second engine is now only the
PC viewer, `tools/ccview`.) It has **no data source**:
the host app tells it what the car does, from whatever it reads (a canbox, a
board, a serial line). Icons and figures on top are the host's own views.

Used by MegaOpen Companion (`android/app`, `car/CarActivity.kt`); meant to be
dropped into BoardLauncher in place of its WebView page.

## Use

```kotlin
val car = FilamentCarView(context)
car.gfx = GfxParams(scale = 0.6f, fps = 30)  // what to draw; the presets: gfx/Resolve.kt
car.paint(Color.rgb(28, 56, 112), Finish.METALLIC, rims = Color.rgb(70, 72, 76))
car.lampTint(LampTint.COLD, position = LampTint.WARM)
car.onFps = { fps -> /* frames drawn in the last second */ }

// as often as the data comes; an equal state leaves the loop alone
car.set(CarState(
    speedKmh = 57f,
    steeringDeg = -30f,                     // the steering wheel, positive = left
    doors = setOf(Door.FL, Door.BOOT),
    lamps = Lamps(position = true, dipped = true, brake = false, reverse = false),
    indicatorLeft = true,                   // steady "on": the view blinks it
    hazard = false,
))
car.resetView()                             // the camera home (a double tap does it too)
```

Speed and steering ease between samples. Once motion and anti-aliasing settle and
pending work finishes, the view stops requesting display callbacks until a change.

Graphics (`gfx/`): the presets of `gfx.json` (low, mid, high, ultra and Auto) and the scenes of `scenes.json` are
resolved into `GfxParams`, one key per effect; `Post.kt` and `SceneRig.kt` put them into Filament. Auto steps up and
down by the frame's time and the heat (`Governor`, `Ladder`). All of it: `docs/design/companion-graphics.md`.
`paint` and `lampTint` apply at once; the host keeps the look (Companion: `CarLook`).

| `CarState` field | what it does |
| --- | --- |
| `speedKmh` | lane marks run, wheels turn |
| `steeringDeg` | front wheels turn, the road bends (ratio 15:1) |
| `doors` | FL, FR, RL, RR, BOOT open and close (eased) |
| `lamps` | position, dipped (+ beam on the road), main, fogFront, fogRear, brake, reverse |
| `indicatorLeft/Right`, `hazard` | amber lamps blink at 1.5 Hz |

Indicator signals that arrive as the blink itself (on/off pulses) need a
latch first: Companion's `IndicatorLatch` holds "on" 800 ms.

## Another car

A car is a `CarModel`: its `.glb`, its lamps `.glb` and its hinges. The car
`.glb`'s scene roots are the parts (`body`, `FL`, `FR`, `RL`, `RR`, `TG`,
`wFL`…`wRR`), their meshes named `<part>|<material>`; the colour menu changes
the `paint` and `rim` materials. x forward, y up, z right, ground at y = 0.

- `tools/glb_merge_parts.js in.glb out.glb` merges meshes per part and
  material (74 → 43 for the Mégane estate) — fewer draw calls.
- `tools/carview_assets.js` writes `road.glb` and the lamps file (positions
  read off the car model).

## Files

`src/main/assets/carview/`: the bodies (`models.json`: a full `.glb`, and a `mid` one for the weaker presets;
`AUTHORS.md` says whose they are), `megane_lamps.glb`, `road.glb`, `gfx.json`, `scenes.json`, `ibl/` (the
panoramas), `mat/` (our materials, compiled from `materials/*.mat` by `tools/carview_matc.py`; `--check`
says when one is stale). Filament 1.74.0 (`filament-android`, `gltfio-android`): Java only,
no Kotlin runtime pulled in.
