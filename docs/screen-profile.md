# Screen profiles: the contract (schema 1)

A **screen profile** is one AFFA3 panel screen as data: which panel screen
(`mode`), its text rows with car values in them, the picture and its layers,
how the rows move. The screen editor (`web/preview`, branch
`feat/screen-editor`) writes profiles; the board reads them and draws them
with AffaDisplay. Both sides follow this page.

- Schema: `docs/screen-profile.schema.json` (JSON Schema 2020-12).
- Examples: `docs/screen-profiles.example.json` (music, car, street, box, one
  of the owner's own).
- **`schema` is 1.** After this commit any change of shape or meaning is a new
  number, written here with what changed. A reader refuses a file whose
  `schema` it does not know.

Written 2026-12-13 against AffaDisplay v2.2.0. Nothing in a profile is a frame
byte: a mode names library calls, the library builds the bytes.

## The file

```json
{ "kind": "megaopen-screen-profiles", "schema": 1, "affaDisplay": "v2.2.0", "profiles": [ ... ] }
```

`affaDisplay` says which library tag the editor previewed against; the board
does not act on it.

## A profile

| field | what |
| --- | --- |
| `id` | `[a-z][a-z0-9_]{0,23}`. A `Cfg::ScreenMode` id (`music`, `car`, `caricon`, `street`, `box`, `box_engine` … `box_drive`, docs/design/screens.md) is that screen redrawn; any other id is the owner's own screen |
| `name` | for the page and the menu, ≤ 40 |
| `mode` | the panel screen, table below |
| `lines` | the text rows, top first; how many and how wide depends on the mode |
| `picture` | the 48 × 48 picture: layers, caption; only in modes that have one |
| `options` | the mode's own fields |
| `popup` | a `74` popup over the screen |
| `timing` | send rates |

Unknown fields are an error (`additionalProperties: false`), so a typo is not
silently dropped.

## Modes

Cells are panel characters. "Sent" is what the frame carries, "seen" what the
glass shows; a line is laid out on the **seen** width.

| `mode` | AffaDisplay call | lines × seen cells | picture | proof (AffaDisplay README) |
| --- | --- | --- | --- | --- |
| `text` | `setTextStyled` (`77`) | 1 × 8 | yes | CAP |
| `street` | `showNavStreet` (`B3`) + `showNavPicture` | 2 × 15 | yes, with caption | CAP / FW; longer than `>`+14: OWN |
| `info` | `showInfoMenu` (`76` × 3) | 3 × 8 | yes, with caption | CAP |
| `box` | `showTextBesidePicture` (`21 05 FF 50 90 49`) or, `options.header: "guidance"`, `showTextBesideGuidance` (`FF 01 00 49`) | 3 × 15 (17 sent) | yes | FW / CAP |
| `full` | `showFullscreenText` (`21 05`) | 3 × 22 | no | CAP |
| `msgbox` | `showMessageBox` (`21 05` + buttons) | 2 × 22, `options.buttons` 1–2 × 6 | no | CAP |
| `menu` | `showMenuIcon` (`21 01`) + `highlightItem` | 2 × 20, `options.title` 26 | no | CAP |
| `list` | `showMenuN` + `selectMenuItem` | up to 10 × 26 | no | CAP (4, 6 items), FW |
| `speller` | `showSpeller` (`21 03`) | 1 × 31 (the typed text) | no | FW |
| `code` | `setText` with a blinking digit (`B0..B9`) | 1 × 4 digits | yes | glass (MegaOpen RadioCode) |
| `clock` | `setTime` (`56`) | 1: `HH:MM` or `{clock}` | no | CAP |

`street`: the panel wraps one text at 15 cells itself. Line 1 is padded to its
width (15 minus the prefix) and line 2 appended; an empty line 2 sends line 1
alone (up to 63 characters, the panel wraps it).

`box`: the first line is the title (the panel draws a rule under it). The
library centres each row in 17; the glass shows 16 and the 16th touches the
vertical line (BACKLOG 2026-12-12), so the contract's width is 15.

## A line

```json
{ "text": "{eng_temp:row}", "anim": "static", "stepMs": 700, "leadMs": 1200, "blink": false, "blinkMs": 500 }
```

Order of work, each time the screen is built: placeholders → animation window
→ blink → the library call (which transliterates and cuts).

### Placeholders

| form | gives | example (eng_temp = 88, batt_v = 1362) |
| --- | --- | --- |
| `{name}` | the value with its unit, `MenuUi::signalValue` | `88C`, `13.62V`, `on` |
| `{name:N}` | the same fitted to N cells (1–9): decimals dropped, rounded, the unit kept | `{batt_v:5}` → `13.6V` |
| `{name:num}` | the number alone, with the signal's decimals | `13.62` |
| `{name:label}` | the driver's word, `MenuUi::label` (≤ 8) | `Coolant` |
| `{name:row}` | `MenuUi::signalRow` on the line's seen width: label left, value flush right. Must be the whole line | `Coolant     88C` |
| `{media.title}` `{media.artist}` `{media.album}` `{media.pos}` | now-playing from the media router; `pos` is `m:ss` | `Obijmy`, `1:23` |
| `{clock}` | the board's clock, `HH:MM` | `12:57` |
| `{XX}` | one raw panel byte, two hex digits (`{B8}{B9}` the ticked box, `{B3}` a blinking 3) | |

`name` is a `Vehicle::Meta` name (`src/vehicle/Signals.cpp`: `speed`,
`eng_temp`, `batt_v`, user signals too). The value is the signal's scaled
integer printed with `Meta.decimals` and `Meta.unit`; a boolean is `on` /
`off`. No value or one older than `MenuUi::STALE_MS` prints `--`. The `?` the
panel menu adds to an unverified decode is **not** added (as on the car
screen). A name that is not a signal stays as typed, braces included. No
signal is named with two hex digits, so `{XX}` cannot clash.

### Animation

The line after placeholders is `s`, the seen width `w`, `t` the time since the
screen (or the text) appeared, `k = max(0, floor((t - leadMs) / stepMs))`.

| `anim` | shown |
| --- | --- |
| `static` | `s` cut to `w` |
| `left` | the buffer `pad(s, w) + 3 spaces`, doubled, from offset `k mod L`, `w` cells (L = the buffer's length) |
| `right` | the same from offset `(L - k mod L) mod L` |
| `ping` | `span = |w - len(s)|`, `o` runs 0 → span → 0 with `k`; a long `s` shows `s[o .. o+w)`, a short one is `s` shifted right by `o` |

`blink: true`: the line (after its animation) is shown for `blinkMs`, blank
for `blinkMs`. `stepMs` and `blinkMs` are at least 500: text goes to the glass
only when it changes and not more often than `timing.textMs` (UiTask's
`TEXT_FLOOR_MS` / `BOX_TEXT_MS`, 1.20.1).

## The picture

```json
{ "layers": [{ "src": "oem:block:96" }, { "src": "oem:block:100", "blend": "or" }], "caption": "{fuel_level:5}", "layout": "guidance" }
```

Layers, bottom first, into one 48 × 48 1-bpp bitmap (288 bytes, MSB left, 6
bytes a row): the first is copied, each next one meets it with its `blend`,
the firmware decoder's four: `copy`, `or` (default), `xor`, `and`.

| `src` | what |
| --- | --- |
| `oem:box:N` (0–7), `oem:block:N` (0–160) | the Carminat image's built-in pictures, `affa::carminat::oemPicture(PictureSet, N, bmp, Blend)`; the catalogue is AffaDisplay `docs/oem-pictures.json` |
| `icon:thermometer` `battery` `fuel` `gauge` `play` `pause` `clock` | MegaOpen's `CarIcon` |
| `scene:beat` `spectrum` `vu` `wave` `stars` | the moving pane (`BeatPane`, `MediaPane` scenes), a new bitmap every `timing.pictureMs` |
| `bmp:arrow` `arrow_offroad` `tryzub` `tryzub_clock` `renault` | the firmware's own bitmaps (`PaneImages.h`, the OEM arrow) |
| `raw:<576 hex>` | the owner's bitmap, 288 bytes |

`caption`: the picture header's text field (`NavPicture.text`), 5 cells after
placeholders; on glass it is the right cell under the picture (`street`,
`info`). `number`: the header's number (`NavPicture.number`), never seen on
glass. `layout`: `guidance` 0x12, `plain` 0x10, `boot` 0x01; left out, the
mode's own (`street` guidance, the rest plain). A caption that changes alone
goes as `updateNavPicture`, no bitmap.

## Options

Only the ones the mode reads; the rest are ignored.

| option | modes | what |
| --- | --- | --- |
| `icons` | text | lit header icons: `news` `news_arrow` `ta` `ta_arrow` `af` `af_arrow` `mode` (the byte is an inverted mask from `kIconsNone` 0x55) |
| `source` | text | `none` FF, `manu` DF, `preset` FD |
| `format` | text | the format byte: 96 (0x60) plain, 49 (0x31) frequency, 113 (0x71) |
| `prefix` | street | the prefix field, ≤ 14 (`>` the current street) |
| `header` | box | `picture` (default) or `guidance` |
| `selected` | info, menu, list, msgbox | highlighted row / button; -1 none |
| `title` | menu, list, speller | the header row |
| `glyph` | menu, list | the panel's glyph for the selected row (0x80 none); drawn by the panel, not a picture of ours |
| `thumb`, `arrows` | menu (list: arrows) | scroll thumb 0 / 0x10..0x58; `none` `up` `down` `both` |
| `buttons` | msgbox | 1–2 labels, ≤ 6 |
| `charset`, `keys`, `cursor` | speller | two character rows ≤ 29, soft keys ≤ 8 × 5, the cursor byte |
| `cursor` | code | the blinking digit, 0–3 |

## Popup and timing

`popup`: `showPopupText` over the screen, 16 cells after placeholders; closed
with `hidePopup` after `ms` (0 = with the screen). The `74` frame is our own
transmitter's (no OEM capture holds it).

`timing`: `textMs` ≥ 500 (default 500), `pictureMs` ≥ 125 (default 125, ~8
pictures a second), `refreshMs` (default 10000) an unchanged screen again.

## Not in schema 1

A switch between profiles by a condition (music playing → car), key bindings,
several pictures in a sequence, per-cell blinking other than the `{Bx}`
digits. Each would be a new schema number.
