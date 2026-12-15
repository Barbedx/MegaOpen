# «Маршрут з телефону»: a route shared on the iPhone opens on the head unit

2026-12-13, task #366, approved by the owner. Code: `android/…/route/` (RouteLink,
NavLaunch, Ntfy, ShareRoute), Settings › «Маршрут з телефону»
(`ui/settings/pages/ShareRoutePage.kt`, address `settings/share-route`).

The owner shares a place or a route on the iPhone (Google Maps, Waze, Apple Maps)
to an iOS Shortcut; the Shortcut posts the link to an ntfy topic; Companion on the
head unit (DUDU7, firmware 260929) listens to that topic and opens the route in the
chosen navigation app, with no tap on the head unit.

CarPlay and Android Auto are not used: the owner wants them off.

## 1. Transport: ntfy

The DUDU firmware has no Google Play Services, so no FCM. The transport is
[ntfy](https://ntfy.sh): a topic with a long random name; publishing is a plain
HTTP POST, listening is a long-lived HTTP stream.

- Topic: `mo-` + 128 random bits (SecureRandom), URL-safe base64 without padding:
  25 characters, e.g. `mo-Q2x1Y2tZb3VyU2VhdGJlbHQ`. Made the first time the switch
  goes on; «Згенерувати нову» makes another (the Shortcut must then change too).
  Whoever has the topic can send the head unit a route: it is a pairing secret.
  It is never logged and never leaves the device (not in `app.json`, §4).
- Listening: `GET https://ntfy.sh/<topic>/json?since=<now − 300 s>`, one JSON
  object per line (`open`, `keepalive` every 45 s, `message`). Read timeout 90 s,
  so a dead connection is noticed within two keepalives.
- Reconnect: backoff 2, 4, 8, 16, 32, 60, 60 … s, reset once the stream says
  `open`; a network coming back (ConnectivityManager default-network callback)
  cuts the wait short.
- `since` five minutes back: a route shared just before the ignition, or during
  a gap in the network, still arrives. A message older than 5 minutes is
  skipped (`Ntfy.fresh`), and the last 20 message ids are remembered across
  restarts (SharedPreferences `share_route`), so a reconnect never opens the
  same route twice.
- The transport is behind `RouteInbox` (one method, `listen`). The alternative,
  plain HTTP on the phone's hotspot network (the board and the head unit share
  it), would be another `RouteInbox`; it is not built.

Where it runs: inside `CompanionService` only, the existing foreground service.
DUDU kills background processes; a foreground service with its notification is
what survives. Nothing listens while the service is not running (autostart off
and the app not opened).

## 2. Link parsing (`route/RouteLink.kt`, pure; `RouteLinkTest`)

A message is the shared text; the first link in it that gives a place wins
(Apple Maps shares "Name\nAddress\nhttps://maps.apple.com/…"). The result is a
`Destination`: a point (lat, lng) and/or a query (a name or an address), and the
source. With both, the point is the destination and the query its label.

| source | understood |
| --- | --- |
| Google Maps | `maps.google.<tld>/maps?q=` (coordinates, `loc:`, or words), `daddr=` (the last `to:` stop), `?api=1&destination=` / `&query=`, `/maps/place/<name>/@lat,lng` (the place's own `!3d…!4d…` point when the link has it, else the viewport), `/maps/dir/…/<dest>/` (the last stop's `!1d…!2d…` point, never the viewport), `/maps/search/<words>`, `/maps/@lat,lng`, `comgooglemaps://?daddr=`; the EU consent page's `continue=` is unwrapped |
| Google short | `maps.app.goo.gl/…`, `goo.gl/maps/…`: resolved by one GET that does not follow redirects (5 s connect, 5 s read, at most 3 hops), off the main thread; the resolver is injected (`Resolver`) |
| Waze | `waze.com/ul?ll=lat,lng`, `?q=`, `/ul/h<geohash>`, `/live-map/directions?to=ll.lat,lng`, `waze://?ll=` |
| Apple Maps | `maps.apple.com/?daddr=` / `destination=` / `ll=` / `coordinate=` (with `q`/`name` as the label) / `address=` / `q=`; `maps.apple/p/…` short links resolve like Google's |
| `geo:` | `geo:lat,lng`, `geo:0,0?q=lat,lng(Label)`, `geo:0,0?q=words` |
| text | `lat,lng`, `lat lng` (both with decimals, in range, not 0,0) anywhere in the text |

Anything else is "not understood" with a reason: `empty`, `not a link`,
`unknown site` (with the host only), `no place in the link`, `short link did not
resolve`. Plain words without a link are not a destination: a stray message on
the topic must not start navigation.

## 3. Launch (`route/NavLaunch.kt` pure, `ShareRoute.open`)

The setting «Відкривати маршрути в»: Auto, Google Maps, Waze, any map app (`geo:`).

Order tried: the chosen app when installed; then **Waze, then Google Maps**
(task #410, the owner 2026-12-15: Waze first; until then Google Maps came
first), each only when installed (PackageManager; the manifest's `<queries>`
names both); last a `geo:` intent. With «any map app» chosen: `geo:` alone. A
named app passed over because it is missing is logged before the tries:
`route: waze skipped (com.waze not installed)` (`NavLaunch.skipped`).

