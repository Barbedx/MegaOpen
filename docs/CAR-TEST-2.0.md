# First drive with 2.0

For the owner. The board is already flashed with 2.0 (one USB flash at home,
`-factory.bin`, NVS kept). Before each step: **do**, **see**, **if not**.
Nothing here needs WiFi except step 9. Use the tablet's USB, not the board's
serial port.

## 0. Install

- **Do**: on the HU install the 2.0 Companion APK (the rc channel in the
  app's update, or the APK from the release page). Allow the USB dialog with
  «always».
- **See**: the app starts, finds the board over USB, the board card shows
  `MegaOpen 2.0.0`.
- **If not**: «no board» with the cable in: USB permission was refused (replug,
  tick «always») or the HU's port is data-less; see the board card's `usb`
  layers (bus, addressed, mounted). The board's panel and UART work without
  the app, so check those first (steps 1-2).

## 1. The panel

- **Do**: ignition on, wait 10 s.
- **See**: the panel registers and shows the board's screens (clock, car data);
  hold the right knob: the menu opens, with a «Recovery mode» row near the end.
- **If not**: a blank panel with the app dead is a board problem; photograph the
  glass and grab the log (step 10). A panel that shows the screens but no
  app values is step 6.

## 2. The UART to the HU (DUDU)

- **Do**: open DUDU's car screens: doors, climate, odometer, speed.
- **See**: doors react, climate and odometer show values, as on 1.23.
- **If not**: the canbox line or the decode. The board forms these frames alone
  (no app needed): kill the app and look again; if it is the same, it is the
  board; photograph the screens.

## 3. Knobs and volume

- **Do**: turn both knobs, press them, first with the app stopped, then with it
  running.
- **See**: volume and keys reach the HU in both cases; the rings light. With
  the app, knob events also appear in its board card.
- **If not**: works without the app and not with it: the app swallows or
  recolours the rings (an alert); works with neither: the knobs, a board
  problem.

## 4. App link

- **Do**: start the app cold (force-stop, start).
- **See**: HELLO within a few seconds; the board card gives build, boot number,
  reset reason, the CAN and log rings, and the last words of the previous run.
- **If not**: a repeating reconnect: the USB cable or the HU's port. The ring
  `lost` counter rising means the app was away longer than ~10 min of CAN.

## 5. Live CAN in the app

- **Do**: open the live CAN / signals in the app while driving a little.
- **See**: speed, rpm, doors, fuel change live; the app's CAN record grows.
- **If not**: values frozen: the CAN A bus is not heard (500k is fixed now, no
  autobaud). The board card's `[can]` state and fps say whether frames arrive.

## 6. Climate cabin temperature on the panel

- **Do**: with the poller on in the app (climate), look at the panel's car
  screen.
- **See**: the cabin temperature shows, and goes to `--` about 30 s after you
  stop the app.
- **If not**: the poller is off or the climate ECU does not answer without its
  session (it needs `diag/ses`); the app's diagnostic log says which. Nothing
  on the glass but the app has it: the app's SIG_SET to the board failed (logs).

## 7. ELM from pyren on the HU

- **Do**: with the adapter on in the app, point pyren (RenScan, Car Scanner)
  at `127.0.0.1:35000` and read the climate or engine ECU.
- **See**: the adapter answers, the ECU's identification reads.
- **If not**: `BUS BUSY` means the app's poller owns the bus; a closed socket
  means the app is not running; a refusal is the firewall (writes only when
  armed, 10 min).

## 8. Check Injection / the blackbox

- **Do**: nothing on purpose. If the engine ECU raises its fault, do not
  switch the ignition off at once.
- **See**: the board saves the CAN ring to a blackbox slot; the app pulls it
  and lists it.
- **If not**: the app shows no slot: take the board's logs (step 10).

## 9. Recovery mode and AP OTA

Do this parked, once, with a phone.

- **Do**: panel menu › «Recovery mode» › «Yes, recovery».
- **See**: the board restarts; the panel goes blank (the recovery image has no
  panel); the WiFi `MegaOpen-XXXX` appears (password `megaopen`). On the phone
  open `http://192.168.4.1`: the upload page with «start the main image».
  Press it: the main image boots, the panel is back.
- **If not**: no AP after a minute: the recovery image did not start (then the
  tablet's app can still flash over USB). The panel not back after «start»:
  grab the log.
- A power-off and on also returns from a manual recovery. After three crashes
  the board stays in recovery until a new image or «start the main image».

## 10. If something fails: what to grab

- The app's board card: build, boot number, reset reason, last words.
- The app's board logs (pull the log ring and push to GitHub, or save from
  the app) and the coredump if the card lists one; the blackbox slot if one
  was saved.
- The app's own log of the poller and the USB link.
- Photograph: the panel's screens (a blank, a wrong row, the menu), DUDU's
  canbox screens, the recovery page.
- Say the time of day and what you were doing; the ring's gap markers and the
  boot numbers are matched against it.
