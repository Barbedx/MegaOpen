# The car view's files

BoardLauncher's page (`web/index.html`, `car.js`, the 2D page) was removed on
2026-12-11: the WebView engine is MegaOpen's own page `view/`. Its lighter
estates (`web/megane_eco/standard/ultra.glb`), which nothing loaded, went on
2026-12-12.

`megane.glb` beside this file is the author's conversion (body, doors FL/FR/RL/RR,
tailgate TG, wheels; four detail levels) of "2006 Renault Mégane Grand Tour"
by tonielpro520, https://sketchfab.com/3d-models/0e5443d16a374c349e54f29acdcd7b8f,
CC BY 4.0, with meshes merged per part and material by `tools/glb_merge_parts.js`.

`megane.glb`, `megane_lamps.glb` and `road.glb` beside this file are for
`FilamentCarView` (experimental): the same model, MegaOpen's lamps and road
(`tools/carview_assets.js`).

`megane_sedan.glb`, `megane_cc_open.glb`: "Renault Megane 2 Phase 2 sedan" by azul88007,
https://sketchfab.com/3d-models/renault-megane-2-phase-2-sedan-0b6392dcfbf74641afa77e6e7caa1f01,
CC BY 4.0; rigged by `tools/blender_rig_sedan.py`, the CC cut by `tools/blender_cut_roof.py`.
Both are thinned for weak head units by `tools/glb_decimate.mjs` (meshopt simplifier,
~130-146k → ~66k triangles each; nodes, pivots and materials unchanged): the same
changes were made to both, so the roof state can be switched without the car jumping.

`megane.glb` here (authored materials: `tools/glb_author_materials.js`) is the
estate for both engines (Filament, WebView).

`megane_l1.glb`, `megane_cc_l1.glb` and `megane_cc_l2.glb` (the race's other cars) are `megane.glb` and `megane_cc.glb` (below) thinned for weaker head units
by `tools/glb_decimate.mjs` (2026-12-25; what is seen gave up less than the cabin and the underside; nodes, pivots
and materials unchanged): modified copies under the same terms as their originals.

`mat/*.filamat` are MegaOpen's own materials, compiled from `android/carview/materials/*.mat` by
`tools/carview_matc.py`.

`models.json` lists every body the app draws (Filament) and the PC viewer
(`tools/ccview`) shows.

`megane_cc.glb`: Swan3DStudios "Renault Megane CC (2003 - 2006)", bought by the
owner 2026-12-11; its author allowed it to be published openly (2026-12-11).
Built from its OBJ by `tools/blender_rig_cc.py` + `tools/glb_author_materials.js`;
its sources stay in the private repo megaopen-assets, with `owner.json` (the
owner's number plate, personal), which a build takes when it has the checkout.

The sedan and CC models' rear is reworked towards the phase 1 CC (2003-06) by `tools/blender_ph1_rear.py`
(MegaOpen's own work on the CC BY model above): new tail lamps (a wedge with the round clear disc), the Renault
diamond and lettering in chrome, the third brake lamp on the lid, and, for the CC with its roof stowed, a long rear
deck. Shapes were taken from photos of 2005-08 CCs on Wikimedia Commons (CC BY 2.0 / CC BY-SA 3.0 / CC0; not
included here) and the-blueprints.com's 2004 drawing (reference only).
The nose likewise (`tools/blender_ph1_front.py`): phase 1 headlamps (wedge, round projector and reflector) and
long grille bars with slat lines instead of the facelift sedan's. The bumper's shape is still the sedan's.

`ibl/*.webp`: the light, reflections and skies of the lighting scenes (`scenes.json`, `Env.kt`),
2k HDR panoramas from Poly Haven, all CC0 1.0 (https://creativecommons.org/publicdomain/zero/1.0/:
no attribution required, credited anyway), downloaded 2026-12-13 (the 2k `.hdr`, md5 checked
against api.polyhaven.com) and turned into RGBM WebP by `tools/ccview/make_env.py <hdr> <webp>`:

| file | panorama | author | source |
| --- | --- | --- | --- |
| `ibl/studio.webp` | Studio Small 08 | Sergej Majboroda | https://polyhaven.com/a/studio_small_08 |
| `ibl/day.webp` | Kloofendal 48d Partly Cloudy | Greg Zaal | https://polyhaven.com/a/kloofendal_48d_partly_cloudy |
| `ibl/dusk.webp` | Venice Sunset | Greg Zaal | https://polyhaven.com/a/venice_sunset |
| `ibl/night.webp` | Moonless Golf | Greg Zaal | https://polyhaven.com/a/moonless_golf |
| `ibl/rain.webp` | Shanghai Bund | Greg Zaal | https://polyhaven.com/a/shanghai_bund |
| `ibl/quay.webp` | Venice Dawn 1 | Greg Zaal, Rico Cilliers | https://polyhaven.com/a/venice_dawn_1 |
| `ibl/winter.webp` | Snow Field | Sergej Majboroda | https://polyhaven.com/a/snow_field |
| `ibl/garage.webp` | Autoshop 01 | Oliksiy Yakovlyev | https://polyhaven.com/a/autoshop_01 |

`rain.webp` was added 2026-12-25 the same way.

The app filters each on the device into a 512 or 256 px reflection cube. Until 2026-12-13 the
studio was `studio_ibl.ktx`, the same panorama prefiltered offline by cmgen (8.4 MB).
