# The USB link (1.6)

The board's USB-C port, plugged into the head unit, carries what WiFi carries
today: the settings page, the alerts for the app (MegaOpen Companion), later the board's way to
the internet (log push, updates). WiFi then becomes the fallback, on only when
no app is on the other end. The canbox UART stays: DUDU's own car screens read it
(com.syu.ms), and nothing else can feed them.

Owner's call, 2026-10-25: all of it ships as 1.6, in one release.

## The device

`ARDUINO_USB_MODE=0` (TinyUSB) in every T-2CAN env. One composite device:

| interface | what | who |
| --- | --- | --- |
| CDC | the serial console, esptool's reset | a PC |
| vendor (class 0xFF, two bulk endpoints, 64 B) | the link | MegaOpen Companion |
| HID (t2can_usbhid only) | media keys | the head unit |

Vendor, not a second CDC: Android hands a vendor interface to the app that asks
for it and nothing else claims it, where a head unit's own services may grab a
serial port. On `t2can` WebUSB is on, which also gives the vendor interface
(interface 0 there) the MS OS 2.0 WinUSB descriptor: a Windows PC talks to it
with no driver install (`tools/usb_link.py`). On `t2can_usbhid` interface 0 is
the HID, so WebUSB stays off.

Two things in the core needed working round, both in `src/link/UsbLink.cpp` and
`variants/t2can/`:

- **The PID.** The core's esp32s3 variant fixes `USB_PID` at 0x1001, the S3's
  USB-Serial-JTAG. Windows kept that device's binding for the new descriptors
  (status Error). `variants/t2can/pins_arduino.h` is the same file with 0x80C3.
  That is not an Espressif allocation; an open-source PID is to be requested.
- **The device class.** With WebUSB on, the core makes the whole device class 02
  (CDC) and leaves bcdUSB at 2.00: one function, not a composite, and the BOS is
  never read (code 28). `tud_descriptor_device_cb` (weak in the core) is ours:
  EF/02/01 with IADs and bcdUSB 2.10. Windows then shows "USB Composite
  Device", "MegaOpen link" (WinUSB) and a COM port.

The link reads TinyUSB's vendor FIFO itself (`tud_vendor_n_read`), not through
the core's `USBVendor`, whose byte queue drops what does not fit. A full FIFO
NAKs the host instead: flow control, nothing lost.

## Frames

Both directions, little-endian:

| bytes | field |
| --- | --- |
| 0-1 | magic `4D 4F` ("MO") |
| 2 | type |
| 3 | flags: bit 0 FIN, the last frame of a message |
| 4-5 | chan: a request's number, 0 for control |
| 6-7 | len, 0..1024 |
| 8.. | payload |
| +2 | CRC-16/CCITT-FALSE over type..payload |

A bad CRC or magic drops one byte and looks for the magic again
(`src/link/LinkFrame.*`, host-tested in `test/test_link`). A frame still short
of its length is dropped as soon as a whole CRC-good frame follows it: a frame
cut by a writer that gave up would otherwise swallow the frames after it.

The board gives up writing a frame only after 3 s with no room in the FIFO (a
flash write stalls it half a second), and then says `91 send` for the channel.

**Nothing waits (1.12).** The car (2026-11-22) showed `applink busy=3597703us`
in a 10 s window: a blocking connect/send to the loopback (5 s) and a TX wait
(3 s) held the one task both sessions share. Now no applink pass waits:

- Each session has one pending data frame (an HTTP answer, an event, the net
  request and body, one frame at a time) and four control slots (PONG,
  HELLO_ACK, NET_ACK, NET_CANCEL, `91`), each with its offset; control goes
  first at frame boundaries. The USB filler is part of the frame. The give-up
  (3 s, 20 ms for an app gone quiet, 500 ms over USB while the host writes and
  does not read) is counted across passes. A full control queue drops the frame
  (`dropped`).
- The data producers take turns: the channels' answers, the alerts, the net
  request, so a long download does not hold the others back.
- Loopback sockets are non-blocking: `connect` goes on over passes (5 s), and
  each channel keeps its own copy of the request bytes, sent `MSG_DONTWAIT`
  (5 s without progress: `91 send`). While any are unsent the pipe is not read:
  USB NAKs the host, BLE's 8 kB buffer fills (`overflow`). `recv` waits while a
  data frame is pending.
