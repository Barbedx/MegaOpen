# The car view's files

BoardLauncher's page (`web/index.html`, `car.js`, the 2D page) was removed on
2026-12-11: the WebView engine is MegaOpen's own page `view/`. Its author's
lighter estates stay in `web/` (`megane_eco.glb`, `megane_standard.glb`,
`megane_ultra.glb`, the same model with fewer triangles).

The `.glb` files in `web/` and `megane.glb` beside this file are the author's conversion (body, doors FL/FR/RL/RR,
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

`megane.glb` here (authored materials: `tools/glb_author_materials.js`) and
`web/megane.glb` (the raw conversion; the page authors its materials itself) are the
same model for two engines (Filament, WebView), not copies; `web/megane_eco.glb`,
`_standard` and `_ultra` are the page's detail levels.

`models.json` lists every body both engines draw. `view/` is MegaOpen's own
page for the WebView engine (three.js r170, MIT, in `view/vendor/three`).
`megane_cc.glb` (Swan3DStudios, paid) is not in this repo: builds take it from
the private repo megaopen-assets (android/carview/build.gradle.kts).
