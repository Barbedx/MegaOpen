# MegaOpen user guide

For the T-2CAN car build, MegaOpen 2.0. The board has no WiFi and no
Bluetooth in its main image: it talks to the head unit's app, **MegaOpen
Companion**, over USB. Flashing and wiring: [README](../README.md).

## First start

1. The first flash is over USB from a PC (the web installer,
   [README](../README.md)); later updates come from the app.
2. Install `megaopen-companion-X.Y.Z.apk` from the release on the head unit
   (Android 7 or newer, no root).
3. Plug the board into the head unit's USB. Android offers to open the app:
   tick «Always». Nothing to type.
4. The app's **Налаштування › Дозволи** lists what it still needs
   (notifications, notification access for now playing, over other apps,
   the microphone for the beat).

The head unit closes apps in the background: exempt Companion from battery
optimisation or put it on its auto-start list (**Налаштування ›
Підключення**).

## The app

Four sections: **Огляд** (the car and its blocks), **Машинка** (the 3D car),
**Налаштування**, **Сервіс**.

- **Налаштування › Плата:** the board's state (image, boot, last words,
  restart, recovery mode), its parts (display, head unit, knobs, …) and every
  board setting. **Скидання до заводських** puts every setting back to its
  default after a confirmation; the odometers stay.
- **Налаштування › Попередження й голос:** the alerts out loud, each on or off
  with your own phrase (`{v}` is the value), repeat, notification, a window
  over other apps.
- **Налаштування › Оновлення:** the app and the board from the same release
  (below).
- **Сервіс › Зв'язок:** the USB link in detail and every USB device the head
  unit sees: start here when the app says «Немає плати».

## The panel menu

Settings and car data on the car's own display.

| do | how |
| --- | --- |
| open | hold the right knob (~0.6 s) |
| move | turn the right knob, or the stalk's track up/down |
| choose / toggle | press the right knob (or the stalk's OK) |
| leave a group | `< Back` |
| close | `< Exit`, hold the right knob again, or wait 45 s |

| row | what |
| --- | --- |
| **Display** | **Screen** (music, car data, clock, auto, the box screens), **Music** (layout, style, picture), **Car** (preset, rows 1-3), **Popups** (key popup, track splash) |
| **Sources** | track source (`hu`, `app`, `auto`), **Clock from HU** |
| **Lights** | the knob rings |
| **Live data** | the car's signals, read-only |
| **Screen off (knob on)** | the display only; the board runs on |
| **Service** | **Firmware** (the board's version, read-only), log level, **Test: text offset**, **Save CAN** (a blackbox event), **Reboot board** and **Recovery mode** (each asks first) |

A yes/no setting toggles on a press; a number or a list opens in `[brackets]`:
turn to change, press to keep. Changes are saved at once and are the same
values as in the app. Do not use the menu while driving.

## The board's role and the radio's code

**Налаштування › Плата › Роль на шині дисплея** (after a restart):

- **Емулятор магнітоли:** no stock radio; the board drives the display.
- **Розширення магнітоли:** the stock radio stays and drives the bus; the
  board draws over it, presses keys and types the radio's code.

**Код магнітоли** (the extension role only): the four digits the board types
when the radio asks for CODE after the battery was off. One attempt per
prompt, at most one a minute; the log says what happened (tag `code`).

## Updating

**Налаштування › Оновлення** checks GitHub's latest release. The app updates
itself (Android asks to confirm the install), then the board: it restarts the
board into its recovery image, writes the new image over USB and starts it.
Keep the head unit on until the app says it is done.

**Without the head unit** (it is dead, or the app cannot reach the board):

1. Enter recovery: the panel menu's **Service › Recovery mode**, or it starts
   by itself after three crashes in a row.
2. On a phone, join the board's WiFi `MegaOpen-XXXX` (password `megaopen`, or
   the one set in **Налаштування › Плата**) and open `http://192.168.4.1/`.
3. Choose `megaopen-t2can-X.Y.Z.bin` from
   [Releases](https://github.com/Barbedx/MegaOpen/releases), upload, then
   **start the main image**.

Recovery never returns to the main image by itself after crashes: a new image,
or «start the main image» (the page or the app), brings it back.

## When something is wrong

**Налаштування › Плата › Частини** shows each part as works / waiting / off /
broken, with a code:

| code | means | try |
| --- | --- | --- |
| `panel_unregistered` | the display does not finish its handshake | CAN B wiring and power; restart the board |
| `panel_foreign_master` | the role is emulator, but another radio syncs on the bus | stock radio fitted: role **Розширення магнітоли** |
| `panel_no_radio` | the role is extension, but no stock radio syncs | no stock radio: role **Емулятор магнітоли** |
| `panel_cluster_only` | only the instrument cluster on this bus | CAN B is on the wrong bus |
| `media_off` / `media_no_panel` | now playing off / nothing to draw on | **Display › Screen**; see `panel_unregistered` |
| `media_no_source` | the track source says nothing | Companion running (source `app`), or the head unit's UART (`hu`) |
| `clock_no_source` | no clock from the head unit for 2.5 min | the head unit's UART (part `hu`) |
| `hu_off` / `hu_silent` / `hu_quiet` | UART off / no frame since start / went quiet | the setting **UART головного пристрою**; the wiring; the canbox profile (Toyota RAV4, 38400) |
| `hu_dialect_vw` | the head unit talks the VW canbox profile | choose Toyota RAV4 in the head unit's car settings |
| `knobs_no_expander` | the knob board (PCF8574) is not found | the QWIIC cable and the adapter's power |
| `lights_off` / `lights_fail` | the rings are off / the LED driver did not start | **Налаштування плати › Lights**; ring wiring |

The board's log and its CAN rings reach GitHub through the app
(**Налаштування › Хмара**); the app keeps them while it is offline.

## For developers

[CLAUDE.md](../CLAUDE.md) (where to look), [ARCHITECTURE.md](../ARCHITECTURE.md),
`docs/design/megaopen-2.0.md` §14 (the 2.0 decisions),
`docs/design/mo-protocol-2.0.md` (the USB link).