- **The claim race.** TinyUSB's `usbd` task is not pinned to a core
  (esp32-hal-tinyusb.c:718) and arms the endpoints as applink does, through
  `usbd_edpt_claim`; when both claim at once, one backs off and nobody arms.
  The packet that fills the 64-byte OUT FIFO never re-arms it (our read does),
  so a lost claim left OUT NAKing for good: bench 2026-11-22, `usb_link.py
  cable` stalled after 1566 frames, the host's writes timed out, and on IN the
  last frame's tail stayed in the FIFO (2 echoes lost). `UsbPipe` `kick()`
  runs every pass: a zero-byte read re-arms OUT, a flush sends a tail, and
  while OUT is idle with an empty FIFO (or a tail waits with IN idle) applink
  comes back next tick. Bench after: `cable 30` GOOD, ~200 kB/s, p99 ~50 ms;
  `bench` ping 1.5 ms (9 ms when only the 50 ms poll caught the race).
- applink is woken by TinyUSB's tx callback (room in the FIFO) and polls every
  tick while a frame waits; `netOpen` still blocks its caller (NetJob) until
  the request is out.

**The filler (1.12).** A host's bulk read ends on a short packet. A frame whose
length is a multiple of 64 ends on a full one, and the app's read (16 kB, 250
ms) waits for more: in the car (boot 291, 2026-11-22) a 128-byte HELLO_ACK
(5-digit `upMs`) was never seen and the app said HELLO every 5 s. The prebuilt
vendor driver has no ZLP call, so over USB such a frame gets one `0x00` after
it, in the same write, and every frame starts on an empty FIFO (one packet), so
its packets start at its first byte. Board to app only. A lone `0x00` between
frames is skipped by `tools/usb_link.py`; the APK before the next one counts it
as `bad`. The WebUSB page's parser (`web/usb/link.js`) counts it as `bad` too,
and a `bad` there cuts the answers in flight: it needs the same skip. A PC's libusb
returns what came on a timeout and so never showed the bug: verify on Android.

| type | way | payload |
| --- | --- | --- |
| `01` HELLO | app → board | JSON `{"app","net","proto":2,"time"}` |
| `81` HELLO | board → app | JSON `{"proto":2,"fw","build","name","chans","upMs","via"}` |
| `02` PING | app → board | anything; echoed |
| `82` PONG | board → app | the PING's payload |
| `10` HTTP | app → board | raw HTTP/1.1 request bytes for `chan`; FIN on the last |
| `11` CLOSE | app → board | give up `chan` |
| `90` HTTP | board → app | raw response bytes; FIN when the server closed |
| `91` FAIL | board → app | `chan` failed: `busy`, `connect`, `timeout`, `send` |
| `A0` EVENT | board → app | JSON, `{"t":"alert","upMs",seq,agoMs,sig,rule,value,text}` (the shape of GET /api/alerts) or `{"t":"bright","v":0..100}` |
| `C0` NET_REQ | board → app | JSON `{"m","url","h":{..},"len"}`; FIN when no body |
| `C1` NET_BODY | board → app | the request body, FIN on the last |
| `C2` NET_ACK | board → app | u32: body bytes the board has taken (the credit) |
| `C3` NET_CANCEL | board → app | stop sending |
| `40` NET_HEAD | app → board | JSON `{"status","len","url"}` (the URL after redirects) |
| `41` NET_DATA | app → board | the response body; FIN at the end |
| `42` NET_FAIL | app → board | why there is no answer |

The high bit of the type is the direction. NET frames carry the transfer's
number in `chan`; a frame of an earlier transfer is dropped.

**Protocol 2 (1.12.18).** HTTP frames' `chan` is the channel in the low 4
bits and the app's request number (1..4095, 0 for tools) above them; the board
echoes it on `90`/`91` and closes on `11` only the request it names, so a late
frame of a request the app gave up on is dropped, never read as the next one's.
The app closes a session whose HELLO says another `proto` (no protocol-1 path:
app and board update together), and one with no frame from the board for 5 s
(it answers every PING). After HELLO the board sends the alerts of the last
30 s again; the app says each number once. The app's times are in one table,
`Frames.Times`; the board's in `src/link/LinkSession.h`.