| app | intent (ACTION_VIEW, NEW_TASK) |
| --- | --- |
| Google Maps | `google.navigation:q=lat,lng` or `q=<words>`, package `com.google.android.apps.maps` |
| Waze | `https://waze.com/ul?ll=lat,lng&navigate=yes` or `https://waze.com/ul?q=<words>&navigate=yes` (Waze's official deep link, which the app claims), package `com.waze` |
| any | `geo:lat,lng?q=lat,lng(<label>)` or `geo:0,0?q=<words>` |

The named apps go by explicit package so com.syu's NaviFilter cannot step
between. For `geo:` every taker is logged; with several, the first that is not
`com.syu.*` is named explicitly (otherwise Android shows the chooser, which is a
tap). The activity that took it goes to the log and the page.

**Background start.** The launch comes from the service, i.e. from the
background. Android 10+ blocks background activity starts unless an exemption
applies; the one relied on is **the app holds SYSTEM_ALERT_WINDOW** («поверх
інших апок», already granted for the door window and the alert window). The page
links to Permissions when it is missing, and the log line says
`(overlay ok)` / `(no overlay: Android may block it)`. Android does not tell the
caller that a start was blocked: `startActivity` returns, and logcat shows
`Background activity start … blocked`. The app targets SDK 34; Android 15's
stricter rule (the overlay must be visible) applies only to apps targeting 35.
Below Android 10 there is no limit.

Seen on the emulator (Android 14, 2026-12-13): with the app behind Google Maps or
the launcher, ActivityTaskManager let the start through as
`BAL_ALLOW_VISIBLE_WINDOW`, because the door window's prewarmed 1×1
APPLICATION_OVERLAY counts as a visible window of the app. With the door
window set to «Вимк» that window is gone, and the SAW permission exemption is
all that is left.

## 4. Settings

| key (DataStore `settings`) | type | default |
| --- | --- | --- |
| `routeOn` | Boolean | false |
| `routeTopic` | String | "" (made on the first switch-on) |
| `routeApp` | String: `auto`, `google`, `waze`, `geo` | `auto` |

All three are in `SettingsFile.DEVICE_KEYS`: never in `app.json`, and a file taken
from the board never changes them (`SettingsFileTest.theSharedRouteStaysOnTheDevice`).
The last route and its outcome, and the seen message ids, live in
SharedPreferences `share_route` (state, not settings).

## 5. Logs

The board's log (`[app]` lines through `boardLog`), short `route:` lines:
`route: listening on ntfy`, `route: stream lost (…), again in N s` (the first of
a streak), `route: listening again`, `route: google 48.8584,2.2945 "Eiffel Tower"`,
`route: opened geo -> <package>/<activity> (overlay ok)`, `route: no navigation app
took it`, `route: not understood (<reason>) <host>`, `route: old message (N s)
skipped`. The topic and the message text never go to the board; logcat tag
`MegaOpen` has the same lines plus each intent's takers and, for a message not
understood, its first 200 characters. A destination does go to the board's log
(and with it to the log push).

## 6. The iPhone Shortcut

Shown on the page with this head unit's topic filled in, with «Копіювати адресу»
and «Копіювати кроки»:

1. On the iPhone open Shortcuts, tap «+» and name the shortcut «To the car».
2. Tap ⓘ (Details) and turn on «Show in Share Sheet». In the «Receive … from Share
   Sheet» line keep only URLs and Text.
3. Add the action «Get Contents of URL». URL: `https://ntfy.sh/<topic>`
4. Tap «Show More»: Method POST; Request Body «File», and pick «Shortcut Input» as the file.
5. Optional, under Headers: Title = MegaOpen, Tags = round_pushpin. The body
   stays the link alone.
6. Done. In Google Maps, Waze or Apple Maps: Share › «To the car». The head unit
   opens the route by itself.

Test from a PC: `curl -d "https://waze.com/ul?ll=48.8584,2.2945&navigate=yes" https://ntfy.sh/<topic>`.

## 7. Risks left for the DUDU check

- **Background start on DUDU's Android.** The SYSTEM_ALERT_WINDOW exemption is
  stock Android; a vendor ROM may differ. Check the `route: opened …` line and
  that the map is really in front.
- **NaviFilter (com.syu)** may still catch the explicit-package intents or
  `geo:`; the log names who took it.
- **DUDU's process killer** may stop the foreground service itself; then nothing
  listens (the `[app]` lines stop, `route: listening again` never comes).
- **Google short links** in the EU go through `consent.google.com`; handled by
  unwrapping `continue=`, but Google may change the redirect chain. A short link
  that does not resolve is "not understood (short link did not resolve)".
- **Apple Maps place links** (`maps.apple.com/place?place-id=…` with no
  coordinates, name or address) carry no place this app can read.
- **The phone's Shortcut body**: «File» with Shortcut Input sends the URL as text;
  if Apple Maps hands the Shortcut its text and URL together, the first link in
  the body is used.
- **ntfy.sh is a public server**: the topic name is the only protection; anyone
  with it can push a route (it only opens a map). A self-hosted ntfy or the
  hotspot transport would remove the third party.
