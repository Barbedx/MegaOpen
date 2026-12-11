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
Both are thinned for weak head units by `tools/glb_decimate.mjs` (meshopt simplifier,
~130-146k → ~66k triangles each; nodes, pivots and materials unchanged): the same
changes were made to both, so the roof state can be switched without the car jumping.

`megane.glb` here (authored materials: `tools/glb_author_materials.js`) and
`web/megane.glb` (the raw conversion; the page authors its materials itself) are the
same model for two engines (Filament, WebView), not copies; `web/megane_eco.glb`,
`_standard` and `_ultra` are the page's detail levels.

The sedan and CC models' rear is reworked towards the phase 1 CC (2003-06) by `tools/blender_ph1_rear.py`
(MegaOpen's own work on the CC BY model above): new tail lamps (a wedge with the round clear disc), the Renault
diamond and lettering in chrome, the third brake lamp on the lid, and, for the CC with its roof stowed, a long rear
deck. Shapes were taken from photos of 2005-08 CCs on Wikimedia Commons (CC BY 2.0 / CC BY-SA 3.0 / CC0; not
included here) and the-blueprints.com's 2004 drawing (reference only).
The nose likewise (`tools/blender_ph1_front.py`): phase 1 headlamps (wedge, round projector and reflector) and
long grille bars with slat lines instead of the facelift sedan's. The bumper's shape is still the sedan's.