## HTTP over the link

The board does not parse a request: it opens a TCP connection to its own web
server on `127.0.0.1:80` and pipes the bytes both ways. Every route, the request
gate and the settings lock work as they do over WiFi, with nothing duplicated.
The app sends `Host: 127.0.0.1` (an IP literal passes the gate). esp_http_server
keeps the connection open whatever `Connection` says, so the response ends where
its framing says (Content-Length, or chunked's last chunk): the app parses it and
then sends the next request on the same channel, or `11 CLOSE`. The server
closing (FIN) also ends one.

The server's sockets have TCP_NODELAY (`WebUi::begin`): httpd writes the headers
and the body separately, and Nagle held the body for the ACK, which lwIP as the
loopback peer delays: 250 ms a small reply, 7 ms without.

Two channels at a time (`Link::CHANS`): the server keeps 4 sockets and each
link request holds two (both ends of the loopback). A third request gets `91
busy` and the app queues it. A channel quiet for 15 s is closed (`91 timeout`).

A chunked reply is written one chunk per write (`ChunkOut`, 2 kB): httpd's
own chunk call writes the size line, the data and the CRLF separately, three
segments each, and with lwIP's small send queue and its delayed ACK on the
loopback, /api/catalog (40 kB) took 3-11 s and was sometimes cut. Now 0.4 s, as
over WiFi. Found by the WebUSB page's tests (megaopen-54).

Measured on the bench (PC, `tools/usb_link.py bench`): the page (66 kB) at
100 kB/s, a small request 7 ms round trip, a ping 1 ms.

## Alerts

After a HELLO the board sends each new alert as an `A0` event, from the same
ring as `/api/alerts`. What was raised before the HELLO is not sent.

The head unit's screen level (`huBright`, src/app/HuBright.h) goes the same
way: `{"t":"bright","v":n}` after each HELLO and whenever the dash dimmer
moves it, at most every 300 ms, before any waiting alert. The app sets the
head unit's brightness with it (android `screen/MsBrightness.kt`: DUDU7's
`com.syu.ms` toolkit, command 10), but only while its own «Яскравість екрана» is off or has no permission
(`screen/ScreenBrightness.kt`, on by default). Links only: over WiFi the app gets none.

## Net: the app's internet

The board's own GitHub requests, the update check and download (`GhOta`) and the
log push (`LogPush`), go through the app when it is on the link and said
`"net":1` in its HELLO; over WiFi otherwise. The board composes each request as
it does for WiFi, Authorization header and all; the app makes it with Android's
TLS and moves the bytes. It goes to GitHub over https only (the board's
`GhRelease::trustedUrl` list, on the app's side too), follows the redirects
itself and says where it ended up; the board checks that URL again.

One transfer at a time (the network worker, NetJob, already serialises GhOta and LogPush). The
response body goes into a 16 kB stream buffer in PSRAM, and the app may send no
more than 16 kB past the board's last NET_ACK: a 1.7 MB image cannot outrun the
flash writes.

Measured on the bench with `tools/usb_link.py gateway` playing the app: the
update check through it (the release JSON, 20 kB, in 0.2 s), then the install:
SHA256SUMS, the 302 to the CDN, 1 669 216 bytes in 24 s (64 kB/s), SHA-256
checked, the image booted and passed its OTA trial.

## Host alive

Any frame from the app marks the host alive; the app pings every second. Alive
means a frame within 3 s. The WiFi policy (later in 1.6) reads that.

## Over Bluetooth LE (1.10)

Owner, 2026-11-07: the head unit's WiFi switches to 5 GHz on its own (the S3
sees 2.4 GHz only) and USB never enumerated in the car, so the app needs a
third way in. The S3 has no classic Bluetooth (no SPP): the same frame stream
goes over one GATT service on BleHub's server.

| what | UUID | properties |
| --- | --- | --- |
| service | `4d4f0100-6c69-6e6b-8000-4d6567614f70` | |
| RX, app → board | `4d4f0101-6c69-6e6b-8000-4d6567614f70` | write, write without response, **encrypted** |
| TX, board → app | `4d4f0102-6c69-6e6b-8000-4d6567614f70` | notify |

