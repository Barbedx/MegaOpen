# The screens: one list

The owner's audit (2026-12-11, #330) and its correction (2026-12-12): **what the
panel shows is ONE choice.** The page, the panel menu and the right knob read the
same list; a new screen is added in one place and shows up everywhere. No switch
on the side that overrides it (1.20.1 had two: «Екрани-бокси» and «2 rows+clock»;
1.20.2 folded them into the list, settings schema v11).

## The list

`Cfg::ScreenMode` (`src/cfg/Settings.h`) is the list. Its ids (`Cfg::screenModeId`)
are the setting `screenMode`'s values on the page (Екран › «Що показує щиток»),
in the panel menu (Display › Screen) and in the settings file. Stored as the
number: a new screen is appended.

| id | what is on the glass | drawn with |
| --- | --- | --- |
| `music` | now-playing in the chosen layout (Display › Music: text, info, menu, fullscreen) | `MediaScreen` + the pane |
| `car` | three car rows, full width | `21 05` box (fullscreen) |
| `caricon` | the car rows beside the first row's picture | info rows + `CarIcon` |
| `clock` | nothing of ours: the panel's own clock | — |
| `auto` | `music` while something plays, `car` once it stopped | — |
| `street` | the media screen (1.20.4): two rows of now-playing (title, artist) beside the picture; under them the panel's own cells: its clock, the outside temperature, and **our text in the right cell** (`paneValue`: track position or a car value). The picture moves in time with the music when Companion hears it (`BeatPane` from the link's BEAT frame, `media/AppBeat.h`), else the chosen scene or play/pause. Nothing plays (`autoShowsCar`, 3 s): the car screen's first two rows, the first row's picture, the third row's value in the right cell | `B3 52` (the panel wraps it 15 a row) + `21 0B` with the 5-character field |
| `box` | the OEM box: title with a line, two rows of 15 cells, the picture beside: now-playing | `21 05` picture variant + `21 0B` (`BoxPages`) |
| `box_engine` … `box_drive` | the same box, a car page each (ENGINE, TRIP, FUEL, CLIMATE, DRIVE) | `BoxPages` |

## The knob

The right knob **turned while held** steps the list (`Cfg::nextScreen`): in the
list's own order, `clock` and `auto` left out (they are "none" and "pick for me",
set on the page or in the menu), a car page with no value skipped. The step is
the setting itself (`PanelMenu::requestSet` → stored like a menu commit), so the
page and the menu show the screen the knob chose. Held and let go without a turn
opens the menu; turned without holding it does what its binding says (tracks).

## What is not a screen

How a screen looks or moves, not which one: Display › Music (layout, text style,
scene), Display › Car (the rows), Display › Picture (`boxPicOnly`: animate the
picture alone or with the box; `paneLine`, `paneValue`: the text beside and on the
picture). These never decide which screen is up.

## Adding a screen

1. Append it to `Cfg::ScreenMode` and its id to `Cfg::screenModeId`.
2. Draw it in `UiTask` (one branch keyed on `g_screenMode`).
3. Its name in `web/i18n/*.json` (`k.screenMode.<id>`).

The page, the menu and the knob have it then; nothing else is wired.

## Next: a screen as data (for the web preview)

The owner wants a preview of the screens on the page, to try them at home. So a
screen should become a description, not scattered send calls: its zones (box
rows, street line, the cells under it, the picture), each zone's width in cells
(15 in the box, 15 a street row, 5 in the right cell), its text and its picture.
`UiTask` sends what the description says, the page draws the same description.
`BoxPages::carRows`/`mediaRows` and `PaneText` are already such pure pieces; the
step left is one `Screen` struct that all of them fill. Not in 1.20.2.
