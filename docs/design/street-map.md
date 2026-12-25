# The street map (Companion)

Owner, 2026-12-25: a map from above "like in GTA" first, then the 3D city; the online map
already exists, take a ready one. Chosen then: OpenFreeMap's tiles, a style started from sickmaps, MapLibre
Native, the whole of Mazowieckie, no internet, our own icons. The 3D city and the game are other documents.

## 1. What it is made of

| part | what | licence |
| --- | --- | --- |
| the data | OpenStreetMap as OpenFreeMap's weekly planet (`tiles.pmtiles`, OpenMapTiles schema), cut to the voivodeship and thinned by `tools/map_pack.py`: 143 MB, zooms 0-14 | ODbL (the file stays under it), CC BY for the schema: `© OpenStreetMap contributors · © OpenMapTiles · OpenFreeMap` is on the big map and on the settings page |
| the engine | MapLibre Native 13.0.2, the OpenGL build (`android-sdk-opengl`): the last one this project's Kotlin 1.9 reads | BSD-2 |
| the look | `assets/map/style.json` + `palettes.json` (day, night), the start of the colours is sickmaps `gta-v` | MIT |
| the letters | Noto Sans Regular and Bold, three ranges of glyphs (Latin, Polish, dashes and quotes), `assets/map/glyphs` | OFL 1.1 (texts: `assets/map/LICENSES.txt`) |
| the icons, the arrow | drawn by us (`StreetMap.kt` `icons`, `drawable/map_arrow.xml`) | ours |

Nothing of Rockstar's is in it: no picture, no font, no name.

## 2. On the screen

- **The round map** over the 3D car (the «Машинка» section and the car's own full screen, at the left): streets and
  a few icons, no names. A tap opens the big one. Off: Settings › «Карта».
- **The big map** (`car/map`): tilted, houses in 3D from zoom 14.5, names, road numbers, fuel, hospitals, police,
  stations. It turns the way the car goes, or stands north up (the button, kept). A finger moves
  it; a button brings it back to the car. The faster, the further it stands (`Here.zoom`).
- Dark with the car's side lights or beams on, as the scene «Як надворі».
- The car is the last fix of the receiver (`AppGraph.here`, `map/Here.kt`), once a second; the arrow and the camera glide
  to where the car will be in a second. Slower than 1.5 m/s the course holds still.
- The demo (dev mode, `--ez demo true` in a debug build) drives round ten kilometres of Warsaw's middle.
- Frames: 30 a second big, 15 round, 8 with the head unit too hot (SEVERE). **Not measured on a head unit: fps, memory, heat.**

## 3. The file

Not in the APK: `no_backup/map/map.pmtiles`. Settings › «Карта» gets it once:

- **Download**: the asset of our own GitHub release named in `MapFile` (name, size, SHA-256); goes on where it broke off.
  The release `map-20261214` is **not published yet** (it needs the owner's word): until then the button says so.
- **From a file**: a `.pmtiles` picked on the head unit (a USB stick), checked by its header.

A new file: run the two commands at the top of `tools/map_pack.py`, publish the result as a release that is not
«latest» (`gh release create map-YYYYMMDD --latest=false`), change `MapFile`'s name, tag, size and hash.

## 4. Privacy

The place stays in the app's memory and on this screen. MapLibre is told there is no network
(`MapLibre.setConnected(false)`), the style has no web address in it (`StreetMapTest`). No coordinate goes to the log.
The file covers a whole voivodeship and so says nothing about where the car goes.