- The bytes are the USB link's, frames split anywhere: the app writes chunks of
  MTU-3 (it asks for 247), the board notifies chunks of MTU-3; both parsers
  reassemble. Everything above the frames is shared: `Link::Session`
  (src/link/LinkSession.*) runs the same HELLO, channels, events and net over a
  `Link::Pipe`, `UsbPipe` or `BlePipe`; one task, `applink`, serves both
  sessions (`AppLink`, src/link/AppLink.*). HELLO's reply says `"via"`.
- **Security.** RX needs an encrypted link, so the first write bonds (Just
  Works, SC, as the iPhone and the HID host do). The board answers nothing
  before a HELLO on an encrypted link. The settings page over BLE is as open as
  over the AP: whoever bonds is in. Плата › Bluetooth › «Забути телефон» forgets
  every bond.
- **Modes.** The service is there in every `bleMode` but `off`; `app` («Лише
  апка на ГУ») is the link alone. The board takes two connections in every
  mode (the head unit's app beside an iPhone). Discovery: the advertising name
  is `MEGA`; `keyboard`, `both` and `app` put `MegaOpen` in the scan response,
  `app` also the service UUID; `ams` keeps MeganeCAN's iPhone-proven packet
  untouched (no scan response), so there the app matches `MEGA`.
  In `ams` and `both` with no iPhone on, the head unit's connection gets the
  iPhone probe first (src/bluetooth.cpp `ServiceAms`): the board asks for the
  bond itself, looks for AMS for the probe's budget, then marks the peer
  `NotAms` and leaves it alone. Harmless (the app needs the bond anyway), one
  pairing prompt on the head unit either way; `app` mode has no probe.
- **WiFi stays.** USB with an app that offered `net` turns WiFi off (`wifiAuto`,
  below); BLE never does. The board's own GitHub requests take the USB app
  first, then WiFi when the station is online, then the BLE app
  (`AppLink::netFirst`): the log push and the update still go out when the head
  unit's hotspot has moved to 5 GHz, slowly.
- **Speed.** Not measured yet on a board. Expect 10-30 kB/s: the page is a few
  seconds, a GitHub update (1.7 MB through the app) a minute or two.
- **Diagnostics.** `/api/status` `linkVia` and `ble` (the session counters plus
  `subscribed`, `mtu`, `peer`, `overflow` = RX bytes the 8 kB buffer had no
  room for, `unencrypted` = writes refused, `notifyRetries`); `/api/health`
  chain `app` (`app_usb`, `app_ble`, `app_none`, `app_none_ble_off`); log tag
  `[link]` (subscribe, HELLO, gone, `app via usb|ble|none`).

## Cost

TinyUSB (its task, the CDC and vendor FIFOs) takes about 23 kB of DRAM before
`setup()` runs: 220 kB free at boot against 244 kB with the USB-Serial-JTAG
console. WiFi off gives back 27 kB (bench: 55 -> 82 kB free); the rest of the
84 kB WiFi took at boot (netif, lwIP, the event loop) stays. Bluetooth off
(Плата › Bluetooth, a reboot) is the other big one.

## WiFi on demand

Settings › «Без WiFi, коли є USB» (`wifiAuto`, off by default, live): once the
app has been on the link for 10 s, WiFi stops (`[wifi] off: the app is on USB`);
10 s after the app is gone it starts again as at boot, home network first, then
the AP (`[wifi] on again`). Never mid-join and never with a phone on the board's
own AP. The OTA trial counts the app on the link as a way in, like WiFi
(`hkWifiSeen`). `/api/status` `mode` is `off` then.

Two things that turned WiFi straight back on: the core's auto-reconnect answers
the disconnect that stopping causes (off before stopping, `start()` puts it
back), and loop() going on into the AP's join retry in the same pass.

## The WebUSB page

`web/usb/` is the same settings page in a desktop or Android Chrome/Edge, over
the same link: https://barbedx.github.io/MegaOpen/usb/ (when Pages is on). WebUSB
on `t2can` names the repo page, https://github.com/Barbedx/MegaOpen (2.0.2: the
Pages site was off and the old address a 404). GitHub Pages
serves only a shell (`.github/workflows/pages.yml`): the board's own page comes
over USB, so it is always the firmware's.

