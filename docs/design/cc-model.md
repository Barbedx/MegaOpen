# The Mégane II CC model (phase 1) — references and the way to it

Owner's ask (2026-12-10): the car view shows the owner's own car, a Mégane II
Coupé-Cabriolet phase 1 (2004, LHD), with full parity: the body, the roof up
and folded (animated), number plates. Before it, other ready models
selectable for an experiment (a hatch, a Mégane III).

## What the car is (sources below; to verify on the blueprints)

| | value | note |
| --- | --- | --- |
| length | ~4355 mm | auto-data, cararac agree |
| width | ~1777 mm (2026 with mirrors) | vehiclesizes |
| height | 1404 mm (auto-data) or 1458 (cararac) | 1458 may be the coupé's row |
| wheelbase | 2522 mm (auto-data) or 2625 (cararac) | 2625 is the hatch's; check |
| roof | two glass panels (3.15 mm heat-reflective), electro-hydraulic, by Karmann | fold into a "V" into the boot |
| roof time | ~21 s open, ~22 s close | reviews |
| phase 1 detail | a central catch above the windscreen, twisted and pulled by hand before the hydraulics | goauto 2004 review |
| boot | 490 l roof up, 190-211 l roof down | |

Unverified, to settle from owner videos or the workshop manual: the exact
order of the boot lid (it takes the roof, hinged at its rear end while the
roof goes in) and the panels, the rear parcel shelf's move.

Our current model (Grand Tour 2006) is **phase 2**: its headlamps, grille and
bumper differ from the owner's phase 1 car. Parity needs a phase 1 front.

## Where a model can come from

| way | what | cost | parity |
| --- | --- | --- | --- |
| buy | Swan3DStudios "Renault Megane CC (2003-2006)": phase 1, ~169k tris, mm scale, exterior detailed, basic interior; on [RenderHub](https://www.renderhub.com/swan3dstudios/renault-megane-cc-2003-2006), [CGTrader](https://cgtrader.com/3d-models/car/standard/renault-megane-cc-2003-2006), free3d ($100) | ~$100 | the body as is; the roof parts to split and rig (Blender, scripted), doors/boot as for the estate |
| free | 3D Warehouse "Renault Megane CONVERTIBLE" (2007, via the Princeton ModelNet mirror) | 0 | unknown quality, SketchUp; worth one look |
| model ourselves | the hatch/estate + the CC rear and roof from the [blueprints](https://www.the-blueprints.com/blueprints/cars/renault/9882/view/renault_megane_ii_coupe_cabriolet_2004/) | weeks | by scripts it ends "GTA 3"-like; needs a hand in Blender |

Recommendation: the bought model, then our pipeline: split into parts
(body, doors, boot lid, roof front panel, roof rear panel with the rear
glass), pivots from the roof's real kinematics, merge per part and
material, the author's materials, a CarModel with the roof hinges and a
`roof` state (0 up … 1 folded) in CarState, fed from the ESP32 LINK.

## For the experiment (free, CC BY, from Sketchfab; a login to download)

- [Megane MK2 2002-2009](https://sketchfab.com/3d-models/renault-megane-mk2-2002-2009-02e1c77abd4748cf8b8abe2db51b40b3) (hatch, phase 1, 340k tris)
- [Megane 2 Ph2 Privilege](https://sketchfab.com/3d-models/renault-megane-2-phase-2-privilege-rouge-vif-50740e1ed4ff4dfd8a246fccb7729f0f) (hatch, 470k tris)
- a Mégane III: [Renault Megane CC by niev](https://sketchfab.com/3d-models/renault-megane-cc-a59c90a2432c43e189d1581692e63fc9) (1M tris, CC BY)

Each goes through the same steps (parts, merge, materials, CarModel).

## The bought model in the view (2026-12-11, branch cc-bought)

Bought: Swan3DStudios "Renault Megane CC (2003 - 2006)", nine formats (3ds,
Blender 2.79, C4D R16, FBX, LightWave 11.6, Max 2012, Maya 2011, OBJ,
SketchUp 8) plus three JPGs (brake, bump, reflection), no licence file, no
.mtl. The OBJ is used: 101 named groups (each lamp's bulb/glass apart),
material names, text (nothing runs). 341k triangles (tyres 123k), inches,
X right, Y forward, Z up; LHD; wheelbase 2.53 m, length 4.37 m: the real
car's.

`tools/blender_rig_cc.py` OBJ → our layout (nodes in its header): splits
faces by place (doors L/R, the roof at the glass seam, the headliner, door
cards, side glass and its frames), pivots, decimates to ~92k triangles;
`tools/glb_author_materials.js` gives the author's materials, a material of
its own to each lamp node (opaque bulbs, see-through covers). 3 MB.

In the view (`CarModel.MEGANE_CC`, `CarScene`): doors FL/FR, `Door.HOOD`,
the boot (front hinge `TG`), the roof fold from `CarState.roofUp` (0 up … 1
stowed in 6 s: side glass down, the lid tips back on its rear hinge `TGR`,
`RR` swings back into the boot carrying `RF`, which folds under it, the lid
shuts; steps in `CarModel.Step`), the lamps from `CarModel.Glow` (side
lights, dipped, main, front/rear fog, brake + high brake lamp, reverse,
indicators/hazards front, side, rear). No model swap for this CC: it folds
itself. The car screen's existing test chips drive all of it (Hood added);
`am start ... --es test "doors=FL+HOOD,roof=down,lamps=pos+brake"`.

Next: the owner's video of the real fold to set the order and angles; the
licence; number plates; the vertical PiP (#315) takes the same CarModel.

## Number plates

A quad on each plate mount with a texture made on the device from the
owner's text (the Ukrainian format: white plate, blue UA band), set in the
car view's settings.

## Sources

- [auto-data: Mégane II CC](https://www.auto-data.net/en/renault-megane-ii-cc-generation-2150)
- [vehiclesizes: Mégane II CC](https://www.vehiclesizes.com/cars/renault/megane/megane-ii-cc-cabriolet-2003)
- [cararac: Mégane cabriolet 2003](https://cararac.com/spec/renault/megane/cabriolet-2003/)
- [GoAuto review 2004](https://www.goauto.com.au/car-reviews/renault/megane/coupe-cabriolet/2004-10-21/38384.html)
- [Auto Express: Mégane CC dCi 130](https://www.autoexpress.co.uk/car-reviews/39711/renault-megane-cc-dci-130)
- [Car and Driving video review](https://www.caranddriving.com/road-test-video-review.aspx?id=211225)
- [the-blueprints: Mégane II CC 2004](https://www.the-blueprints.com/blueprints/cars/renault/9882/view/renault_megane_ii_coupe_cabriolet_2004/)
