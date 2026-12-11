# The owner's CC, scanned (iPhone) — for checking the car view's model

Put the scans here (not committed if large; `*.usdz`, `*.glb`, `*.obj` are ignored by size, add what you keep):

| file | the roof |
| --- | --- |
| `scan_closed.*` | closed |
| `scan_open.*` | stowed |
| `scan_mid.*` | half way (the fold: for the later roof animation) |

Compare with the car view's models (`android/carview/src/main/assets/carview/megane_sedan.glb` = roof closed,
`megane_cc_open.glb` = stowed):

    blender -b --factory-startup --python tools/blender_scan_compare.py -- art/cc-scan/scan_closed.usdz \
        android/carview/src/main/assets/carview/megane_sedan.glb out/closed [scale|-] [rot_z_deg]

It scales the scan to the model's length, stands it on the ground, centres it, and writes side / front / rear 3/4 / top
views of the scan and of the model; `python tools/scan_overlay.py out/closed` then overlays them (both grey, scan only red,
model only cyan).
The scan's front must look to +x; turn it with `rot_z_deg` (90, 180, ...) when it does not.
Check the nose (lamps, bumper), the tail (lid length, lamps) and the roof line first: what the car view still gets wrong.
