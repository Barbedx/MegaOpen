# Companion in the emulator, on a board on the PC's USB (the bench)

Status: 2026-12-14, branch `feat/bench-avd` (on `feat/2.0-app`, link protocol 3).

Goal: run the debug app in the Android Emulator (AVD) on the PC and have it
talk to a real board on the PC's USB exactly as on the head unit: the same
`LinkSession`, the same protocol 3 (`mo-protocol-2.0.md`), the same frames the
board's vendor interface carries (`usb-link.md`). The board can read CAN from a
bench emulator meanwhile; nothing on the board changes.

## Why a bridge

The Windows emulator cannot pass a USB device through. So the PC opens the
board's vendor interface and the app reaches it over TCP:

```
board (303A:80C3, vendor itf, WinUSB)
   | libusb (pyusb)
tools/link_bridge.py  127.0.0.1:7780       raw bytes both ways, unchanged
   | TCP (the AVD's 10.0.2.2 = the PC's 127.0.0.1)
app: UsbLink -> TcpPipe -> LinkSession     the rest of the app as on USB
```

- `tools/link_bridge.py`: opens the board as `tools/usb_link.py` does (it
  imports its backend and CRC), one TCP client at a time (a new one replaces
  the old). The port listens only while the board is open: off USB, a connect
  is refused (the app sees no device); when the board leaves USB the client is
  dropped (as an unplug ends the head unit's session) and the port closes until
  it is back. It never
  parses or alters the stream; its 10 s line counts frames in a copy. The
  board's bytes with no client are read and dropped, so its IN endpoint never
  stalls.
- `link/TcpPipe.kt`: a `Pipe` on a socket; the socket's end is the pipe's
  `gone` (`bench bridge closed`), so the session ends at once, not after 5 s.
- `UsbLink.bench` (`TcpPipe.Target`): set, `UsbLink` connects to it instead of
  the USB device, with the same session and HELLO timeout; its state, stats and
  `mo` are the USB ones, so `BoardConnection` shows "USB" and every consumer
  (poller, rings, capture, OTA, ELM) works unchanged. `plugged()` replaces
  `device() != null` in `BoardConnection`.
- Debug builds only: the setter keeps `null` unless `BuildConfig.DEBUG`;
  `link/Bench` stores the target in the app's `bench` preferences and is set by
  MainActivity's debug extra `bench` (`host:port`, a port, or `off`). A release
  APK has no way to set it and behaves as before.
- `MoBench` log tag (debug, bench only): `target`, `HELLO {...}`, `failed`,
  `ended`.

## Running it

```
py -3 tools/avd_bench.py --fake              # no board: tools/fake_board.py answers on the port
py -3 tools/avd_bench.py                     # the board on USB through link_bridge.py
py -3 tools/avd_bench.py --headless --wait 90  # no window, exit 0 once the app logs HELLO
py -3 tools/avd_bench.py --build             # gradle assembleDebug (its own build dir) first
py -3 tools/avd_bench.py --off               # clear the target: the app is back to plain USB
```

By hand:

```
py -3 tools/link_bridge.py --port 7780
adb install -r -g app-debug.apk
adb shell am start -n ua.megaopen.companion.dev/ua.megaopen.companion.ui.MainActivity --es bench 10.0.2.2:7780
adb logcat -s MoBench
```

`--build` uses its own build dir (`-I D:/mo-build/gradle/init-avd.gradle`, out
in `D:/mo-build/gradle/out-avd`), not the one other worktrees share.

The AVD: `mo_bench`, x86_64 android-34 google_apis, 1280x720 at 160 dpi (a
head unit's), in `D:/mo-build/avd` (`ANDROID_AVD_HOME`). The connection
setting must allow USB (`auto` or `usb`, the default `auto` does).

## Limits

- One link per board: the bridge holds the vendor interface, so
  `tools/usb_link.py` and WebUSB cannot use it at the same time.
- The PC's USB timing is not the head unit's; the link's own times (PING 1 s,
  5 s dead, the board's 3 s app gone) hold over TCP on loopback.
- `tools/fake_board.py` serves HELLO, LAST_WORDS, PING, `/api/status` and
  RESULT for the rest (caps `http leds sig knob`): enough for the session, not
  for the rings, CAN stream, diag or OTA. Those need the board.
- Tested without a board (2026-12-14): `TcpPipeTest` (a session over a real
  socket), the AVD with `fake_board.py` (HELLO, LAST_WORDS, PING, HTTP, an
  alert EVENT answered by LEDS, DIAG_REQ refused), and `link_bridge.py` with
  its `Board` swapped for a simulated one (the AVD through the bridge, the
  board leaving USB and coming back: the app reconnects in ~4 s).
- Found on the way and fixed (BACKLOG «Done», 2026-12-14): the APK lacked
  `ddt/x84.json.gz` (the app died on its first poll; the asset is
  `ddt/x84.json.gzip` now, `DdtPackagedTest`), and a pipe dying during the
  HELLO wait stopped the app's connection loop (`BoardConnectionTest`).
