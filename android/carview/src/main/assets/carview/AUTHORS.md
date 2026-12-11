# The car view's files

`web/` (`index.html`, `car.js`, `index2d.html`, `car2d.js`, `drive2d/`) is
BoardLauncher's 3D car page (packages `ua.megane.hu`, `ua.board.audio`, its
version 1.27), used as it is with its author's permission, given to the
MegaOpen owner on 2026-12-10; MegaOpen and BoardLauncher are developed
together for Mégane II owners. `car.js` bundles three.js r162 (MIT).

The `.glb` files in `web/` are the author's conversion (body, doors FL/FR/RL/RR,
tailgate TG, wheels; four detail levels) of "2006 Renault Mégane Grand Tour"
by tonielpro520, https://sketchfab.com/3d-models/0e5443d16a374c349e54f29acdcd7b8f,
CC BY 4.0, with meshes merged per part and material by `tools/glb_merge_parts.js`.

`megane.glb`, `megane_lamps.glb` and `road.glb` beside this file are for
`FilamentCarView` (experimental): the same model, MegaOpen's lamps and road
(`tools/carview_assets.js`).

`megane_sedan.glb`, `megane_cc_open.glb`: "Renault Megane 2 Phase 2 sedan" by azul88007,
https://sketchfab.com/3d-models/renault-megane-2-phase-2-sedan-0b6392dcfbf74641afa77e6e7caa1f01,
CC BY 4.0; rigged by `tools/blender_rig_sedan.py`, the CC cut by `tools/blender_cut_roof.py`.
