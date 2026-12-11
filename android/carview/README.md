# carview — the 3D car

An Android library: the car, the road with moving lane marks, the lights,
the doors, the windows, the roof and the wheels, in two engines behind one
Kotlin API (`CarDisplay`): `FilamentCarView` (native) and `CarView` (a
WebView with MegaOpen's three.js page `assets/carview/view`). Both draw the
bodies of `assets/carview/models.json` from the same .glb files; only the
drawing differs. It has **no data source**:
the host app tells it what the car does, from whatever it reads (a canbox, a
board, a serial line). Icons and figures on top are the host's own views.

Used by MegaOpen Companion (`android/app`, `car/CarActivity.kt`); meant to be
dropped into BoardLauncher in place of its WebView page.

## Use

```kotlin
val car = CarView(context)                 // or <ua.megaopen.carview.CarView> in XML
car.quality = Quality.LOW                   // weak head units: the page's eco model, 20 fps
car.paint(Color.rgb(28, 56, 112), Finish.METALLIC, rims = Color.rgb(70, 72, 76))
car.lampTint(LampTint.COLD, position = LampTint.WARM)
car.onFps = { fps -> /* frames drawn in the last second */ }

// as often as the data comes; equal states cost nothing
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

Quality maps to the page's graphics modes: LOW eco, MID standard, HIGH high.
The page keeps the look (colour, finish, rims, lamp tints) in its localStorage;
`paint` and `lampTint` write it and reload the page.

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

`src/main/assets/carview/`: `megane.glb` (see `AUTHORS.md`), `megane_sedan.glb` and
`megane_cc_open.glb` (~66k triangles each, `tools/glb_decimate.mjs`), `megane_lamps.glb`,
`road.glb`. Filament 1.74.0 (`filament-android`, `gltfio-android`): Java only,
no Kotlin runtime pulled in.
