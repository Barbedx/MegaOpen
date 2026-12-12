# Companion over USB: now playing, keys anywhere, a virtual panel

Status: slices **1 and 2 written** (2026-11-07, branch feat/ble-link), not yet
on a board; 3-5 still a plan. Owner's ask of 2026-10-28: "take as much information as we can
and make a great media screen, maybe with the cover as a bitmap; use USB HID
instead of the UART for keys and map them where we want; a «virtual keyboard»
page to check every key." Builds on the USB link (docs/design/usb-link.md) and
MegaOpen Companion (docs/design/companion-app.md).

**What was built, and how it differs from the plan below.** The media and the
cover go as plain HTTP, not as link frames `B0`/`B1`: `POST /api/app/media`
(JSON: `app`, `pkg`, `title`, `artist`, `album`, `state`
playing|paused|none, `pos`/`dur` ms, `rate`, `art` = CRC-32 of the cover as 8
hex) answers `{"ok":true,"needArt":bool}`; `POST /api/app/art` (`h`, `bits` =
576 hex in MediaPane's format) sends the cover once per track. HTTP rides every
way the app reaches the board (USB, Bluetooth, WiFi) with nothing per
transport. On the board: `AppMediaSource` (src/media/, host test
`test_appmedia`), `MediaRouter` mode `app`, and `auto` = the app while it plays,
then the head unit's text, then the iPhone; the source is gone 60 s after the
last post (the app posts every 20 s). The pane's new scene «обкладинка»
(`cover`) shows the cover, the Media scene while there is none. The header row
is the player's name. The «Екран» page (also inside the app) picks the source,
the layout and the scene, and its glass preview shows the cover.

**The beat (1.20.4).** The one stream that is not HTTP: the music's level and
8 bands, ~15 a second, too often for a request each. Companion's `BeatSender`
runs Android's Visualizer on the output mix (session 0, RECORD_AUDIO, the Home
check asks it) while a board is reached and a session plays, and sends a link
frame `BEAT` (0x20, app to board, no answer; payload: level, then 8 bands, a
byte each 0..255) on USB and Bluetooth, or `POST /api/app/beat`
(`{"l":…,"b":[8]}`, ~8 a second) on WiFi. Nothing in silence, without the
permission, or while the Visualizer refuses (tried again a minute later; the
refusal goes into the board's log as `beat: visualizer refused: …`). The board
keeps the loudest since its last picture (`src/media/AppBeat.*`); the street
screen draws it (`src/display/BeatPane.h`) and falls back to the chosen scene
or play/pause one second after the last beat. Log: `[ui] street: beat on/off`.

## Today

| what | how | limit |
| --- | --- | --- |
| now playing on the panel | `HuMediaSource`: the head unit's UART text frame `0x99` (short fields, its own charset, only what DUDU's own player reports); `AmsMediaSource`: the iPhone over BLE | no app name, no cover, nothing from Spotify/YouTube Music on the head unit unless DUDU forwards it |
| panel keys to the head unit | `KeyRouter` → destinations `uart` (RAV4 key codes), `ams` (iPhone), `hid` (env `t2can_usbhid` only: media keys) | UART codes are what the canbox protocol defines; HID is a separate image without WebUSB |
| checking keys | the panel itself, `/api/display/key` (one panel key from the page) | no page that shows every key and where each one went |

`MediaInfo` (src/media/MediaInfo.h) already holds what AMS gives: title,
artist, album, player name, state, rate, elapsed, duration, queue, shuffle,
repeat, volume. The panel has a 48×48 one-bit picture pane (the owner's own
picture, the tryzub scenes).

## 1. Now playing from the head unit's Android

