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

## The screens of #368 (`docs/screen-profiles.default.json`)

| id | mode | what | schema |
| --- | --- | --- | --- |
| `street` | street | «artist - album» / «track», the position as the picture's caption, `scene:beat` | 1 |
| `street_progress` | street | the same rows; pictures: `media` (both times and the bar), `beat`, `tape` | 2 |
| `box` | box | track / artist / album, each row moving its own way; pictures: `tape`, `vu`, `spectrum`, `wave`, `beat`, `media` | 2 |
| `box_media_time` | box | track / artist / «1:23 / 3:45», `scene:tape` | 2 |
| `box_climate` | box | CLIMATE · «Out -1C In 22C» · «Set 22C Fan 4», the big thermometer (`icon:thermometer`) | 1 |
| `box_fuel` | box | FUEL · «Left 31L 420km» · «L/100 7.2/6.8», `icon:fuel` | 1 |
| `box_engine` | box | ENGINE · «Eng 88C In 24C» · «Battery 13.62V», `icon:battery` | 1 |
| `general` | box | MEGANE + clock · range · average; pictures: `gen:tiles` with 4 pairs, 6 pairs, 3 large, and the thermometer | 2 |

`box_climate`'s cabin temperature, setpoint and fan come from the climate
diagnostic read (off by default): without it they print `--`.

## For the firmware (#367)

A reader of schema 1 needs, for schema 2: `pictures` beside `picture` and an
index of the one shown; a layer source `gen:tiles` → `TilePane::draw` on the
resolved texts; `scene:<name>` through `MediaPane::sceneFromName` (and `beat`
→ `BeatPane`), an unknown name → no picture; `{media.dur}` in the placeholder
resolver. Nothing of schema 1 changes meaning.
