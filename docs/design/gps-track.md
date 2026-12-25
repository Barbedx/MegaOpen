# The GPS track (Companion)

Owner, 2026-12-16: "record GPS, it helps the diagnosis: match on the map which
stretch of road it happened on, and replay how the car went". The trip
timeline with a map (#449, #450) reads these files.

## What and where

The head unit's own GPS receiver (`LocationManager.GPS_PROVIDER`), read by
Companion (`android/.../gps/GpsRecorder.kt`, `GpsTrack.kt`), written next to the
app's own log of the same run:

| step | path |
| --- | --- |
| on the head unit first | `filesDir/hu-gps/<run>/gps-NNN.csv` |
| then, through the Outbox (category Logs, same token and switch as the logs) | `megaopen-logs/<hu-XXXXXX>/<day>/<run>/gps-NNN.csv` |

`<run>` is the run of `cloud/HuLog` (`run-yyyyMMdd-HHmmss`, the app's start in
local time), so `log-NNN.txt` and `gps-NNN.csv` of one run sit in one folder.
`hu-XXXXXX` is the head unit's folder (board or none), never a board's.

Pieces go like the log's: every 15 min while fixes came, at once at 256 kB,
and what a killed run left goes at the next start. About 45 B a row: a
one-hour drive is ~160 kB, four pieces.

## Rate

The receiver is asked for a fix every second. A fix becomes a row when:

- moving (GPS speed >= 1 m/s, or >= 10 m from the last row and further than
  the fix's own accuracy): at least 0.9 s after the last row, so ~1 a second;
- standing: 15 s after the last row;
- the clock went back: always.

Thresholds: `GpsTrack.Pace` (unit-tested in `GpsTrackTest`).

## Format (CSV, one header row per piece)

```
t,lat,lon,acc,spd,brg,alt,gdt
1765800000000,50.450123,30.523457,4.3,13.9,87,171,120
```

| column | meaning |
| --- | --- |
| `t` | the fix's time, unix ms, on the head unit's clock (now less the fix's age by the monotonic clock) |
| `lat`, `lon` | degrees WGS84, 6 places (~0.1 m) |
| `acc` | horizontal accuracy, m (68 %), 0.1 |
| `spd` | GPS speed, m/s, 0.1 (km/h = ×3.6) |
| `brg` | course, whole degrees 0–359 |
| `alt` | altitude, whole m above the WGS84 ellipsoid |
| `gdt` | the satellites' time of the fix minus `t`, ms: how far the head unit's clock is off |

An empty field: the receiver did not give it. A new column is only ever added
at the end.

## The same clock as the board and the CAN

`t` is `System.currentTimeMillis()` of the head unit. The app's log lines
carry the same clock (`HuLog.stamp`), and the board's wall clock is set from
it on every link (`LinkSession`: `time` in the hello). The board's log lines
and CAN segments carry uptime plus the wall clock of that uptime
(`Cap.Header.wallMs`), so a CAN frame, a board line, an app line and a GPS row
line up on one axis. `gdt` tells when the head unit's clock itself was wrong.

## Permission and privacy

- `ACCESS_FINE_LOCATION` (with COARSE, as Android 12+ wants), asked once at the
  app's first start in the same dialog as the notifications; after that only
  Settings › Permissions › «Місцезнаходження» asks. Without it nothing is
  recorded and nothing fails: one line `gps: no location permission: no track`.
- The service takes the `location` foreground type when the permission is
  granted (a while-in-use grant reaches a background service only so). Android 14
  refuses it from a boot start: the service retakes its types whenever the app
  comes on screen (`CompanionService.retype`).
- The track goes only to the logs repository (private, megaopen-logs) and the
  app's private storage. No coordinate is ever written into a log line or sent
  to the board; on the screen the place shows only as the arrow of the street map
  (`street-map.md`; owner, 2026-12-25), which keeps it in memory. The log has only state lines (`gps: track
  on`, `first fix after N s, ±A m`, `receiver off`, `refused`).
- Before any GPS row, map or car page leaves, the Outbox asks GitHub
  (`GET /repos/<repo>`) that the repository is private (`Outbox.positions`,
  `Cloud.repoPrivate`; either answer kept 5 min). Public (only GitHub's plain
  `"private": false` for this very repository, `full_name` checked, and the repository
  not changed meanwhile): those files
  are dropped, never sent; any other answer (a redirect, 401/403/404, no network,
  a renamed repository): they wait; the other logs go either way.
  One `cloud:` line at each change, and one for each drop: how many files,
  which, and that the repository is public.
