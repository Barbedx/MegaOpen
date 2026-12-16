# The car's page in the logs repository (#449)

Owner, 2026-12-16 (form #419): "a page with all the car's latest values, spelled
out, as last taken in the car; the journal too". The repositories are private,
Actions are off (billing), Pages do not serve private repositories: so
Companion itself writes Markdown, SVG and GeoJSON into the private logs
repository, and GitHub draws them (also on a phone's browser, logged in).
Nothing goes anywhere else.

Code: `android/.../latest/` (`LatestPublisher` the glue, `Snap` the board's
replies, `Trip` the drive and its journal, `Render` and `Geo` the files,
`Texts` the words). Tests: `LatestTest`.

## Files (in the board's folder, `mo-XXXX/`)

| file | what |
| --- | --- |
| `LATEST.md` | the last drive (links, summary, charts), the engine's fault codes, the journal (this drive's events newest first, then links to the earlier drives' pages, 20 at most), every value of the car |
| `trips/<yyyy-MM>/trip-<start>/README.md` | one drive's page as it was when it ended (the same, without the earlier drives) |
| `.../track.geojson` | the route (GPS rows), a point every 10 s with speed, rpm, throttle, boost, voltage, coolant (`properties`), and the events |
| `.../events.geojson` | the route and the events alone: each its own pin, its time and text in the pin's popup |
| `.../charts.svg` | speed, rpm, throttle, boost, battery, coolant over the drive, one under another; a red dashed line at each loud event |

Links are relative: the drive's board log is `boot-NNNNN/` (the board's ring,
its lines carry the time), the app's log of that run `../hu-XXXXXX/<day>/<run>/`
(next to the GPS rows, `docs/design/gps-track.md`).

GitHub's map has no link to one point and clusters a busy map: so each
journal line links to `events.geojson` (its pin) and to the raw log, not to a
line of the track. Checked on GitHub 2026-12-16 with made-up data in
`megaopen-logs/_sample/` (desktop browser; `?plain=1#Lnn` shows the map, not
the line, for a `.geojson`).

## Values

`/api/map?live=1&meta=1` (every signal: name, unit, decimals, group; value,
age, source letter, origin). Shown: the car's side (`car` 1) with a value,
under headings: battery and power, engine, temperatures, levels and fuel,
lamps and faults, driving, body, climate, wheels, own, the board, other
(`Groups.of`). Each: the app's words for it (`k.sig.*`, `res/raw/board_words.json`),
the value in its unit (a range like `0-15` is no unit), when the board last got
it (clock and age), from where (CAN frame + id, diagnostic read + ECU,
formula, derived, constant, pinned).

Fault codes: `/api/diag` (the engine's stop-frame), code, name, status.

## A drive and its journal

- **Start**: the board answers and rpm >= 400 or speed >= 3 km/h. **End**: the
  car stood with the engine off for 5 min, or the board was gone for 2 min.
- Every 2 s one `/api/live` with the charts' and the journal's names.
- Journal lines: start and end; a lamp or fault lit and gone (`mil`, handbrake
  up while driving, no lights, fuel low, indicator faults, roof fault); the
  board's other alerts; oil level changed; refuel (+4 L between samples);
  a voltage dip (under 11.5 V until back at 12.0 V: its lowest and how long);
  a fault code appeared or went (the stop-frame read once a minute while
  driving; the codes of the first read are the table's, not news).
- Kept in the app's memory only: a killed app loses the drive after its last
  sent page.

## When it is sent

- During a drive every **15 min**: `LATEST.md`, the two maps, the charts (4
  commits, ~16 an hour). A finished drive must be on GitHub when the owner
  looks, and a breakdown mid-drive should show; every minute would be 240
  commits an hour of 100 kB maps.
- At its end: the same plus the drive's `README.md`.
- Once a session when the board comes and no drive runs (the values at rest).
- Through the Outbox, category Logs (the same token and switch as the logs): no
  network keeps only the newest copy of each file waiting.
- Only into a private repository: `LATEST.md`, the drives' `README.md` and both
  maps go only after GitHub says `private: true` (see `docs/design/gps-track.md`,
  Permission and privacy). `charts.svg` has no position and goes as a log does.

## Misfires and the engine's lamp (#452)

- Each detection of the app's `21 A6` watch (`MisfireWatch`, the poller's
  `misfires` flow) is a journal line and a red pin whose properties are
  `{"type":"misfire","at":…,"cyl":1,"n_trip":2,"per_min":2,"rpm":760,"map_mb":300,"coolant_c":78,"boot":2155}`;
  the drive counts them by cylinder: «Пропуски 1/2/3/4: a/b/c/d».
- The ECU's MIL (0x551 byte 4) comes in `/api/diag` (`mil`, `milBlinks`,
  `milBlinkMs`: at its last change, this boot), read every 4 s while driving:
  a change is a line and a pin `{"type":"mil","from":"off","to":"blinking","blinks":…,"blink_s":…,"boot":…}`
  (the lamp test of each start left out); «Check Injection блимала K× (S с)»
  is the board's count less what it had when the drive began.
- Before the app wrote them, `tools/latest_from_logs.py` builds the same pages
  from the rings already in the repository (no map, no `21 A6`).

## The link a PC offers (USB)

Owner, 2026-12-16: "the link that opens when the board goes into USB: with a
token, to this page; without, the usual main page". The board has no token
(2.0: GitHub only from the app), so the app decides and sends the address only:
`latest/UsbPagePublisher` sets the board's setting `usbPage` at each session and
when the cloud's settings change, to
`https://github.com/<repo>/blob/HEAD/<mo-XXXX>/LATEST.md` when it has a token,
the logs are on and GitHub says the repository is private; else "" (the
build's `USB_WEBUSB_URL`, the project's page).

On the board (`src/link/UsbPage.*`): the core copies its WebUSB URL once, when
USB starts in `app_main`, before any setting is read; so the link's one wrap of
the core's vendor request (`UsbPipe.cpp` `__wrap_tud_vendor_control_xfer_cb`,
`-Wl,--wrap` with the link, #428) takes first the standard requests to the
link's endpoints (ClearFeature), then the landing page request (bRequest 1,
wIndex 2) with the setting's address; everything else (the MS OS 2.0
descriptor, a landing page with none set) goes to the core as before.
Only `https://github.com/...`, printable, at most 120 characters. The host reads
it at its next enumeration: the link's start detaches once (`UsbPipe::begin`),
so a boot already serves the stored one; a change shows from the next plug-in.
The recovery image never sets one (it keeps the build's page); env:t2can_usbhid has no WebUSB.
