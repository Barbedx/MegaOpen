# Screen profiles: schema 2

Schema 1 (`docs/screen-profile.md`) plus four things the media and car screens
of #368 need. **Additive:** every schema-1 profile is a schema-2 profile
unchanged; a reader of schema 2 reads both, by the file's `schema`. Written
2026-12-13.

- Schema: `docs/screen-profile.schema-2.json`.
- MegaOpen's screens as a file of it: `docs/screen-profiles.default.json`
  (written by `node tools/gen_screens.mjs` from `web/preview/profiles.js`).

## What is new

### 1. A set of pictures a screen: `pictures`

```json
"pictures": [ { "name": "tape", "layers": [{ "src": "scene:tape" }] },
              { "name": "vu",   "layers": [{ "src": "scene:vu" }] } ]
```

Instead of `picture` (a profile has one or the other), up to 8 pictures; each
is a schema-1 picture (`layers`, `caption`, `number`, `layout`) with an
optional `name` (≤ 16) for the page and the menu. The first is shown first;
the owner steps through them (the gesture is still being agreed: the encoder
held). Which one is up is the board's state, not the profile's.

### 2. A picture made from live values: `gen:tiles`

```json
{ "src": "gen:tiles", "tiles": [ { "icon": "temp", "text": "{out_temp:num}°" },
                                 { "icon": "fuel", "text": "{fuel_level:num}L" } ] }
```

Up to 6 pairs "mini icon — value" drawn into the 48 × 48 bitmap, top first; a
layer like any other (it can be blended). `text` takes the placeholders of a
line; what is drawn is its first 6 characters (ASCII and `°`, anything else
`?`). `icon`: `temp` `fuel` `batt` `cool` `speed` `rpm` `range` `cons` `cabin`
`clock` `none`.

Layout, the same on the board and in the previewer: n rows of 48/n pixels; the
icon 8 × 8 at the left, centred in its row; the text flush right in the 5 × 7
font (a cell advances 6 columns, `:` 4). With 3 rows or fewer, a text that
fits 36 columns doubled is drawn doubled.

**Firmware:** `src/display/TilePane.h` — `TilePane::draw(const Tile*, n,
out)`, `Tile{Icon, const char* text}` with the text already resolved,
`TilePane::iconFromName()`. Pure; `pio test -e native -f test_tilepane`
compares it with the previewer's pictures byte for byte
(`test/test_tilepane/golden.h`). A picture with a `gen:tiles` layer is drawn
again when one of its texts changes.

### 3. Scene and bitmap names are open

`scene:<name>` and `bmp:<name>` take any `[a-z0-9_]{1,16}`; a name the board
does not know draws nothing. The board's scenes are `MediaPane::sceneName()`:
`media` `vu` `wave` `clock` `stars` `bounce` `rings` `spiral` `scope` `rain`
`radar` `life` `tape` `tunnel` `gmeter` `tryzub` `tryzubclock` `renault`
`cover` `custom` (`MediaPane::sceneFromName`), and `beat` (`BeatPane`).
`scene:cover` is the track's cover from Companion (48 × 48, one bit); laid
over a picture (`"blend": "copy"`), it shows while the track has one and is no
layer at all while it has none, so the picture under it stays (`box` and
`box_media_time` start with it over the cassette; owner, 2026-12-22).
Schema 1's `spectrum` is the spectrum of `media`; its `bmp:tryzub`,
`bmp:tryzub_clock`, `bmp:renault` are the scenes `tryzub`, `tryzubclock`,
`renault`. More scenes and still pictures (#369) are new names, nothing else.

Two of them carry the media screens of #368:

- `scene:tape`: the cassette, reels turning while it plays, the tape wound by
  the position (`MediaPane::Scene::Tape`).
- `scene:media`: elapsed / remaining, a progress bar (`Scene::Media`). This is
  where "0:00/3:45" goes: the picture's `caption` is 5 cells (the header's
  text field), so it holds the position alone.

### 4. `{media.dur}`

The track's length, `m:ss`, beside `{media.pos}`: `"{media.pos} / {media.dur}"`.

### 5. `{media.sub}` and no text twice (2026-12-22, the board ahead of the editor)

`{media.sub}` is the row beside the title: «artist - album», or the one the
track has, or nothing; never a bare « - ». The street screens use it.