| file | what |
| --- | --- |
| `link.js` | the frames, the HTTP framing as `HttpWire.kt`, a `Board` on a WebUSB device: the app's `UsbLink.kt` |
| `shell.js` | the chooser, the bar, `GET /` over the link drawn in a frame, `window.MOLink` in that frame |
| `index.html` | the shell; its first script hands a reloaded frame back to the shell |
| `sw.js` | the shell's four files kept, so it opens without internet after one visit |

The shell asks for vendor 303A with an interface of class FF, sends HELLO
without `"net"`, and gives the frame `MOLink.request/download/saveText` before
the page's own script runs: 10-api.js takes the app's path unchanged. The frame
is written with `document.open()`, so its URL is the shell's and the page's
`#board` links stay in the same document. The page's language switch reloads
the frame onto the shell's address; the shell's first script sees itself framed
and has the parent draw the board's page again. A `fetch('/…')` of the page's
own (`/i18n/en.json`) goes over the link too.

Where the app and the browser differ:

- **Idle channels.** The board drops a channel quiet for 15 s with `91 timeout`,
  which can cross a new request on it. The page sends `11 CLOSE` on its own
  idle channels at 10 s.
- **A lost request.** A GET answered by `91` or by FIN with no bytes yet, when
  the server dropped the socket under it, is sent again once. A POST is not.
- **The page's own timeout.** `11 CLOSE`, then a PING with a number. The
  channel is used again only when that PONG is back, behind anything the board
  had sent on it.
- **An error answer.** The server may close after a status of 400 or more. The
  channel waits up to 300 ms for that FIN before the next request.
- **A cut frame.** `send()` gives up a frame after 500 ms without room and the
  channel closes without a word. The cut frame's length would make a parser
  wait for bytes that never come, swallowing the frames after it. The page's
  parser stops waiting once a whole frame with a good CRC follows, and the
  answers in flight are dropped: a GET goes again once, a POST fails.
- **Silence.** No frame for 15 s ends the link. The page reconnects by itself
  after a replug or a reboot: the browser keeps the device allowed.

To the board the page is an app on the link: it pings every second, so with
«Без WiFi, коли є USB» on, WiFi stops 10 s after it connects and comes back
10 s after the tab closes.

Only one program holds the vendor interface: the app, the page, or
`tools/usb_link.py`. On Windows the WinUSB binding is the MS OS 2.0 descriptor,
which only `t2can` has; under `t2can_usbhid` the page cannot open the board.

Tests: `node tools/test_webusb.mjs` (CI, the Pages workflow) runs `link.js`
against a fake board. `node tools/webusb_e2e.mjs` runs the whole page in
headless Chrome with a fake device, the real `PAGE_APP_GZ` and the simulator's
mock board behind it.

## Diagnostics

`/api/status` `usb` (also in the status snapshot the log push sends every 10
minutes) and the `[usb]` log lines say what the bus did, in three layers:

| layer | fields | means |
| --- | --- | --- |
| the bus | `sof`, `sofAgoMs`, `busUps` | a host drives the bus: the S3's DSTS.SOFFN moves once a millisecond once a host has reset the bus and enabled the port, enumerated or not. Still: no cable, no data wires, a dead or latched port. Read by the usblink task every pass, no TinyUSB callback needed. |
| enumeration | `addressed`, `mounts`, `unmounts`, `suspends`, `resumes`, `mounted` | `addressed` (`tud_connected`): the host read the descriptors and set an address; `mounted`: it chose a configuration. Addressed and never mounted: a host that refused the composite. |
| the app | `alive`, `hello`, `open`, `reqs`, `fails`, `dropped`, `rx`, `tx`, `bad` | frames and requests from MegaOpen Companion or the WebUSB page. |

In the car on 1.6.9 (boots 196-204, 2026-10-30/31) the second and third layers
stayed at zero for days and could not say whether a host was even there; the
first was added for that (1.6.10). The log: `host: SOFs on the bus`, `host:
bus idle, no SOF for N ms`, `host: addressed the device`, `host: bus reset or
unplugged`, `host: bus suspended` / `resumed`, `link up: a host configured the
device`, `link down`.