Companion reads the **active media session** of whatever plays on the head
unit (Spotify, YouTube Music, a radio app, DUDU's player if it publishes one):
`MediaSessionManager.getActiveSessions` through a `NotificationListenerService`
(the user grants «Доступ до сповіщень» once; the app shows how).

- **What it sends** (link type `B0 MEDIA`, app → board, JSON): `title`,
  `artist`, `album`, `app` (the player's label), `state`, `pos`/`dur` (ms) with
  the time they were read, `queue` when the session has one. On every metadata
  or state change, and on HELLO; never polled.
- **The cover**: `B1 ART`, app → board: Companion scales the session's
  `METADATA_KEY_ART` to 48×48, grey, Floyd–Steinberg to one bit: 288 bytes plus
  a 4-byte hash. The board asks only for a hash it does not have (a cover is
  sent once per track, not per state change).
- **On the board**: `AppMediaSource`, a third `IMediaSource` beside HU and AMS,
  filled from the link task. `MediaRouter` picks among the three
  (source priority on «Екран»: app > HU > iPhone by default, while each is live).
- **The media screen**: the header is the player (`app`); title and artist
  scroll on the text row; a progress line from pos/dur (extrapolated, as AMS
  does); the cover on the 48×48 pane as one of the media scenes (carousel stop
  only while it has one). The panel's limits stay the limits: 8 characters on
  the text row, 22 on the fullscreen layout.

## 2. Keys: to the app, and as USB HID, mapped anywhere

Two new destinations in `KeyRouter`, mapped per key like `uart`/`ams` today:

- **`app`**: the key goes over the link (`A1 KEY`, board → app: key, press/
  release/hold, the knob detents). Companion maps it to an **action**: the
  active session's transport controls (play/pause/next/previous/seek, which
  reach Spotify directly, not through a keycode), volume, open an app,
  voice assistant, navigation home, or a custom intent. The map lives in the
  app (its settings screen), with factory rows.
- **`hid`** in the main image: the USB composite gets the HID interface next to
  CDC and the link, so the separate `t2can_usbhid` env goes. Consumer page
  (media, volume, AC Back/Home) and keyboard page (arrows, Enter, Escape) per
  key; Android handles them system-wide, with no app running. WebUSB today needs
  the vendor interface at 0 (usb-link.md: on `t2can_usbhid` interface 0 is the
  HID, so WebUSB stays off): slice 2 starts by checking a descriptor order that
  keeps both, and if none does, the owner picks (HID or the WebUSB page).

The UART codes stay for what only DUDU's own screens read (com.syu.ms). Per
key the owner chooses any mix: uart, app, hid, ams.

## 3. «Віртуальна панель» page

A page (Кнопки › «Віртуальна панель», `#vpanel`) drawn like the real panel:
the front keys, the steering-wheel remote, both knobs (turn left/right, click,
hold). Pressing one goes into `KeyRouter` as the panel's own key would (a
`Web` lane source, as `/api/display/key` does), so every destination answers
as in the car. Each press shows a line: key → which destinations took it
(uart code sent, app action, HID usage), with latency. Real panel presses light
up on it too (live, from the `[key]` path), so the page also checks the panel's
wiring. In the simulator the mock answers the same.

## 4. Where the car is

The owner, reading a drive's logs: which boot was where? The head unit has a
GPS; the board has none. Companion sends the location (`B2 GEO`, app → board:
lat, lon, accuracy, speed, heading, time; once a minute and on a stop/start,
not per fix) when the user allows location for the app. The board puts it
in the `[drive]` line, the 10-minute status snapshot (`geo`) and a `[geo]`
line at boot and at the end of a drive; later a «де стоїть» signal for rules
(home/garage zones). The log repository is private; a public build keeps
`geo` off unless the user switches it on.

## 5. The head unit's report

What the 3D work on the DUDU7 needs to know (../dudu7-lab/unity/NOTES.md; today
`test.bat info` gets it over adb from a laptop) and what a USB or display
problem needs, collected by Companion with no adb and no root:

| what | how |
| --- | --- |
| model, build (`ro.product.device`, `ro.build.display.id`), DUDUOS version, Android and SDK | `Build.*`, `getprop` |
| screen: pixels, density, refresh | `WindowManager` metrics |
| the launcher `com.dudu.autoui`: versionName, versionCode, path (its Unity 3D car) | `PackageManager` (a `<queries>` entry) |
| WebView: package and version | `WebView.getCurrentWebViewPackage()` |
| graphics: GL ES version, GPU and driver (renderer, vendor, version), Vulkan level | `ActivityManager.deviceConfigurationInfo`, an off-screen EGL context, `PackageManager` features |
| RAM, CPU, ABIs | `ActivityManager`, `Build.SUPPORTED_ABIS` |
| adb: `ro.adb.secure`, `ro.debuggable`, `service.adb.tcp.port` | `getprop` |
| the launcher's OBB folder | readable only up to Android 10; said as "not readable" otherwise |

It shows in «More» › diagnostics with a «Поділитись» button (Android's share
sheet), and goes to the board once per app start (`B3 REPORT`), which puts it in
the next status snapshot (`hu`), so it reaches the log repository like the rest.

## Slices

1. **Media from the app**: Companion's listener + `B0 MEDIA`; `AppMediaSource`,
   `MediaRouter` priority, `/api/media` shows the source; the panel text. Host
   tests for the frame and the source; the app's unit tests.
2. **The cover**: `B1 ART`, the dither in the app (tested on fixed images), the
   pane scene.
3. **Virtual panel page** (no protocol change; useful before 4 and 5).
4. **Keys to the app**: `A1 KEY`, the `app` destination, Companion's action map.
5. **HID in the main image**: the composite descriptor, the `hid` destination
   for every key, `t2can_usbhid` deleted; the WebUSB decision.
6. **Location** (`B2 GEO`, the log lines, the snapshot's `geo`).
7. **The head unit's report** (the screen, the share sheet, `B3 REPORT`, the snapshot's `hu`).
8. **Docs**: USER-GUIDE (the permissions, the screen, the key map), CHANGELOG.

## Depends on

- Rules 1.7 (session megaopen-03) owns `HuMediaSource`, `HuTask`,
  `src/proto/canbox` until its step 5b lands: slice 1 touches `MediaRouter`
  only, after that.
- The head unit: Android version and whether DUDU's own player publishes a
  media session (one check on the car with the app's listener on).

## Open questions (owner)

1. Source priority when both play: the app over the iPhone, always?
2. The cover as a scene: only while playing, or also paused?
3. HID vs the WebUSB page, if one descriptor cannot have both.
4. The app's action list for keys: what else beyond media, volume, open an
   app, voice, navigation?