The three texts reach every media screen already distinct
(`src/media/TrackFields.h`, applied where the sources fill the screen,
`UiMedia.cpp`): an artist that repeats the title is empty, an album that
repeats the title or the artist is empty (a single, a radio station, a
podcast). Compared as the glass shows them, whatever the case. So
`{media.artist}` and `{media.album}` may be empty where the player gave a
text: the row is then empty, not a repeat.

A line of one's own such as `"{media.artist} - {media.album}"`: when a
`{media.*}` in it comes out empty, the board drops a « - » left at the line's
start or end («Album», not « - Album»; `ScreenProfile.cpp` `resolve`). One in
the middle of a line stays. The editor's preview does not do this yet.

## The screens of #368 (`docs/screen-profiles.default.json`)

| id | mode | what | schema |
| --- | --- | --- | --- |
| `street` | street | «artist - album» (`{media.sub}`) / «track», the position as the picture's caption, `scene:beat` | 1 |
| `street_progress` | street | the same rows; pictures: `media` (both times and the bar), `beat`, `tape`, and #369's `waterfall`, `pulse`, `fireworks`, `abduction` | 2 |
| `box` | box | track / artist / album, each row moving its own way; pictures: `tape` (the cover over it when the track has one), `vu`, `media`, `beat`, and #369's `scope`, `ring`, `fire`, `warp` | 2 |
| `box_media_time` | box | track / artist / «1:23 / 3:45», `scene:tape` (the cover over it when the track has one) | 2 |
| `box_climate` | box | «CLIMATE -1C» (outside, in the title) · «Cabin now 21.5C» (the cabin sensor) · «Set 21.5C Fan 4» (the setpoint), the big thermometer (`icon:thermometer`) | 1 |
| `box_fuel` | box | FUEL · «Left 31L 420km» · «L/100 7.2/6.8», `icon:fuel` | 1 |
| `box_engine` | box | ENGINE · «Eng 88C In 24C» · «Battery 13.62V», `icon:battery` | 1 |
| `general` | box | MEGANE + clock · range · average; pictures: `gen:tiles` with 4 pairs, 6 pairs, 3 large, the thermometer, and #369's stills `bmp:cow_ufo`, `bmp:sunflower`, `bmp:night_road`, `bmp:tryzub_heart` (PaneArt's `kCowUfo`, `kSunflower`, `kNightRoad`, `kTryzubHeart`) | 2 |

`box_climate` reads three different signals: `out_temp` (outside, the car's
CAN broadcast), `cabin_temp` (the cabin SENSOR: the climate ECU's `21 C1`,
byte 9; `ClimDiag.h`: no broadcast frame carries it) and `clim_set` (the
SETPOINT the driver chose: `21 90`, 15.0–30.5). The last two and the fan come
only from the climate diagnostic read (off by default): without it they print
`--`. `clim_air_set` (0x374, broadcast) is the blown-air target, not either.

### «Test: text offset» (`test_offset`)

Panel menu › Service › «Test: text offset» (again = off): the street screen
with two full 15-cell rows beside a picture whose first ink, a 2 px bar, is
0, 1, 2 or 4 px in from the left edge (labelled; the right knob held and
turned steps them). Not of the profile file and not on the left knob's list;
a left-knob step leaves it. `src/display/ScreenTestOffset.inc`.

### Calibration: the caption's tail (`calib_caption`, `_up`, `_dn`)

For "0:00/3:45" as a caption: the panel draws five cells, the rest is to be
drawn as pixels at the picture's left edge (`src/display/CaptionTail.h`,
`CaptionTail::draw`). Where the caption ends against the picture is measured
on glass with these three screens (street mode, caption `12345`, rows of 8
pictures): picture `xN` draws "678" from column N (0..7) at row 32 + dy
(dy 0, -1, +1 a screen), the variant written in the corner. The scenes are
`scene:captail_x<0-7>_<m|z|p>`; the board draws them with
`CaptionTail::fromScene(name, out)` (true when the name is one of them) —
try it for a scene name `MediaPane::sceneFromName` does not know. Photos put
the sixth cell about 3 columns left of the bitmap, so a seamless tail may
not exist; the screen shows the nearest.

## For the firmware (#367)

A reader of schema 1 needs, for schema 2: `pictures` beside `picture` and an
index of the one shown; a layer source `gen:tiles` → `TilePane::draw` on the
resolved texts; `scene:<name>` through `MediaPane::sceneFromName` (and `beat`
→ `BeatPane`), an unknown name → no picture; `{media.dur}` in the placeholder
resolver. Nothing of schema 1 changes meaning.
