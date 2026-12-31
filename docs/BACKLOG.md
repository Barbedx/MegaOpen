# Firmware backlog

The owner's standing ask (2026-09-27): take the firmware to "ideal" over many
sessions, and write down every bug and rough edge as it is seen, so it can be
implemented later. One line of what, one of evidence, one of where. Newest
findings at the top of each section; move an item to **Done** with its commit.

Evidence rule: "seen on camera" means the laptop camera pointed at the bench
panel (`py` + OpenCV, device 0), not inferred from an ACK.

## Findings

The owner's ask (2026-11-03): every inconsistency, bug, suspicion or rough
edge an agent sees goes here first, even when it is off the task, and is not
fixed on the side. The owner asks for a sweep from time to time; then each
entry is fixed (moved to **Done** with its commit), promoted to an Open section,
or dropped with a word why. Newest at the top. One entry: date, what, evidence,
where.

- **2026-12-31 (form #743): `clim_evap` (0x374 byte 3) behaves as the evaporator; its row is still marked a hypothesis.** `mo-4580`, 16-30.12, 45 boots, `can-*.bin`: compressor
  (`0x625` b1 bit 7) on for 30 s and more: 5° or less in all 2910 points, median 3.0; off for 60 s and more: median 9.0, 5..95 % = 6..13.5, but 3 % are 5° or less in the cold (27.12: down to 1°). After switching off
  it rises 3 -> 12 in ~30 s (29.12 20:26:32), after switching on it falls 14 -> 3.5 in 30 s (30.12 19:51:15). Sent with no poll (`boot-02161`: 24 requests in 24 min); 0xFF mostly within 5 s of the engine's stop.
  Not proven by DDT: `21 90` «Temperature Evapo» (`Clim_X84_SERIE`, byte 19) is `FFFF` on this car in all replies looked at. No warm weather in these logs. `DF_HYPOTHESIS` in `decode_defaults.inc` not touched.
- **2026-12-31 (#763): `AppSync` can write over an edit of `app.json` made on GitHub in the second between its read and its write.**
  `AppSync.send` calls `Cloud.put` with no sha; `GitHub.put` asks for the present sha itself, and asks again after a 409, so the edit is
  overwritten with no word. Read in the code, not seen. `BoardSync` does it with `Cloud.replace` (only over the copy read, else merge again);
  the same would do here, but AppSync has no merge by key: it needs C8 decided too (`docs/web-diag/BACKLOG.md`).
- **2026-12-30 (#744): the head unit's brightness by the dash rheostat and by day: possible, but «Screen by dash» as it is does not fit this car.** Read only: `hu-851907` and `mo-4580`
  (`can-*` 2026-12-24 .. 12-29), DUDUOS 260929. Bytes below count from 0.
  - **Proven, what the screen does now.** Android's `screen_brightness` runs over 1..255 on this unit (`hu-*` `settings set` lines), so the 155 of `MsBrightness.kt`'s comment (the default
    `S2`/`U2` in `u0/b.java`; the platforms override it to 0, 50, ...) is not its floor. The level goes by `car_mode`, which follows the position lamps about 1 s later, by day too (12-27 12:22, 13:51).
    Lamps off: 232 (91 %) since 12-24, 255 before. Lamps on: 255 on 12-27, dragged down to 1 on 12-28 16:11:04, 1 in every drive since. So at night the setting is already at its bottom.
  - **Probable, why «dim by day»:** the lamps on by day give the night level, now 1; lamps off give 232, not 255. No daytime log after 12-28 16:47, so not seen.
  - **DUDU's own means** (strings of `com.dudu.autoui`, its code is packed): «Надзвичайно темний режим» (`a7h`, with a brightness `a7i` and a link to the night mode `a7j`) and «Регулювання струму
    підсвічування» (`dr5`: the minimum current sets the darkest screen, not under 30, flicker or black; the maximum the brightest, not over 75, burns the panel). The second is the backlight itself.
    The first is probably Android's Extra Dim, a darker picture on the same backlight: `reduce_bright_colors_activated` is written 2-4 ms from the brightness when the mode flips. Its value is refused to
    the app. An app needs WRITE_SECURE_SETTINGS for it (adb or a system signature); where the current is stored was not found (nothing in system, system_ext, product, `com.syu.ms`).
  - **Proven, the rheostat:** `0x645` b1. Steady values only about 0x31-0x35 (12-24 16:15 .. 12-27 14 h) and 0xF1-0xF6 (since), noise ±2 with the knob still; the turn of 12-24 16:15:19 passes
    15..243 in 100 ms frames, so it is continuous, not steps. Each lamp switch-on fades from the top to the set value in 1-2 s. b2 (`DashBacklightDayMax`) is 0xFF in all 6690 records.
    `signal-glossary.md` still calls the row a hypothesis; it was confirmed on 2026-10-25.
  - **«Screen by dash» (`huBright`)** is in board 2.1.1 and the app has its switch (Settings › Board › «Екран ГУ за реостатом приладів»). Never ran in the car: no `bright:` line in any `mo-4580` or
    `hu-851907` log; `config/settings.json` says false (stale, 2026-12-14). Turned on as is, by the code and the values above:
    (1) the knob is at the top now, 0xF4 -> 96 % -> 245 of 255 at night (gain 20 % would give 19 %);
    (2) `HuBright::level` gives `huBrightMax` for 0xFF, so one Max serves both the day and the night top, and auto dipped beams with the dash unlit (0x60D b0 = 02, 12-25 15:28:56) give full brightness at night;
    (3) about 3 s after each lamp switch something, probably the launcher («Яскравість слідує за світлом»), writes its own 1 or 232; the board does not send a level twice (`_brSent`) and `com.syu.ms`
    drops an equal one (`u0/d.java` R/T), so the launcher's stays until the knob moves.
    The app has no WRITE_SETTINGS either; `com.syu.ms`'s toolkit needs no permission.
  - **By day:** the setting's ceiling is 255; past it only the maximum current. Light outside: the climate's sun sensor (`21 C1` byte 10 (from 1), x3 W/m², read by the app) and 0x35D b5 (0 at night, up to 54
    on 12-27, 0 much of that day too, so not enough alone). Auto dipped beams and the time are the fallback. The head unit's own light sensor: not found, not proven absent.
  - **Proposed, app only:** Companion holds the level itself: night = the knob over its own range, day (by the sun, not by the lamps) = 100 %, its own day and night limits, sent again after each `car_mode`
    or foreign `screen_brightness` change. The board already gives `0x645` through `/api/live`, no firmware needed. First the minimum current in the car: no app goes darker than that.
  - **2026-12-31, built (form #742), Companion only: `android/.../screen/ScreenLevel.kt` (pure), `ScreenBrightness.kt`, the page «Яскравість екрана», on by default.** «Screen by dash» acts only with it off or not permitted.
    - **«Dim by day» is proven now:** 12-31 10:16:28 `car_mode` 0 -> 1, 10:16:32 the brightness 232 -> 1, in daylight.
    - **The sun sensor alone cannot tell the day from the night:** in all 21066 `61 C1` readings (12-15 .. 12-31) byte 10 is not 0 only with the sun 8° up or more, often 0 up to 14° (12-27 14:00-15:28 all 0),
      always 0 at night. So day = the sensor sees light, or the sun is up by the clock and the place (GPS, kept on the device to a degree).
    - **Not checked on the head unit:** the permission, the writes against the launcher's, the look of the night levels (1..64 of 255 by the knob) and of the dusk (0° .. -5°, set by two drags by hand, 12-24 and 12-28).
      Read the app's log `screen:` lines after the first drive.

- **2026-12-30 (#741): `accel_long` (0x2A0) cannot show a slope: it is computed, not measured.** The X84 matrix names it «Accélération longitudinale calculée» (`v84.05.json`,
  `Vehicle_Dynamic`). In the car: 0 in all 71 stands; over 8928 points of driving `accel_long` = 1.0 × dv/dt + 0.015 (±0.13) × g × the road's grade by GPS altitude (an accelerometer gives 1).
  `accel_lat` is a real sensor (DDT `Esp_X84_Phase_2_v4`, `21 0A`, has its learnt offset): in stands 0.008..0.088 g, noise 0.005 g; driving, `accel_lat` − v × yaw keeps 0.026 g (1.5°) of scatter,
  median +0.056 g on a straight. Its sign for a tilt (+ = the right side lower) and its zero are not checked in the car.
- **2026-12-30 (#741): `yaw_rate` (0x2A0 b4-5) is + to the LEFT, its scale right: proven, no longer a hypothesis.** Board `mo-4580`, 2026-12-27 12:55 .. 12-29 22:13, against the GPS course of `hu-851907`
  (`gps-*.csv`, `brg`, + clockwise): 9275 pairs of fixes, correlation −0.867, slope −0.953; of 342 turns of 10° and more between two fixes 327 have the opposite sign (178 right, 164 left). E.g. 12-27 21:33:36
  the course +39°, the yaw integral −30°; 12-29 19:27:15 −52° and +50° (`run-20261229-192414`). The same drives also say, not changed in the decoder: 0x285 `wheel_rr` − `wheel_rl` goes with it (0.997, sign the same
  in all 1023 points), 0x284 too (0.939), so the wheels' right and left are as named; `accel_lat` is + in a left turn (98 %).
- **2026-12-30 (#741): the car's own tilt angles are on 0x75E, which this car does not send.** «Inclinaison véhicule en pente / en dévers» come from the electric parking brake; no 0x75E in 1143
  capture files of `mo-4580` read (every fourth of `boot-*` and `cap/`), and the DDT4all scan of 2026-06-14 lists no such ECU.
- **2026-12-30 (#741): the DUDU7's firmware drives an accelerometer; the chip itself is not proven.** Official DUDUOS 260929 (`6318_1.zip` → `payload.bin`). In the firmware: the sensor hub's image
  `ch_sys` has the drivers `acc_/gyro_lsm6dsl` and `acc_/gyro_lsm6dsoq` (ST; both on I2C bus 5, address 0x6B, position 0: the axes as the chip has them) and a barometer SPL06; `sprd-sensorhub` is in all
  three device trees of `vendor_boot` (the first: UIS7870SC); the HAL is `sensors.unisoc.so`, `android.hardware.sensor.accelerometer.xml` and `.gyroscope.xml` are in vendor. `com.syu.ms` starts the sensors on the 7870 with
  no check. NOT proven: that the chip is soldered on this unit (the hub looks for it at start, `check id failed` if not; the feature files and the HAL's static list say nothing), and how the
  chip stands to the car. Companion says both in its log (`sensors:`, `sensor:`, `sensor check:`, `tilt:`). To read after the first drive; then one known slope to check the sign.
- **2026-12-30 (#741): the launcher's slot is 808 dp high, the tilt fits.** All 43 embedded starts in `hu-*` logs: 597x808 (26), 608x808 (15), 441x808 (2); the tilt needs 480 dp.

- **2026-12-29 (form #721): the steering lock's eight signs are read, to find what is behind the UCH's 9500** (`feat/uch-lock-signs`; tests only, never asked of the car). 9500 «UCH DTC unique»
  is one code for 59 signs of the UCH: 51 are in `21 14` (read; none changed when 9500 came on 23, 27, 28 and 29.12), the other 8 only in `21 AA`, beside the key secret «Code verrou _84»
  (bytes 19-20). `diag/LockSigns.kt`: one request object passes `MoDiagPort`, which cuts the reply to the signs and wipes it; any other `21 AA` is refused as before; a board under 2.0.4 (no
  `SecretMask.h`) is not asked. Asked by the poller after the codes (first pass, with 9500, once after it) and by the UCH's faults page. **Not confirmed:** the bits are the same in all ten
  UCH_84* files, and this UCH (soft 0322, version 0460) is in `UCH_84_J84_05_00`'s list, but no reply of it was ever seen; one that is not 26 bytes long is not decoded. Next: the first real reply's length and signs with 9500 there (`poll: blk_uch lock signs`).
- **2026-12-29: 25.0 «Tension verrou hors limites» is in DDT's `21 AA` only**, not in pyren's DF002 (10058): with that sign alone pyren shows no fault while 9500 is there.

- **2026-12-28 (#698): the owner's words of 2026-12-15 were done in another place.** «давай туди просто вольтаж … типу 13.4V якраз 5 символів» was about the text
  beside the picture on the media screen; 2.0.2 put the voltage under the tryzub inside the scene `tryzubclock` and left the caption and its tail. Fixed on `fix/caption-short`.
- **2026-12-28 (#698): the bench page draws the caption one cell off** (`web/benchsim/affa3.js` `valueCell`, and `info`): from the left, a pitch of 10, so a fifth
  character runs into the picture. The glass has a pitch of 9 and sets the text against the picture. Its source branch `feat/screen-editor` is gone, so are
  `web/preview/*`, which `tools/gen_screens.mjs` needs: that tool cannot run.
- **2026-12-28 (#697): the feed's request to the board is full.** `CarFrame.query()` is 505 of the 512 characters its server takes (`CONFIG_HTTPD_MAX_URI_LEN`);
  one more name in `Sig.FEED` and the whole answer is refused. The A/C's three go in a second request (`Sig.FEED_AC`, every other round); the next signals go there.
- **2026-12-28 (#697): stray values in `61 A0`.** 13 of 112 954 replies in the last 45 boots of `mo-4580` have byte 21 at 0 or 43-45 bar with another reply's bytes in
  them (boot 2188, 2190, 2206, 2212: `... E1 E1 19 19 ...`). The A/C pressure takes the median of three; `boost` and `eng_batt` come from the same replies unfiltered.
  Not known whether the log lost frames or the reply reached the app so.
- **2026-12-28 (#688): the fog test has never met a real UCH or UPC.** What the car has to tell: whether the UPC lights the fogs at our
  0x60D (0x625 byte 1 0x08, and by eye: 0x625 comes only every 100 ms, a shorter blink is not in it), at 10 ms or only at 5 ms, and
  whether `tec` stays 0 beside the UCH's own 0x60D. The bench's car emulator was off the network, so no second node either.
  `FogTest.FRAME_FW` in the app («потрібна прошивка 2.1.1») must be the release that brings the board's part. Where: `src/diag/FogTest.*`.
  Bench (mo-8428, a temporary image with a simulated car, the controller in internal loopback): 1999 frames in 20.0 s, 1898 of the first 1900 gaps
  10 ms, the longest 15.2 ms, UCH and UPC frames none lost; no ACK on the wire -> one frame, `can_error`; stop and 3 s of silence end it.
  With ec8b447a (review's fixes), the same way: a word every 5 ms for 20 s ends by time, not «link»; a deaf UPC -> 5 ms after 5 s (~178 frames/s);
  D+ dropped mid-test -> over in 2.9 s; the engine's flag -> the test over, `10 C0` and `17 FF 00` out in the plain normal mode with no controller restart
  between; the key off -> over, and no start. `/api/status` beside the test: 46 -> ~70 ms (the bench's own car task load in it).
- **2026-12-28 (#688, bench): mo-8428 falls off USB for good, with and WITHOUT the fog test; cause open.** Twice the same end: «Device Descriptor
  Request Failed», `MO-UsbHeal` and `MO-UsbHealForce` no help. (1) boot 1292, the test and `/api/status` in a row; after the replug the boot was
  1293, `poweron`: no panic, no watchdog restart; the coredump in flash is an old image's (`7995ac58`, benchsim's TWAI). (2) `D:/mo-build/fog/hang.py`:
  2 repeats with the test ok, the control (no FOG_TEST, only `/api/status`): 1 ok, 1 lost, 0.9 s after the link opened.
  `MO-UsbHealForceCtl` (once, 21:48, the owner's OK, form #692) did not bring it back either: hub and controller answered rc=3010 (Windows wants a reboot).
  Common to both: Windows halted the IN pipe and `usb_link.py` cleared it (`clear_halt`) seconds before; other runs met one halt and lived.
  The branch's USB code is 2.0.15's (`UsbPipe.cpp`: a comment). **(3) Clean 2.0.15 (eb9de312, another USB serial), no test, the halted pipe NOT cleared**
  (`hang2.py noclear`: the tool closes the link and opens it again): 1 repeat ok (boot 1303), the second lost (boot 1304, 1.1 s after the link
  opened, ~40 `/api/status` in). So it is older than the fog test, and `clear_halt` is not needed for it; a halted pipe came before all three.
  Still open: the board's USB or the PC's (one PC, one root hub port, no other host tried). After (2) the boot went 1299 -> 1301: one more
  start than the replug explains, maybe the bench rescue's restart, which then did not help; not proven.
  **Not seen in the car on 2.0.15** (logs of 22-28.12, «Log reviews»): 19 boots, 11.4 h of link, no loss the board did not come back from by itself.
  Next: the same scenario on another host (Android); `D:/mo-build/fog/bench-hang-nvs.bin` keeps the USB registers in NVS. The main image has no
  watch for a deaf link (the recovery has: `RecoveryLink.cpp`, `s_deaf`). mo-8428 carries 2.0.15 with the serial MOBENCH550A.
  Read in the code since (nothing found that could stop USB or HTTP): FOG_STAT and the log go to queues that drop when full, never wait; the car
  task (prio 4, core 0) sleeps on its notify between passes; the critical sections copy one struct; TinyUSB's task has the highest priority.
- **2026-12-28 (#688): one shot and a lost arbitration, not proven.** The fog test's mode sends each frame once (`Mcp2518Source`, `once`). What the
  MCP2518FD does with a frame that LOSES ARBITRATION in that mode (dropped, or left in the one-frame FIFO) was not read: Microchip's manual (DS20005678) answered 403,
  and internal loopback has no second node. No ACK was tried twice on the bench: the test ends, the controller is restarted. On the car a wrong
  guess here shows as `refused=` in `[fog]` and the end `tx_refused`, or fewer of ours than counted; the restart at the end clears the FIFO.
- **2026-12-28 (#696): «Діагностика» leaves the OBD adapter's switch on.** `RenScanHost.arm()` posts `on` and `arm` to `/api/obd`; nothing puts
  `on` back, and the board stores it (`CarDiag.cpp`, `setObd`): after one armed command an external ELM app gets in for good. Read in the
  code only. The fog test puts its own back (`FogTest.putBack`). Where: `android/.../diag/RenScanHost.kt:65`.
- **2026-12-28 (#690): the UCH's `21 15` currents are crossed against DDT's names on this car.** All 18 non-zero replies (boots 2155, 2188,
  2190, 2192, 2194) beside 0x60D byte 1: right blinking (12) in bytes 2-3 («gauche»), left (6) in bytes 4-5 («droite»). Companion's
  `ind_cur_l/r` are fixed (`CarReads.uch2115`). Still by DDT's names: `web/diag` (`tools/webdiag_labels/uch.json:77`) and the bench's
  reference (`src/benchsim/core/ClimRef.cpp`, `decode2115`), and «Діагностика» › UCH › «Екрани DDT» › «Усі запити» › `2115`
  (none of DDT's own screens shows them; that base is for many UCHs: the owner decides). `21 14` (`ind_fault_l/r`): no proof either way, its indicator bits (byte 5,
  from 0) are 0 in every reply of these boots; a lamp taken out on a known side would tell.
- **2026-12-27 (#661): this car's UCH is 10058, not 10019.** The tab's scan on the head unit says `10058 UCH_BC84_S_0450_4C_A`
  (`hu-851907/2026-12-22/`, 21:05:08); supplier 001, soft 0322, version 0460, diag 76 is an exact match of DDT's `UCH_84_J84_05_00`
  (corrected 2026-12-28 from 0450, which is only in the name of pyren's file: the raw `21 80`, boot 2155, 1797433773.857, is
  `61 80 82 00 30 96 91 4C 30 30 31 00 00 32 04 02 03 22 04 60 …`, DDT bytes 17-18 soft, 19-20 version).
  The entries below that say 10019 took a neighbour of it. Its other blocks there: 10088, 10014, 10073, 10032.
- **2026-12-27 (#661): the windows after a door, in the base.** No setting by that name (glass down on opening, up on closing) in this
  UCH (10058, `UCH_84_J84_05_00`), in the phase 2 UCH files (`UCH_84P2_85_V2`..`V9_3`) or in the roof's `UCT_E84_SERIE_3`. Phase 2 has two window
  bits phase 1 has not: «Avec relevage auto vitres» (`3B A0 41`), «Avec liaison multifonction» (`3B A0 3E`). The roof's «Window Mode»
  (`21 0D` byte 5: 170 «after 1s», 255 «after second push») is about its button. This car's `21 0D` was never read: not in the logs.
- **2026-12-27 (#650): the graphics test takes much memory.** The app's PSS on the head unit: 450-640 MB in a drive, up to 1182 MB in
  «Тест графіки» at «Ультра» (log `hu-851907/2026-12-27/run-20261227-133513`, `gfx level=` lines). No crash seen. Where: `GfxTest`, `scale` 2 with `taa`.
- **2026-12-27 (#650): the effects' cost in ms misleads** (`EffectRuns.effectRow` `deltaMs`): it holds the pipeline's wait; `offFps` / `onFps` in the same row are right.
- **2026-12-27 (#555, #468): before the next board firmware is released, check on a board** updated from 2.0.15: the owner's own
  signals and the rows of the «Car» screen are still there (`SIG_USER_0` moved down by 6 when `SIG_DDT_0..5` went; the rows are stored
  by name, `carSigN0..2`, so they should be), and the «Firmware» row in the panel menu's Service shows on the real display. Neither seen on hardware yet.
- **2026-12-27 (#555): code with no caller in the product, left in: the owner decides.** Astra's review says "remove"
  to all but the `save*` and the constants. (1) Display wrappers, 0 callers: `PanelOps::postTime/postMenu/postHighlight/postConfirmBox/postInfoPopup/postMessageBox/postSelectButton/postTextStyled/postKey/postAbort`,
  `Ui::splashNow/noteManualClock/queueNotice`. (2) The editors' way in, 0 callers: `KeyPath` `gestureCfg/resMapCfg/resLearnReq/affaCfg/keyLast`,
  `Hu::sendNowWait` with its request channel; `Config::saveKeyMap/saveAffaMap/savePaneBits/saveResMap/saveHuSend`
  are the only writers of keys Config reads (removing them needs a migration step). (3) Called by tests only:
  `Migrations::Carry`, `CapFormat` v1 encode/decode, `Vehicle::setDiagPeriodMs`, `ResistiveMap::autoAssign`, `Rav4Emitter` setters.
  (4) Protocol constants with no use: `Mo.kt` (`OTA_IMAGE`, `NO_SLOT`, `DIAG_BAD`, `OBD_PARAM`, ...), kept as the protocol's table.
  **Done 2026-12-27 (`chore/car-editor-leftovers`, form #629):** the old car editor's: `diag/DdtWatch`, `SIG_DDT_0..5`, `Car::ruleSet/ruleLive/formulaSet/testRule`,
  `DecodeTable`'s edits (`apply`, `setMeasured`, `bindCan/bindConst`), `DecodeJson::canFrom`, `Keys` trigger/effect names. Left: the formulas and the rules
  still sit in `Staged<>` (`CarTask.cpp`, `CarRules.cpp`), which nobody stages into now; `/api/map`'s `const` source has no writer.
- **2026-12-27 (#555): code that reads an older format, left in on purpose.** Each moves stored data once; none is a shim for an older board or app.
  - `PollConfig.kt` `oldFormat` / `moveOn`: the head unit's `poll.json` of before (seconds under `interval`; the switches in the file). Without them an update puts the owner's intervals and switches back to the defaults.
  - `ItpmsConfig.kt` `OLD_DEFAULT_LEARN_KM` (`Settings.kt` `itpmsMigration`, `SettingsFile.kt`): a stored or filed 10 km was the old default, goes to 5 once (mark `itpmsCfgV`). Without it an old install stays at 10.
  - `CarLook.kt` `migration` / `fromOld`: the car's look from SharedPreferences `car_view` (before 2026-12-11) into the DataStore. Without it an update from such an install loses the colour, the body and the plate.
  - `Rav4Emitter.cpp` `DOORS_MIGRATED` and the 32-byte blob (v1) in `Tuning::fromBlob`: a board's stored head-unit tuning (NVS). Without them a board with an old blob gets the bonnet shown open (doors length 1) or loses its tuning. Stays: board 2.0.15 reads the same blob.
- **2026-12-27 (#555): knob readings nobody shows**: `Knobs::Service::Live` `potRaw/potLevel/potZone/potSteps`, `mA/mAWanted`, `busy` lost their reader with `/api/knobs/live`; `docs/knobs.md` §3-4 still names buttons of the old Кнопки page.
- **2026-12-25 — The 3D town, known gaps** (`CityWorld.kt`): bridges and flyovers lie flat on the ground; the
  carriageway's width goes by the road's class, the map's file has no lanes. Speed, memory and heat on the DUDU not measured.
- **2026-12-25 — The PC viewer (`tools/ccview`) does not know the graphics waves**: no own materials (paint, road,
  beams), no road marks, puddles, planar reflection or street lamps. A scene looks different there than in the app.
- **2026-12-25 — Filament names a material instance's textures only in `beginFrame`** (1.74.0): a texture replaced
  between `beginFrame` and `render` and destroyed at once is used after it is freed, and the process dies (the planar
  reflection switched off in «Ефекти»). `Planar.kt` and `SceneRig.kt` keep the old one a frame longer; any new
  texture that is replaced on the go needs the same.
- **2026-12-25 — Half floats in our materials**: `mediump` really is 16 bits (the emulator, the Mali too): a value over
  65504 turns infinite (a white spark or a black block in the bloom), a hash of fractions lines up in rows. Fixed where
  seen (`car.mat`, `beam.mat`, `ground.mat`); a new hash or a sum of lamps is `highp` or whole numbers.
- **2026-12-25 — FIXED (graphics wave 1): a stopped «Тест графіки» lost everything it measured.** The report was
  written only after the last run (about 4 min), so leaving the page, a crash or an update left pictures and no
  numbers; start and per-run lines went to logcat only. No `gfx/` path and no `gfx test: upload` line ever came to
  megaopen-logs from the car, though the owner remembers running it; the one trace is `settings gfx test: none`
  (`mo-4580/boot-02151/log-000013.txt:55`, about 2026-12-15 19:43, 2.0.1). Pictures of a stopped run may still be on
  the head unit: `Pictures/MegaOpen/gfx/<stamp>/`, a finished report in `Download/MegaOpen/gfx/`.
- **2026-12-25 — Suspicion: a day/night switch of the head unit stops «Тест графіки»**: `MainActivity` does not
  handle `uiMode` in `configChanges`, so it is recreated and the page's run is cancelled (now saved as stopped).
- **2026-12-25 — The car screen builds its 3D scene twice at a cold start**: `CarActivity` with no board logs `engine
  OPENGL` at about 1 s and again at about 5 s of the same process and the same activity (the view blinks empty for
  half a second). On the emulator, the same before the graphics wave (d5081945's view code). Cause not looked for.
- **2026-12-25 — FIXED (graphics wave 2: each effect has its own scene, camera and lamps): «Тест графіки» › «Ефекти»: bloom and soft shadows hardly show in the test's picture** (under
  0.5 % of the pixels at dusk, emulator): the cost is measured, the look is not. For wave 2 (bloom, shadows).
- **2026-12-25 — FIXED (graphics wave 2): car view: the model is loaded twice** (the car and its mirrored copy, `CarScene.init`
  `load(model.car)` x2): twice the parse, the textures and the GPU memory. `AssetLoader.createInstancedAsset`
  would share them. Found while planning the graphics waves; planned for wave 2.
- **2026-12-25 — FIXED (graphics wave 2): «Авто» never goes above the class's start preset**: `Governor` only steps down from it
  and back (`Ladder`), so a head unit with room to spare stays on «Середня». Not measured on a head unit.
- **2026-12-25 — Suspicion: the frame time the governor judges is rounded up to the display's 16.7 ms.**
  `FilamentCarView.pollFence` reads the fence once per vsync, so 17 ms of GPU work reads as 33: at a 60 fps
  budget that may drop to 30 fps with no need. To check against `gfx level` lines from the car.
- **2026-12-25 — `tools/avd_bench.py --build` is stale**: its `JAVA_HOME` names
  `openjdk/jdk-21.0.8`, which this PC no longer has. `--apk` works.
- **2026-12-25 — Compare view: tile B follows tile A's skyline** (`background.skyline`): the drawn city is one
  entity for both tiles, so «Нічний дощ» in B shows A's while driving.
- **2026-12-24 — FIXED (2026-12-27, form #627: the refuel's own window, 15 s, a tap opens its card; its line in
  the log; not seen on a screen yet): a found refuel is easy to miss on the screen.** The window over
  the other apps («Заправка? Підтвердіть у журналі») is there for 2.5 s and takes
  no touch; after it only the overview's action line says so, and a fault there
  now goes before it. The log has the `journal: found` line but none that the
  window was shown. Where: `service/AlertWindow.kt` (`SHOWN_MS`),
  `service/CompanionService.kt` (`journal.onFound`), `ui/overview/Attention.kt`.
- **2026-12-23 — The climate's sun sensor answers but reads very little.**
  `clim_sun` (0x764 `61 C1`, byte 10 x 3 W/m², DDT `Climatisation_regulee_Redesign_P0_X84_SERIE`
  and `Clim_X84_SERIE`) in every record of `mo-4580` so far: 0 after dark (one
  sample of 9 on 23.12 18:37:50), 6-9 on 17.12 11:58-12:44, the only one in
  daylight. It follows the light: 6 at `sun_lux` 46-58 klx, 9 at 65-74 klx, 0
  where `sun_lux` falls to 0. That is a raw byte of 2-3 of 255. Were both scales
  right, 50 klx would be some hundreds of W/m²; `sun_lux`'s scale is itself a
  hypothesis, so a weak sensor, a covered one and a wrong scale are not told
  apart. The climate had no fault code in the checks of 22-23.12 (DDT has 9102
  for this sensor). The effect of the sun on the climate: no data. To record: a
  sunny summer day, the climate on AUTO at one setpoint, 10 min in the sun, 10 in
  the shade, the sensor covered by a hand and lit by a lamp; look at `clim_sun`,
  `sun_lux`, `clim_air_set`, `clim_evap`, `cabin_temp`.
  0xFF as "no value" for this byte is not known: DDT says nothing of it, and
  6855 replies of the rings (raw 0, 2, 3 only), 42 in the board's text logs and
  41 in the blackbox dumps have no 0xFF in byte 10 (nor in the cabin's byte 9;
  only the evaporator's byte 8 has it). So `CarReads.clim21C1` takes 0xFF for 765
  W/m², the sensor's top; look again once a record has it.
- **2026-12-23 — Companion's live feed is 7 characters under the board's URI
  limit.** `/api/live?names=` with `Sig.FEED` is 505 characters now; the board's
  server takes 512 (`CONFIG_HTTPD_MAX_URI_LEN`) and refuses a longer one whole,
  so one more name would leave the car view with no data. `CarFrameTest` holds
  the limit. The next signal needs the feed split in two requests or a short form
  on the board. Where: `car/Sig.kt`, `src/net/WebUiMap.cpp` (`want[640]`).
- **2026-12-22 — RenScan dropped fault codes without a word (fixed in
  2.0.17; unit tests and the emulator only).** `readFaults()`
  skipped (1) a code not in the block's file, (2) a known code whose status
  type does not fit CLIP's formula, (3) all but the last of several faults with
  one code (airbag 9031, 9034-9036, ABS 50C3), and took an unparsed reply for
  an empty list. 2502 is not lost by our conversion: CLIP's own file of this
  engine (10088, `FG0110088`, S3000 A7, ident A791) has 57 codes and no 2502;
  the shipped `renscan.rsdb` against `pyrendata_236` over the model's 78 block
  files: 2439 codes, 0 lost, no text differs. DDT's `S3000_A791` has 71 codes
  and names it «Alternateur», so the names come from DDT where CLIP has none.
- **2026-12-22 — 2502 is "present" (`6E`) after every engine stop and `4E`
  while it runs** (hu-851907, see «Log reviews»): normal, the alternator does
  not charge. Companion does not count it as present with the engine stopped
  (`FaultWords.atRest`; only this code).
- **2026-12-23 — The heater's relay outputs are recorded; what they show is to
  be seen on the car.** `diag/poll/HeaterOutputs.kt` asks the UCH `21 12` once a
  second while the heater can work (unit tests only). In the records before it
  the 11 replies all came at 0 W: no CTP bit was ever seen set. To check on a
  cold start: the UCH answers every second with its `10 C0` renewed each 4 s,
  and which of CTP 1..3 are on at 300, 600 and 1000 W
  (`tools/drive_chart.py`, METHOD.md §9). Not read: the first 10 s of the
  engine (its start's record holds the queue). Without power the read lasts at
  most 5 min of a cold start, in summer too: no outside temperature the heater
  stays off at is known (it never came on in one drive at 8 °C, 21.12 19:26).
- **2026-12-22 — The UCH's stored DF027 was seen nowhere in the app (fixed in
  2.0.18; unit tests only, not seen on the car).** 10058 is a
  FAILFLAG file (faults as flags of `21 xx`, no `17 FF 00` in the base). Its
  `21 14` had byte 19 = 25 in every reply of boots 2155 and 2188-2194: DF027,
  the outside temperature sensor's circuit, stored, not present; `17 FF 00` says
  0 codes. The overview counted the list only, the block list had no number, and
  the page failed whole: DF002 needs `21 AA`, which the app refuses
  (`KeySecrets`), and the refusal ended the read (boot 2190, 21:05:08: `21 10`,
  `21 13`, `21 C0`, `21 14`, then nothing). So 2.0.17 did not show it either. Now
  one refused read costs its own flags (DF002, DF029, DF030: named on the page
  as not asked), and the page, the block list and the poller count by the same
  formulas (`flags.ts` -> `car.json` `poll.flags` -> `Flags.kt`; both sides are
  tested on `uch-flags.json`). A code of the list that repeats a flag is one
  fault: `UCH_84_J84_05_00` and `UCH_84P2_85` have one code, 9500 «UCH DTC
  unique», for all the flags, `UCH_84_J84_03_60` a code per fault (9501..950E,
  9209).
- **2026-12-22 — The roof (UCT, 0x74B) is read by its DDT file (`feat/roof-read`,
  unit tests and the emulator only).** The file: `UCT_E84_SERIE_3.json` in
  `../ddt-db/ecu.zip`, the base's only one for 74B; it was missed because the
  74 files unpacked for Companion before were picked by "X84" in the name and the CC is
  E84. This car's block, mo-4580 boot 2155, 2026-12-16 16:09:35: `21 80` ->
  diag 4, supplier 330, soft 0005, version 0004 (the file lists 0000..0002, so
  the version is not an exact match), `17 FF 00` -> `57 00` (inside `10 C0`).
  With no session this block refuses `17 FF 00` (`7F 80`; mo-4580 boot 2188,
  2026-12-22 20:12:29, 2.0.15), though the file does not deny it: the pass then
  goes on inside `10 C0`. Released in 2.0.16, its values but the codes marked
  "not checked on the car yet", the raw `21 0F` / `21 04` in the app's log.
  Before, only `17 FF 00` was asked; now twice a drive `17 FF 00`, `21 0F`,
  `10 C0`, `21 04`. Owed on the car: that `21 0F` and `21 04` answer, that a set
  bit of `21 0F` means "met" (only the items' names say so) and is the state now
  (DDT's request is «Last Error», its screen «Current Error»), and what makes
  «Roof Cycles without Error» start over.
- **2026-12-22 — `tools/gen_ddt_subset.py --out` on another drive ends in a
  traceback.** The file is written whole; only the closing line fails
  (`os.path.relpath` across C: and D:, line 190).
- **2026-12-22 — The oil level's scale is 0-8, not 0-15 (Companion fixed on
  `fix/oil-scale`; the board not).** `../ddt-db/ecu.zip`, `DisplayedOilLevel_84`
  of 0x715 (`v84.05.json` and the other CAN files alike): 0 = warning, 1..8 =
  bargraph elements, 15 = not available. The board still says "0-15"
  (`src/vehicle/Signals.cpp:149`, `Signals.h:200`, `CarSim.cpp:279`, and from it
  `web/diag/data/signals.json`) and shows 15 as a level on the panel: for the
  next board release. So the 1-2 of 2026-11-30 are 1-2 of 8, and the 0 of 16.12
  is the cluster's warning.
- **2026-12-22 — A Companion-only release hides the last board image from an
  older board.** `Releases.plan` looks only at the newest release: a board on
  2.0.9 is told "up to date" once 2.0.16 (no image) is Latest, though 2.0.15 has
  one. Both boards are on 2.0.15 already (HELLO: the car's mo-4580 22.12
  19:59:00, the bench's mo-8428 22.12 over USB), so nothing is lost now. `android/.../update/Releases.kt`.
- **2026-12-22 — The steering (742), the UPC (74D) and the UCH (745) say nothing
  to a read outside a session (fixed in 2.0.18, unit tests
  only).** mo-4580's CAN rings, boots 2188-2194: the UCH answered `17 FF 00` up
  to 5.4 s after its last `10 C0` (sent by the indicators) and never 7.2 s or
  more after it; the steering and the UPC never answered one without a session
  (22:13:50, engine running: silent) and answered at once after `10 C0`
  (21:05:45). The poller opened a session only on `7F xx 80`; now on a silence
  too, for every block whose DDT file has `10 C0` (`BlockClient.wantsSession`).
  Still open: the steering was silent to `10 C0` too at 21:10:37, and the airbag
  at 21:10:32, the ignition off since 21:09:06 (0x60D); the UPC answered then.
  Asleep with the ignition off is a guess. The poller asks the steering only
  with the engine not running, so it may stay unread: its two answers in
  `10 C0` (16.12 16:09:35, 22.12 21:05:45) both came with the engine running.
  Owed on the car: `10 C0` with the ignition on before the start.
- **2026-12-22 — The time after a stop is often too short for the other blocks.**
  mo-4580, CAN rings of boots 2188-2194, seven stops, from 0x181 = 0 to the key
  off (0x60D acc and ignition 0): 1.7, 1.9, 2.4, 9.0, 102, 156, 496 s. The
  stop's record (0638) holds the queue to about +6 s (first block asked +5.75
  .. +6.4), so after three stops of seven nobody is asked, and the record must
  not be cut. With the ignition off the steering is silent (0 of 16 requests),
  the ABS (once), the UPC and the roof answer. Done on
  `fix/silent-block-session`: UPC, roof, ABS, airbag, steering in turn
  (`Blocks.TURNS`), before the UCH's and the climate's codes; who had no turn
  is "not read" and goes first next time (`EventTurns`, `turns.txt`). Left: a
  car always parked in under 6 s with the board waking to a running engine
  never has these blocks read; only the owner's word can trade the record's
  last seconds for them.
- **2026-12-22 — The blocks read by event were asked with the engine running.**
  mo-4580, 2.0.16, CAN ring: boot 2194 22:13:50.2 / 22:13:53.0 the steering,
  the roof and the UPC (0x551 b5=02, 700-880 rpm: the board got its power with
  the engine running, and `DriveEvents` gave a "start" read to a standing car);
  boot 2190 20:57:58.0 the steering (a dip: 386, 0 for 0.1 s, 435 rpm, counted
  as a stop). Fixed on `fix/silent-block-session`: they are asked only while
  the engine is known to stand (rpm 0 for 1 s), the queue itself holds them
  else; `PollScheduleTest`. Price: a drive whose record begins with the engine
  running (most so far) has no read of them before the stop, and the steering
  has answered `10 C0` only with the engine running yet (16.12 16:09:35, 22.12
  21:05:45): owed on the car, with the ignition on before the start.
- **2026-12-22 — `poll.dtcReq` of the car file is not checked to be a read.**
  `BlockClient.dtcReq` sends whatever hex the file names (the engine's alone
  goes through `EngineSession.readOnly`; the flags' requests are checked since
  `fix/silent-block-session`). RenScan writes only `17FF00` / `1902AF`; the
  board's gate still refuses a clear or a write that is not armed. Not done.
- **2026-12-22 — The diagnostic page does not decode the roof's replies.**
  `web/diag/data/ddt.json` is cut from `DdtIdent.CAR`, which has no roof slot
  (`61 04` / `61 0F` of 0x76B are in the CAN ring). Found on `feat/roof-read`,
  not done.
- **2026-12-22 — fix/diag-audit after the review of 084f27c8.** mo-4580,
  rings 17-21.12: the key (0x60D acc and ignition 0) went off 3.9-7.1 s after
  the engine's stop in 6 of 9 stops with both in the ring (82-167 s in three),
  and the stop's record holds the queue 5 s, so "after the stop" alone would
  often read nothing; whether the blocks answer with the key off is not
  known (nothing is asked then). Added: a read at the drive's start
  (`DriveEvents`: the first link of a board's boot, engine running or not;
  not when the car already moves, and that is the only place a speed is
  asked for); the drive's counts on disk every 30 s and at the key going
  off, taken up after a kill, the table told at the key going off and ended
  at its last request. The poller's file glue (save, restore) has no test of
  its own; `Coverage` and `DriveEvents` have (since the review of 8e4c0eef
  the file is `CoverageFile`, with `CoverageFileTest`; a speed not known
  is not a standing car for the start's read; a start cut short by a lost
  link is given again to the blocks not read on that boot). The 51 user slots: the
  firmware's own formula set has 15 rows and `test_formulas` passes; the
  car's last stored car file (1.23, `config/car.json`) names no signal of its
  own; a set over the limit is refused with `formula_rows`, not cut.
- **2026-12-22 — fix/diag-audit after the review of 041ce549, and the bench.**
  The steering, the ABS, the UPC and the roof are read by event (a schedule,
  not a speed check: `Blocks.Def.scheduled`), the board got `dtc_climate`
  (51 user slots), the arbiter keeps one request in flight itself. Bench,
  mo-8428 with a bench-only build of 036831d4 (USB serial `MOBENCH550A`: the
  way round Windows' lost interface GUID, flashed through the ROM's port
  after the 1200 bps touch; that image is still on the board):
  `tools/bench/flashgate.py` GOOD; Companion in the emulator over
  `link_bridge` said HELLO and pulled the rings, and every poll was refused
  `obd_quiet`: the bench has one board, so no car bus and no BenchSim ECU at
  the same time. Nothing of the diagnostic reads is checked on a board: the
  sessions, the climate on the move, the events, the drive's table from real
  replies. With `tools/fake_board.py` the app wrote its `start:` line, the
  engine's codes and `backoff` (never `stopped`) for the silent blocks. Also
  seen: `avd_bench.py --headless` loses the emulator seconds after the app
  starts (three runs; with a window it stays); `tools/car_report.sh` calls
  `python`, which Git Bash on this PC does not have ("no board on USB");
  `usb_link.py get` prints only the first ~4.7 kB of a long reply.
- **2026-12-22 — The owner's last word on the same day replaces "standing
  only" in the entry below: no read waits for a standing car.** The poller's
  clients have no speed (`PollClient.standing` is gone), the climate keeps its
  `10 C0` session the whole drive, the UCH's and the blocks' sessions open at
  any speed, RenScan's scan is not greyed on the move; the board's gate was
  already right (reads and `10 C0` at any speed, a clear only armed and
  standing, `10 86` / `10 FA` never) and is pinned by `test_obd`. The climate
  screen's temperature: the hidden spells of `cabin_temp` / `clim_set` in the
  rings of 17-21.12 began on the move in 13 of 16 cases (`boot-02163`,
  `02175`, `02183`, `02184`; a value is hidden ~60 s after its last good
  read); fixed by reading on the move and by holding the last value 2 min
  (`SigBook.holdOf`). Not checked on a board or in the car. Open: the bus
  has no cabin temperature or setpoint (0x374's blown-air and evaporator
  rows are hypotheses), so these two stay diagnostic reads.
- **2026-12-22 — After the audit, on `fix/diag-audit` (unit-tested; the bench
  check is owed, BenchSim has no ABS / UPC / roof / airbag ECU, so their
  session and freeze-frame paths are tests only).** Built: the blocks' codes
  standing (ABS, steering, roof, UPC, climate; the UCH's on the move too with
  no session), `10 C0` only after a "not in this session" and only where the
  block's DDT file names it, the freeze frame `12 00 04 <code>` for the ABS
  and the steering, no block stopped by itself; each code's coming and going
  (`poll: <id> code ...`); the engine's codes every 5 s; the drive's table
  (`coverage:`); the open CAN segment at the drive's end; the start's marks
  (`start:`); the engine read beside «Діагностика» on the move. Left open:
  (a) the roof (0x74B): "no DDT file" here was wrong, it is
  `UCT_E84_SERIE_3.json` in `ddt-db/ecu.zip` (done on `feat/roof-read`, the
  entry above); (b) the first frame
  of the bus is not in the `start:` line (the board gives no such time; the
  CAN ring's first record has it); (c) `blk_abs` and `blk_cluster` are
  stored `false` in the owner's settings (`config/app.json`, 17.12), so the
  ABS stays off until he switches it on: the drive's table says "off";
  (d) the UCH's ids are masked in the board's CAN record (key secrets), so
  its codes are in the app's log lines, maybe not in the ring: not checked;
  (e) `IndicatorsClient` still stops on a refused `21 14` until switched on
  again (not a block's codes; left as it was); (f) the climate on the move
  and the airbag wait for the owner's word.
- **2026-12-22 — Diagnostic audit (owner: "who polls what, what is really
  recorded"): only three ECUs are ever asked in a drive.** Every ISO-TP
  message on 0x7xx of `mo-4580` `boot-02151` .. `02184` (15-21.12): requests
  go to 0x7E0, 0x744, 0x745 only. The other blocks (ABS 740, DAE 742, cluster
  743, roof 74B, UPC 74D, airbag 752) were asked once, by RenScan's scan,
  16.12 16:09:33-35 and 16:29:39-52 (`57 01 90 31 53` airbag, `57 01 92 0F
  47` UPC; never read again). `config/app.json`: `blk_abs`, `blk_cluster`
  false, the rest at the default (off). No `12 ..` (freeze frame) request in
  any ring; DDT has one for the ABS, the airbag and one cluster file
  (`12 00 04 00 00`), none for `S3000_A791`. Where: `PollConfig.kt`
  (`ON_BY_DEFAULT`), `Clients.kt` (`BlockClient`: no session but the UCH's, so
  a block that wants `10 C0` stops at its first `7F 17 80`; three silences
  stop a block until the next link session, against the owner's "no block
  leaves by itself"). Report: `dist/diag-audit/` (not in the repo).
- **2026-12-22 — The climate is not read on the move at all.** In the 2.0.9
  rings, speed >= 1 km/h: `21 C1` 382 asked, 2 answered `61 C1`, 163 `7F 21
  80`, the rest silent (boot 02183); `21 C0/C2`, `21 82` silent. Standing:
  answered. The ECU answers its reads only inside `10 C0`, and the client
  opens it only standing (`Clients.kt`, `ClimateClient`; "the cabin alone"
  in its comment does not hold on this car).
- **2026-12-22 — The climate's `10 C0` / `10 81` storm went on (the 12-19
  entry): 21.12 19:58:34-20:11:15, 8 700 pairs, ~11 a second for 12.5 min**
  (`boot-02184`); also 18.12 21:18:42 (28 s), 19.12 18:22:44 (87 s), 20.12
  15:03:08 (13 s). Every client after the climate in the queue (the blocks,
  the DDT watch) waits meanwhile. Fixed on `fix/diag-audit`
  (`ClimateClient.due`: a pending session step ends when the car moves;
  `PollClientsTest.movingOff*`). Not checked on a board.
- **2026-12-22 — The page's codes lane does not read the app's `codes`
  lines since 2.0.9.** `Poller.kt` writes `poll: blk_engine codes 2, now 1:
  ...`; `web/diag/js/logs.js` `classify` wanted `codes N:`. Fixed on
  `fix/diag-audit` (`logs.test.mjs`). The lane and the health card still
  take the engine alone (`diagring.js` 0x7E8, `health.js` `blk_engine`).
- **2026-12-22 — Every record starts with the engine running and five of
  thirteen end with it running.** First frame at uptime ~0.6 s has `0x551`
  state 2 in every power-on boot (02163 .. 02184); rings of 02165, 02171,
  02177, 02181, 02184 end before the stop. `boot-02183/can-end.txt`: "The
  board restarted ... before the app took its can ring from segment 96 on".
  The stop's reads are kept as text by the stop record (`hu-851907`,
  `stop-record` lines, 21.12 20:11:58), the bus frames are not.
- **2026-12-22 — Opening «Діагностика» on the move stops the engine watch.**
  21.12 19:37:24-19:37:45: no `21 A0/A1/A2` for 21 s while RenScan's page
  started twice (`renscan: # блок 10088`, app log 19:37:23, 19:37:35).
- **2026-12-22 — Windows can lose the link's interface for good.** After an OTA
  of mo-8428 (2.0.9's recovery, then the new main) Windows set `MI_00` up twice
  in one second (17:09:11: no driver, then winusb) and its `DeviceInterfaceGUIDs`
  was gone from the registry (`Enum\USB\VID_303A&PID_80C3&MI_00\...\Device
  Parameters`; `ExtPropDescSemaphore` = 1, so it is not read again). The board
  runs and its COM port works, `usb_link.py` says `[Errno 2] Entity not found`;
  a restart of the board, the ROM and `MO-UsbHealForce` do not help. The likely
  cause: the MS OS 2.0 descriptor not answered in time in that one enumeration.
  The way back, as admin: `pnputil /remove-device` of the board's device, then
  `/scan-devices`; or a build with another USB serial. A PC only; Android does
  not use the GUID. `usb-heal.ps1` could do it itself.
- **2026-12-22 — one BB_DATA frame (1016 bytes) of one pull did not come.** The
  first of 16 pulls of a blackbox dump on mo-8428 by `tools/bench/flashgate.py`;
  not seen again, also with PINGs and erases beside it, and where it went
  was not recorded (the script says it now). Companion checks the CRC and
  leaves such a slot on the board, but does not ask again in that run
  (`BoardLogs.kt`, `bbSkip`).
- **2026-12-22 (#464) — the board polling the blocks by the app's filter: not
  built (owner, 2026-12-22: Companion polls).** It reverses decisions 4, 5 and 9 of
  `megaopen-2.0.md` §14 (the app owns what and when), and the logs show little
  to gain. mo-4580, boots 2150-2184 as far as they are on GitHub: 22 239 s
  up, the app away 1 447 s, of them 1 380 s one gap (boot 2161, on 2.0.4,
  cause not looked at); the rest is the 2.1-2.8 s from power-on to HELLO in
  most boots (7-15 s in three). Every engine start the board saw came with the app
  connected; in most boots the engine ran before the board had power. Not
  covered: the boots with no log there (most even numbers).
  The filter is not a flat list either: the S3000's session with its back-off,
  the start and stop records (16 requests a second), the climate's and the
  UCH's sessions only standing, `21 A6` after a misfire. All of it would be a
  second poller beside the app's (1.x had it: `ClimDiag`, `Blocks`, `Sources`,
  deleted in 2.0), and the app needs the replies anyway (misfires, codes, the
  journal).
- **2026-12-22 (#442) — the indicators' state on the bus has an "invalid" the
  board does not check.** X84 matrix v84.05, `0x60D` «Etats Clignotants» b2.0/3:
  000 none, 001 left, 010 right, 011 both, 111 invalid. `decode_defaults.inc`
  reads two single bits, so 111 would show both arrows. Never seen: 17 646
  recorded frames of mo-4580 (boots 215x-218x) hold 0, 1, 2, 3 only. The blink
  there is 320 ms on, 320 ms off, inside the 500 ms latch. Left as it is.
- **2026-12-22 — The values the app reads constantly never become board
  signals: every `SIG_SET` of them is refused `sig_unknown`.** The app's
  watch (`DdtWatchClient`, «Читати постійно», before it «Взяти в
  спостереження») puts each value under a name of its own (`rs_7e0_pr055`,
  before `ddt_...`). The board takes a `SIG_SET` only for a name
  `Vehicle::sigByName` knows (`src/link/MoData.cpp` `parseSigSet`), and the
  six slots kept for them (`SIG_DDT_0..5`) get a name only from
  `Vehicle::setDdtSignal`, which nothing calls since 2.0 (grep: only its
  definition in `src/vehicle/Signals.cpp`; before 2.0 the board's own
  `DdtWatch` named them from the car file). So the value is read (its reply
  is in the CAN ring and the logs, the app shows it in «Фонове читання») but
  is not on the board's map, the panel or in a rule; `SigBook` stops
  resending after the second refusal and the log gets one `poll: SIG_SET
  sig_unknown` line a session. Found reading the code for #444, not seen on a
  board. To have them as signals the board needs a way to name a slot from
  the app (a protocol step), or the push is dropped from the watch.
  2026-12-27: `SIG_DDT_0..5` and `setDdtSignal` are removed (no caller); the refusal is the same.

- **2026-12-22 — `can2` and the K-line fields are still in `car.json` and in
  the tab's scan** (`android/renscan/src/diag/scan.ts`): the board reaches
  neither, the scan skips them (`BoardLink.reaches`). Left when the ELM code
  was cut (#443): they are pyren's model of the car and part of the file's
  format; the «CAN2» and «slow init» switches of the settings screen are gone.

- **2026-12-22 — the media rows and the cover (fix/media-rows-and-cover).**
  FIXED on the branch: (1) the same text on two rows: the built-in `box`
  gives title / artist / album a row each and `street` «artist - album» over
  the title, nothing compared them, and a profile's `left` line moves even
  when it fits, so a single (album = title) ran its title twice
  (`docs/screen-profiles.default.json`, `ScreenProfile.cpp` `placeholder`);
  now `src/media/TrackFields.h` in `UiMedia.cpp`, `{media.sub}`. (2) the cover
  on the glass: the car's screens are profiles (`[ui] screen profile:
  street / street_progress / box / box_media_time`, boots 02151-02184), none
  named `scene:cover`, and `UiProfile.cpp` `bits()` drew a `cover` scene on a
  pane of its own that `setCover` never reached (only `g_pane`, `UiMedia.cpp`).
  Left open, found on the way:
  - Whether Spotify's session on the DUDU gives a bitmap at all is in no log:
    Companion logged nothing of its media (its own log and the board's `[app]`
    lines, 16-21.12), the board only `[media] source:`. The new lines say it
    on the next drive; if the session gives only an address (`ART_URI`),
    `MediaWatch` needs a loader, not written.
  - Companion shows the cover only as the board's 48 × 48 one-bit picture
    (`MediaBlock.kt`, `TrackRow.kt`, `MediaPage.kt`), a dark square without
    one: the owner may have expected the colour cover there.
  - A profile line with `anim: left` moves although its text fits the row
    (`ScreenProfile.cpp` `animLine`: `L = n + pad + 3`, as the editor's
    `modes.js`): «The Weeknd» runs on `street`. The editor's contract, so not
    touched.
  - The street screens have no cover. The position's tail in their picture,
    the reason then, is gone since 2026-12-28 (#698). The owner's call.
  - TO DO before anyone runs `node tools/gen_screens.mjs`: it writes
    `docs/screen-profiles.default.json` from `web/preview/profiles.js`
    (feat/screen-editor), and the file was edited by hand here. Carry
    `{media.sub}` and the `scene:cover` layers into `profiles.js` and the
    editor (with `resolve`'s rule for a « - » at a line's end after an empty
    `{media.*}`), then regenerate `test/test_screens/vectors.h`; else the
    generator wipes them.
  - The firmware's own street row 2 (`UiTask.cpp`, the branch with no
    profile) turns from the artist to the album by `now - s_lineSinceMs`,
    and the turn itself changes `s_lineSrc`, which resets `s_lineSinceMs`:
    the album shows for one pass and the artist is back. Read in the code,
    not seen on glass (a board with its built-in profiles redraws `street`
    through the profile). Only the empty-row case was fixed here
    (`TrackFields::second`).
  - `test/test_screens/vectors.h` holds the `default …` cases of the built-in
    file as it was (they carry their own file text, the test passes); the
    editor (`web/preview`, `feat/screen-editor`, not in this checkout) does
    not know `{media.sub}` nor the cover layer's "no cover, no layer" yet:
    its `signals.js`, `modes.js` and `profiles.js` need the same, then
    `tools/screen_vectors.mjs` again.
  - `mo-4580/config/settings.json` in megaopen-logs is of fw 1.23.4 (2.0
    boards no longer upload it): stale, misleading in a review.

- **2026-12-21 — 2502 follows the validity of 0x215's DF byte, not the charge; no line common to 2502 and 0638 is shown.**
  All 51 records with the engine running, 22.11 - 21.12 (10.9 h): DF is `FF` for 10 % of the running time while
  `batt_v` stays 13.1-13.6 V. Status `6E` comes 6-26 s after DF turns `FF`, `4E` 14-28 s after it is back
  (21.12: `FF` 19:29:33, `6E` 19:29:39; valid 19:40:06, `4E` 19:40:34), and `6E` at every stop is the UPC's
  `FF` of a stopped engine. Two shapes: (a) `FF` from the start until the first rise of rpm through
  1330-1455 (12 of 22 returns, the first byte then `FE`), (b) lost while driving (13.12 19:39:59,
  16.12 16:03:35, 21.12 19:29:33: 47.7 % decays to 0 in 0.36 s, `FF` a second later, 633 s). The UPC read
  inside (b) on 16.12 16:09:35 holds only `920F 47` («NOT a default: bad WakeUp», `UPC_84_(v4.1)`).
  Against a shared feed: S3000 `21 82` (bus off, mute, absent modules) is one value in 1082 reads, `21 A9`
  byte 12 (throttle and pedal track faults) and `21 A1` byte 21 are `00` in every read, the board's
  MCP2518 shows `rec=0 tec=0 hwOvf=0` in 363 samples (a stuff-error flag, `bdiag1` bit 20, in boots 2151
  and 2155 only), no ring has a GAP record. 146 dips under 12.5 V with the engine running are all at
  500-700 rpm and 0-5 km/h (parking, to 11.25 V on 16.12 15:59:18); the 0638 stops and the clean stops
  both follow them. `21 A8` «Compteur resets moteur tournant» reads 0 / 1 / 0 / 1 across boots: not a
  counter in this layout. Not known: the other blocks' codes after 16.12 16:29 (the app reads the engine
  only), the 5 V feeds (in no reply). Scripts: `D:/mo-build/diag-scratch/c519`.
- **2026-12-21 — 0x215 carries the alternator, and it is live; the note «DF
  100 % / rotor 12.04 A is its unregulated value» is wrong (#515).** X84
  matrix (`../ddt-db/ecu.zip`, `v84.05.json`, frame `0215`
  `UPC_Fast_Frame`): «Borne DF_84» byte 1 (0.390625 %), «InfoIRotor_84»
  byte 3 (0.0472 A), «Numéro alternateur» byte 4 low nibble. In the car's
  rings (`mo-4580`, 22.11 - 20.12, six units read): `FF`/`FF` only with the
  engine stopped (taken as "no value"; the matrix does not say so); running,
  DF 32-41 % and 1.3-1.8 A as a drive's median (20.12 16:29: 35 %, 1.5 A at
  13.43 V), up to 99 % / 4.5 A on 13.12; alternator number 4 (LIE150). The
  earlier entry on `0x35D` (the heater) quotes the stopped value. The page
  decodes both (`web/diag/js/decode.js` EXTRA: `alt_df`, `alt_rotor`); the
  board's table (`decode_defaults.inc`) has only neutral and reverse of 0x215.
- **2026-12-21 — `2502` «Alternateur» is there at every start; charging sits
  at the low edge since the first log (#515).** Every `17 FF 00` reply since
  the first one read (16.12 16:09:34, `57 05 .. 25 02 6E ..`) holds `2502`.
  Its status is `6E` (present) with the engine stopped and for the first
  0.5-2 min after a start, then `4E` (stored) while it runs; cleared 17.12
  12:23:10, back as `6E` at 12:25:24, 27 s after the next start. The charge
  lamp (`batt_lamp`) never lit with the engine running. Voltage with the
  engine running, median a drive, `batt_v` (0x625): 13.00-13.56 V in all 53
  drives from 22.11 to 20.12 (none at 13.8); the engine ECU's own `21A0`
  «Tension batterie mesurée» reads 0.31 V higher (median of 2232 points,
  19-20.12), so 13.3-13.9 V there. The «12.18 V at idle» of 20.12 16:34 is a
  dip of about a second (1.8 % of that drive under 12.9 V). Not known: when
  `2502` first came (no code was read before 16.12); the alternator's own
  frame 0x215 is not decoded by the page. DDT `S3000_A791` `FirstDTC`
  names it «Alternateur» only; pyren has no text for this ECU (other ECUs:
  «alternator charge information», a signal fault). Where: the page shows it
  now (`web/diag/js/health.js`, limits in `web/diag/data/health-rules.json`).
- **2026-12-20 — Two leftovers still call the left encoder «bare» (#499).**
  Owner: both encoders are EC11 modules. The drawing and `docs/knobs.md` are
  fixed (pins as `BoardProfile.h`: left S1 = P6 / pin 13, S2 = P4 / pin 11,
  KEY = P5 / pin 12). Not touched: the DevKit branch comment in
  `src/board/BoardProfile.h` (~l.184-191, «bare encoder», R1 2k on GPIO36) and
  the «Stale, DevKit era» entry «The left (bare) encoder has never run» under
  Keys / input below. The T-2CAN read path has nothing bare-specific
  (`KnobService::readLines`: active-low, PCF8574 quasi-bidirectional pull-up,
  same decoder and 20 ms button debounce for both).
  Where: `src/board/BoardProfile.h`, this file.

- **2026-12-20 — The stop record (#488) is not yet proven on the car.** Its
  16 reads/s ran only against a simulated engine (Companion in the emulator,
  no boards on the desk); how the real S3000 takes them, and whether the head
  unit keeps the pace while its screen goes off (gaps of 150-670 ms after the
  stop of 2026-12-19 18:04), only the first drives say: `stop-record:` lines
  in `hu-*/log-*.txt`. Where: `diag/poll/StopRecord.kt`.
- **2026-12-20 — `tools/avd_bench.py` names a JDK that is gone**
  (`jdk-21.0.8`; the PC has `jdk-21.0.13.1`), so `--build` fails; and the
  emulator dies (exit 139) while the app draws its 3D scene, even with
  `swiftshader_indirect`: the app has to be sent to the background (HOME).
- **2026-12-17 — `key_on` and `key_acc` (0x60D) are still `DF_HYPOTHESIS`; the X84 matrix
  names both bits.** `v84.05` (ddt-db `ecu.zip`), UCH_GeneralStatus: b2.5/1 «Etat distribution
  APC (copie)» is the row's bit 10 (`key_on`), b2.6/1 «Etat alimentation by UCH», SERV ON, is
  bit 9 (`key_acc`). On boot 2163 (2026-12-17) `key_on` falls at 12:44:49.859, 0.09 s after the
  UPC's own «Etat distribution APC» (0x625 b1.0) and 1.2 s before the engine stops; `key_acc`
  falls at 12:44:55.958 in the frame that opens the driver's door. The flag can go; `key_acc`
  is the UCH's service supply, not a key position. Also in that frame and not in the table: the
  key card's number (b7.4/4: 1 while driving, 15 from 12:44:51.059), the card message for the
  cluster (b8.0/5), and in 0x35D the START button (b7.5/1, pressed 12:44:49.621) and the UCH's
  start mode (b1.0/2). The page decodes them (`web/diag/js/body.js`).

- **2026-12-20 — After an engine stop the app reads only `21A0/A1/A2/A6`,
  never `21A7`.** The spring-fault bit (`21A7` b13, mask 0x40) and the learning
  bits (b12) are what the shutdown check sets, and no `21A7` reply exists within
  15 s after any of the 9 polled stops; the 17FF00 list came 13 s after the
  stop of 2026-12-19 18:04. So the moment of the fault is seen only through
  `0x551` and `21A1` b22. Where: `diag/poll/Clients.kt` (`pick`, HEAD / rest).
- **2026-12-19 — Climate session churn while moving, mo-4580 boot 02171.**
  On 18 Dec local time 21:29:49.071–21:34:07.271, 5,601 consecutive requests
  on 0x744 alternate 10 C0 and 10 81, with 5,601 replies on 0x764 and
  no 21 C1. Speed at the first open was 1.96 km/h, at the last 0.84.
  In Companion `diag/poll/Clients.kt:156–196`, a CLOSE on moving clears
  inSes but leaves step 1 pending. The next due can return OPEN again.
  Separately, the ring contains 19 C1 requests, three complete 61 C1 replies
  and eight 7F 21 80 responses. Fixing OPEN/CLOSE alone would not establish
  that C1 works outside the session.
- **2026-12-19 — A last known cabin temperature disappears from the chart.**
  The three 61 C1 replies in boot 02171 read 12.5 °C at 21:29:33.204,
  21:29:36.282 and 21:29:39.498. The trip lasts until 21:34:33.010.
  In the owner's 21:33:05–21:36:12 window, `web/diag/js/chart.js`
  visibleRange and `signals.js` inWindow both stop at the last sample.
  The cursor has a separate 30 s grace period in `decode.js` / `diagring.js`.
  The 2190 depBA field with a similar label has no unit and a different
  scale in the DDT export. It cannot replace this 21C1 series.
- **2026-12-19 — The log viewer is awkward on a phone (owner).**
  At 390 × 844 the trip and signal picker covers the plot. The lower pane
  takes 37% of the workspace even when only the chart is needed, with
  horizontal scrolling for the filters and the table separately
  (`web/diag/css/app.css:141,258,276,297`). Zoom relies on a wheel or
  Shift/right drag, with a single pointer tracked and no pinch gesture
  (`web/diag/js/chart.js:407–475`, `docs/web-diag/BACKLOG.md` W12).
  The tables use fixed 22 px rows even on touch screens and redraw while
  hidden. Tapping a long lane can pin a time outside the zoomed window
  (`chart.js` _bind). A trip change can leave the cursor on the previous trip
  (`web/diag/js/table.js`, `app.js` renderTrips). On narrow maps the tile
  selector overlaps the label and attribution covers the scale. With
  fewer than two fixes in the window the map shows the entire track
  (`web/diag/js/map.js` _proj).
  Touch QA in Chrome on the synthetic drive at 390 × 844: after an
  instantaneous 230 px jump and a scripted scroll reset the next tap
  on «Разом» sent pointerup but no click. A gradual swipe and tap
  worked on the first attempt. Not checked on physical hardware.
- **2026-12-19 — Web diagnostics mixed time ranges and sources in the signal picker.**
  The owner's screenshot has 1,743 series, with 16 hits for `ext` including
  `[media] text`, antenna bits and fault flags, but no `out_temp` (0x60D).
  `web/diag/js/app.js` searched the whole loaded dataset regardless of zoom.
  `decode.js` reads periodic frames and `diagring.js` reads diagnostic replies.
  A field being present in a reply does not establish that the option is fitted.
- **2026-12-19 — DDT field names bypassed the Ukrainian RenScan texts.**
  `web/diag/js/diagring.js` used the raw item name for the label. RenScan
  uses numeric IDs (`assets/renscan/lang/UK.json`, e.g. 10277). The page's
  static profile is `DdtIdent.CAR`, with no 2180 match per recording. The
  climate tooltip listed both files even for reads taken from just one
  (`tools/gen_webdiag_ddt.py`, 2190 and 21A0 from `Clim_X84_SERIE`).
- **2026-12-19 — UCH outside temperature 2115 is not a verified °C reading.**
  `megane2-kb/diag/ddt/md/UCH_84_J84_05_00.md:714,791,1379` gives
  “exprimée en ???” at byte 9 for the 16-bit item despite its name. 2119
  byte 3 has x, 21C1 byte 3 has x−40. Keep them separate.
- **2026-12-19 — Ambiguous DDT names and overlapping fields in the car profile.**
  Under `megane2-kb/diag/ddt/md/`, `UCH_84_J84_05_00.md:334–335` has the
  G/D indicator comments reversed and :562–563,675–676 call both SSPP
  antennas #1. `Clim_X84_SERIE.md:126–127,147,153–155` has overlaps at 21A0
  bytes 11, 38 and 39. Its 8-bit `corr_dis_Text_141` scale x×0.1−170
  gives at most −144.5 °C. Identical bit locations for different names also occur
  in `S3000_A791_Can_1_X84.md:583–584` (21D1 brake/clutch change),
  `Tdb_BCEKL84_serie_4emeRev.md:163–164` (2182 bus counter/UPC absent)
  and `ACU4_X84_MK2.md:285–286` (2108 byte 3 bit 0). The page follows
  the definitions. These pairs do not give independent observations.
- **2026-12-19 — Commas in DDT names break a saved signal selection.**
  `web/diag/js/app.js` joins and splits the URL's sig on commas. UCH
  `Température extérieure (16 bits, °C)` itself contains one.
- **2026-12-19 — Long graph legends were cut off at phone widths.**
  `web/diag/js/chart.js` reserved a fixed gutter even on a 390 px display
  and drew the complete signal name beyond the canvas edge. Its axis range
  also included the previous recording's last point after the series ended.

- **2026-12-17 — the diagnostic polls never stop after the ignition is off:
  they keep the car's bus awake.** The only stop is a quiet bus
  (`Scheduler.h:104` `QUIET_MS` 2 s, `CarDiag.cpp:96`; Companion's
  `EngineSession` waits for the board's `obd_quiet`), and the ECUs' own
  replies keep the bus from being quiet. `mo-4580/boot-02163`: ignition off
  12:44:50, door 12:44:55 (`0x60D` acc 0, on 0), locked 12:45:02; `0x7E0`
  ~33 requests/s, `0x745` every ~5 s, answered, to the end of the received
  ring 12:49:02, with `0x181`/`0x551` at 10–100 Hz. `boot-02151` (2.0.1, 15.12)
  the same with `0x744`/`0x745` after 19:56:10. So no cycle shows the car's
  network falling asleep by itself, and the polls may hold the ECUs awake
  (battery). Where: `src/diag/Scheduler.*` (the gates), Companion
  `diag/poll/EngineSession.kt`, `Poller.kt`; a gate on `0x60D` acc/on
  (`decode_defaults.inc` `SIG_KEY_ACC`/`SIG_KEY_ON`) is what is missing.
- **2026-12-17 — a power-on boot loses the end of the run before it.** Each
  `reason=poweron` boot (`02151`, `02153`, `02157`, `02159`) has `last words 0
  B` and the app's "not received from segment N on" for the run before
  (227, 77, 16): the app stops taking the rings when the head unit sleeps
  (`boot-02163`: the last push 12:49:18, 4 min after locking), the board
  keeps recording until its power goes, and the PSRAM ring dies with it.
  The moment the bus sleeps and the board loses power is never in the
  repository.
- **2026-12-17 — Companion's codes line names `0638` but not `2502`; LATEST
  says no codes while two are stored.** `hu-851907/.../run-20261217-122114`
  12:21:15 `poll: blk_engine codes 2: 2502, 0638 DF079 MOTORISED THROTTLE UNIT
  CONTROL` (2502 is «Alternateur» in DDT `S3000_A791` `FirstDTC` 9474; the
  board's `EngStop.cpp:84` has it as "alternator"). `mo-4580/LATEST.md`
  updated 12:21 shows «Fault codes: None (the engine's stop-frame)» while the
  ECU answered `57 02 2502 4E 0638 CA` at 12:21:14. Where:
  `diag/poll/Poller.kt:246` (`codesText`), `latest/` (which source it reads).
- **2026-12-17 — nothing runs `AppGraph`'s construction before a release
  (#467).** Companion 2.0.4 crashed at every start in the car: `latest`
  (`App.kt`) started `LatestPublisher`, whose first coroutine ran at once on
  `Dispatchers.Main.immediate` and read `poller`, a `by lazy` declared further
  down: its delegate was still null (logcat on the AVD, 2.0.2 → 2.0.4:
  `NullPointerException ... kotlin.Lazy.getValue() at AppGraph.getPoller(App.kt:186)`).
  Unit tests and lint never build the graph; the release steps do not start
  the release APK on an AVD. Fixed in 2.0.5 (started in `init`). Open: a
  release step "install over the previous release on the AVD, start, no
  `-b crash`", and any other forward reference in `AppGraph`'s initialisers.
- **2026-12-17 — the head unit's UART is not in the 2.0 CAN ring, so `[hu] R
  <hex>` is no repeat (#458).** LOG-AUDIT R3/F8 say the bytes are "on the CAN
  ring as bus 2"; in 2.0 `App::Rings::Bus` has only `BUS_CAR` and `BUS_PANEL`
  and the car's segments hold `can0`/`can1` only (`mo-4580/boot-02155/
  can-000040.bin`, `boot-02157/can-000005.bin`). `[hu] R` is the one record of
  what the head unit sends; kept. The comments that say "the frame itself is in
  the capture (bus 2)" are 1.x's: `src/app/HuLink.cpp:132`, `:370`,
  `src/app/LogSetup.cpp:22`.
- **2026-12-17 — the engine watch's main reads come ~1.1-1.4 times a second,
  not 4 (#458).** The owner wants `21 A0/A1/A2` at ≥ 4 Hz. The 150 ms interval is
  a floor from each reply to the next request, and a cycle is A0, A1, A2, A6
  every third, one of the rest: ~4.3 reads, ~0.7 s (`ReadNotesTest.
  everyEngineReadComesRoundTheSameEveryRun` asserts 0.8-1.4/s for A0). No car
  ring has the watch yet (boots 2151-2157: no 0x7E0/0x7E8 traffic of it). 4 Hz
  needs the floor per cycle (250 ms a cycle): ~17 reads a second, ~5 frames
  each, about +2.3 MB/h in the CAN ring. FIXED in fix/log-dedup (the owner's
  pick by default, form unanswered): the interval counts from a cycle's start
  (250 ms by default), the three one after another 10 ms after each reply, A6
  and the rest in the cycle's spare time (one waits at most 8 cycles); 4 Hz each
  while the S3000 and the link answer within 50 ms, ~3.75 Hz at 70 ms
  (`PollClientsTest.theThreeAt4HzWithoutOverloadingTheEcu`).
- **2026-12-17 — the key's secrets reached the CAN ring raw (FIXED in
  fix/log-dedup 0f6f9e4a + c42dbe4e).** The UCH rotation
  (`diag/poll/ParamLog.kt` ReadRotation) excluded only `210A 210B 210C 216F`;
  by DDT (every UCH_84P2_85 file of the asset, UCH_84_J84_05_00) `2108` holds
  «Code APV», «VSC PSWTag», «VSC Code_IDE» and `21AA` «Code verrou _84».
  ParamLog cut the items from its text, but the raw reply crossed CAN A into
  the board's ring (`CarTask.cpp:411`), the tablet's copy and, with Хмара › CAN
  on (as in the car), GitHub. Only while «Опитування блоків» › UCH was on (off
  by default). Now: `diag/KeySecrets.kt` (UCH 0x745 only) refused in
  `MoDiagPort` for every caller; `src/rings/SecretMask.h` blanks 0x765's
  `61 08/0A/0B/0C/6F/AA` before the ring and the live stream (an ELM tester
  still gets the whole reply off the bus).
- **2026-12-17 — the old global secret set dropped other ECUs' reads.**
  `ParamLog.SECRET` matched request bytes on any ECU: it would have dropped
  the engine's `21AA` (throttle area curve) had `21AA` been added there, and
  the `210A`-`210C` (configuration) of other climate files (Clim_Derivatives).
  The car's own climate file (Redesign P0) has none of them, so nothing it
  asks changed. KeySecrets is scoped to the UCH (fix/log-dedup 0f6f9e4a).
- **2026-12-17 — the airbag's `2180` names an item «code APV»** (ACU4_X84_MK2,
  ACU4_B_C_X84, «Identification du système»): there it is the part's
  after-sales reference, not a key code, and 2180 is an identity read (off by
  default, `ParamLog.PRIVATE`). Left as is; say if it should be a secret too.
- **2026-12-17 — the board's CanSniffer keeps the last frame per id,
  0x765 included, unmasked** (`src/vehicle/CanSniffer`, read by
  `WebUiCan.cpp`, `WebUiMap.cpp` `raw`). A live view, not a log, and Companion
  no longer asks the secret reads; an ELM tester's last CF of a 2108 reply would
  sit there until the next 0x765 frame. FIXED in fix/log-dedup: the car task
  blanks them once, after CarDiag and before every record (the tap's frame
  ring, the CAN ring, the live stream, the sniffer), and CarDiag's sendFrame
  does the same for the TX side; `Rings::SecretMask` also blanks a tester's
  requests carrying the APV code (`3B 08`, `31 30`, `31 33` to 0x745).
- **2026-12-17 — log audit #458 (stage 1, read only).** Duplicates in what
  leaves the car, per hour: the diagnostic reads raw in the CAN ring (measured
  2.0.2, climate only, ≈ 240 kB/h; with the 2.0.4 engine watch at 150 ms
  estimated +~1 MB/h) and decoded in Companion's ParamLog (~175 kB/h); the
  blackbox's CAN copy (~430 kB an event) of segments the cloud already has when
  Хмара › CAN is on; Companion's lines in its own log and as `[app]` in the
  board's (R1 of `docs/web-diag/LOG-AUDIT.md`). ParamLog (merged with
  feat/misfire-rate 8c84a6d9) goes against C3/W8 of that audit (values on the
  ring, the page decodes them by DDT). The CAN ring in total: 64 kB per 44 s ≈
  5.3 MB/h (`mo-4580/boot-02155/can-000040.bin`), 0x0C2 41 % of frames. The
  board's text log has the wall clock only in its `[time]` line. Which to
  keep is the owner's call (paused 2026-12-17); evidence in
  `dist/audit-458/logs-audit.md`.
- **2026-12-16 — a text setting longer than 63 characters was cut in
  `/api/settings` (FIXED in feat/usb-page, needed there).** `SettingsJson.cpp`
  (the GET's Str branch and `differs`) and `Registry::setText` read a Str into
  `char b[64]`, while `logTags` takes up to 160 (`LogTags::SPEC_MAX`): a longer
  tag spec was stored whole but came back cut, and a POST of the same value
  read as a change. Found while adding `usbPage` (120). Now `Registry::TEXT_BUF`
  (192) in all three; `test_the_usb_page_takes_a_github_address_whole` reads a
  120-character value back whole.

- **2026-12-17: the UCH's other reads carry the key's codes; decision owed.**
  Checked ParamLog's identity filter on the DDT files' item names
  (`UCH_84_J84_05_00`, the climate's, the S3000's; the logs hold no UCH
  rotation line yet, none of `Barbedx/megaopen-logs` holds a VIN). The VIN,
  badge numbers, SkId, serials, traceability were caught; not caught until
  this fix: «Code APV» (2108, 210A: the immobiliser's after-sales code),
  «SSPP Code apprentissage APV» (216F), «Ident dernier transpondeur lu»
  (21A9), «Code verrou _84» (21AA), «VSC Code_IDE» (2108), the tyre valves'
  «SSPP Identity roueN» (2161). Now they follow the ids switch (off by
  default). Open: with the UCH's identities on, the APV code goes to the log
  like the VIN; the key badge (210B/210C) is never read. Decided
  2026-12-17 (form #425, the recommendation): 210A and 216F are never read
  either (`ParamLog.SECRET`); the APV value inside 2108 and the rest stay
  under the ids switch. Then (orchestrator, 2026-12-17): the «Code APV»
  value inside 2108 is never written either (`ParamLog.isSecretItem`).
  Found then: 2108 also has «VSC PSWTag» (likely the transponder's password
  tag), written until then even with the ids off. Decided (orchestrator,
  2026-12-17): a key secret, never written; so is 21AA's «Code verrou _84»
  (`ParamLog.SECRET_ITEMS`). The logs repo
  is private (`private: true`, checked 2026-12-17); HuLog does not check it
  as Outbox does for positions (feat/misfire-rate, `ParamLog.kt`).
- **2026-12-17: the engine's rotation read its VIN (`21 81`) since 2.0.3**
  (the raw reply in the CAN ring). Owner: one plain config, no crutches.
  Companion, Settings › «Опитування блоків»: per block «читати» (the engine
  and the climate on by default, the rest off) and its identities (VIN,
  part numbers: `2180`/`2181`/`2184`, a block's `21 80`), off by default;
  in the settings log and the app's file; «Моніторинг» switches the same.
  Nothing leaves a rotation by itself any more: a silence or a refusal is a
  line in the log (feat/misfire-rate).
- **2026-12-17 (#452): every engine parameter to the app's log; no misfire
  counter in the bases.** pyren 10088 (INJ_S3000 _A791_44_A): 151 parameters
  and states, all on `21 xx`; for misfires only the four cylinder flags of
  `21 A6` (E060/E074/E075/E076). DDT S3000_A791: 18 reads `21 xx`, 464
  items; `21 A7` byte 22 «Taux misfire» (DDT: the end-of-line test's rate)
  and bytes 20-21 «Compteur PMH diag misfire»: on the car (boot 2155,
  16:10:00-16:12:15) the TDC counter climbed 11323 -> 14366 (~22.5/s at
  idle) and the rate stayed 0; a "reset with rate 1" at 16:12:15 was a reply
  put together from the next 21 80's frames (its bytes carry "A791"), not the
  ECU's. So no counter; the flags stay the count. On feat/misfire-rate: each
  decoded read goes to the app's own log (HuLog, not the board's ring), one
  line per request at most every 10 s with what changed, all every 5 min
  (ParamLog); «Моніторинг» shows the trip's detections by cylinder with the
  flags' limit. The rotation was already all 18 reads (A0/A1/A2 every cycle,
  A6 every third, one of the rest each: each of the rest ~every 12 s).

- **2026-12-16 — #428, USB losses on Windows (branch `fix/usb-windows-losses`,
  bench mo-8428, logs `D:/mo-build/c428/`).**
  - FIXED on the branch: REBOOT's RESULT never sent. `Session::service` takes
    `now` at the start of its pass and stamps the REBOOT it parses in that
    pass with `millis()`; read unsigned the 1 ms back was 4294967295 ms, past
    REBOOT_MAX_MS, and the board restarted at once (`restarting 4294967295 ms
    after the answer (not taken)` in the next boot's LAST_WORDS). After the
    fix 1 REBOOT answer missed in 52, and that one to a halted pipe (below);
    7 of 26 on 431951a0. `src/link/LinkFrame.h` `rebootDue`, test in
    `test_link`.
  - FIXED on the branch: a host's ClearFeature(ENDPOINT_HALT) on the link
    wedges the board. WinUSB clears a halted pipe with it (`usb_link.py`
    since c0b63141); TinyUSB 0.16 resets the toggle only for a pipe it
    stalled itself, and the core's `tud_vendor_control_xfer_cb` takes any
    bRequest 1 for WebUSB. On 2.0.2 one clear left EP0 answering STALL to
    everything (even GET_DESCRIPTOR), the bulk pipes dead, until a replug
    (`D:/mo-build/c428/togg.py`). `src/link/UsbPipe.cpp`
    `__wrap_tud_vendor_control_xfer_cb`, `-Wl,--wrap` in platformio.ini.
  - OPEN: flash writes during USB traffic make the host halt the link's pipes
    (`Pipe error`, IN or OUT) about once in 3 OTAs on this PC and hub
    (0BDA:5409 behind 0BDA:5411). The board is fine when it happens
    (mounted, SOFs, OUT armed, no STALL bit). Without flash writes: 0 in 20
    OTAs and 0 in 60 s of PINGs at 240 kB/s; erasing the image up front
    (`esp_ota_begin(size)`): still 7 of 26. Cause below the firmware, not
    found. The clear above does not save it: the board wedges (EP0 and OUT
    dead, the host's ClearFeature never arrives) until the recovery restarts
    30 s later. Taken (form #409): the recovery keeps the image in PSRAM and
    writes ota_0 only at OTA_END (`src/recovery/OtaFlash.*`). Main's own
    writes (NVS, the blackbox; the log has not gone to flash since 2.0) wait
    for a quiet link since 2026-12-22 (#456, `src/utils/FlashGate.h`; `[usbbus]
    flashWaits= forced= waitMax=`). On mo-8428 (2026-12-22,
    `tools/bench/flashgate.py`, a CAN ring filled by a bench-only task, PINGs
    without a pause): a setting saved in 1.03-1.05 s, there after a restart;
    dumps of 1.78 MB in 35.5 s, 10.0 s of it waiting; no late task, no halted
    pipe. A real power cut was not made.
  - Main writes the quick-power-on count to NVS 10 s after boot: exactly when
    `rounds2.sh` (8 s after the power-on) talks to it, so the failures there
    cluster after a quick power-on (`src/boot`, `[boot] quick power-on`).
  - FIXED on the branch: `usb_link.py` exited through `sys.exit` with its
    reader still in a libusb read on every refusal path (`OTA_END refused`,
    `chunk refused`): a segfault (exit 139/127), 6 of 20 runs. Open links are
    closed at exit now (`_OPEN`, atexit).
  - FIXED on the branch: the recovery drops a frame over 512 B (its queue's
    slot), so `usb_link.py cable` against it read a third of the echoes as
    "lost"; `cable` keeps its PINGs to 512 B there.
- **2026-12-16 — since 2.0 nobody syncs the board's settings or the car file
  with GitHub; the copies in megaopen-logs are stale.** `mo-4580/config/settings.json`
  says `"fw": "1.23.4"` (last commit 2026-12-14, the board's own over WiFi),
  `car.json` is from 2026-12-13; `src/net/CfgSync` is not in master, and
  Companion's `cloud/AppSync.kt` carries `config/app.json` only (`PATH`).
  The owner's task #57 (switch `huBright`, `autoTime` from a page at home)
  has no path today. Tasks C6, C7 in `docs/web-diag/BACKLOG.md`; the page
  shows both files read-only. **C6 done 2026-12-31 on `feat/board-settings-sync`** (form #746: `cloud/BoardSync.kt`,
  `board/BoardFile.kt`; stand-in board only, not run with a real one); the car file (C7) is open. Also there: `AppSync.decide` lets the app's
  copy overwrite a GitHub edit with no log line when both changed (C8).

- **2026-12-16 — the logs as data (found building the diagnostic page,
  `web/diag`): repeats, and what is missing to rebuild a drive offline.**
  Measured on mo-4580 boots 2151..2157 and the 1.23.x folders; the tables and
  a proposed format are in `docs/web-diag/LOG-AUDIT.md`, the tasks in
  `docs/web-diag/BACKLOG.md` (F1..F9 firmware, C1..C5 Companion). The larger
  ones: (1) the ring's tail is not in the repository for boots 2151 and 2155
  (`can-end.txt`: "not received from segment 227 / 77 on") though the board
  recorded for 200..950 s after the car stopped; (2) the segment header's
  wall clock is whole seconds (one boot's offsets spread 726..993 ms) and
  exists only once the app connected; (3) Companion's lines are in its own
  log and again, cut to 216 characters, as `[app]` lines of the board's log
  (88 of 118 distinct lines of 16.12; the cut lost the end of the fault codes
  read at 16:09:37); (4) `[task]` is 11..12 % of the board's log, `[hu] R`
  hex 6..8 % (the same bytes are on the ring), the tablet's settings dump
  6 %; (5) gear, consumption, range and the formulas are not on the ring;
  (6) the decode table of the boot is not recorded with it.
- **2026-12-16 — `key_on`, `key_acc`, `starter` (0x60D, 0x1F9) are still
  `DF_HYPOTHESIS`; the rings of 15..16.12 agree with their names.** Over
  4 700 s of bus time: engine running -> `key_acc` 1, `key_on` 1 (2 666 s, 7 s
  with `key_on` 0); cranking -> `key_acc` 0, `key_on` 1, `starter` 1 (3 s);
  engine off, bus alive -> `key_acc` 1 with `key_on` 0 or 1. Evidence:
  `web/diag/tools/inspect.mjs` on the checkout; the page marks the three `?`.
  A look in the car (key in, ACC, ON, START) would clear the flag.

- **2026-12-16 — the «Діагностика» page's source moved into the repo whole
  (`android/renscan/`), the phone app's parts with it.** The tab never uses:
  the ELM link and its ISO-TP (`src/diag/link.ts`, `src/elm/`), the BLE / TCP
  / Web Serial transports (`src/transport/ble.ts`, `tcp.ts`, `webserial.ts`,
  with the Capacitor packages in `package.json`), the ELM terminal and the
  adapter settings (`src/app/appViews.ts`), the log upload to another GitHub
  repo (`src/logUpload.ts`), K-line. They are in the bundle the APK packs
  (110 kB in all). Kept on purpose in the move, so the build could be shown
  to be the released code; cutting them is its own change (done 2026-12-22,
  #443: all of the list but K-line in the scan; the bundle is 75 kB). 2.0.2's page was
  built with packages linked from another checkout, which changed the hashed
  file names (not the code): never build a kept artefact through a link.
  Also: `ci.yml` job `diag-page` compares the kept build with a fresh one
  with `continue-on-error` (a Linux build has not been seen yet), and names
  `actions/setup-node@v4` (the newest major was not checked).
- **2026-12-17: `pingsEverySecond` failed once and passed on the rerun**
  (no code change between; the same run also had "Could not connect to
  Kotlin compile daemon"): a timing test that a loaded PC can break. Where:
  `android/app/src/test/java/ua/megaopen/companion/link/LinkSessionTest.kt`.

- **2026-12-16 (#452): where the car says misfire.** The broadcast (X84
  matrix v84.05) has no misfire counter: only the ECU's MIL in `0x551`
  byte 4 bits 6-5 (blinking = catalyst-damaging misfire), «Défaut injection
  gravité 1/2» (bits 2/1) and the cluster's MIL in `0x715` byte 4 bits 7-6;
  «Numéro de cylindre» is in `0x061` (the LPG frame, not on this car). The
  S3000 (DDT `21 A6`) has flags by cylinder, «Détection Misfire cylindre
  1..4» (byte 4), «Misfire cylindre N au GAZ» (byte 27), «Mode dégradé
  misfire», «Diag misfire terminé»; `21 A7` byte 20 «Compteur PMH diag
  misfire» (the window's TDC count), byte 22 «Taux misfire» (end-of-line
  test only). 16.12 in the rings: `21 A6` read 29 times 16:10:00-16:10:18
  (RenScan), every flag "non"; none read while the codes came (16:20-16:27).
  `0x551`: MIL blinking 16:25:16 (15.9 s) and 16:26:29 (15.4 s), idle
  729-785 rpm, pedal 0, coolant 78-80 C, 13.3 V; 15.12 18:59:55 «gravité 1»
  with the lamp test at the start (bb seq 8). Done on feat/misfire-watch:
  the board logs the MIL's changes and counts its blinks a boot
  (`Trigger::mil`, test_diag); the app reads `21 A6` every turn and counts
  each rising flag by cylinder with rpm / MAP / coolant (MisfireWatch).

- **2026-12-16 — the «Діагностика» page's source moved into the repo whole
  (`android/renscan/`), the phone app's parts with it.** The tab never uses:
  the ELM link and its ISO-TP (`src/diag/link.ts`, `src/elm/`), the BLE / TCP
  / Web Serial transports (`src/transport/ble.ts`, `tcp.ts`, `webserial.ts`,
  with the Capacitor packages in `package.json`), the ELM terminal and the
  adapter settings (`src/app/appViews.ts`), the log upload to another GitHub
  repo (`src/logUpload.ts`), K-line. They are in the bundle the APK packs
  (110 kB in all). Kept on purpose in the move, so the build could be shown
  to be the released code; cutting them is its own change. 2.0.2's page was
  built with packages linked from another checkout, which changed the hashed
  file names (not the code): never build a kept artefact through a link.
  Also: `ci.yml` job `diag-page` compares the kept build with a fresh one
  with `continue-on-error` (a Linux build has not been seen yet), and names
  `actions/setup-node@v4` (the newest major was not checked).

- **2026-12-16 (car, 2.0.2, mo-4580 boot 2155): this S3000 answers its reads
  only in `10 C0`; the board's stop-frame asked in the default session.**
  Ring: 16:10:14.532 `7E8 03 7F 17 80` and 16:12:41.448 `7F 21 80` once
  RenScan's session had gone; every `21 xx` and `17 FF 00` answered inside
  `10 C0` (16:09:33..16:12:12). **Fixed on fix/engine-session (owner's form
  #412):** the app opens the session (EngineSession); the board's stop-frame
  sends `10 C0`, then `17 FF 00` (`Diag::Eng::stepRequest`, `Diag::allowed`
  takes `10 C0` to 0x7E0 and nothing more; test_diag). Not yet on a board.
- **2026-12-16 (fix/companion-small-cards): the 3D scene is built on the main thread; on a cold
  emulator that took 6.5 s and an activity of the same process went «not responding». MITIGATED,
  NOT FIXED.** Cause in our code: `FilamentCarView.startScene` -> `CarScene` creates the engine,
  compiles the materials and `loader.createAsset` + `resources.loadResources` the glbs (several MB,
  textures decoded) synchronously on the main thread. Evidence (mo_pip, 2 GB, cold): `START
  CarActivity` 21:38:01.244, `stage main: scene built in 3349 ms` at 04.265 (MainActivity paused by
  then), `stage car: … 1426 ms` right after: ~4.8 s in a row; before, a 6.5 s block (`Skipped 390
  frames`); the ANR was MainActivity's `Waited 5005ms for FocusEvent(hasFocus=false)` while
  CarActivity started over it (one process, one main thread). The emulator is starved after a cold
  boot too (SystemUI itself went «not responding» once).
  Mitigation (3d600d42, then StageGate): MainActivity builds at once in front (RESUMED); seen but
  not in front (STARTED: a dialog or a panel over it, a split screen on Android 9) after 1.5 s and only
  while CarActivity does not show the car; so the two builds no longer meet. Seen: four cold starts
  without our ANR (43f27d8d: one in three); built under a Settings panel (three runs); CarActivity
  started right into PiP builds its own (1.2 s). Logged now: `stage <name>: scene built in N ms on
  the main thread` (logcat and the app's own log), so a drive shows the DUDU's figure.
  Still open (the fix): each build is still 0.4-3.3 s of the main thread; gltfio's
  AsyncResourceLoader (`asyncBeginLoad` + `asyncUpdateLoad` each frame) with the build split over
  frames would take it off. Where: carview `CarScene.load`, `FilamentCarView.startScene`.
- **2026-12-16 — the PiP section of this file lagged the code.** Checked
  against v2.0.2: status chips, the heater signal, tyre alerts, the drive
  warnings, the roof fold and the hood hinge were built but still read as
  planned here (fixed on `feat/pip-boost-graph`). Two leftovers seen: the
  KDoc of `CarState.roofUp` (`android/carview/.../CarState.kt:15`) still says
  "the roof does not fold in the view yet" while `CarScene` animates it; and
  `SyuCanbus` lists the canbox's door code 0 (bonnet) but `CarFeed` never maps
  anything to `Door.HOOD`, so an open bonnet never shows on the model.
- **2026-12-16 — the car in the slot: white patches at night (#446).**
  - Owner's photo (Companion 2.0.2, DUDU UIS7870 = Mali-G57, backend
    **vulkan**, scene auto → night, dipped beams on, slot «eco»): torn white
    patches through the rear window (the cabin), on the lower rear bumper,
    round the tail lamps and the mirrors; the body is fine. Not seen on the
    emulator (NVIDIA host, GLES and Vulkan): the beams light only the road there.
  - The pattern is the headlamp spots (`CarScene.spot`, 900/2600 cd,
    `castShadows(false)`) lighting the car: with the spots forced to omni
    lights (a debug build) the emulator draws the same white edges on the
    cabin, the tail lamps and the mirrors. Why the cone leaks on the Mali under
    Vulkan is **not proven** (no device here); fix/carview-artifacts puts the
    beams on light channel 1 that only road.glb takes, so they cannot reach
    the car whatever the driver does. Owed: the build on the DUDU at night
    with dipped beams; for a quick check without it, OpenGL ES in
    Налаштування › Графіка should also clear it if the leak is Vulkan's.
  - Shots: `dist/carview-artifacts/`.
- **2026-12-16 — #447 the handbrake warning (fix/handbrake-alert).**
  - `docs/signal-glossary.md` (`SIG_HANDBRAKE`) says the 0x5C5 bit is a
    "CONFLICT, left out of decode_defaults"; `decode_defaults.inc` has it
    (`0x5C5` b0 bit2), and the captures agree with the lever (bit2 1 -> 0
    0.8 s before the car moved, boot 2153 10313 ms).
  - Backlog's Companion item "Handbrake / lights warnings: on the intent to
    drive (gear, clutch, throttle, engine running), not on speed" (owner,
    2026-12-10) is half done by #447 (handbrake: the gas); the lights part
    is not touched.

- **2026-12-15 (night) — the bench while checking RenScan in Companion.**
  - The emulator `mo_bench` exits by itself: with `tools/avd_bench.py
    --headless` (swiftshader) three times out of three about 20 s after the
    app starts, with a window twice in five runs. No crash record
    (`D:/mo-build/avd/mo_bench-emulator.log` ends mid-line, nothing in
    Windows' application log), 10 GB of RAM free. Not this branch's page: it
    happened before the tab was opened.
  - `adb shell input tap` does not press a button inside a WebView page; a
    120 ms `input touchscreen swipe x y x y 120` does. Worth a line in
    `bench-avd.md`.
  - One board on the bench: it is BenchSim or MegaOpen, never both, so every
    check written as "the app on mo-8428 with BenchSim" (benchsim.md,
    bench-avd.md, the stage table of renscan-in-companion.md) cannot be run.
  - pyren's base says this car's UCH (10019) has no `17 FF 00` list
    (FAILFLAG), while `Blocks.ALL` polled `dtc_uch` with it in a session
    (#419). Which is right is the car's to say; the poller now follows the base.

- **2026-12-15 — seen while designing RenScan in Companion
  (`docs/design/renscan-in-companion.md`); read-only, nothing run on a board.**
  - The app has no order between its diagnostic users: `MoDiagPort` is one
    mutex with no priority, and the poller is not paused while an ELM client
    is on 35000 (`diag/DiagPort.kt:44`, `diag/ElmPipe.kt`). The board's
    per-ECU hold cannot help: in 2.0 both come to it as "the app".
    `IndicatorsClient` sends `10 81` to the UCH every pass
    (`diag/poll/Clients.kt:265`), which would end a tester's session there.
    Not seen on a car.
  - A poll may open `10 C0` in ABS / steering / airbag while the car moves:
    #419's uncommitted `BlockClient` (D:\mo-wt\block-poll-fix) opens the
    session after `7F xx 80`, with no speed gate in the app. The board's
    standing check covers the modify tier only.
  - Docs name a file that is not there: `diag/ElmBridge.kt` in
    `megaopen-2.0.md` §1 and §10 and in CLAUDE.md's OBD row; the code is
    `diag/ElmPipe.kt`.
  - `../pyren-web`'s `BoardLink` (`src/diag/boardLink.ts`) posts to
    `/api/obd/req`, a route 2.0 removed: RenScan's "MegaOpen board" adapter
    cannot work with a 2.0 board.
  - A doubt: `android/app/src/main/assets/ddt/x84.json.gzip` (a DDT2000
    subset) is tracked in this public repo. Whether that data may be
    published is the owner's to say.
- **2026-12-15 (fix/companion-light-hold): a late board answer still drops the car model to
  defaults for a moment.** FIXED on the same branch at the owner's word (orchestrator,
  2026-12-15): frames "held" up to `CarFeed.HOLD_MS` 10 s with the last values, the defaults only
  with no board or no answer for 10 s; late answers logged (`car feed: late answer …`, `LateLog`).
  The entry as written: `CarFeed.run` shows the board's values only while the last answer is
  at most `FRESH_MS` 1.5 s old, but a live request may take `LIVE_TIMEOUT_MS` 2 s and a failed
  one waits 1 s more; in that gap each frame is source "none" with empty values, so the model's
  lamps (and the dipped beams on the road), doors, speed and roof read "off / closed / 0" until
  the next answer. The scene's night (the «Як надворі» lighting, the owner's flicker) now keeps
  its last value (`CarFeed.night`); the rest does not. Evidence: the code
  (`android/.../car/CarFeed.kt` `run`, `FRESH_MS`, `LIVE_TIMEOUT_MS`); boot 2151 shows a steady
  USB link (`[link] fails=0`), so the gaps are on the app's side (the request's own time), not
  measured: the app does not log a late answer.
- **2026-12-15 (fix/companion-light-hold): the DUDU switches its own night mode.** Boot 2151's
  `[app] settings set secure ui_night_mode` 1 -> 2 / 2 -> 1 six times (659, 1080, 1366, 4030,
  4224, 5145 s), each with `screen_brightness` 255 <-> 237 and, at the drive's ends, `car_mode`:
  the head unit's own day/night (from its canbox lamps), seen by SettingsSnapshot, not written by
  the app. Minutes apart, so not the owner's one-second flicker; noted so it is not taken for it.
- **2026-12-15 (fix/car-2.0.1-findings): the screen editor still draws gen:tiles one
  reading a row.** The board draws 4+ tiles two a row in a 3x5 font since this branch
  (TilePane::draw, the owner's ask). test_tilepane's "four"/"six" goldens and 9 test_screens
  vectors (1F1 frames of the general and tiles-six profiles) are taken from the board, not the
  editor. Next: web/preview/genpics.js (feat/screen-editor) the same layout, then
  `node tools/gen_screens.mjs` and `node tools/screen_vectors.mjs` again, and both files are
  generated again. Previews: dist/2.0.2-screens/general-tiles-before-after.png.
  **FIXED 2026-12-15:** feat/screen-editor's genpics.js on fix/editor-tiles-two-a-row
  (f6087550, local) draws them as the board does; test_tilepane's golden.h and the 257
  test_screens vectors generated from it again (rc/2.0.2 e22dd9ba) and equal the board's.
- **2026-12-15 (car, boot 2151): AffaDisplay's TX gate takes a probe with nothing sent for a
  listener.** With the key out (the panel unpowered) the gate reopens after 1 s, sees no
  failure (no frame went out, TEC reset by abortTx) and resets its backoff to 1 s; the board's
  next transmit, 30.0 s later, runs unACKed until the gate's next 100 ms sample shuts it again
  (boot 2151: only with the panel unpowered, 30.0 s apart; with the panel up no shut and
  buserr +0; while the panel session still sent, the backoff doubled 1-16 s as designed). MegaOpen
  now logs it once (LogQuiet); the gate needs `a probe with no frame sent is not evidence` in
  the library (TxGate.cpp, the probing branch), then a tag and the pin. Where: AffaDisplay
  src/link/TxGate.cpp.
  **FIXED in AffaDisplay v2.2.1 (9645b5b, tagged and pushed 2026-12-15):** a probe with
  nothing sent shuts again with the backoff doubled, said at DBG; MegaOpen pins v2.2.1.
- **2026-12-15 (car, boot 2151): Companion opened its session 4 more times with USB up**
  (hello=5 at 30, 57, 68, 86 min; at 57 the launcher embedded the app on display 6, at 68 and
  86 DUDU's car_mode went 1 -> 0 with the engine stop). Harmless (no USB drop, 2 of 67
  requests failed); the app's own log (#417) says why. Not read further.
- **2026-12-15 — Settings in the logs cannot be reviewed well (log review of
  `boot-02150/02151`).** (1) Companion never logs a change of its own settings
  (key, old -> new, from the page or from GitHub): `config/app.json` is one
  snapshot, so what the owner changed this evening cannot be told. (2) The
  `settings set …` lines are the head unit's Android settings changing under
  the app (DUDU's night mode: `car_mode`, `ui_night_mode`, `screen_brightness`
  255<->237 together, 4 times; `volume_music_speaker` 39 times), not who
  changed them; no `bright:` line, so Companion set no brightness. (3) «Знімок
  налаштувань» dumps every row with `secure/android_id` and certificates into
  the log (`boot-02151/log-000013.txt`, line at 3260129 ms). (4) `[app]` lines carry the
  board's uptime only, no wall clock. (5)
  `secure/reduce_bright_colors_activated` reads `(refused)` on each night
  switch (Android 13). (6) `config/settings.json` is the 1.23.4 board's
  (2026-12-14), stale under 2.0. (7) HELLO says `crashes=1630` at boot 2150.
  Where: `diag/SettingsSnapshot.kt`, `settings/Settings.kt`,
  `cloud/AppSync.kt`. Fixed the same day on `fix/companion-own-logs`
  (orchestrator's order): (1) `app setting <key>: <was> -> <now> (<from>,
  stored)` for every write (`page`, `github`, `update`, `measured`; a failed
  write says `NOT stored`); (3) the snapshot hides `android_id`,
  certificates, keys, SSIDs and the like as `<hidden #xxxx>`, where the rows
  are read; (4) every `[app]` line starts with the head unit's `MM-dd
  HH:mm:ss`. Not done: who changed a head unit setting (the app on screen
  needs the usage-access permission); (6) no code reads `config/settings.json`
  any more, deleting it from `megaopen-logs` is left to the owner.

- **2026-12-15 — Companion's own log never left the head unit (fixed on
  `fix/companion-own-logs`, owner's order).** In the car mo-4580 (2.0.1) on
  the DUDU7's USB showed nothing, and `Barbedx/megaopen-logs` had no file from
  Companion, ever. Cause: every app file went to the folder of the board last
  met (`Cloud.config.device`, set only by a HELLO); with no board ever met the
  gate said `NoDevice` and the Outbox kept the file for good; the app's own
  lines (`BoardLog.say`) went only to the board, dropped with none. Now
  `cloud/HuLog` + `HuEvents`: every line said, USB comings and goings (VID:PID,
  classes, permission), the USB link's steps (permission asked/answered, open,
  claim), the way to the board, each HELLO, the network and the cloud's waits
  go to `hu-XXXXXX/<day>/<run>/log-NNN.txt` through the same Outbox and token.
  Each flush is one new piece (only the lines since the last), every 15 min
  while lines come, sooner at the start and on USB events, never two within a
  minute; SSIDs, IPs, hosts, MACs and e-mails are masked. No token: the
  overview's line says «Хмара: нема токена, логи не йдуть» (first, before «no
  board»). Same day, same branch: the app looks for its update by itself
  (30 s after the start, then daily) and asks «Є vX.Y.Z. Оновити?» in the
  shell (MainActivity) and as a notification leading to
  Settings › Updates. A debug build `X.Y.Z-dev` counts as `X.Y.Z`: the release
  of its own number is not offered (it would not update the `.dev` package).
  Over the car screen only the notification asks, never a dialog (review).

- **2026-12-15 (car, 2.0.1, mo-4580 boot 2151): the engine ECU answered
  nothing the board sent it.** Blackbox seq 8 (17:58:19-18:00:00 UTC):
  the app's engine watch `7E0 02 21 A0` 17:58:48.9, `21 A2` 17:58:51.0,
  `21 A1` 17:58:53.0, again 17:59:23.9-28.0 (ignition on, engine off); the
  board's stop-frame `7E0 03 17 FF 00` 17:59:55.9 (engine just started,
  Check Injection lit): no `7E8` frame at all, not even a `7F`. No `7E8`
  in any capture of `mo-4580/cap` either. The climate (0x744) answered the
  same 3-byte frames every 2 s. Every S3000 read known to work
  (`../MeganeCAN/notes/dt4all log`, 2026-06-14) went through an ELM327,
  which sends DLC 8, and opened `10 C0` first; DDT (`S3000_A791`) allows
  `21 A0` and `17 FF 00` outside a session (`deny_sds` empty). Changed on
  fix/companion-block-poll: Diag::IsoTp pads every frame to 8 with 00
  (test_isotp, test_diag, test_obd). Not proven: if the engine stays silent
  with DLC 8, the next suspect is the `10 C0` session (the owner's word
  needed, CLAUDE.md). The board log's app lines hint at one positive engine
  reply between 17:59:30 and 18:18:18 UTC (`poll: engine_watch backoff`
  logged again at 1766123 ms, so the state was `live` in between); no
  capture covers it. Where: `src/diag/IsoTp.cpp`, the next drive's
  `[app] poll: blk_engine` lines and a 7E0/7E8 capture.
- **2026-12-15 (car, boot 2151): the ABS wants a session for its codes.**
  18:20:21 UTC `poll: blk_abs idle 7F 80`, then `poll: blk_abs stopped
  7F 80` (NRC 0x80, not in this session, to `21 80` and `17 FF 00`).
  1.23.7's `Blocks.cpp` asked the same. Not opened on purpose (RenScan
  architect, 2026-12-15): no session in the ABS, the steering or the
  airbag; sessions only in the engine, the climate and the UCH, and never
  while the car moves. On fix/companion-block-poll: the ABS stops with
  `7F 80` shown; the UCH block opens `10 C0` on `7F 80` only standing; no
  client opens a session on the move or with no fresh speed; no per-pass
  `10 81` (indicators, blocks). Reading the ABS codes needs an owner's
  decision (a session standing only?).
- **2026-12-15: nothing in the app read the engine's codes.** The board's
  stop-frame reads `17 FF 00` once per fault rise (timed out, above); the
  app's poller had no engine `17 FF 00` (not in `Blocks.ALL`). Fixed on
  fix/companion-block-poll: `blk_engine` (`Blocks.ENGINE`, on by default,
  30 s, first in the queue, never stopped by silence, no session) ->
  `eng_dtc_n`, the codes in `[app] poll: blk_engine codes N: ...`.
- **2026-12-15: the app's DDT subset has no `17FF00` for any S3000 file**
  (`ddt/x84.json.gzip`: `S3000_A791_Can_1_X84` lists only `21xx`;
  `manualsend` requests dropped by `tools/gen_ddt_subset.py`?), so the
  engine's codes have no names, on «Діагностика» either. Where:
  `tools/gen_ddt_subset.py`, `Ddt.Ecu.dtcRequest`.
  **Bridged on fix/companion-block-poll (until RenScan's car.json):**
  `assets/diag/s3000_dtc.json`, 57 codes of pyren's ECU 10088 (RU), made by
  `tools/gen_engine_dtc.ts`; `blk_engine` names its codes by it
  (PollClientsTest `theEngineCodesOfThisCarByPyrensNames`, this engine's own
  `17 FF 00` from `dt4all log`: 0638 DF079, 2502 (not in pyren), 0235 DF004,
  0243 DF054 x3).
- **2026-12-15: Companion acked CAN segments 0..226 of boot 2151 but only
  157..226 reached GitHub** (`[rings] can 149..212 ... acked=211`; the
  repo's history adds no `can-00000x..156`), so the drive's start
  (17:49-18:54 UTC) with the engine watch's traffic is gone. Where: the
  app's ring upload (fix/companion-own-logs may touch it).
  **Cause and fix (fix/companion-block-poll):** BoardLogs pulls the CAN
  ring when the app's own record wants it and acks it, but queues it for
  the cloud only while «Хмара» › CAN is on; it came on at 19:55 local
  (`[app] cloud: app settings sent to GitHub ... new` at 3971814 ms, the
  first `can-000157.bin` pushed 19:55:58). Now, once the cloud's CAN is on,
  the segments of the boot the app's record keeps and the Outbox never got
  go too, once (`cansent:<device>` note; BoardLogsTest
  `theCloudsCanSwitchedOnLateGetsTheBootsStart`).
- **2026-12-15: the pushed ring segments' headers carry a stale segLen.**
  `mo-4580/boot-02151/can-000157.bin`: 65515 bytes, header segLen 13001
  (records 2553 of 13145); `tools/can_dump.py` then reads the rest as a
  second segment and fails (`not a MegaOpen capture (magic b'\xf0...')`).
  69 of 70 files; `can-000216.bin` is right. Read here by setting segLen to
  the file size. Where: the board's ring writer (`src/capture/*`) or the
  app's segment upload; `tools/can_dump.py` `read_segment`.
  **Cause and fix (fix/companion-block-poll):** the board patches the
  newest segment's header as it grows (CapFormat.h, segLen "kept current");
  the app appends what it pulls to a part file, so the header of the first
  pull stays. A closed CAN segment whose first bytes came before it closed
  has its 80-byte header pulled again (BoardLogsTest
  `aCanSegmentPulledWhileItGrewGetsItsClosedHeader`). `tools/can_dump.py`
  reads a stale segLen as the span to the next MOCAP2 or the end (selftest;
  boot 2151's 70 files: 688089 frames, as with the hand-set segLen).
- **2026-12-15: "boost" in the app is fed only by CarDemo.** `Sig.BOOST`
  is in no board table (`Sig.NOT_BOARD`) and no app code sets it, so the
  overview's boost tile is "--" in the car. The value is the S3000's
  `21 A0` bytes 16-17 «Pression de suralimentation» (see 2026-12-11); the
  engine watch already reads and decodes `21 A0` into `live`, nothing maps
  it to `boost`, and the board has no `boost` signal for its screens.
  Where: `car/Sig.kt`, `diag/poll/Clients.kt` `EngineWatchClient`,
  `src/vehicle/Signals.cpp`.

  **Fixed on fix/companion-block-poll:** the engine watch sets `boost`
  (bar x100) from every `21 A0`: «Pression de suralimentation» less
  1047 - «Dépression altimétrique» (this car's own reply, dt4all
  2026-06-14: 998 - 999 mbar -> 0.00 bar); the board has the signal
  (`SIG_BOOST`, user slots 53 -> 52), the app's tile reads it from the
  feed. The watch reads `21 A0/A1/A2` every turn (one other read in four),
  150 ms floor by default, 50 ms and the three alone from the ignition to
  60 s after the start (rpm > 400), 2 s back-off there.
- **2026-12-15 (fix/companion-no-1x) — 1.x leftovers after removing the
  board's web page; what the branch did NOT fix.** The branch removed from
  Companion the Bluetooth/WiFi ways and the WebView page (Settings › Board is
  native: HELLO status, `/api/health` parts, every registry setting through
  the new `GET /api/settings/meta`), `web/` but `web/benchsim`, the page's
  tools and CI jobs (gen_pages, export_page, check_pages, build_sim,
  check_i18n, ui_audit, sim_http, rc_smoke, the WebUSB shell and its tests,
  `installer/settings.html`), and in the firmware the `ancs`/`phone` health
  chains, `clock_phone`/`clock_waiting`, the AMS/HID key destinations,
  `ancsPopup`, `routeAms`/`routeHid`, `devMode`, the track source «iPhone»
  (migration v16: `medSrc=ams` -> `hu`), `wifi_rssi`, the menu's Network
  level, the BLE/CAP log tag rows and the 1.x log texts. A second pass (same
  branch) moved the page's words for the settings into the app (uk + en,
  `res/raw*/board_words.json`, the signals too; `test_catalog` checks every row has words), dropped `Catalog::write` (only
  `writeSettings` is left) and `GET /api/alerts`, added a factory reset (MO
  `FACTORY 04`, Settings › Board, with a confirmation), rewrote
  `docs/USER-GUIDE.md`, `docs/RELEASING.md` and `tools/car_report.sh` (over
  the USB link, `usb_link.py save`) and took the NET gateway out of
  `tools/usb_link.py`. Left:
  - **Another agent's files (screens, day/night, the clock becomes the
    voltage):** `src/app/UiTask.cpp` `servicePhoneClock` and `ClockSrc::Cts`;
    `src/app/UiMedia.cpp:105` "NO PHONE" (now only for no source at all).
  - Internal names: `Housekeeping::Hooks::wifi` (runs AllocWatch), `web`
    ("ElegantOTA"), the "verdict"/"OTA trial" comments in `Housekeeping.h`,
    `KeysTask.cpp`, `UiTask.cpp`, `LoopTask.cpp`; the design notes under
    `docs/design/` still describe 1.x where they were written for it.
  - `apPass` posted to the main image marks `pendingReboot` for nothing.
  - Migration v16 here; a step another branch adds must take the next number.

- **2026-12-13 — OEM audit: the library sends bytes the OEM never sent, and
  several docs call our own transmit "capture".** Read-only re-check of the
  AFFA3 protocol against the 24 OEM CSVs and the SH1 image, plus the Carminat
  8000 / cluster research. Wire differences: two-row list `[35]`/`[62]`,
  `[35]` read as "first visible", popup `74`, `selectMenuItem`, arrow byte
  `00` (`src/app/PanelMenu.cpp:172`), box and `setText` bodies, the general
  `showNavStreet`. Stale: `docs/DISPLAY-INIT-SPEC.md` (hello, 1 Hz, §10).
  Cluster: one typed forum log is the only source. Evidence, the full list and
  the 8000 verification plan: `docs/oem-audit.md`. Nothing fixed.

- **2026-12-15 (fix/2.0.1): running MegaOpen 2.0 on the emulator board took
  BenchSim off the network.** 2.0's migration drops `ssid`/`pass` from the
  `megaopen` namespace, the only place BenchSim read its home WiFi from
  (mo-8428: `ip=0.0.0.0` after the recovery test). **FIXED (same branch):**
  BenchSim's serial `wifi SSID PASS` keeps them in its own `benchsim` namespace
  (read first); `wifi` alone says the station's state.
- **2026-12-15 (fix/2.0.1 bench, mo-4580): after old recovery -> new main,
  Windows marked the port `Unknown USB Device (Device Descriptor Request
  Failed)`** (stress4 round 1, COM4 open through the restart): the main image
  ran (the emulator saw the panel registered, `Door open!` drawn) but never
  re-enumerated; pnputil restart needs admin, so a replug. One in ~40 such
  restarts today. Not read further. Where: the main image's USB start
  (esp32-hal-tinyusb tinyusb_init), the host.
- **2026-12-15 (fix/2.0.1): the CDC notification endpoint 0x85 gets a fake FIFO 5,
  and dcd_esp32sx writes its DIEPTXF[4], past the four the S3 has (0x114).**
  Harmless while nothing sends on 0x85 (TinyUSB 0.16's CDC never does); a
  notification would go to a FIFO that does not exist. Where: the core's
  dcd_esp32sx.c dcd_edpt_open (`epnum == 5`).
- **2026-12-15 (fix/2.0.1): `usb_link.py` crashed (0xC0000374 / 0xC0000005)
  after `no HELLO reply`.** hello() called sys.exit with the reader thread in a
  libusb read, the case close() exists for. Fixed in the same branch: close()
  first.
- **2026-12-15 (2.0.0 release, mo-4580): `usb_link.py ota` hit `[Errno 32]
  Pipe error` a third time** (main rc1 -> REBOOT recovery -> first chunks). This
  time the recovery's own watchdog (dd5ebcf) restarted it within ~30 s (boot
  2047, `main:false`, its USB back), and a second `ota` wrote cf60531 in 8.2 s.
  The app's path (AVD + bridge, the board already in recovery) did not hit it in
  two runs. Still unread: the host side right after the recovery enumerates.
  Where: tools/usb_link.py (ota), src/link/UsbPipe.cpp.
  **2026-12-15 (2.0.2 smoke, mo-8428): reproducible, not fixed by 2.0.1.**
  A quick power-on (tools quickcycle: EN reset from the ROM's JTAG port) and
  then `usb_link.py ota` from main: 17e92b55 failed 3 of 4 runs, 3fa9fd1b
  failed the first run (D:/mo-build/fix201/ota-r*.log, otaB-r1.log). Three kinds:
  main does not answer REBOOT in 5 s (`no RESULT`, it still goes to recovery);
  the recovery's bulk OUT stalls mid-transfer (`Pipe error` at 30 %/80 %) and
  its watchdog restarts it 30 s later (`wdt: ota: no data for 30 s at up 39 s,
  784380 of 957232 B written`); once (boot 301) the recovery's link stayed dead
  over 8 min, OUT accepted and no IN, with no watchdog restart, until a
  1200-baud touch. After the restart a plain `ota` from recovery passes (13.7 s).
  Without the power-on first, 20 reboots + HELLO and an OTA passed.
  **2026-12-16 (fix/recovery-usb-hang, 431951a0): two fixes, one left open.**
  Fixed and shown on mo-8428: the recovery restarts on a deaf link (a build
  made deaf on purpose restarted 10 s later, `wdt: usb: link deaf, nothing
  out for 10 s at up 17 s`); main restarts only once REBOOT's RESULT left
  (a host that reads 1 s late: the old main lost it, the new one delivers it,
  `restarting 1005 ms after the answer (it left)`). `usb_link.py ota` now
  retries. Open: quick power-on + OTA from main passed 26 of 26, but 9 needed
  the tool's retry (7 REBOOT RESULTs not received, 2 `Pipe error` on a chunk
  OUT; D:/mo-build/fix201/ota-q20-*.log, ota-q6-*.log). Losses follow the
  PC's load, not the board: all failures came with slow transfers (17-89 kB/s
  against ~108), a full-CPU burn brought 2 of 5 back, a quiet PC ran 26 clean
  rounds in a row. Unread: whether WinUSB drops data in a read the tool's
  reader cancels on its 200 ms timeout (usb_link.py Link._read), and why
  Windows answers a chunk OUT with ERROR_GEN_FAILURE and then marks the
  device not functioning. Companion's BoardFlash has no retry yet.
- **2026-12-15 (2.0.0 release check B): Companion cannot flash the board
  through the recovery: its OTA_CHUNKs leave out of order.** AVD mo_bench +
  link_bridge, mo-4580 in recovery (dd5ebcf), app 1fbfdcd debug on the rc
  channel, v2.0.0-rc1's t2can bin: three tries, each `Stopped at «Board:
  writing»: chunk: 33 resends` at ~20-30 %. A sniffing copy of the bridge
  (D:/mo-build/rel200/sniff.log) shows the app writing `CHUNK chan=8 off=3060`
  before `chan=7 off=2040`; the board answers `ota_offset` and every restart
  reorders again. Cause: `BoardFlash.send` starts each chunk in its own
  `async`, whose `port.result` -> `LinkSession.call` sends from
  `withContext(Dispatchers.IO)`: the writeLock serialises the writes, not
  their order. The same code runs on the head unit over USB. The dead
  transfer left ota_0 invalid (`main:false`, by design); `usb_link.py ota`
  (one writer, in order) wrote the same board in 8.2 s. Where:
  android/.../update/BoardFlash.kt (send), link/LinkSession.kt (call).
  **FIXED 2026-12-15 (owner's ask):** `Port.post` / `LinkSession.begin` write
  the chunk before returning; one coroutine posts them in offset order, only
  the RESULT waits overlap. BoardFlashTest `chunksReachTheBoardInOrder...`
  and `aLostChunkRestartsInOrder...` (a fake whose writes take 0-4 ms) fail
  on the old send. Other `call` users checked: each sends from one coroutine
  in sequence (SIG_SET push loop, LEDS from one collector, ring/BB pulls, ELM
  open -> ELM_IN posts from the socket reader -> close), so no change there.
- **2026-12-15 (2.0.0 release build): `lintRelease` fails, 3 errors**
  (release.yml runs it; the local release did not): MicDiag.kt:120
  MissingPermission (checked at :114, lint does not see it); canview/
  CaptureView.kt:85 `ThreadLocal.withInitial` needs API 26, minSdk is 24 (a
  crash on Android 7 head units); AndroidManifest.xml:41 QUERY_ALL_PACKAGES.
  Report: D:/mo-build/gradle/out-wt-fw/_app/intermediates/lint_intermediate_text_report/release/lintReportRelease/lint-results-release.txt.
  **FIXED 2026-12-15:** CaptureView's ThreadLocal subclass (API 24), MicDiag
  checks RECORD_AUDIO in record() itself, QUERY_ALL_PACKAGES kept (owner: the
  voice snapshot lists every voice package) with tools:ignore and the reason.
- **2026-12-15 (2.0.0 release check A): a 1.23.x app with a typed board
  address never offers the 2.0 APK.** v1.23.4/1.23.7 BoardConnection keeps a
  `WifiBoard` for a typed `host` even when it does not answer; UpdateRunner.check()
  then calls `boardIs` (`/api/fw`) first, which throws, and the state is
  Failed before the plan is read. With Auto and no typed address the board is
  null (USB closes on `proto` 3 != 2, 2.0 has no WiFi, the recovery's httpd has
  no `/api/status`), the plan is app-only and the APK installs (same key,
  versionCode 20000 > 12307). Workaround for such a head unit: clear the
  address, or install the APK by hand. Where: v1.23.x android/.../board/BoardConnection.kt, update/UpdateRunner.kt.
  2.0.0's CHANGELOG / release notes say it (the old apps are released, not changed).
- **2026-12-15 (bench-can2): the climate box shows `Set 27.5C` while the
  emulator's setpoint is 20.** Glass `CLIMATE 12C / Cabin now 23.5C / Set
  27.5C Fan ...` (D:/mo-build/bench-can2/item2-glass-box-climate-crop.png);
  benchsim's `21 90` reply was `61 90 19 06 00 00 00 00`. Either benchsim's
  encoding of the setpoint or the decode of `clim_set` is off; not read
  further. Where: benchsim `Ecu.cpp` (0x90), the app's climate client
  (diag/poll/Clients.kt) / ClimDiag's 21 90 decode.
  **FIXED 2026-12-15 (fix/2.0.1, 1934633b): not a decode bug.** `61 90 19` is
  27.5 °C by the car's own encoding (`61 90 0A` = 20.0, 2026-10-28); benchsim
  encoded what it held and the app / glass decoded it right. The emulator's page
  drew its sliders at fixed first values (20 / 21.5) and never read the ECU
  back, so an earlier change showed as 20. The poll carries the panel now
  (`Ecu::climJson`), the page shows it, `clim` prints it; live on mo-8428:
  `CLIM {"set":20.0,...}`. test_climate_panel_state_is_reported.
- **2026-12-15 (bench-can2): benchsim answers no J1979 request.** ELM `0100`
  through mo-4580 reaches the wire (`CTRACE 7DF 02 01 00`) and ends `NO DATA`
  (obd timeouts +1 each); the S3000 model answers only its `21 xx`. Where:
  benchsim `src/benchsim/core/Ecu.cpp`; evidence item1-emu-trace.txt.
  **FIXED 2026-12-15 (fix/2.0.1, 188d1b72):** the engine takes single frames on
  0x7DF as well as 0x7E0 and answers modes 01 (00 01 05 0C 0D 0F 11 1C), 03 / 07
  (P0300 P0301 under checkinj) and 09 (00, 02 = VIN `VF1BENCHSIM000001`, multi-
  frame, flow control to 0x7E0); an unsupported PID is not answered.
  test_engine_answers_j1979 fails on the old code.
- **2026-12-15 (bench-can2): the door popup is timed, not held.** `door_open`
  shows ~5 s (the notification's time) and goes while the door is still open;
  Companion's door window stays until it closes. If the glass should hold it
  while open, the rule's popup needs a held notice. Where: App::Car popups ->
  App::Ui::queueNotification.
- **2026-12-15 (bench-can2): the panel menu cannot be opened on the bench.**
  Its only opener is `Action::Menu`, the right knob's hold (KnobConfig); no
  panel key maps to it (AffaMap), no route injects it, the link's KNOB frame
  is board->app only; mo-4580 has no knob expander (health `knobs_no_expander`).
  Needed: a PCF8574 (or mo-8428 as an I2C target at 0x20, P2 low >= 600 ms)
  on the DUT's QWIIC 2. «Recovery mode» in the menu is not verified on the bench.
- **2026-12-15 (full CAN bench, Companion in the AVD): Diagnostics › Fault codes
  shows `0300` / `0301`, not `P0300 misfire...`.** The board's log names them
  (`engDtcName`); the app prints the raw number under the reply. Where:
  the app's Diagnostics page (diag UI), `Diag::engDtcName`'s list.
- **2026-12-15 (full CAN bench, AVD): Google Maps opened by itself** while the
  app logged `route: not understood (not a link)` / `the message was: triggered`
  (ntfy topic, 13:23-13:29); not read further. Where: Companion's route
  listener (share-route).

- **2026-12-15 (full CAN bench): no door popup on the glass by default.** The
  owner expected one; the factory rules are fuel_low, drive_no_lights and
  drive_handbrake (src/vehicle/Rules.cpp:132-135), no door rule, and no release
  had one (git grep 1.23.3). Companion's door window does show (AVD, door FL
  open over the home screen, gone when closed). A door rule (`rises(door_fl
  || ...)` -> Popup) would be the board's side, if wanted. **DONE 2026-12-15
  (owner's ask):** factory rule `door_open` (RuleSet::doorOpen, "Door open!",
  once per open while the engine runs or the car moves, pause 10 s), car file
  v4 adds it to a saved rule set; test_rules, test_carfile.
- **2026-12-15 (full CAN bench, mo-4580 + benchsim mo-8428): `usb_link.py ota`
  wedged the 2.0.0 recovery again.** Same as the entry below: main 867ff06 ->
  REBOOT recovery -> chunks; the host's bulk OUT write failed `[Errno 32] Pipe
  error`; from then 303A:80C3 stays enumerated but every control request
  fails (no string descriptors, COM4 "not functioning", a libusb reset changes
  nothing); its AP `MegaOpen-4580` is up. Needs a power cycle (or the AP's
  `/ota`). The recovery at b906172 (its own watchdogs) is not on this board
  yet. Second time in a day on this PC: the host side of `ota` (tools/usb_link.py)
  should be read too, not only the recovery.
- **2026-12-15 (full CAN bench): no way to open the panel menu on a board
  without the knob expander.** The panel menu opens on `Action::Menu` only,
  which only the right knob's hold makes (src/knobs/KnobConfig.cpp:23). The
  panel's own keys map through `AffaMap` (src/keys/AffaMap.cpp:49-66, no Menu
  row), whose web editor is gone (`KeyPath::affaCfg()` has no caller); no
  route posts a key. On the bench (knobs_no_expander) «Recovery mode» in the
  menu cannot be reached; only a gesture rule with the Menu action (the car
  file) would do it.
- **2026-12-15 (full CAN bench): the ELM session answers `CAN ERROR` for the
  adapter being off.** `ATZ` -> `ELM327 v1.5`, then `0100` and `21A0` (ATSH7E0)
  -> `CAN ERROR` with `diag/obd` off (src/app/ObdElm.cpp:71 maps obd_off with
  quiet/fault/tx to BusError). A client (and its user) reads a wiring fault;
  `?` or an `NO DATA` with a log line would say less wrong. DIAG_REQ reads go
  with the adapter off (9b), the ELM's do not: the same read differs by path.
- **2026-12-15 (full CAN bench): after two acks the blackbox has no empty slot
  for ~17 min each.** BB_ACK of slots 0 and 1 (185 kB and 203 kB of data):
  `[bb] slot0=erasing/1 slot1=taken/2`, `erased` +60 a minute (~1 sector/s of
  the whole 4 MB slot, 1024 sectors), so a Check Injection in that time has no
  slot. Erasing only the sectors the dump wrote (dataLen + header) would free
  a slot in seconds. Where: src/rings/Blackbox.*.
  **FIXED 2026-12-15 (fix/2.0.1, 8137b104):** an ack (and a taken header read at
  start) erases only the sectors header + dataLen cover; a dump starts only in
  a whole-erased slot, so the rest is 0xFF. Garbage, a partial and a failed dump
  are still erased whole. test_bb_ack_erases_only_the_dumps_sectors fails on
  the old code (258048 for 8192: the slot's last sector first).
- **2026-12-15 (full CAN bench): MCP2518FD BDIAG1 carries RX error flags in
  listen-only on a clean bench.** `[can2] bdiag1=0x003A....` (NBIT1, NFORM,
  NSTUFF, NCRC) with fps 558, rec 0, hwOvf 0 before the first normal-mode
  switch; after the restart for a diagnostic read `0x0000xxxx`. Sticky from
  the hours of the crossed wiring, or the benchsim's TWAI in NO_ACK? Read
  them again on a fresh boot.

- **2026-12-15 (recovery watchdogs): a panic in the recovery image writes its
  coredump where main's lives.** The prebuilt SDK writes an ELF coredump to
  the `coredump` partition on every panic, in either image; the recovery's
  task WDT now panics on a hang (§14 1b), so after it the main image's next
  boot (src/app/BootLog.cpp) reports that dump as main's last crash and the
  app decodes it against main's ELF: wrong task names, wrong backtrace, and
  main's own earlier dump is gone. Not changed (the SDK's config is baked in).
  Where: src/app/BootLog.cpp (could check the dump's ELF sha against its own),
  src/recovery/RecoveryWatch.cpp.
- **2026-12-15: the cause of the recovery's USB-OTA wedge is still open**
  (the finding on bench/canprobe 25e8767; watchdogs added, see Done). Ruled
  out by the prebuilt sdkconfig (Arduino 2.0.17's: interrupt WDT on both
  CPUs, task WDT panic on IDLE0, 5 s): a frozen CPU, interrupts off, core 0
  starved, a stuck flash op (the loop writes on core 1, ipc0 spins on core 0
  and would starve IDLE0). Left, unproven: (1) `usbd` (priority 24,
  unpinned) blocked in `arduino_usb_event_post(..., portMAX_DELAY)` with
  Arduino's 5-deep USB event queue full; USBCDC's `_onUnplugged` posts into
  that queue from its own task (a self-deadlock once it is full; needs the
  CDC port open, DTR); (2) the DWC2 OUT endpoint touched from two cores at
  once: UsbPipe's `kick()` zero-length read and flush run on the loop task
  (core 1) while `usbd` and the USB ISR (core 0) work the same endpoint, the
  race UsbPipe.cpp already documents; libusb on Windows says `Pipe error`
  for ERROR_GEN_FAILURE, i.e. the device stopped answering, not a STALL we
  sent. The AP going away is explained by neither. Next time: the new
  `[wdt]` line and HELLO `reset` say which watchdog fired; a CDC console on
  COM4 open during the OTA would keep the last lines.
  Where: src/link/UsbPipe.cpp, src/recovery/RecoveryLink.cpp, the core's
  cores/esp32/USB.cpp / USBCDC.cpp.
  **2026-12-15 (fix/2.0.1): one USB defect found and fixed, the incidents'
  own trigger still unproven.** Arduino 2.0.17's dcd_esp32sx.c (dcd_edpt_open)
  gives IN endpoints FIFO numbers in open order but writes DIEPTXF[epnum - 1]:
  the CDC console's EP 0x84 sends from FIFO 2, whose register keeps its power-
  on 0x01000300 (read on mo-4580: `[usb] IN FIFOs ... 002F0044 01000300
  01000400 002F0073`), 256 words from word 0x300 of a 256-word RAM. With COM4
  open (DTR, the board writing its log there) the link's IN died for good in
  main and in the recovery (every HELLO_ACK dropped; old build failed on the
  2nd and 8th reboot+HELLO, once 8 HELLOs into a fresh recovery). ba2284fd
  sets DIEPTXF1-4 on every mount: 20 of 20 reboot+HELLO with COM4 open. But
  the release session's COM4 had DTR off (rel200/com4.py), so the console
  wrote nothing then and this defect cannot have been the trigger there. The
  third incident's ~30 s fits the httpd probe (30 s), not usbd (5 s): USB and
  WiFi went together, as in the first (the AP gone). d4e49a7f keeps the
  watchdog's reason over the restart (`[wdt] the last restart`, HELLO `wdt`):
  the next hang names its probe. The recovery changes reach a board only by
  the USB factory flash. Bench 2026-12-15 on the 2.0.1 factory image (fbc87272):
  mo-8428 (temporarily MegaOpen) 20/20 recovery<->main restarts with COM7 open,
  3/3 OTAs killed at 30 % then a full OTA, an abandoned OTA restarted by the
  timeout with HELLO `wdt: 'ota: no data for 30 s at up 33 s, 293760 of
  954928 B written'`; mo-4580 factory-flashed to 2.0.1 (NVS kept, boots went
  on from 2119), 20/20 reboot+HELLO with COM4 open, left in recovery.
- **2026-12-15 (CAN wire probe, bench): an interrupted USB OTA wedged
  mo-4580's recovery image.** `usb_link.py ota` of a 965 kB main image
  (bench/canprobe, env:t2can_canprobe) into the 2.0.0 recovery: at 30 % the
  host's bulk OUT write failed `[Errno 32] Pipe error`
  (`UsbPipe`/`RecoveryLink` side not read). From then on the device stays
  enumerated (303A:80C3, sn 80456B2CDAF8) but every control request STALLs
  (GET_STATUS, GET_DESCRIPTOR: pipe error; COM4 "device not functioning"; a
  libusb port reset changes nothing), and its AP `MegaOpen-4580`, seen in the
  scan right after, was gone a minute later and stayed gone for 15+ min: no
  WDT reset either. ota_0 was rewritten up to ~30 %: after a power cycle the
  board needs an image through the recovery. Where: src/recovery/RecoveryLink.cpp,
  src/link/UsbPipe.cpp, src/boot/OtaSession.cpp (no watchdog on a dead link?).
- **2026-12-15 (CAN wire probe): the 1.23.7 cantest's BDIAG1 decode was
  wrong.** D:/mo-build/cantest.patch printed NBIT0/NBIT1/NACK... from BDIAG1
  bits 0-7; in the MCP2518FD those are EFMSGCNT, the flags are bits 16-23
  (NBIT0ERR 16, NBIT1ERR 17, NACKERR 18, NFORMERR 19, NSTUFERR 20, NCRCERR 21,
  TXBOERR 23). Its "NBIT0" verdicts (ct1/ct2) say nothing; src/canprobe/CanProbe.cpp
  reads the right bits. Also: the vendor's std schematic render
  (D:/mo-build/t2can-sch/std.pdf, hi-1.png) draws an MCP2515 with a 16 MHz
  crystal on CAN A, while the emulator (mo-8428) answers as an MCP2517/18FD at
  40.002 MHz (DEVID reads 0, CiNBTCFG 011E0707): that render is not these boards'.
- **2026-12-15 (2.0 rc work on mo-4580): `/api/logs?since=0` over the USB
  link never ends.** `usb_link.py get`-style request of it on the rc main
  (boot 1987, ~110 lines in the ring): the chunked reply stops after 5213
  bytes and nothing more comes in 10-20 s (`no end of response`); /api/status
  and /api/coredump over the same link end fine. Suspect `ChunkOut` /
  `logLines` (src/net/WebUi.cpp:62) with the link's HTTP bridge, not read
  further. The log ring over RING_PULL works (used for the OTA cycles).
- **2026-12-15 (GpioIrq, 41d31e2): the MCP2518FD's interrupt through the new
  GPIO path is not yet seen with traffic.** The bench's CAN emulator was
  offline: no frame, so no INT edge in the five OTA cycles. The car task
  still drains on INT's level every wake (20 ms), so a dead edge would show as
  `intKicks` climbing in `[can2]` / `/api/status`, not as lost frames. Check
  on the car or a live bench: `intKicks` stays near 0 with traffic.
- **2026-12-15: ipc0 keeps 204-268 bytes free with the GPIO fix (ipc1 280).**
  What is left on it is IDF's own (the flash-op block function, and an
  interrupt frame on top). Fine today; any future `esp_ipc_call` of ours, or a
  library's, gets those bytes only (CONFIG_ESP_IPC_TASK_STACK_SIZE is 1024 in
  the prebuilt SDK).
- **2026-12-15 (rc1 bench run, side findings).** (1), (3), (8): Done (see
  there). (1) `tools/usb_link.py`
  `hello()` dies on the old main's garbage name: `json.loads` is strict, the
  bytes held control characters (722ec31 made them UTF-8-safe, not
  control-safe), and `print` fails on a cp1252 console; `reconnect()` after
  OTA_END raised a `USBError` while the board re-enumerated (twice) instead of
  retrying. (2) A refused OTA_END (`ota_image`, the recovery's own .bin)
  leaves `main: false`: the slot was already overwritten, the board stays in
  recovery until a good OTA. (3) With the board's OBD adapter off (`/api/obd`
  `refused 64`) the app's Monitoring shows the engine watch as `idle`: the
  scheduler holds on `OBD_OFF` and the client never sees the refusal; the
  app's `poll: engine_watch idle` repeats in the board log. (4) The headless
  AVD (`-gpu swiftshader_indirect`) died (exit 139) about 30 s after the
  app's 3D scene started; with a window it ran 15 min. Stopping
  `avd_bench.py`'s shell also took the emulator down despite the detach
  flags. (5) CLAUDE.md's symptom table points at `/api/sources`: 404 on the
  2.0 main. (6) The app's Board page shows `catalog: 404 · Not found on the
  board` under Theme. (7) `esptool read_flash` with `default_reset` on
  COM4 left the board in download mode on another COM (PID 1001); the read
  needed `--before no_reset` there. (8) mo-4580's recovery is
  `642434e-dirty` and reports fw `1.23.7`, not the rc's recovery build.

- **2026-12-15 (bench, mo-4580 USB-only): both of mo-4580's CAN
  transceivers work; the fault is between the boards, most likely CANH/CANL
  swapped.** A boot-time self-test image (uncommitted, `env:t2can_cantest`,
  kept as `D:/mo-build/cantest.patch`) OTA'd through recovery, then 2.0 main
  `12cf6b6` put back (HELLO image=main). CAN B (TWAI): RX idle high, driven
  (pull-down does not move it), 0 lows in 300k samples; TX GPIO7 low -> RX
  low 128/128 samples, high -> 0/128 (echo through the TD501MCAN); NO_ACK
  self-rx 10/10, no error; normal mode one-shot x20: all ECC `0xD9` (ACK
  slot, TX), TEC 8..128 then flat: ACK errors only. CAN A (MCP2518FD,
  normal, one-shot): BDIAG1 `0x00040000` = NACKERR only, no NBIT0/NBIT1, TEC 8.
  Both ports heard 0 frames and 0 RX errors in 3 s each, but benchsim mo-8428
  had dropped off the network by then (TCP timeouts from ~02:45, then ARP
  "host unreachable", not on 192.168.100.0/24): reverse tests not run.
  Inference: the product run's TEC 240 / bus-off on mo-4580's B (and benchsim's
  MCP TEC 248) need bit errors, i.e. a node's own dominant read back recessive
  while the far node also drives; with a correct pair the far frames would be
  received, with an open pair there are no bit errors: only reversed polarity
  (H on L) gives bit errors with zero reception, and 60 Ω measures the same
  either way. Where: the bench wiring (terminal pin 2 CANH, pin 3 CANL on
  both boards, vendor schematic P1/P2); benchsim needs a power cycle.

- **2026-12-15 (mo-4580 on USB, 2.0 main `f8acf96`): HELLO_ACK's `name`
  is garbage, sometimes not UTF-8.** `Link::Session::begin` keeps the
  pointer (`_name = name`, `src/link/LinkSession.h:97`) and `setup()` passes
  its own stack buffer (`char name[40]`, `src/main.cpp` before
  `AppLink::begin`), gone when `setup()` returns. Seen: `"name":""`, then
  `"name":"MegaOpen\x9dc\\+\xc6"` (boot 1968), and `usb_link.py ota` ended in a
  `UnicodeDecodeError` on the main image's HELLO after a good OTA. The app
  parses the same JSON. Where: `src/link/LinkSession.h`, `src/main.cpp`.
- **2026-12-15 (mo-4580): panics leave no new coredump.** Three diagnostic
  2.0 images panicked three times each (boots 1951-1963, `reason=panic`);
  the coredump partition (0xFF0000) still held an older image's dump (elf
  `4f714a19…`), and BootLog's `[crash]` line reported that stale dump as the
  last crash on every boot. Not explained: maybe the dump of ~16 tasks after
  the USB link is up no longer fits 64 kB, maybe the panic path fails. The
  panic text reached RTC only through a `--wrap=panic_print_*` diagnostic.
  Where: `src/app/BootLog.cpp` (`[crash]` names the partition's dump, not
  this image's), the partition table (`coredump`, 64 kB).
- **2026-12-15 (bench): the benchsim (mo-8428, 192.168.100.110) and
  mo-4580 hear nothing of each other on either bus.** benchsim: car (mcp)
  tx 5.37 M, rx 0, tec 128-232; panel (twai) tx 37, rx 0, tec 128; WIRING
  `straight`, `certain:false`. mo-4580 (2.0 `f8acf96`): `[can2]` frames=0,
  health `panel` rxFrames 0 / `panel_unregistered`, its TWAI bus-off
  (txerr 128, buserr 140) and `[AFFA] link down … recovered` every ~40 s;
  the MO live stream (CAN_START, both buses, 5 s) gave 5 empty batches. So
  no pair is connected (crossed A<->B would still show frames on the other
  side). Where: the bench harness, not the firmware.
- **2026-12-14 (review fixes, feat/2.0-impl): two blackbox points left
  open after the fixes.** (1) The erase stall that made the erase-ahead wait
  for a quiet CAN A (`Rings::Bb::Slots::eraseNow`) is inferred from the IDF
  config (no `CONFIG_SPI_FLASH_AUTO_SUSPEND`), not measured: check `[can2]`
  overflows during an erase on the bench with a busy bus before tuning it.
  (2) The NVS `bb/clean` bits that let a blank slot header count as erased
  survive a flash of a 1.x image over the 2.0 table (its littlefs lies over
  the blackbox partition) followed by 2.0 again without an NVS wipe: then only
  the header sector's all-0xFF check stands between old littlefs data and a
  dump. Where: `src/app/Blackbox.cpp` (`begin`, `sectorBlank`, `keepClean`).
  The recovery image now refuses 1.x images (`src/boot/ImageMark.h`), so the
  path needs a USB flash of 1.x.

- **2026-12-14 (car board mo-4580, full flash dump before the 2.0 flash):
  the boot loop on the board was 1.23.4, not 1.23.5, and it was memory
  corruption, not a task WDT from capwr's /cap scan.** Evidence, all from
  `dist/diag/mo-4580-2026-12-14-full.bin` (16 MiB, read twice, sha256
  `b44db3b4…94f24fc` both times): both app slots hold the exact
  `v1.23.4` release image (`d026255`), otadata seq 27 (app0); no `fw=1.23.5`
  line anywhere in the flash log; NVS `sys` boots=1916 crashes=1609. The
  coredump partition was empty (BootLog copies it to `/crash/<boot>.cdmp` and
  erases it), so the dumps were carved out of littlefs
  (`dist/diag/mo-4580-2026-12-14-crash/`, 28 whole ones, `lfs_ctz_carve.py`;
  pio's mklittlefs 0.2.3 cannot read this disk, "Corrupted dir pair at 1 0",
  the fs is lfs disk version 2.1) and decoded with the 1.23.4 ELF
  (`D:/mo-build/dist-1.23.4/elf/`). Two signatures, ~half each: (a)
  LoadProhibited in `vListInsert(xDelayedTaskList1)` on a "Corrupted TCB",
  the TCB at 0x3fcb62d0 (`knobs`) or 0x3fcb9738 (`hu`), about 0.5-1 s after
  `[cap] ready` (which itself came 7.5 s into setup with 121 files); (b)
  DebugException (the end-of-stack watchpoint) in `ipc0`, stack 912 used /
  108 free, backtrace ends in 0xa5a5a599: ipc0's stack overflowed. The one
  task WDT (boot 371 -> 372, `task_wdt_isr`, httpd current) was after 1159 s
  of uptime, not in setup. So the "capwr starves IDLE0" cause is NOT what
  this board's flash shows; a stray write over the knobs/hu TCBs and an ipc0
  overflow are. Where: 1.23.4 `src/knobs/KnobService.cpp`, `src/app/HuTask.*`
  (their TCBs), whatever runs `esp_ipc_call` on core 0 at ~9 s (2.0 does not
  run this code; recorded for the 1.23 line). Odometers in NVS before the
  flash: `odo` kmC=263462, svO=263323, svB=26400, svS=26250, svK=1 (no
  `km` key).
  2026-12-15: ROOT CAUSE found on the 2.0 line (Done: «Screen::load built a
  53 kB Profile on net_svc's stack»): 1.22.0..1.23.x have the same
  `p = Profile();` in `Screen::load` (since `708b2dd`) and net_svc is in
  `Screen::load` in these dumps; the TCB overwrites fit its memset. The 1.23
  line is not fixed: a 1.23.x board with screenMode street (or any profile
  redrawn at boot) loops the same way.
- **2026-12-14 (merge of feat/2.0-app): the main image's HELLO_ACK named
  fewer caps than it serves, and the app gates on them.** The board's `caps`
  were `http can ring diag elm`, with no `bb` object, while §3 says "main: all
  but ota"; the app pulls the blackbox only when `"bb" in caps`
  (`android/.../cloud/BoardLogs.kt:80`), so it would never have pulled or
  acked an event and both slots would have stayed full. Fixed in the merge's
  check commit (`src/link/LinkSession.cpp` hello: `bb` + `{"slots","dumped"}`
  when the blackbox is on, `sig`, `knob` and `leds` when hooked); the JSON
  keys are not in the shared vectors (they are text, not a layout). Where:
  bench, read one HELLO_ACK.
- **2026-12-14: LEDS refuses bytes after its layout's end; the contract says
  they are ignored.** `Knobs::parseLeds` checks `len != 5 + 3n`
  (`src/knobs/LedOverride.h:35`), §2 of `mo-protocol-2.0.md` says "Bytes after
  the layout's end are ignored (none are sent)". Harmless today (the app sends
  none); one of the two should change. Where: `LedOverride.h`, the contract §2.
- **2026-12-14: four page strings no page uses.** `py -3 tools/check_i18n.py`
  warns `unused key ca.obdDisarm`, `ca.obd.off`, `ca.obd.idle`, `ca.obd.busy`
  (left by the OBD routes' move to DIAG_REQ). Where: `web/i18n/*.json`.
- **2026-12-14: env:t2can_wdt removed, env:recovery added to CI.** t2can_wdt
  was t2can under another name (the task WDT is on in `[t2can_common]`);
  recovery was built by nothing in CI, only by `-t factory` and the release.
  CI's firmware matrix is now `t2can t2can_usbhid recovery direct`; recovery
  uploads no feature list (no page). Where: `.github/workflows/ci.yml`,
  `platformio.ini`.
- **2026-12-14 (F7-hardening): the 2.0 hardening switches and what they left.**
  (1) `-Wno-format-truncation` and `-Wno-missing-field-initializers` are off in
  `build_src_flags`: ~25 `snprintf`s into fixed buffers (MediaScreen, UiTask,
  PanelOps, Fixed.h) truncate by design, and `SEntry`/`Raise112` rows lean on
  member defaults; a real pass would size the buffers and list every field.
  (2) The task WDT is now on in every car build (`FEATURE_TASK_WDT=1` in
  `[t2can_common]`), covering keys, hu, knobs, car, ui, the loop (limits in
  `TaskPlan.h`) and both IDLE tasks; applink, ble_svc, net_svc, blackbox and
  netjob are not subscribed (long blocking calls), so a hang there is still
  only a `[sup]` line. `env:t2can_wdt` is now identical to `t2can` and could go
  with its CI row. (3) The new CI `static` job (cppcheck, clang-tidy) was
  written without running either tool (not on the dev PC): the first CI run may
  need a suppression. Where: `platformio.ini`, `src/app/Supervisor.cpp`,
  `.github/workflows/ci.yml`. Also: `build_src_flags` reaches `test/` too under
  `test_build_src`, so four test files were fixed for it.

- **2026-12-14 (F6-appsig): app signals are not on the car side of «Сигнали».**
  `Vehicle::fromCar('a')` is false (source letter `a`, `WebUiMap.cpp putLive`),
  so a signal the app set (cabin temperature from the head unit's own sensor,
  say) lands on the head unit's side of the map page and `72-map.js` paints it
  `board`. Whether the car side should take it is the owner's call. Where:
  `src/vehicle/Signals.h` fromCar, `web/js/72-map.js` lvCls.

- **2026-12-14 (F6-appsig): KNOB events skip the pot.** With the left knob in
  pot mode (`PotMode::Steps`/`Brightness`) its zones are key events but not
  KNOB records (only the two encoders' turn/press/release/click/hold are
  told). Where: `Knobs::Source::samplePot`, mo-protocol-2.0.md §14.

- **2026-12-14 (F6-appsig): a SIG_SET that loses to the bus answers `ok`.**
  The car task refuses an entry for a signal with a fresh bus value or a pin
  after the RESULT has gone; the app is not told. The queue is 32 deep
  (`busy` when full). Where: `App::Car::appSet`, `State::appMaySet`.

- **2026-12-14 (F5-blackbox): the blackbox's flash pacing is not measured.**
  A dump is one 256-byte page program every 3 ms for ~50 s (4 MB), each
  stalling both cores' cache ~1 ms; the erase-ahead one 4 kB sector (~45 ms
  stall) a second for ~17 min after an ack. Whether AFFA3, the UART acks and
  CAN A's FIFO keep up under that was not tried on a board: watch `[key]`
  p99, `[hu]` desync, `[can2]` overflows and `[stall]` during a «Save CAN»
  and after a BB_ACK. Where: `src/app/Blackbox.h` (`PAGE_GAP_MS`,
  `ERASE_GAP_MS`), `src/app/TaskPlan.h` (`BB_*`).
- **2026-12-14 (F5-blackbox): an engine flag makes a blackbox event even with
  the stop-frame switched off** (`diag/eng` off, a quiet bus, a bus fault:
  the event goes without the reply). Decision 6a lists the flags as events on
  their own, so it was built that way; the owner may want the switch to cover
  both. Where: `src/app/CarDiag.cpp` (`engLoop`, `blackbox()`).
- **2026-12-14 (F5-blackbox): two CRC-32 implementations.** `Rings::Bb::crc32`
  (incremental, the blackbox) and `AppMediaSource::crc32` (the cover art) are
  the same IEEE CRC. Where: `src/rings/Blackbox.cpp`,
  `src/media/AppMediaSource.cpp:4`.
- **2026-12-14 (F5-blackbox): the app has no blackbox side yet.** BB_LIST /
  BB_PULL / BB_ACK / BB_SAVE (protocol §9, §17 item 5) are on the board only;
  until Companion pulls and acks, both slots fill on the first two events and
  every later one is `no_slot`. Where: `android/`.
- **2026-12-14 (F4-isotp): Companion and the page still call the routes F4
  removed.** `/api/obd/req`, `/api/obd/elm`, `/api/sources`, `/api/watch` and
  `/api/diag`'s poll fields (climate, UCH, watch, sweep) are gone from the
  board; Companion's `diag/ElmBridge.kt`, `diag/ObdReq.kt`, `ddt/DdtClient.kt`,
  `canview/Sources.kt`, `MonitoringPage.kt` and `web/sim/mock.js` still use
  them. They move to DIAG_REQ / the ELM channel (protocol §17 items 6-7) and
  the app's own pollers. Where: `android/app/src/main/java/ua/megaopen/companion/`.
- **2026-12-14 (F4-isotp): the climate / UCH / engine signals have no writer
  on the board until SIG_SET.** `SIG_CABIN_TEMP`, `SIG_CLIM_*`, `SIG_IND_*`,
  `SIG_ENG_BATT`, `SIG_DTC_*` were the board's polls; the box page CLIMATE
  (`src/display/BoxPages.cpp:25`) and the HU's climate fields show nothing
  until the app pushes them (decision 5, protocol §13). `SIG_ENG_DTC_N` is
  still set by the stop-frame. Where: `src/vehicle/Signals.h`.
- **2026-12-14 (F4-isotp): dead after F4.** `Vehicle::setDiagPeriodMs` has no
  caller (FieldView's diag-origin stale limit is STALE_MS again; decision 6's
  30 s for app values belongs to SIG_SET); `src/diag/DdtWatch.*`, the car
  file's `watch` rows (`CarFile::watchRowTo/getWatch`), `CarDefaults::watch`
  and `SIG_DDT_*` have no board consumer (the DDT watch is the app's); the
  scheduler's `trial` gate is always false (`obd_trial` reserved);
  `tools/gen_ddt_subset.py` names the deleted `tools/gen_s3000.py`. Where:
  `src/vehicle/Signals.cpp`, `src/cfg/CarFile.cpp`, `src/diag/Scheduler.h`.
  Removed since (#555 and `chore/car-editor-leftovers`, 2026-12-27): the car file, `DdtWatch`, `SIG_DDT_*`.
- **2026-12-14 (F4-isotp): the stop-frame reads less than 1.x did.** Decision
  9's text: the trigger is a flag rising *with the engine running*, so a 0x181
  rise with the engine known off is not read (1.x read any 0x181 rise); the
  boot-time pass and the 18 `21 xx` reads after `17 FF 00` are gone (the
  app's, when it is there). If the owner wants the boot read back, it is one
  more `Eng::Event`. Where: `src/diag/EngStop.cpp` `Trigger::frame`.
- **2026-12-14 (F4-isotp): DIAG_RESP and ELM_OUT ride the data frame, not
  the control queue.** §16 lists them as control; the session sends them
  first among the data (before live CAN), so a half-written HTTP_RESP or ring
  frame goes out before them (one frame, ~1 ms on USB). The control queue
  (4 slots) holds the one-frame refusals. Where: `src/link/LinkSession.cpp`
  `nextData`, `diagOne`, `elmOne`.
- **2026-12-14 (F4-isotp): the ELM task stays once started; ATRV reads the
  bus.** The task (4 kB internal stack) is created on the first ELM_OPEN and
  never ends; ATRV prints `SIG_BATT_V` (the bus's) since the engine's 21 A0
  and the UCH's 21 15 are not read any more. Where: `src/app/ObdElm.cpp`.
- **2026-12-14 (F3-rings): LAST_WORDS only from the main image.** The
  contract (`mo-protocol-2.0.md` §3) says both images send it; the recovery
  image cannot read the main image's RTC variables (its own may lie over
  them, `CrashGuard.cpp`), so it says `lw 0`. Reading them needs one fixed
  RTC address both images agree on (a linker section). Where:
  `src/recovery/RecoveryLink.cpp`, `src/app/Rings.cpp` (`s_rtc`).
- **2026-12-14 (F3-rings): the last words miss what LogBus had not drained.**
  The RTC tail is a LogBus sink (the LogBus task, priority 1): lines still in
  the LogBus queue at a panic never reach it. Writing the tail in
  `LogBus::line` itself would catch them, at a cost on every logging task.
  Where: `src/app/Rings.cpp` `logSink`, `src/utils/LogBus.cpp`.
- **2026-12-14 (F3-rings): the log ring's line text is not pinned by the
  contract.** §8 says "log lines as `/api/logs` prints them"; `/api/logs` prints
  JSON. The board writes `<uptime ms> <line>\n` (the line as LogBus has it,
  `W [tag] msg`). The contract should say so, in one commit with the app.
  Where: `src/rings/CanLog.cpp` `TextLog::line`, `docs/design/mo-protocol-2.0.md` §8.
- **2026-12-14 (F3-rings): HELLO_ACK `caps` lists what is served, not "all
  but ota".** Today `http`, `can`, `ring`; `bb`, `diag`, `elm`, `sig`, `knob`,
  `leds` come with their steps. The app must read `caps`, never assume.
  Where: `src/link/LinkSession.cpp` `hello`.
- **2026-12-14 (F3-rings): the CAN ring's v2 records carry no TX flag.** The
  board's own CAN A frames (CarDiag) and the panel frames the board sends are
  in the ring like received ones; only the live stream flags them (§7). The
  ring's reader tells them by id (0x7E0, 0x744 ... are the board's). Where:
  `src/app/Rings.cpp` `frame`, `src/capture/CapFormat.h`.
- **2026-12-14 (F3-rings): the CAN ring's STATS records are written inside
  its spinlock.** Once a second, one record per id seen (~100 on CAN A plus the
  panel's): an estimated 50-100 µs with interrupts off on the car task's core.
  Unmeasured; measure on the bench (`[stall]`, the panel's TWAI overruns)
  before the car. Where: `src/app/Rings.cpp` `tick`, `src/rings/CanLog.cpp`.
- **2026-12-14 (F3-rings): the coredump is over HTTP, not an MO type.**
  `GET /api/coredump` (raw image, 404 none) and `POST /api/coredump/erase`
  through HTTP over the link; the contract has no coredump message and §12
  keeps HTTP for now. The boot no longer erases it; its summary line is said
  only on the boot right after the crash. The app's side (take, store, send
  home, erase) is open. Where: `src/net/WebUi.cpp` `routesCrash`,
  `src/app/BootLog.cpp`.
- **2026-12-14 (F2-strip): `env:direct` has no way in any more.** The DevKit
  has no USB OTG (no MO link) and the main image no WiFi, so the direct build
  still compiles (CI) but has no OTA and no reachable web server: it is
  flashed over its serial port only, against CLAUDE.md's "every image keeps
  OTA". The owner decides: a WiFi recovery image for the DevKit, or direct
  parked. Where: `platformio.ini` `[env:direct]`, `.github/workflows/ci.yml`.
- **2026-12-14 (F2-strip): the app still calls board routes that are gone.**
  Companion uses `/api/cloud*` (`cloud/AppSync.kt`, `CloudClient.kt`,
  `car/gfx/GfxUpload.kt`), `/api/fw` (`update/Updater.kt`), `/api/releases`,
  and its bundled page (`ui/BoardScreen.kt`) reads `/api/catalog`, `/api/display*`,
  `/api/knobs`, `/api/rules`, `/api/screens`, `/api/config`, `/api/wifi` ...:
  all answer 404 now. The app side of decision 3/4 (GitHub from Android, the
  page's screens) is its own step. Where: `android/app/src/main/java/ua/megaopen/companion/`.
- **2026-12-14 (F2-strip): `tools/car_report.sh` and `tools/rc_smoke.sh` speak
  HTTP to a board IP**; the main image has none. They need the USB link
  (`tools/usb_link.py`) as their transport. Where: `tools/car_report.sh`,
  `tools/rc_smoke.sh`.
- **2026-12-14 (F2-strip): dead code left by the strip, kept to keep the step
  small.** The panel menu's network rows (`PanelMenu::Deps::address`,
  `showAddress`, `wifiJoin`, `wifiJoinText`; `MenuUi::AddressView` and its
  tests) are never set; the probe trace ring (`display/ProbeTrace.h`,
  `LoopTask.cpp` probeTap) fed `/api/display/probe`, gone; the AMS/HID key
  destinations (`KeyDests` DEST_AMS/DEST_HID, settings `routeAms`/`routeHid`,
  `ancsPopup`) have no sink; `SIG_WIFI_RSSI` is never set; `Migrations::Carry`
  (v7's reminder speeds for the car file) has no reader; `Housekeeping`'s
  `beatSlow` hook and `CTX_JOIN`/`CTX_JOB` bits have no user; `Catalog` still
  builds the page's lists for a page the board no longer serves. Comments
  still name the removed modules (CarStore, LogPush, WifiManager, LogFile,
  NetJob, LittleFS ...) in `BootLog.cpp`, `CarDiag.h`, `CarTask.h`,
  `Housekeeping.h`, `HuTask.h`, `LogSetup.cpp`, `PanelMenu.h`, `CapFormat.h`,
  `CarFile.*`, `Text.h`, `DdtWatch.h`, `LedStrip.cpp`, `RequestGate.h`,
  `HeapSentinel.h`, `Version.h`. Where: as named.
- **2026-12-14 (F2-strip): `/api/watch` POST now applies for the run only**
  (no car file to save to). The DDT watch moves to the app
  (decision 4), so this is the intended end, but until then a reboot brings the
  built-in rows back. Where: `src/net/WebUiMap.cpp`.
- **2026-12-14 (F2-strip): `httpd` cannot bind to 127.0.0.1 alone in IDF 4.4**
  (`httpd_config_t` has no address; it binds `INADDR_ANY`). With no WiFi the
  loopback netif is lwIP's only interface, so the effect is the same; a radio
  added back to the main image would expose every route. `check_rules.py`
  now fails on a WiFi/BT header outside `src/recovery/`. Where:
  `src/net/WebUi.cpp` (`listen(80)`), `tools/check_rules.py` («no radio»).

- **2026-12-14: the MO contract has no `why` for a recovery start with no
  mark.** The bootloader starts `factory` by itself when ota_0 holds no valid
  image or otadata is blank (a USB flash of the recovery image alone); the
  recovery image then has no NVS `boot/why`. It stays (like `crashes`) and
  says `crashes`, the closer of the two words. Where:
  `docs/design/mo-protocol-2.0.md` §3, `src/boot/BootLogic.h` (`whyName`).
- **2026-12-14: the main image's pages still offer a firmware upload.** With
  `FEATURE_RECOVERY` the t2can image has no `/ota/start` / `/ota/upload`
  (ElegantOTA out) and no GitHub update, but the web app's board page
  (`web/js`), the rescue page (`src/net/RescuePage.h`) and Companion's HTTP
  update path still call them; `GhOta.*`, `WebUiGhOta.cpp` and `App::OtaMode`
  are compiled out of t2can and live on only for env:direct. Where: those
  files; the app's update goes to MO `REBOOT 1` + OTA (contract §17.2).
- **2026-12-14: NVS keys of the removed OTA trial stay on boards.** Namespace
  `ota` (`rbSeen`, `rbBuilt`, `rbWhy`, written by the deleted `OtaTrial.cpp`)
  and the bench's `motest/grown` are never read or removed now. A
  `Migrations` step (or a decision that other namespaces are not its
  business) is open. Where: `src/cfg/Migrations.*`.
- **2026-12-14: the CAN scheduler's `trial` gate is dead.** `CarDiag` passes
  `trial = false` to `Scheduler::tick` since step 0, and the OTA trial is
  gone; `obd_trial` (code table, `WebUiMap.cpp`, i18n) can no longer occur.
  Where: `src/diag/Scheduler.*`, `src/app/CarDiag.cpp:234`, `src/net/WebUiMap.cpp`.
- **2026-12-14: decision 2's "every task under the task WDT" is not done.**
  t2can builds with `FEATURE_TASK_WDT=0`, so a hung task is not a reset and
  the crash guard never counts it; only IDLE starvation (IDF default) and
  panics do. Where: `platformio.ini`, `src/Features.h`, `src/app/TaskPlan.h`.
- **2026-12-14: the web installer takes one `-factory.bin` for 0x0.**
  `tools/stage_installer.py` splits that file around nvs; 2.0's
  `tools/factory_bin.py` writes two parts (`-factory-boot.bin` at 0x0,
  `-factory-apps.bin` at 0xe000, a JSON) and no single file, so the next
  release's Pages run finds no factory image for t2can. Where:
  `tools/stage_installer.py`, `installer/`, `.github/workflows/pages.yml`.
- **2026-12-14: the main image's HELLO_ACK is half protocol 3.** It adds
  `boot`, `reset`, `image`, `crashes`, `lw: 0` and serves `REBOOT`, but
  `Link::PROTO` is still 2 and `caps`, `rings`, `bb`, LAST_WORDS are not
  there; the recovery image says `proto: 3`. Where: `src/link/LinkSession.*`.
- **2026-12-14: the app's HELLO aborts the recovery page's upload.** Both
  writers share one `Boot::OtaSession`, and a new HELLO closes a transfer
  (contract §2), so Companion connecting mid-upload ends a phone's WiFi
  upload with `state`. By the contract, but worth a word on the page.
  Where: `src/boot/RecoveryProto.cpp`, `src/recovery/RecoveryWeb.cpp`.
- **2026-12-14: megaopen-2.0.md §3 still describes A/B slots, the OTA trial
  and safe mode.** §14 decisions 1-3 replace them (the code now follows §14);
  the intro (line 7, `OtaTrial.h`) and §3's table read as current. Where:
  `docs/design/megaopen-2.0.md`.
- **2026-12-14: the recovery image and the 2.0 table are not on a board yet.**
  env:recovery and t2can build, `test_boot` passes, `-t factory` writes the
  parts; nothing was flashed (F1-recovery). The first flash wipes littlefs
  (the car file, screens, /log). Where: bench, then the car.

- **2026-12-14: the knob rings keep an alert's colour for a fixed time, not
  until it is answered.** `RingLook` (app `board/`) sends LEDS with a duration
  (4..10 s) and the board returns the rings by itself; an alert that lasts
  longer (a tyre falling for minutes) is shown once, not held. A held look needs
  the app to resend before the duration ends, and an "alert cleared" event it
  does not get today. Where: `android/.../board/RingLook.kt`, `KnobLink.kt`.
- **2026-12-14: the board status card is link-only and edits two settings.**
  HELLO_ACK exists only on USB/BLE, so a WiFi board has no card; it edits
  `ledEnabled` and `ledBrightness` through `/api/settings` (the contract keeps
  settings on HTTP, section 12). `panelRole` (reboot) and the adapter's switch
  stay on the board's page below the card. Where: `ui/BoardStatusCard.kt`,
  `board/BoardSettings.kt`.
- **2026-12-14: the app's gradle build needs `MO_PYTHON` on this PC.** `python3`
  is the Store alias; `app/build.gradle.kts` `exportPage` reads `MO_PYTHON`
  (set it to the real `python.exe`). The CLAUDE.md build recipe does not say so.

- **2026-12-14: the app's poller is refused while the board's adapter is
  off.** In 2.0 every DIAG_REQ passes `Diag::Obd::check` and `diag/obd`
  (§10 of `mo-protocol-2.0.md`, `obd_off`), and the adapter is off by default
  (CLAUDE.md); the board's own CarDiag reads never needed it. So the climate
  and the engine watch, on by default, read nothing until the owner switches
  the adapter on; the app's poller holds 10 s on `obd_off` and shows
  "--". Decide: the read tier of the app's poller passes without the switch,
  or the switch is the poller's. Where: `android/.../diag/poll/PollScheduler.kt`
  `holdFor`, `src/diag/ObdGate.*`.
- **2026-12-14: the climate's session requests from the app may not pass the
  gate.** The app's climate sends `10 C0`, `3E 01` and `10 81` to 0x744 (as
  CarDiag did with `diag/ses`, on by default) through DIAG_REQ; whether
  ObdGate's tiers take a session open / tester present from the app in the
  read tier (not armed) is not stated in the contract. A refused `10 C0`
  leaves `clim_set` out for the link session. Where:
  `android/.../diag/poll/Clients.kt` `ClimateClient`, `src/diag/ObdGate.*`.
- **2026-12-14: the DDT watch's signals have no name on the board.** The
  watch rows now live in the app (`filesDir/ddt-watch.json`), and their values
  go out as SIG_SET with the row's name (`ddt_*`). The board named its
  `SIG_DDT_0..5` from its own rows (`setDdtSignal`); with no rows on the
  board, those names are unknown and SIG_SET answers `sig_unknown` (the app
  keeps the refusal and shows it). §13 says "a user slot's name" but no
  message names a slot. Where: `android/.../diag/poll/Poller.kt` `pushLoop`,
  `src/vehicle/Signals.cpp` SIG_DDT_*.
- **2026-12-14: the blocks' start gate is not in the app.** The board's
  blocks were never asked "while the starter turns nor in the first 3 s of a
  start" (can-architecture §2.5); the app's BlockClient has no starter signal
  and asks on its interval. Either the board's gate holds every DIAG_REQ then
  (it says `obd_busy`, the app retries) or the app needs `starter`. Where:
  `android/.../diag/poll/Clients.kt` `BlockClient`.
- **2026-12-14: the board on feat/2.0-app still polls.** The firmware on
  this branch keeps CarDiag's climate, UCH, engine watch, blocks and DDT watch
  (and `/api/sources`, `/api/watch`); with the app's poller (A3) both read the
  same ECUs until the board's side drops them. Where: `src/app/CarDiag.*`.
- **2026-12-14: settings the 2.0 app no longer has.** The climate's session
  switch (`climSession` in `poll.json`, default on) has no row on
  «Моніторинг»; the board's passive "broadcast" row (fps) is gone from that
  page; the DataStore key `obdBridgeAny` stays on devices that had it (the app
  has no settings-migration step for its own preferences). Where:
  `android/.../ui/service/pages/MonitoringPage.kt`, `settings/Settings.kt`.
- **2026-12-14: the capture format has no TX bit, so the app's live file
  asks for no TX frames.** CAN_FRAMES flags each record TX / RTR (§7 of
  `mo-protocol-2.0.md`), but neither v1 nor v2 of `src/capture/CapFormat.h` has
  a field for it, and the app writes its live stream as v1 (so `can_dump.py`
  reads it). `CanCapture.live` therefore sends CAN_START without
  `CAN_WITH_TX`: the board's own diagnostic requests are not in the app's live
  file (the ring may hold them, unflagged). Where: `src/capture/CapFormat.h`
  KINDS, `android/.../capture/CanCapture.kt` `live`.
- **2026-12-14: the newest ring segment's partial pull is orphaned when the
  board restarts.** `BoardLogs.ring` keeps the newest, still growing segment in
  `filesDir/rings/<device>/boot-N/{log,can}-S.*` until it closes; a new boot
  moves the cursor on and nothing hands that part over or deletes it. The log
  ring's part went to the Outbox at most every 5 min; the CAN ring's never
  reaches the app's record (`CanCapture` takes closed segments only), so up to
  60 s / 64 kB the app *had* is shown as lost in the power-loss gap and the
  file stays forever. Where: `android/.../cloud/BoardLogs.kt` `ring`, `RingPlan.resume`.
- **2026-12-14: the car journal still reads the car over `/api/map`.** The
  Detector runs on `CarFeed` frames (HTTP over the link to the board's
  `/api/map?live=1`), not on the CAN the app now records; 2.0 moves the decode
  map to the app (`megaopen-2.0.md` §1), after which the journal has to be fed
  from the app's own decode. Where: `android/.../journal/CarJournal.kt` `onFrame`,
  `car/CarFeed.kt`.
- **2026-12-14: protocol 3 has no coredump transfer.** `megaopen-2.0.md` §1
  ("coredump partition: streamed / pulled by the app") and §14 decision 4
  ("logs, coredump to GitHub: app") want the app to push coredumps, but
  `mo-protocol-2.0.md` has only LAST_WORDS (the RTC log tail); no type reads the
  coredump partition, and the board's HTTP route for it went with littlefs. The
  app (feat/2.0-app) pushes last words, rings and blackbox dumps, no coredump.
  Where: `docs/design/mo-protocol-2.0.md` §2 type table, `android/.../cloud/BoardLogs.kt`.
- **2026-12-14: the contract calls `BoardFlash.kt` "ROM flashing".**
  `mo-protocol-2.0.md` §17.2: "`BoardFlash.kt` (ROM flashing) stays as the
  floor". It never was: it was the HTTP `/ota` upload, and on feat/2.0-app it is
  now the MO OTA through recovery. The app has no esptool/ROM flasher (variant
  B of `megaopen-2.0.md` §3). The earlier entry below about its START_MS comment
  is moot there (the file was rewritten). Where: `docs/design/mo-protocol-2.0.md` §17.
- **2026-12-14: HELLO_ACK names no build env, and the board's folder hangs on
  its name.** The app picks the release image for `t2can` by a constant
  (`Updater.ENV`) since protocol 3's HELLO_ACK has `fw build name` but no env
  (`/api/fw` was the source); and the GitHub folder `mo-XXXX` is derived from
  HELLO `name` "MegaOpen-XXXX" (the AP name setting + MAC suffix), which the
  contract does not fix. A renamed `apName` would give no folder. Where:
  `mo-protocol-2.0.md` §3, `android/.../update/Updater.kt`, `cloud/Cloud.kt` `deviceOf`.
- **2026-12-14: the app still offers `net` and runs the NET proxy.** Decision 0
  says no NET proxy over the link; the contract keeps the NET types "until the
  board's GitHub client is removed". feat/2.0-app keeps `"net":1` in its HELLO
  and `LinkSession.netRun`; both go with the firmware's GhOta/LogPush/CfgSync.
  Where: `android/.../link/LinkSession.kt`.
- **2026-12-14: an update through recovery may meet Android's USB permission
  dialog.** `REBOOT 1` re-enumerates the board; `UsbLink.connect` asks
  permission per plug unless «Always» was ticked, so on a head unit the wait for
  the recovery HELLO (60 s) can end in a dialog nobody answers. Not seen yet,
  a suspicion. Where: `android/.../link/UsbLink.kt` `connect`, `update/BoardFlash.kt`.
- **2026-12-14: the Android build's `exportPage` needs `MO_PYTHON` on this PC,
  and the shared init script shares one build dir between worktrees.**
  `python3` is not on PATH (exit 9009) unless `MO_PYTHON=py`; and
  `D:/mo-build/gradle/init-d.gradle` points every worktree at
  `D:/mo-build/gradle/out/`, so parallel worktree builds overwrite each other
  (feat/2.0-app used its own `init-wt-app.gradle`). Where: `android/app/build.gradle.kts:29`.
- **2026-12-14: on the bench, mo-4580 says nothing, on USB or on CAN.**
  COM4 (USB serial 80456B2CDAF8 = mo-4580) enumerates as MegaOpen's TinyUSB
  device, but its link gives no HELLO reply (`usb_link.Link().hello()`, ~21:50),
  it is not on the home WiFi (192.168.100.0/24 scanned), and on the wire the
  bench emulator (env:benchsim on mo-8428) shares with it nothing came in 75 s:
  no 0x3AF answer to the panel's `61 11 01`, no 0x7E0 after the Check
  Injection flags. The emulator also found its own CAN A and CAN B on one wire
  (`WIRING verdict=joined`, each port ACKs and hears the other's probe), so the
  owner's "CAN A connected with CAN B" may be that. Not touched further.
  Where: the bench; docs/design/benchsim.md.
- **2026-12-14: on a bench where the car bus and the panel bus are one wire,
  0x551 means two things.** The car's engine frame 0x551 (coolant, run state)
  is also the AFFA ACK id of 0x151 (0x151 | 0x400): AffaDisplay's ACK matcher
  (`handleAckFrame`, any id with 0x400) would read the car's frames as the
  panel's answers to our renders. Harmless in the car (two buses); it only
  bites when both are tied together.
  Where: `.pio/libdeps/*/AffaDisplay/src/core/AffaTx.cpp`, the bench wiring.
- **2026-12-14: a USB-Serial-JTAG `Serial.println` blocks while the PC has the
  port closed**, `setTxTimeoutMs(0)` notwithstanding (arduino-esp32 2.0.17's
  HWCDC): measured in env:benchsim, its CAN task (which printed) stopped for
  minutes and resumed the moment a terminal opened COM3. MegaOpen's images use
  TinyUSB's CDC, not HWCDC, so they are not affected; an image that does (a
  recovery or test image) must print from a task that may block.
  Where: `framework-arduinoespressif32/cores/esp32/HWCDC.cpp`; `src/benchsim/main.cpp`.
- **2026-12-14: the web installer's site is gone.** `https://barbedx.github.io/MegaOpen/`
  (and `/channels.json`, `/fw/v1.23.4/t2can/manifest.json`) answer GitHub's
  404 "There isn't a GitHub Pages site here"; `gh api repos/Barbedx/MegaOpen/pages`
  is 404 too, while the Pages workflow runs "success" after every release
  (runs 49312206772, 49337061139, 49342967101). So the first-flash path in the
  release notes and `installer/` reaches nothing, and the WebUSB descriptor's
  URL (`USB_WEBUSB_URL`) too. Seen while looking for a way to unbrick mo-4580
  in the car. Where: repo Settings › Pages, `.github/workflows/pages.yml`.
- **2026-12-14: Companion's BoardFlash comment still says "confirms as soon as
  it has started (START_MS = 15 s)".** The board now confirms after a minute
  (fix/bootloop-guard, `OtaVerdict::CONFIRM_MS`); the wait itself (8 s + 40 x
  3 s) covers it. Where: `android/.../update/BoardFlash.kt:14-20`.
- **2026-12-14: `/api/status` in safe mode reads WiFi before WiFi is up.**
  `statusJson` calls `WiFi.RSSI()`, `WiFi.softAPIP()` with no WiFi mode set
  for the first 10 s of safe mode (fix/bootloop-guard); harmless on the bench
  if the IDF error lines stay quiet, but noted. Where: `src/net/WebUiStatus.cpp`.
- **2026-12-14: the car journal cannot record the range or the place.**
  `range` (`SIG_RANGE`) has no row in `src/vehicle/decode_defaults.inc`, so
  `/api/live` gives it only when pinned; the factory formula `range_calc`
  (`Formulas.cpp:116`) is a user signal `/api/live` does not serve. Companion
  has no location permission (`AndroidManifest.xml`: the location pair only
  up to SDK 30, for BLE), so a refuel has no place. Where:
  `android/.../journal/Detector.kt` (`Sig.RANGE`), `CarJournal.kt`.
- **2026-12-14: on the dev PC `python` is the Microsoft Store alias.**
  `python tools/check_rules.py` prints "Python was not found" (exit 49); the
  real one is `C:/Users/Andru/AppData/Local/Programs/Python/Python312/python.exe`
  (`gr.sh` sets `MO_PYTHON` to it). A script that calls bare `python` fails
  quietly here.

- **2026-12-14: the `logbus` task ran low on stack once.** `W [stk] low
  task=logbus free=752 limit=1024` at 11443 s on the bench on 1.23.1 (boot 122,
  cloud off, no CAN frames); its usual free is 1.3-1.7 kB. Not traced to what
  wrote that line. `src/utils/LogBus.h`, `TaskPlan.h`.
- **2026-12-14: the bench's GitHub token is refused (401).** The same on 1.23.1
  and 1.23.2; its last successful push was 2026-12-13 19:08Z on 1.22.0. Until the
  owner stores a new token there, log push and sync cannot be tested on it.

- **2026-12-14: left over from the web trim.** `PanelOps` still has
  `postMenu`, `postHighlight`, `postMessageBox`, `postConfirmBox`,
  `postSelectButton`, `postTextStyled`, `postAbort`, whose only callers were the
  removed routes. `src/net/RescuePage.h` is still Ukrainian and English (not in
  the t2can image).

- **2026-12-14: the CAN architecture steps 2-9 cost ~4 kB of heap; 3.6 kB of it moved
  to PSRAM.** The bench (mo-8428, no CAN frames), heap after ~3 min: 100.2 kB on
  1.22.2 (4addbd3), 96.1 kB on e495ecc (static DRAM 41.4 % -> 43.0 %, 135676 ->
  140836 B), 99.7 kB with the move (137236 B; `setup end` 109.8 -> 113.4 kB).
  Moved (owner's go, 2026-12-14; nothing an ISR, DMA or the TWAI driver touches):
  the reads' reply rooms and the DDT watch's rows, staged copy, view and room
  (one PsHeap block in CarDiag), the DDT slots' names (taken at the first name),
  State's origin table (taken at the first origin), RR::Channel's slots. Left in
  DRAM: RR's semaphores (the tick interrupt walks their waiting lists, also while
  the flash cache is off), the scheduler and the IsoTp (small, the car task's hot
  path). The ~0.5 kB left: the scheduler, the ports and the queues.
- **2026-12-14: the DDT watch cuts toward zero, the page rounds.** The board's
  `Diag::Ddt::cut` (`src/diag/DdtWatch.cpp`) does `v * mul / div + add` in
  integers, so a watched value is truncated: the S3000's battery `0x8E` is
  12.565 V, the watch says 12.56 while Companion's «Діагностика» shows 12.57
  (`WatchRowTest.s3000BatteryAndCoolantScale`). Off by one in the last decimal.
  **Gone 2026-12-27:** the board's `DdtWatch` is removed; the watch is the app's.
- **2026-12-14: `deny_sds` read as "needs 10 C0" is DDT4all's convention, not
  checked on the car.** `tools/gen_ddt_subset.py` marks a request `ses` when the
  DDT file's `deny_sds` has `nosds`; 47 of the UCH file's 49 reads carry it,
  including `21 14`, which the firmware reads after its own `10 C0`
  (`src/diag/ClimDiag.cpp`). The climate's `21 80` is denied in every session
  but the default one: identifying an ECU left in `10 C0` may fail.
- **2026-12-14: the S3000 reply in the 10b brief decodes to 12.57 V / 88.75 °C,
  not "~13.7 V / ~79 °C".** `61A08ECE5E…` through the DDT file's own scaling
  (same as `src/diag/S3000Table.inc`); MAP 1000 mb and 0 rpm say engine off, so
  12.57 V is plausible. The brief's numbers came from somewhere else.
- **2026-12-13: the OBD job handoff is its own, not `RR::Channel`.** The `s_job`
  atomics and two semaphores in `src/app/CarDiag.cpp` do what
  `src/app/RequestReply.*` does (the design: "like RequestReply"). Not a drop-in:
  an abandoned job must keep its request buffer until the car task is done.
- **2026-12-13: an OBD request holds the whole web server.** `obdCall` blocks
  the one httpd task until the ECU answers (`/api/obd/req`, `/api/obd/elm`,
  `src/net/WebUiMap.cpp`): a silent ECU costs its timeout, a pending one up to
  ~10 s, and no other request is served meanwhile.
- **2026-12-13 — a boot number reused on the same device name lands in an
  old folder, and the push takes GitHub's 422 as "sent".** The bench
  mo-8428's `sys/boots` started again (now 99..102) while megaopen-logs still
  holds `mo-8428/boot-00071..00208` from October. On 1.22.0 (2d12647):
  `flash-00..07.log` of boots 93..99 got 422 and were counted as sent
  (`src/net/LogPush.cpp:561,698,752,802` "422: sent before, the reply was
  lost"), so those flash logs never went up; the live parts walked
  `boot-00099/0000..0073.log` one 422 at a time, ~7 s each (`failed()`,
  `++*part` at `:299`), so this boot's log would have waited ~35 min behind
  283 old parts, and each 422 doubles `s_backoff` (`:300`). Happens only
  after a lost NVS (factory reset, a new board under an old name); the car's
  mo-4580 is unaffected. Evidence: `dist/reports/logs-path/gateway.txt`.
- **2026-12-13 — `tools/usb_link.py gateway` exits when the board
  re-enumerates** (a reboot or OTA: `USBError [Errno 5]` in `_read`, then the
  main loop's PING fails). The bench stand-in for Companion has to be
  restarted by hand after every reboot; Companion reconnects.
- **2026-12-13 — Check Injection with limp mode after a short cold trip: what
  the car bus shows (mo-4580, sessions `cap/4767` and `cap/4831`, all 37
  sessions 22.11–13.12 compared).** Boot 368 (18:35 UTC) started with the
  fault; the trip before (boot 367, 17:31–17:38 engine time, coolant 6 → 63 °C)
  had the only stall in all the captures (17:34:30, 0x551 b5 02 → 01 for 3.5 s,
  rpm 861 → 0 in 0.2 s while creeping; the owner: a hill start). Three signs
  seen ONLY in 4831: (a) `0x181` byte 5 bit 7 set in every frame (elsewhere
  always 0, except one frame in 4447 at 2026-12-12 15:27:03, likely noise):
  undecoded, looks like the ECU's limp/torque-limit flag; (b) `0x181` byte 2
  (torque/throttle demand) capped near 88–92 with the pedal (byte 3) up to
  `0xFC`, where other drives reach 170–189: the speed limit the owner feels;
  (c) `0x551` byte 3 = `84` (running + bit 2): bit 2 otherwise only with the
  engine stopped (1311, 1695, 2527, 4767); here it rose at the engine stop of
  17:38:25 and stayed through the next run until 18:40:44. Normal start
  sequence of b3: 60 → E0 → 80. `0x551` byte 5 & 3 reads 0 off / 1 stopping
  (a stall holds it) / 2 running / 3 cranking: from the captures, no matrix.
  No rpm dropout in any session (≥250 rpm in one 10 ms frame above 700 rpm:
  one, 1361 → 959 in 2719), so nothing on the bus points at the crank sensor;
  its sync at the start is not in any capture (below). Not decoded as signals:
  both flags, the b5 engine state. The engine stop-frame read
  (`feat/engine-diag`, `diag/eng`) logs them and reads the DTCs; the first
  car report with `[diag] engine DTC` settles the cause. Report:
  `dist/diag/2026-12-13-check-injection.md` (main checkout).
- **2026-12-13 — PsychicHttp cuts every request body at its first NUL.**
  `PsychicRequest::loadBody` (`.pio/libdeps/*/PsychicHttp/src/PsychicRequest.cpp:157`)
  reads `content_len` bytes and then does `_body = String(buf)`, so a binary
  body ends at its first zero byte and `body().length()` lies. No route can
  take a binary file; `PUT /api/cloud/upload` takes base64 for that reason
  (`src/net/Cloud.h` `UP_*`). Fix in the library (keep the length:
  `concat(buf, n)`) or keep base64 for every binary body.
- **2026-12-13 — the «Тест графіки» upload queue on the board is RAM only.**
  `PUT /api/cloud/upload` answers 202 once the file is in `LogPush`'s queue
  (`s_up`, PSRAM, `src/net/LogPush.cpp`); the app drops its copy then. A
  reboot or OTA before the push loses it. Accepted for 1.21.0 (a graphics
  report can be run again); a flash spool, or an answer only once the file is
  on GitHub, would close it.

- **2026-12-13 — Seen while writing the «Екрани з редактора» card (branch `feat/screens-web`).**
  (1) `tools/check_rules.py` fails on the base (708b2dd, #371): 2 problems,
  `src/app/KeyPath.cpp:351` `App::Ui::stepDisplay` and `:352`
  `App::Ui::stepPicture` ("gestureFilter: the render state is App::Ui's: only
  its asking calls"). (2) `tools/check_i18n.py` with `build/catalog.json`
  present fails: "catalog: no words for k.arrows.15 (uk.json)". (3) The error
  code `file_failed` is shared: `e.file_failed` says "not saved to the car
  file", but `/api/screens` (ScreenStore save/select) answers it for the screens
  file; the card shows its own words (`sc.scrFileFailed`), other routes reusing
  the code would show the car-file text. Same for `bad_json` ("запит не
  прочитано") on an uploaded file: the card says `bd.notJson`. (4) `call()` in
  web/js/10-api.js had no way to send a raw body; it now takes a string as the
  body as is (`application/json`), used only by `/api/screens`.

- **2026-12-13 — Screen profiles on the board (branch `feat/screen-profiles-fw`).**
  (1) The box row is 15 cells in schema 1 (docs/screen-profile.md), the OEM
  box shows 16 (the 16th touches the vertical line, 2026-12-12). Kept at 15 as
  the contract says; a wider row is a schema change. (2) The editor's preview of
  `icon:fuel` and `icon:gauge` is a few pixels off the board's: web/preview/affa3.js
  ports MediaPane's line (Bresenham, not MediaPane::line's DDA) and circle
  (floating sine, not the integer isin) by itself. test_screens names the two
  (`editorDrawsOtherwise`) and fails the day they agree. (3) A moving layer
  (`scene:*`, `icon:clock`) is the editor's own animation in the preview and
  MediaPane/BeatPane on the board: the frames match only for still pictures,
  by design. (4) `ROUTE_MAX` went 112 -> 128: `/api/screens` (GET, POST) and the merge of feat/companion-v2;
  123 `route("` calls exist in src/net, some behind feature flags. Whether the
  t2can image already lost a route (`_routesLost`, logged by WebUi::begin) is not
  checked on a board. (5) The left knob's click (Mute) is now on the release,
  not the press (#371: a press may still become a held turn): a few hundred ms
  later than before. (6) The previewer draws #369's stills (`bmp:cow_ufo`,
  `sunflower`, `night_road`, `tryzub_heart`, src/display/PaneArt.h) as empty
  pictures (feat/screen-editor d509964): the board draws them; test_screens
  names them with (2). (7) `scene:scope` in a profile is #369's oscilloscope
  (MusicViz); MediaPane's Lissajous scene is `scene:lissajous` in a profile only,
  its stored name (the pane setting) stays `scope`: two names for one scene.
  (8) «0:00/3:45»: "/3:45" drawn into the picture. Removed 2026-12-28 (#698):
  it covered the picture. The guess here that a fifth character lands on the
  picture was wrong: the panel sets the field against the picture, "12:57" ends
  where "1:26" does (`docs/screen-profile-2.md`, «The caption»).
- **2026-12-12 — Companion build: «e: Daemon compilation failed: null» on every
  clean build (release/1.20 b99059c too).** The Kotlin daemon throws
  (`GradleKotlinCompilerWork.compileWithDaemon`) and Gradle falls back to an
  in-process compile, so the build passes, twice per build (app + test sources).
  Seen in the P01 baseline log of the untouched branch, so not P01's. Where:
  `D:/mo-build/companion/gr.sh` runs (`-I init-d.gradle`, build dir on D:),
  maybe the daemon and the D: build dir / TMP. Costs time, hides real `e:` lines.
- **2026-12-13 — Left over from the OEM-bytes pass (branch `fix/affa3-oem-bytes`).**
  (1) The `74` popup (key popup, `/api/display/popup`) has no OEM frame to
  check against: the nav image builds no radio frame, the 24 captures hold no
  volume change; its bytes come from a MeganeCAN log of our own transmitter.
  A capture of the OEM radio's volume popup over the nav menu would settle them.
  (2) The two-row panel menu always sends the screen with `[2] = 7E` and moves the
  bar with `07 29 01 7F`; the OEM resends the whole screen with `[2] = 7F`, `[8] = 07`,
  `[35] = 00` when the selection reaches the bottom row (`MENU SAVED DEST
  MEMORIES … .csv` L30), then the highlight. Bytes are OEM, the sequence is ours
  (`src/app/PanelMenu.cpp`, `src/ui/MenuEngine.*`). (3) Not in the pass, still off
  the OEM: `KeySource::Wire` transmits `1C1 03 89 ..` (audit section 2 row 11, no
  OEM capture or image), the selectable `kLegacyHello` (row 4), and the probe /
  nav-sweep cards (audit section 4).

- **2026-12-13 — DDT's UCH `21 14` byte 22 names the indicator sides the other way from byte 6.**
  (2026-12-22, #442: only in `UCH_84P2_85_V9_3`. The car's own file,
  `UCH_84_J84_05_00`, has byte 22 as byte 6 and pyren: 22.3 left, 22.6 right.
  The app reads byte 6 only, by that file.)
  `megane2-kb/diag/ddt/md/UCH_84P2_85_V9_3.md:497-500` (byte 6, LE bits:
  6.3 left CO/CC, 6.4 left lamp, 6.6 right CO/CC, 6.7 right lamp) agrees with
  pyren (`megane2-faults.md` UCH 10019: `_PPRIGHTOPENLOAD=2114:b6.1` = 0x40,
  `_PPLEFTOPENLOAD=b6.4` = 0x08). Byte 22 (`:559-562`) says 22.3 (0x08) right
  and 22.6 (0x40) left, while pyren says `_MPRIGHTOPENLOAD=2114:b22.1` (0x40)
  and `_MPLEFTOPENLOAD=b22.4` (0x08), the same layout as byte 6. The firmware
  follows pyren (`Diag::decode2114`); a pulled bulb on one side settles it
  (`[diag] uch 21 14: ... b22=`). Also unknown: whether 0x651 b2's passenger
  fields read 10/11 (invalid) on this car, which would leave `pass_present` /
  `belt_pass` empty on «Сигнали» (DF_STATE2 skips them): `[diag] belts`.

- **2026-12-13 — The probe page still writes its own marks through the library's `setText`.**
  «PROBE ON» and «Pnn END» go out via `/api/display/text` (`web/js/89-probe.js`), i.e.
  the library's 77 text, which the audit (docs/oem-audit.md §2 #10, master 99a4bfe) says
  NUL-pads to 14 cells; every OEM 77 carries 8 space-padded cells. Not a probe step, so
  left on by fix/probe-oem-only. Also: the WIP extras on `wip/probe-extra` (L, wide
  pictures, 21 03) were not audited there, since they are not on release/1.20.

- **2026-12-12 — Task watchdog in `applink` inside lwip `recv` (car, boot 365 → 366, 1.20.4).**
  Coredump: `task_wdt_isr` while `applink` was in `Link::Session::pumpOne`
  (`src/link/LinkSession.cpp:291`, `recv(fd 51, 1024, MSG_DONTWAIT)`) ←
  `nextData` ← `txService` ← `AppLink::run`. The app was Companion 1.20.1
  (no BEAT frames), so not the beat. `crashes=77` on that board: look whether
  this frame recurs in older coredumps. Where: `src/link/LinkSession.cpp`, `src/link/AppLink.cpp`.
  2026-12-12 later: `crashes=77` is the board's lifetime counter (it read 40 at boot 136, 1.5.2).
  The car's logs (megaopen-logs, mo-4580): 12 task_wdt + 11 panic boots since boot 136; the
  recent ones 357/359/360 (1.20.0, the SPI lock, mitigated in 1.20.1) and 366 (this one).
  Boot 365's last 10 s: WiFi `STA disconnected reason=201` 5 s before the reset, CAN A
  capture at ~807 fps (car 12 ms, capwr 33 ms, net_svc 55 ms busy a window, all on core 0),
  applink (prio 2, core 0) the task running at the ISR. The IDF names the starved task only
  on the console, so which one missed its feed is not known: the coredump shows IDLE0 had run.
  1.20.6: `src/app/WdtTrace.*` logs `W [wdt]` on the boot after one (cores' idle ages, running tasks, every task's passes); moving the car task to core 1 waits for that evidence (orchestrator, 2026-12-12).
- **2026-12-12 — The street screen's car data repeats the panel's own outside temperature.** FIXED for 1.20.6 (`MenuUi::withoutPanelCells`).
  Glass photo of 1.20.4 (street, no music): row 2 «Outside -3C» while the panel's own
  cell under it shows -3°C. The rows are the car screen's (Display › Car), chosen for the
  full-width car screen where the panel's cell is not shown. Maybe skip `out_temp` on the
  street screen and take the next row. Where: `src/app/UiTask.cpp` (street idle rows).
- **2026-12-12 — Filament 1.74's JNI refuses a cubemap mip past level 0.**
  `Texture.setImage(engine, level, x, y, z, w, h, depth, pbd)` sizes the buffer in
  `getTextureDataSize` with `height >> level`, though `h` is already the mip's height:
  a whole 256 x 256 x 6 level 1 came out as 786432 bytes, "buffer overflow ... smaller
  than specified region {{0,0,0},{256,256,6}}" (filament-android
  `src/main/cpp/Texture.cpp`, v1.74.0). `carview/Env.kt` uploads one row of the six
  faces per call around it (1 >> level stays 1). If Filament is bumped, check whether
  the whole-level call works again and drop the row loop.

- **2026-12-12 — 1.20.1 duplicated the screen choice (owner).** The box screens
  and the two-row street were switches on the side (`boxScreens`,
  `paneLongStreet`), and `boxScreens` overrode `screenMode` and every layout: the
  page offered «2 rows+clock», the glass showed boxes. 1.20.2 makes them values of
  `Cfg::ScreenMode` (docs/design/screens.md), the knob steps that list, schema v11
  carries boards over. Done on fix/screens-one-choice.
- **2026-12-12 — the car task stuck on SPI, found from the coredump of boot 356
  (rc2 1d6321c, decoded with a rebuilt ELF, app SHA re-stamped):** the task
  watchdog fired with `car` in `Mcp2518Source::service` (src/bus/Mcp2518Source.cpp:173)
  → `ACAN2517FD::errorCounters` → `SPIClass::beginTransaction`, waiting for the
  SPI lock; the library's ACAN2517Handler idle on its semaphore; another task was
  logging `page upload over: core 0 idle watchdog back on` — an OTA upload had
  just ended (boot 357 shows a second upload 287 s → 375 s, then nothing). Who held
  the SPI lock is not in the dump (statics are not dumped). 1.20.1 stops the car
  task for the whole update (App::OtaMode) and keeps the climate read off until a
  new image is confirmed; the hold of the SPI lock itself is still unexplained:
  if `[car]`/task_wdt shows up outside an update, look here first.
- **2026-12-12 — the pane's rate in the comments is stale: "~2 images/s
  (measured 21-24 per 10 s)"** (src/cfg/Settings.h paneSpeed, UiTask "the wire
  delivers ~2 images/s", MediaPane.h "3-5 fps at best"). The car's logs on the
  T-2CAN say ~8 per second: mo-4580 boot 303 (1.12.9) `panes=494` at 72 s and
  `1013` at 132 s, 0 failed (8.6/s); boots 294-327 all 7.9-8.6/s. The 2/s was the
  DevKit bench. The box screens (rc3) cap at 1/s on that wrong figure
  (UiTask BOX_MIN_MS) and resend the whole `21 05` box with each picture.
- **2026-12-12 — rc2's "screen jumps from small text to big" (owner), read
  from mo-4580 boots 354/355:** settings `screenMode auto`, `mediaLayout text`,
  `mediaPane tryzubclock`, `splashMode music`, `mediaSource app`. The log has no
  line for a track splash nor for a source change, so the jump is not proven;
  the likeliest: the track splash (a 4 s full-width title over the narrow Text
  layout on each new track) and, in Auto, the car screen (full width) taking over
  3 s after a pause. 1.20-rc3 logs both (`[ui] splash:`, `[media] source:`), no
  splash over the box screens. The "00:00" under the tryzub was TryzubClock's
  clock with no time source, not the track (fixed: it shows the position). Next
  car log: check those two lines against the moment of a jump.
- **2026-12-12 — glass, v1.20.0-rc2 (owner): `B3 52` up to 63 characters is
  wrapped by the panel BY CHARACTERS, 15 cells a row**, probes S6/S7:
  "3REPUBLIQUE PLA" / "CE DE LA", ">LITOMSKA, ULIC" / "A 12345"; the prefix
  takes its cells in row 1; the clock and temperature frames stay, the picture
  on the right. This is the screen the owner wanted: «картинка + текст» is now
  built on it (row 1 padded to 15, PaneText::twoRows; paneLongStreet on).
- **2026-12-12 — glass, v1.20.0-rc2 (owner): the `21 05` box in its picture
  variant ([3]=50, [4]=90) WORKS**, probes P1 and P2: two or three rows centred
  on the left, the first drawn as a title with a line under it, a vertical
  line, the picture (type 10) on the right. But the box takes the whole glass:
  the panel's own clock and temperature frames are not shown in it, which is
  not what the owner wanted (his OEM photo has two rows beside the arrow AND
  the clock/temperature, likely the `B3 52` street screen; S6/S7 pending).
  So `pictureText` stays off by default. web/js/89-probe.js P1/P2;
  src/app/UiTask.cpp picMode.
- **2026-12-12 — the AFFA3 probes of 1.20-rc2: what is deliberately NOT from
  the OEM firmware** (Opus check of the bytes, owner's ask). The frames' layout
  is the firmware's (FUN_090f76d8, FUN_090f72ae, FUN_090f87a4); these contents
  are ours: S6's prefix "3" (an OEM radio's photo, not the Becker SH1, which
  only sends ">"); X4's "300m" (the firmware formats distances as KM/MI only);
  the bitmap in P1/P2 (the OEM takes a built-in picture from its table at
  0x090f71ec; we send the navi-start arrow, its "OFF ROAD" rows cleared); S7's
  21-character street (the firmware cuts at 14 after ">"). A verdict on glass
  for these says what the panel does with such bytes, not what the OEM sends.
  web/js/89-probe.js (P1/P2, S6/S7, X4).
- **2026-12-12 — the web glass preview draws the Info layout 8 wide while
  `pictureText` (on by default) puts 17 on the glass:** `/api/catalog`
  layouts[].cols comes from `MediaScreen::colsFor(layout, false)` (the catalog
  has no settings), src/net/Catalog.cpp:315. The panel itself is right.
- **2026-12-12 — `check_i18n --strict` fails on release/1.12.18 (752cbd4)
  before any change:** `src/net/WebUiMap.cpp replies with code bad_request,
  which uk.json has no e.bad_request for`. CI runs it strict (ci.yml:51).
  Seen while integrating AffaDisplay 2.0 on feat/affadisplay-2; not touched.
- **2026-12-12 — MediaPane.h says the library borrows the pane's bytes
  ("does not copy them ... the double buffer in main.cpp")**, while PanelOps.h
  and UiTask say the library copies them at the call, and main.cpp has no
  double buffer. One of the two is stale (src/display/MediaPane.h:20-22).
- **2026-12-12 — second architecture audit (three Fable 5.2 agents, read only,
  v1.12.17-rc3 b09e93f): the plan for 1.12.18.** Phase A (bugs) is on
  release/1.12.18: formula targets aged into "--" on the panel; the verified
  bits flickered false for formula targets; the road style was not applied at
  start; the parked door window's Filament loop ran all drive; the odometers
  were dropped for good by a bus silence. The rest, open, by phase:
  (B, data) `CarFeed` shows a hung or stale board map as live and lets the
  canbox's whole-km/h echo override the board (`car/CarFeed.kt:60,187-204`,
  `SyuCanbus.kt:69-73`); the live poll is all 242 signals at 2.5 Hz parsed on
  main (`WebUiMap.cpp:100-109`); the HU emitter sends any value that `has()`,
  however old (`proto/canbox/FieldView.h:22-29`); alerts arrive two ways and a
  rise during a reconnect is never spoken (`link/LinkSession.cpp:389-466`,
  `board/BoardConnection.kt:184-200`).
  (C, cleanup) dead: `/api/tyres`, the app's `tyre_*` fallback, 9.3 MB of
  unreferenced `carview/web/*.glb`, `[stk]`, `CompanionService.stop`; test hooks
  in production (`CarActivity` intents, demo frames in the door window, the
  page's PC panel); `Sig.kt` hand-kept (5 names) against `Signals.cpp`; five
  fixed-point formatters, six State serializers; tyre levels lost on restart
  (`itpms/ItpmsAuto.kt:52-62`).
  (D, structure) two car-view engines copied "line for line" and already
  diverged (low beam with main, home camera, tall-slot zoom, orbit); link has
  no request id and no proto check (`android/.../link/LinkSession.kt:206-315`);
  the car file has three apply paths and "factory" means two things
  (`cfg/CarStore.cpp:173-233`); one setting lives in four places (`Settings.h`,
  `Config.cpp` load/save, `SettingsRegistry.cpp`); update logic written three
  times with two rc flags (`net/GhRelease.h`, `update/Releases.kt`).
  Also: `heater-fw` (heater_w from 0x35D) never reached a release, so the app's
  heater chip has no signal; `boost` is not a board signal either.
  Owner decisions pending (orchestrator's form): engines, source priority,
  live data shape, who flashes the board, minimum board, heater, hypothesis rows;
  editors stay on the board's page (decided).

- **2026-12-12 — the track splash covered the car screen, by the music's layout (#330).**
  `UiTask.cpp` «the track splash» gated on `g_mediaAuto` and the music layout being a
  narrow one: `g_mediaAuto` is on for Car too, so with an `info`/`text` music layout every
  new track put the 4 s splash over the car rows, and with `fullscreen` never; after it the
  car screen came back only on its next change or its 10 s refresh (`s_carSent` unchanged).
  The owner: a feature, with a setting. Now Display › Popups › Track splash
  (off / music / always, `Cfg::splashShows`), settings schema v9 keeps each board as it was,
  and the car screen repaints when the splash ends (feat/screens-330).
- **2026-12-12 — correction to the entry below.** It said «Layout» has 15 layouts: there
  are 4 layouts (text, info, menu, fullscreen); the 15 are the text **styles**, and the
  doubled names (`clock`, `vu`, `tape`) are between «Text style» and «Scene». #330 takes
  the clock face out of the carousel and hides the rows' clock while the pane shows one;
  the panel menu offers five styles. Left: under the `text` layout the panel draws its own
  clock, so a Clock scene picked by hand still shows two.

- **2026-12-12 — `tools/check_i18n.py` fails on release/1.12.17 as it is.**
  `ERROR: src/net/WebUiMap.cpp: replies with code bad_request, which uk.json
  has no e.bad_request for` (seen on `b09e93f`, before any change of
  feat/affa3-probe). Where: `src/net/WebUiMap.cpp`, `web/i18n/*.json`.
- **2026-12-12 — the OEM panel reports its clock on `0x1C1` and nothing reads
  it.** After the two boot closes the panel sends `1C1 05 63 "HHMM"` (values
  match the capture times) and `02 64 0F` after power-on; AffaDisplay only
  ACKs them. Could seed the clock when no other source has one. Hypothesis
  from captures, not tested. Where: AffaDisplay `CarminatDisplay` RX path;
  `docs/affa3-protocol.md` §1.3.
- **2026-12-11 — the panel menu audit (owner): the menu's header comment did not say what the code did.**
  `src/ui/MenuEngine.h` said Next/Prev move the cursor "(wrapping)" while `Engine::key`
  stops at the ends since #292 (9d8f633, `test_cursor_stops_at_the_ends`), and its tree
  listed only «Power off» (no address, «WiFi: connect» or «Restart» rows). Rewritten with
  the new tree on fix/menu. Left from the same audit, not done: Display › Music's «Layout»
  (15 layouts) and «Scene» (20 scenes) both offer `clock`, `vu` and `tape`
  (`MediaScreen.cpp` layout list, `MediaPane.h` Scene), two names for one look each.
  «Car+icon» (feat/car-icon) is written but never on glass: unchecked are the switch
  from the car fullscreen to the info screen (a fullscreen left up swallows later text,
  Settings.h `mediaLayout`), which side of the glass the pane is on (the owner asked for
  the picture on the right; the panel decides), and how the 8-column rows read
  ("ba 12.4V": `signalRow` keeps the value and cuts the name). The clock picture has a
  second hand, so it is a new image every second, as the Clock scene is.

- **2026-12-11 — rc3 in the car: the roof fold started only at "stowed"; the DUDU slot showed the menu.**
  Roof: `Sig.roofUp` dropped `roof_pos` 2/3 (closing/opening) as "unknown", so the view waited
  for 1; now 3 folds and 2 raises at once (fix/roof-slot). `roof_pos` itself is still a
  hypothesis: the car may only say 0/1 ("stowed" bit); the CAN viewer is looking for the
  real start-of-fold bit (to add as its own step). Slot: MainActivity's redirect only knew
  multi-window/PiP, and it opened the car in a NEW task (full screen, out of the slot). Now:
  embedded = another display, multi-window, PiP or a window under 60 % of the screen; the
  car in the same task; Settings toggle `car_slotCar` (default on); the figures go to the
  board's log as `[app] slot: referrer=... display=... window=... screen=...` to confirm
  on the DUDU (not seen there yet).
- **2026-12-11 — The door window was built on the main thread (ANR): FIXED in pip-pages, see below; on Android 12+ it is capped at 80 % opacity.** (1) Fixed: the window is built once, kept parked (1 x 1 px, alpha 0) and only resized and faded when a door opens; a changed look is rebuilt while no popup is up; the first build is 4 s after the service starts (`DoorWindow.prewarm`). Before: `DoorWindow.make()` created a
  Android 12+ it is capped at 80 % opacity.** (1) `DoorWindow.make()` creates a
  Filament engine and loads a 3.8 MB model inside the frames' collector (main
  thread). On emulator-5574 (software GL) pressing BACK on the car screen just
  as the window was built gave "MegaOpen Companion isn't responding"
  (`Input dispatching timed out`, 5 s). A slow head unit may do the same. Fix
  direction: build the engine off the main thread or keep one view alive.
  (2) logcat: `has a system alert window (type = 2038) with FLAG_NOT_TOUCHABLE
  and LayoutParams.alpha = 1.00 > 0.80, setting alpha to 0.80`: from Android 12
  the system clamps such a window to 80 %, so the opacity setting's 100 % is
  80 % there (a DUDU on Android 9/10 is not affected). Where:
  `service/DoorWindow.kt` `make()`, the layout params.
- **2026-12-11 — Reverse gear (R) in the Companion rests on unmeasured rows.**
  The owner asked for R in PiP and on the car (#315). `CarFrame.reverse` takes
  `reverse` (`0x60D` b7.2/2, `DF_STATE2`), `reverse_upc` (`0x215`) or the
  derived `gear` = -1. The owner calls `reverse` a hypothesis, but its row in
  `src/vehicle/decode_defaults.inc:74` carries no `DF_HYPOTHESIS` flag (the
  `/api/map` ✓ state would say "measured"); not measured on the car per the
  owner. Where: `decode_defaults.inc:31,74`, `android/.../car/CarFeed.kt`
  (`CarFrame.reverse`). Check on the car: R chip while reversing, and mark the
  rows `DF_HYPOTHESIS` until then.
- **2026-12-11 — audit step 7 ("one alert text") closed without a change.**
  The glass and the voice need two texts: the panel shows ASCII only
  (`affa::toAscii`, `src/display/TextFold.h`), so the rule's popup is "Lights
  off!", while the voice speaks in the app's voice language (Companion
  `Phrases`, keyed by `voiceLang`, editable per alert). Not a duplicate.
  Where: `src/vehicle/Rules.cpp` `reminderText`, `android/.../alerts/Alerts.kt`.
- **2026-12-11 — Companion used `light_dipped`; the board's signal is
  `light_dip`.** Worse than the CAN view's cell: `CarFrame` put the canbox's
  dipped beam under `light_dipped` and read the model's dipped lamp from it, so
  the board's `light_dip` never lit the model. Seen while writing the
  reminder formulas (audit 6b: `expr_name`). FIXED on `audit/fix-light-dip`
  (`Sig.LIGHT_DIP`).
- **2026-12-11 — a settings file exported before car file version 2 does not
  get the reminder rows when imported.** `CarFile::upgrade` runs on the
  board's own `/cfg/car.json` at boot; `/api/config` and the GitHub copy
  (CfgSync) go through `WebUi::mapFromFile`, which takes `formulas` as it is.
  Where: `src/net/WebUiMap.cpp` `mapFromFile`, `src/cfg/CarStore.cpp` `begin`.

- **2026-12-11 — #317 the handbrake warning on the intent (done on `handbrake-intent`, not in a build).**
  Owner: shifting with the handbrake still up should be shouted at at once,
  not at 5 km/h. In 18 captures (mo-4580) `0x215` neutral and the two reverse
  bits (`0x215` b2.0/2, `0x60D` b7.2/2) agree; neutral reads 0 for minutes at an idle
  with the clutch up (0607 872-1211 s, 1311 968-1468 s: 1372 s over 10 sessions
  against 59 s of real shifts), so "not neutral" alone would nag. Rule in
  `Derived::safety`: handbrake up, rpm > 400, under the reminder speed, and
  reverse, or neutral 0 with the clutch pressed, held 400 ms, off at once;
  the speed band stays as the fallback; the reminder speed 0 switches both off.
  Repeat 30 s is the alert's (`Rules.cpp`). All the inputs are `DF_HYPOTHESIS`
  rows: car-test row 18. Not done: a gear lever position does not exist in CAN.
- **2026-12-11 — architecture audit (read only, release/1.12.16 2e7f66b).**
  The owner chose all ten steps of the plan; each is its own branch
  (`audit/N-*`). What was seen:
  (a) The two driving reminders are C++ (`Derived::safety`,
  `src/vehicle/Derived.cpp:187-199`, speeds via `setReminderSpeeds` from both
  `main.cpp:414` and net_svc's beat `app/NetHooks.cpp:267`), not rule rows as
  `docs/design/rules.md` plans; the lights text lives three times
  (`Rules.cpp:44` "Lights off!", Companion `alert_lights`, `Alerts.kt:30`
  «Увімкніть фари»). Steps 6-7, after #317.
  (b) Companion polls the board in 4-5 loops: `CarFeed` `/api/map?live=1`
  every 400 ms, `CanPoller` the same every 1 s plus `/api/can/ids`,
  `/api/messages`, `/api/canbox/last`; `Reminders.still()` `/api/signal`;
  `BoardConnection` `/api/alerts`. Step 3.
  (c) Signal names and meanings scattered in Kotlin: `wheel_fl..rr` six
  times, `roof_pos` read twice (`CarFrame.roofUp`, `CanData.CanRoof`), the
  heater's 0..3000 W twice (`CarStatus.kt:73`, `CanData.kt:129`). Step 4.
  (d) Status colours outside the theme: 81C784/FFD54F/E57373 in `CanScreen`,
  `CarStatus`, `LinkBadge`; D7DBE1 five times; nine font sizes 10-14 sp;
  `CarSettingsSheet.kt:94-109` its own label/switch rows instead of
  `Kit.SwitchRow`. Step 5.
  (e) Firmware glue: 21 `attach*` raw pointers in `net/WebUi.h`, ~21
  includes per route file; `CarTask.cpp` 987 lines (rules, popups, odometer,
  formulas, tests), `UiTask.cpp` 1423; `env:t2can_usbhid` copies t2can's
  `build_flags` instead of extending them. Steps 2, 8-10.
  Checked and NOT a problem (the audit's first draft said otherwise): the
  voice phrases in `Alerts.kt`/`TyreAlerts.kt` are by design in code, keyed by
  `voiceLang` (not the UI locale), user-editable and unit-tested pure;
  `car_label` and `media_listener` are used by the manifest. The CAN tab's
  heater cell said "ТЕН 600 W" among English cells: now "PTC 600 W" (step 1).

- **2026-12-11 — the door window opens over the car screen itself.** With a
  door open and the car screen in front, `DoorWindow` puts its own 3D car in
  the middle, over the full-screen one: two cars, the window's covering the
  controls bar. Evidence: emulator-5574, the car screen with `--es test
  "doors=FL+BOOT"` (side-panel branch, the panel off on the car screen; the
  door window's logic is unchanged from car-link-badge). Where:
  `service/CompanionService.kt` (the frames' collector calls `doors.update`
  without looking at `graph.carScreen`).
- **2026-12-11 — #292's root cause is f079b6f (2026-11-24, the panel's
  highlight): a menu screen coalesces in place, its highlights queue FIFO
  behind it.** Since f079b6f a step inside the window sends only a Highlight,
  enqueued plain FIFO (`PanelOps::render`, `d.enqueue`), while a scroll sends
  `showMenu`, which the library puts in `RenderSlot::Menu` and coalesces at
  the OLD job's place (`CarminatDisplay.cpp:242`). A fast turn queues
  [screen1][hl][hl]; the next scroll's screen2 replaces screen1 in front, so
  the glass shows screen2 and then the stale highlights of screen1's window
  (the row jumps), and every highlight is an acknowledged frame, so the
  queue drains late ("nothing, then suddenly again"). This is the mirror of
  the reordering f079b6f fixed. fix/menu-292 (wake the ui task per key, stop
  at the ends) treats the symptom; waking more often submits more
  highlights and can lengthen that queue. The fix: one menu op in flight,
  the next render only after its completion ticket, always the latest
  cursor (the ui task already tracks tickets, UiWaits). Not done; not seen
  on glass yet, read from the code. Where: `src/app/PanelMenu.cpp`
  `render()`, `src/display/PanelOps.cpp` Highlight.
- **2026-12-11 — boost over K-line? the friend's diesel sketch reads OBD
  PID 0x0B the same way.** `OBD_DZIAŁA_PRAWIE_NEW.ino` (owner's Downloads):
  ESP32, OBD2_KLine library, ISO 14230 fast init, header `C0 33 F1`, OBD
  mode 01 PIDs 0D speed, 05 coolant, 0B MAP (kPa, shown /100 as bar), 0C rpm:
  a diagnostic poll over K-line, no broadcast frame. On our car the engine's
  Renault reads work on CAN (`ATSH 7E0`, `21A0`, the 2026-06-14 DDT4all log);
  the standard OBD probe `7DF 02 01 00` seen on CAN in session 0607 got no
  answer with the engine idling (788 rpm), so the legal OBD may be on K-line
  (pin 7) here: not checked. K-line would give PID 0x0B, the MAP after the
  throttle, not the boost sensor; the T-2CAN has no K-line transceiver.
  What the captures cover: CAN A only (the car bus, 500k: ECM, ABS, UCH,
  cluster, UPC, clim all on it); `can2` in the dumps is the head unit's UART.
  Loaded driving is in them: full pedal (252/255) and torque up to 74 % in
  sessions 1183 and 2335, 15 and 20 s at >= 50 % torque above 2500 rpm, so
  boost was built while recording; every varying byte of every frame is a
  field of the X84 matrix. What would make "not broadcast" proof: one
  capture with a boost reading beside it (Car Scanner or the experiment
  branch below) and `tools/can_corr.py corr`.
- **2026-12-11 — boost IS there: the engine ECU's diagnostic read `21A0`
  (7E0/7E8), as Car Scanner shows it; it is in no broadcast frame.** (Corrects
  this session's first entry, "not on the car's bus", which the owner rightly
  refused.) Car Scanner's own profile for the car
  (`../MeganeCAN/notes/PR_7E0_7E8_10088_ru.csv`): «PR_ДАВЛЕНИЕ НАДДУВА» (PR041)
  = request `21A0`, header `7E0`, `0.0578125*(N*256+O)+103` mbar, 120..2200;
  «PR_ДАВЛЕНИЕ ВПУСКА» (PR032) `0.0578*(D*256+E)+103`; «PR_АТМОСФЕРНОЕ
  ДАВЛЕНИЕ» `1047-3.7*F`; wastegate duty (PR846) `100*R/256` %. Car Scanner's
  A is the byte after `61 A0`, so N,O = DDT `21A0` bytes 16-17 «Pression de
  suralimentation», D,E = bytes 6-7 «Pression collecteur»: the same fields.
  Decoded from `../MeganeCAN/notes/dt4all log` (2026-06-14, warm idle):
  `61 A0 B3 BE 65 0D 7A 0D .. 3C 70 5F 00 03` = 13.75 V, 78.8 °C, MAP 302 mbar,
  atmosphere 999 mbar, boost 998 mbar (atmospheric at idle: the sensor sits
  before the throttle), wastegate 1.2 %. The old tool's sequence: `ATSH 7E0`,
  `10 C0`, `3E` keep-alive, `21A0` (a 26-byte multi-frame reply). Not in
  the broadcast: `0x061` «Pression collecteur» is the LPG frame, absent from
  all 13 captures; a wider search (every id, every byte and 16-bit word
  against torque gated by rpm, `tools/can_scan.py corr` and a word scan) finds
  only the documented torque / pedal fields. The captures hold no 7E0/7E8
  traffic (no Car Scanner session was recorded alongside). For the board to
  show it: the owner's OK to add `0x7E0` to CarDiag's allowlist (`10 C0`,
  `3E 01`, `21 A0`, `10 81`; reads only) and a boost poll beside the climate
  one, flow control in answer to the reply; CLAUDE.md's CAN A rule and
  `tools/check_rules.py` change with it. Until then the broadcast stand-ins:
  `0x181` b3 effective torque, `0x161` b3 max torque.
- **2026-12-11 — the PTC heater (ТЕН): warm-up fields that switch off with
  the coolant, four sessions.** `tools/can_scan.py warmup`: while the coolant
  is cold, `0x1F9` b2.3/5 «Puissance mécanique maximale autorisée» = 1300 W
  and `0x35D` b1.2/1 «Demande de ralenti accéléré (UCH)» = 1; `0x35D` b4.3/5
  «Puissance électrique commandée (UCH)» steps 300 / 600 / 1000 W for part of
  that window; all three drop (1F9 b1.6/2 «coupure consommateurs» -> 2) at a
  coolant of 64-66 °C (0607, 2079) or 55-57 °C (2527, flapping once). 0607:
  8 °C -> 300 W at 51-63 °C; 1503: 7 °C -> 600 then 1000 W from 17 °C;
  2079: 56 °C -> 300/600 W; 2527 (28 °C) none. The same field name is the
  climate ECU's `21C2` byte 5 (x100 W), and 300/600/1000 look like the
  stages of a «CTP 1000W» (`21C0` byte 6). Against it: the board's sweep
  (boot 195, 2026-10-28) read `21C0 -> 61 C0 08 00 00 00 00`, Type CTP 0
  «pas de CTP», but its next byte says «no evaporator probe» while `0x374`
  broadcasts a moving evaporator temperature, so this ECU file's config bytes
  are not trusted yet. The alternator's `0x215` DF 100 % / rotor 12.04 A is
  its unregulated value (also with the engine stopped), not the heater.
  Confidence: `0x35D` b4 as the heater's commanded power, medium. To
  confirm: a cold morning, blower on, heat full; the opt-in diag session
  reading `21C2` (byte 5) beside `0x35D` b4; blower off should take it to 0;
  a clamp on the PTC feed. Where: `docs/megane-can-ids.md` has none of these.
- **2026-12-11 — something on the car's bus sent OBD functional requests.**
  Session 0607 (2026-11-29): `7DF 02 01 00` and `18DB33F1 02 01 00` (mode 01
  PID 00, 11- then 29-bit), twice, a typical OBD app's probe; no `7E8` answer.
  Not the board (CarDiag sends only to 0x744). An ELM327 or the head unit's
  OBD app? Nothing to fix; worth knowing before trusting a capture as "the
  car alone".
- **2026-12-11 — the panel menu jumps under a fast turn (#292; owner: "скаче,
  потім не робить нічого, і раптом знову").** mo-4580 boot 338 (2026-12-09,
  `flash-00.log` 955-1009 s): 35 steps in 1.7 s (958.034-959.713), the 9-row
  list lapped three times through the wrap `Restart -> < Exit`; steps land
  two or three in one ms (`958.562/958.563/958.563 prev`), else ~33 ms apart.
  Cause in the code: `PanelMenu::filter` pushes into `s_keys` and wakes no one
  (`src/app/PanelMenu.cpp:368`); the ui task runs on a panel completion or
  every `WAIT_MS` = 50 ms (`src/app/UiTask.cpp:51`, `:1176`), so the cursor
  moves on the glass in jumps of 2-3 rows. Then «WiFi: connect» selected at
  960.359 with nothing on the glass to say so; pressed three more times
  (963.643 / .846 / .998, `join now: already joining`), 45 s without a key,
  `closed (idle 45 s)` at 1009.048. No freeze: `loopGapMax=12616 us`,
  `[ui] timeouts=0 uiqDrops=0`, `[panel] failed=0`, no reset in that boot.
  Not in the log: whether the steps came from the encoder or the panel keys
  (menu keys are swallowed before `onKeyEvent`, so `encSteps` / `[key]` never
  count them; the health `knobs` counters were snapshotted only at 1 and 11
  min). `s_keys.push` ignores a full ring (16) silently. Plan (not started):
  wake the ui task on a menu key; stop at the list's ends instead of wrapping;
  a visible answer to «WiFi: connect»; log the knob's detents / line errors
  and a full `s_keys`; check `ppd` against clicks on `/api/knobs/live`.
- **2026-12-11 — the car's tyre check gets no wheels: the saved map still has
  no `0x284` / `0x285` rows.** Every boot 316-340 logs `[tyre] no wheel data`
  and never another `[tyre]` line, with `[can2] fps=811` (bus alive);
  `mo-4580/config/car.json` (pushed 2026-12-02) has no wheel rows. So the
  board's `Itpms` never ran in the car, and Companion's `ItpmsAuto`
  (`CompanionService.kt`, fed from `/api/map?live=1`) would get no `wheel_*`
  either. The fix is the owner's button «Додати колеса в мапу» (entry
  2026-11-30 (e)). Where: `src/vehicle/Itpms.*`, the car file.
- **2026-12-11 — `ItpmsAuto` learns a puncture as the new normal.** Replayed
  offline on the car's captures (sessions 0607-2527, a Python port of
  `ItpmsAuto.kt` at 828674d, wheels from `0x284`/`0x285`), with one wheel made
  faster by hand after 80 km: +0.5 % → yellow, +1.2 % → orange, but +6 % (a
  flat) → `RELEARN` after 3 km and all four OK. One wheel off by x moves the
  other three by about -x/4 against the mean of four, so past ~4.8 % three
  wheels exceed `RELEARN_PCT` = 1.2 and the "tyres swapped" rule fires. Where:
  `android/.../car/ItpmsAuto.kt` `closeWindow`.
- **2026-12-11 — `ItpmsAuto` thresholds: no false alarm seen, but they react
  late, and 30 km of learning is ~75 km of this owner's driving.** Same
  replay: 7 steady 2 km windows in 34.5 km of capture; window ratios move
  ±0.03 % (FL 1.00189-1.00251); no wheel above 0.045 % from its normal
  without injection. Yellow (0.35 % against the mean) needs the wheel ~0.47 %
  faster (+0.35 % injected: max 0.307, no warning); by the firmware's own
  guess (0.15 % = a quarter of the pressure, `Itpms.h`, unmeasured) that is far
  past a quarter. The noise would allow ~0.15 %. Where: `ItpmsAuto.kt`
  constants.
- **2026-12-11 — the board's last crash: `task=logbus` on 4294987
  (2026-12-03).** Boot 330 `reason=task_wdt`, `[crash] task=logbus
  pc=0x403781be cause=29 ... bt(corrupted)`, coredump pushed as
  `mo-4580/boot-00329/coredump.bin`; none since on c6c89de (`crashes=73`
  through boot 340). Not decoded. Where: the coredump against 4294987's ELF.
- **2026-12-11 — smaller things in the car's logs (boots 316-340).** (a) The
  climate read: `[diag] climate 21C1 refused: 7F 21 80 (not in this session);
  polling stopped` in boots 332-340, timeouts in 332-336. (b) `[page] home:
  Cannot read properties of undefined (reading 'filter')` (boot 338, 248 s).
  (c) On 1.12.12 (boots 318, 322) the heap ran out under TLS: `esp-aes:
  Failed to allocate memory`, `[mem] low min=1652` during a page upload; not
  seen on 1.12.15. (d) `[push] no answer (ESP_FAIL)` ×10 with retries, none
  lost. Where: `src/app/CarDiag.*`, `web/js/`, `src/net/LogPush.*`.
- **2026-12-11 — one car view, two engines (branch car-one): what is left.**
  Both engines draw `carview/models.json` (bodies, hinges, roof fold, lamps,
  light) and the same .glb files; CarView loads the page `carview/view`, which
  now has the road (lane dashes, edges, the city), the bend with the steering,
  the chase camera while driving and the narrow-window field of view; the
  scene's numbers are models.json `scene`, held equal to Motion by SceneTest.
  Left: (1) BoardLauncher's page `carview/web/` and `web/megane*.glb` (~15 MB)
  are loaded by nothing: delete after the owner's OK; (2) the page has no
  mirror floor (Filament's reflection) and none of the tall-slot zoom /
  dusk backdrop / car-only popup that pip-pages adds to CarScene; (3)
  CarScene's own numbers (door rate, lights, beams, chase eye/target) are in
  models.json but CarScene still has them in code, checked by hand only
  (CarScene is being changed by pip-pages and the audit); (4) WebView costs
  ~170 MB more (its renderer process) on the emulator; DUDU numbers to measure.
- **2026-12-11 — own binary format for the paid CC (owner: later).** For now
  the paid model is only for the owner's own builds (private megaopen-assets
  beside the repo or MEGAOPEN_ASSETS). A proprietary format for Filament
  (keys in the private repo) is the way to ship it; ~3-3.5 days.
- **2026-12-11 — the paid CC's licence (TurboSquid Standard, b).** No open
  format (.glb, glTF, OBJ, an open-standard encrypted archive) and no WebGL
  other than Unity/Unreal/Lumberyard/Stingray exports in anything
  distributed. So: the CI step that fetched megaopen-assets is gone (CI is
  out of minutes anyway); `cc` is `filamentOnly` in models.json (CarModel.load
  with webView, CarView refuses the file, the page shows it only on
  127.0.0.1 for the owner's own viewer). Open, awaiting the owner: a
  proprietary binary format for Filament (keys in the private repo), ~3-3.5
  days; until then the paid model is in local builds only.
- **2026-12-11 — the bought CC model may not go into this public repo.**
  `megane_cc.glb` (Swan3DStudios, paid) is gitignored and built locally by
  `tools/blender_rig_cc.py`; no licence file came in the archives, and a public
  repo or a public APK asset is redistribution. Until the owner settles it
  (which shop, its licence; a private assets repo or a CI secret), only local
  builds have it; others fall back to `MEGANE_CC_OPEN` (`CarModel.cc`).
- **2026-12-11 — CC model on the emulator (branch cc-bought): rough edges.**
  One thin bar stays above the rear seats with the roof stowed (a leftover
  piece of `Side_window_frames` or `Interior_base`); the rear fog barely
  shows (the driver's tail lamp a bit brighter); the headlamp beams on the
  road are not seen at the default camera; which headlamp reflector is
  dipped vs main is a guess (`blender_rig_cc.py` LAMPS); the fold order and
  angles (`CarModel.MEGANE_CC.roof`) are not from the real car (owner's video
  to compare). Clips: `Downloads/megaopen-can/model-*.mp4|gif`.
- **2026-12-11 — Companion: no clear "the board is connected and talking"
  anywhere (owner).** The car screen says only the data source («канбокс»,
  «плата», «немає даних»); Home shows the link state in a list item, PiP and
  the door window show nothing. Wanted: one always-visible link badge (USB /
  BLE / WiFi / none, last frame age) on the car screen, in PiP and on Home.
  Where: `ui/HomeScreen.kt`, `car/CarActivity.kt`, `board/BoardConnection.kt`.
- **2026-12-10 — handbrake and lights-off warnings wait for speed (owner:
  wrong).** `Derived::safety()` raises `SIG_DRIVE_HANDBRAKE` and
  `SIG_DRIVE_NO_LIGHTS` only above a speed band; a car with the handbrake up
  barely moves, and the lights warning comes late. Owner wants the intent to
  drive instead: gear engaged / clutch released / throttle, engine running;
  lights at once. Where: `src/vehicle/Derived.cpp:194`. Plan:
  `docs/design/pip-dashboard.md` § Signal fixes.
- **2026-12-10 — no heater (ТЕН/PTC) signal; no boost signal.** Owner does
  not know if or when the PTC heater runs (guess: engine on + blower on +
  coolant under a threshold). Boost has no source at all. Both wanted on the
  PiP dashboard. Where: `src/vehicle/Signals.h` (neither exists).
  Plan: `docs/design/pip-dashboard.md`.
- **2026-12-11 — the PTC heater (ТЕН) is on this car: `0x35D` b4.3/5 x100 W, factory row `heater_w` (DF_HYPOTHESIS).**
  DDT (`ddt-db`): UCH `21 C1` byte 5 «PTCPowerDriven» x100 W is "identique CAN UCH_SystemControl.PTC"; the climate ECU's
  `21 C2` byte 5 «Puissance électrique commandée» is the same field (5 bits, x100 W); `0x35D` already carries the UCH's
  A/C and rear-defrost requests, so it is UCH_SystemControl. Captures (mo-4580, 8 sessions): 300 / 600 / 1000 W in 3-6 s
  steps, 100-210 s after the engine started in the cold, off at 38-70 C of coolant (once flapping at 38/40 C, 1311); two
  warm restarts (61 C, 74 C) also stepped. The climate sweep's `61 C0 08 00 00 00 00` («Type CTP» 0) is wrong or
  uncoded: its evaporator-probe byte is 0 too, while the probe reads. Unconfirmed: the sign of the stages against
  `21 C2` (car-test row 17). Where: `src/vehicle/decode_defaults.inc`, `Signals.h` `SIG_HEATER_W`.
- **2026-12-02 — one unexplained crash on the first boot after an OTA of the
  settings-sync build (bench mo-8428, not reproduced).** The first OTA of the
  test build (c6c89de + CFGSYNC_BASE stand-in, 1.12.14 stamp) panicked inside
  its 60 s trial: `[crash] task=ipc0 pc=0x40384458 cause=65 vaddr=0x0
  bt(corrupted): 0x40384458 0x403825b9 0x403807f8` (spinlock_acquire in
  vTaskSwitchContext), coredump `/crash/00051.cdmp` on the bench, rolled back
  by the trial (boots 51-52, `crashes=2`). The same image OTA'd again booted
  clean, as did ~15 reboots after it (5 of them in the risky-setting trial)
  and the rc3 asset (c6c89de, boots 61, CONFIRMED). Not tied to any code of the
  sync; the backtrace is corrupted. Next time it shows: pull the coredump.
  Where: `src/app/BootLog.cpp` (the summary), `src/app/OtaTrial.cpp`.
- **2026-12-02 — settings.html: group names for `lights.r`, `lights.l`,
  `cap`, `raise` show as their ids.** `GROUPS` in `installer/settings.html`
  names ten groups; these four come from the registry's sub-groups and have no
  word. Cosmetic. Seen in the headless Chrome run against the stand-in.
- **2026-12-02 — GitHub's release list lagged the new release by minutes**
  (`v1.12.15-rc3` published 19:19Z; the unauthenticated `/releases` list the
  board's check reads still gave rc2 at the top 5+ min later, Cache-Control
  max-age 60), and Actions took ~5 min to start CI after the push. A check on
  the test channel right after a release can say "current".

- **2026-12-02 — the board's /cfg/car.json (7135 B, 63 decode rows) is not
  the copy on GitHub (16338 B, 2026-11-29).** Boot 325: `[car] /cfg/car.json:
  7135 B`, `decode map: file, 63 rows`; `mo-4580/config/car.json` on
  `megaopen-logs` is 16338 B. Either the file was shrunk by a later save and
  the push never followed (the car had no internet), or the two differ in
  wording. Not checked: the sync's state on the board (`/api/cloud` now). Where: `src/net/CfgSync.cpp`,
  `src/cfg/CarStore.cpp`.
- **2026-12-02 — settings.json sync: a hand-made file before the board's first
  push is a conflict, not a pull.** No `base` sha is stored, so `decide()`
  answers Conflict for any difference (`CfgSyncLogic.h`); the owner presses
  «Взяти з GitHub» once. Left as is (the safe answer); say so on the page if it
  bites. The risky-entry trial waits up to 5 boots with no bus alive (a bench
  with no CAN), then puts the old values back: a risky change taken on the
  bench is undone by design.
- **2026-12-02 — not synced, on purpose:** the knobs blob (rings, colours: its
  own NVS record, no registry rows), the WiFi names/passwords, the AP
  password, the GitHub token, the OTA channel, `radioCode` (a secret),
  `wifiAuto` (a wrong value strands the board with no way to take the next
  file). `src/cfg/SettingsSync.cpp` `never()`.

- **2026-12-01 — the auto-lights button (left of the wheel, three dots)
  sends nothing on CAN A, at least while the engine runs, the car stands and
  the lights are off.** Owner's test, boot 318, capture session 1311
  (`mo-4580/cap/1311`, r1311-r1334): lights off (`0x60D` b0 06→04 at 567.0 s),
  dash rheostat down (`0x645` b1 F4→0D at 576.2 s), then 2 long + 3 short,
  10 s, 2 long + 3 short, rheostat back up (`0x645` b1 0C→F3 at 634.7 s).
  Between 577 and 634 s no byte of the 55 ids changes in that rhythm and no id
  appears for the first time; what does change is counters (`0x551` b0 /
  `0x60D` b5, `0x374`), `0x645` b1 ±1 jitter, `0x2A0` and the fuel level
  (`0x5C5` b7 ±1). So the button goes to the UCH by wire, or its message lives on
  another network; whether the auto mode shows up later as a state (dipped
  beam switching on by itself in the dark, `0x60D` bit 17) is untested.
  Side result: `0x645` b1 follows the rheostat again (row `SIG_BACKLIGHT`).
- **2026-12-01 — `0x35D` byte 5 (`SIG_SUN_LUX`, hypothesis) behaves like a
  light sensor, but only dark data exists.** Session 1311 (after sunset):
  0 at rest, 1-3 at 93-95 s, flicking 0↔1 every few seconds while driving
  345-430 s (street lights?). Every capture on GitHub (29.11, 01.12) is
  after dark, so the scale (`1000 lux/LSB` in the row) is unchecked. Test: a
  phone torch on the sensor behind the mirror, standing, or a daytime drive.
- **2026-12-01 — wipers: `0x35D` byte 2 bits 5-7 is right, Racelogic's bits
  1-3 are not; `0x625` byte 0 carries the wiper motor too.** Same session
  1311, between two handbrake double-toggles (942.7-945.0 s and
  990.2-991.4 s, `0x5C5` b0 40/44) the owner put the stalk in 1 for 3 s, 2
  for 2 s, 0, then 1 → 4. `0x35D` b2: C0 948.1-949.0 (one wipe), C0
  950.4-952.0, 00; then C0 982.3-983.2 (one wipe), C0 from 984.0, E0 from
  985.9 to 993.7. So 0 = off, 6 = slow (an intermittent wipe shows as a short
  6), 7 = fast: it reads the motor, not the stalk position (position 1 is not
  its own value). `0x625` b0 at rest 82: 84/86 slow, 88/8A fast, bit 0x02
  flipping about once a second while fast (the park switch, a guess). Nothing
  else on the bus moved in that rhythm. Not checked: the stalk's single wipe
  (down) and the washer.
- **2026-12-01 — the car (1.12.12) cannot take an update from GitHub: it goes
  through the app on USB and breaks off 3-5 kB short.** Boot 318: `[ota]
  github: through the app (usb, release-assets.githubusercontent.com)`, then
  `gh_broke 1888336 1891408` (1167 s) and `gh_broke 1886288 1891408`
  (1248 s) for `megaopen-t2can-1.12.14.bin`. That is the lost-packet bug 1.12.13
  fixed (`df16fe8`, `src/link/UsbPipe.cpp`), so the fix cannot arrive by the
  route it fixes: `AppLink::netFirst()` prefers an app on USB over WiFi, with
  no way to pick WiFi by hand. Same line: `this 1.12.12 (installed as
  v1.11.0)`: the stored tag of the last GitHub install says v1.11.0, though
  the car has had several builds since (`src/net/GhOta.cpp:340`).
- **2026-12-01 — internal heap ran down to 1.7 kB in the car (1.12.12),
  then WiFi/TLS allocations failed.** Boot 318: `[hb] heap` 59660 at 12 s,
  ~33-37 k after 400 s; `W [mem] low min=1752 big=6132` at 2182 s right after
  `[mem] alloc failed n=4 last size=323 task=wifi`; then `esp-tls-mbedtls:
  mbedtls_ssl_handshake returned -0x7280` (2241 s) and `esp-aes: Failed to
  allocate memory` (2347, 2518 s); log push to GitHub stopped arriving after
  19:50 UTC while the board ran on. Running at the same time: cap push (r1377),
  USB link with the app (`bad=9118` frames), the app's reconnect at 1856 s.
  Not analysed which one holds the memory.
- **2026-12-01 — Companion on the head unit sends no media: `mediaPosts=0`**
  (health `app`, boot 318 status-0027) while the panel shows "Take/Leave /
  OHKAYA": that came from the head unit's UART text (`HuMediaSource`, `[media]
  hu frames=90 text=7`), not from the app's listener. The app does not try:
  `[link] reqs=6` over 30 min, where `MediaSender` posts every 20 s while
  `MediaWatch.now` is set; so `now` is null — no notification access, or the
  playing app (DUDU's own player) has no MediaSession. The board cannot tell
  which: Companion does not report its media access or the sessions it sees
  to the board (`[app]` carries the tablet and app versions only).

- **2026-11-30 — Racelogic's Mégane II file against `decode_defaults.inc`:
  two rows it has and we do not, three where it disagrees.** The file
  (`../decode/Renault-Megane II (2002-2010).REF`) holds 30 records, 20 signals
  without the mph copies; its start bit counts from the frame's end (bit 63 =
  byte 0 bit 7), which puts rpm, steering, pedal, handbrake and all nine
  `0x60D` bits (acc 49, on 50, main beam 51, indicators 53 / 54, dipped 57,
  side 58, doors 59 / 60) exactly on our rows, so `SIG_KEY_ACC` / `SIG_KEY_ON`
  (`DF_HYPOTHESIS`) have a second source. Not in ours: `Brake_Position`
  `0x35D` bit 28 (byte 4 bit 4; ours takes the brake from `0x181` byte 5, and
  has byte 4 bit 6 as `SIG_ROLLING`, a hypothesis); `Ignition_-_Starter_Position`
  `0x1F9` bit 60 (byte 0 bit 4; no `0x1F9` row at all). Disagrees: wipers
  `0x35D` bits 41 / 42 / 43 (byte 2 bits 1-3: fast, trigger, once) against our
  `SIG_WIPERS` at byte 2 bits 5-7; coolant `0x551` byte 0 as raw - 50 against
  our raw - 40; `Fuel_Consumption` `0x551` byte 1 as 1 mm³ a count against
  our 80 mm³ (`DF_HYPOTHESIS`). None of the five checked against a capture.
- **2026-11-30 — the four wheel speeds are on the car's bus: `0x284` and
  `0x285`, 50 frames/s each; the docs say the ids are unknown.** Racelogic's
  Mégane II file (`../decode/Renault-Megane II (2002-2010).REF`, decoded):
  `0x284` front, `0x285` rear, 16-bit big-endian at bytes 0-1 and 2-3
  (its start bits 48 / 32 = FR / FL and RR / RL, by the same numbering that
  puts rpm at `0x181` bytes 0-1: left/right not checked against a turn),
  `0x284` bytes 4-5 = indicated speed x100. In the car's capture
  (mo-4580 session 0607): bytes 4-5 equal `0x354` (71.10 vs 71.04 km/h),
  the four fields agree on a straight (14443 / 14506 / 14387 / 14425) and
  split by side in a turn (4312 / 4800 / 4256 / 4718); byte 6 counts, byte 7
  changes each frame (a checksum?). Raw / speed there is about 203 per km/h,
  so Racelogic's factors 0.00541 / 0.00537 read 78 km/h at an indicated 71:
  the scale is not settled. Not in `decode_defaults.inc`;
  `docs/raise-protocol.md` §6 (line 403, 432) and `docs/megane-can-ids.md`
  have no ids for them. Asked for as the source of an indirect tyre-pressure
  warning (owner, 2026-11-30). SAME DAY: four factory rows (hypothesis) and
  `docs/megane-can-ids.md` have them; the tyre check is `src/vehicle/Itpms.*`.
  A colleague's code for the same car reads bytes 0-1 as the LEFT wheel and
  takes the speed from bytes 2-3 x0.01 (that is a wheel count: 145 at an
  indicated 71 in our capture).
- **2026-11-30 19:40 — v1.12.14 (605a2b3) is Latest; its rc1 asset is
  bench-verified.** `megaopen-t2can-1.12.14.bin` (sha256 8d40bc85..) by OTA
  to mo-8428 from 1.12.13: `[ota] CONFIRMED (healthy 60s)` at 72 s, rc_smoke
  63/0. On the bench (no car bus): `GET /api/tyres` state 0, `bound` true;
  `POST {"test":true}` sent `2E 25 06 C4 16 16 0A 14 FF C7` (seen in
  `/api/canbox/last`), `{"calibrate":true}` 200; `starter` exists, no value.
  The bench has no head unit and no wheels: the tablet's tyre panel and the
  check itself are still unseen. The owner's idea the same day, not started:
  a check list in the page for after an update (each signal's live value, a
  step to do in the car, ✓ / ✗ into the map's confirm).
- **2026-11-30 — the tyre check (Itpms) is written from recordings and has
  never run in the car.** Open: (a) left / right of `0x284` / `0x285` (the
  card's «Поміняти лівий і правий»; in ten long turns of sessions 0607, 0991,
  1183, 0280 the bytes 2-3 wheel is the outer one exactly when `steering` is
  positive, so the two questions are one); (b) the head unit's tyre panel
  with our `0x25` has only ever been seen with pinned values; (c) the
  threshold (0.15 %) and the pressure guess (0.15 % = a quarter) come from
  general figures, not from a tyre let down on this car; (d) no factory rule
  shows a popup for `tyre_low` (a rule `tyre_low != 0` does it by hand);
  (e) the car's saved map has no wheel rows until «Додати колеса в мапу» is
  pressed. Evidence for what is known: `test/test_itpms`, replayed on
  sessions 0607 / 1183 / 0280 (diagonal within 0.03 % as recorded).
- **2026-11-30 — Racelogic's Mégane II file against our rows, checked on the
  car's 13 capture sessions (mo-4580).** (a) Coolant `0x551` b0: ours
  (raw - 40) holds, theirs (raw - 50) does not: a cold start in session 0607
  reads raw 48 = 8 °C with 5 °C outside (theirs: -2 °C), a warm engine raw
  120-125 = 80-85 °C. (b) Fuel counter `0x551` b1: ours (80 mm³ a count)
  gives 6.3 / 8.5 / 13.9 / 16.8 / 18.4 L/100 km over five short winter drives,
  theirs (1 mm³) 0.1-0.2: the row is still flagged a hypothesis. (c) Their
  brake, `0x35D` byte 4 bit 4, is the same signal as our `0x181` brake:
  equal in 709 of 714 frames where either is set; nothing to add. (d) Their
  starter, `0x1F9` byte 0 bit 4: rises 7 times in 5 sessions, each time at
  0 rpm; we have no such signal. (e) Wipers `0x35D` byte 2: the values seen
  are 00, 20, 40, C0, E0, so only bits 5-7 (our row) ever move; their bits
  1-3 never do in these sessions (whether the wipers ran is not marked).
  Not done: an audit of every factory row against the captures (the owner
  asked for one).
- **2026-11-30 — which frames a factory tyre-pressure system (SSPP) puts on
  the bus is not known here.** The owner asked about SENDING them so the
  cluster shows pressures. `../ddt-db` has only the diagnostic side (UCH
  `2166`, the cluster's option `Présence SSPP`, write `3B110B10`); the X84
  broadcast matrix the decode rows came from (commit daa4580, "DDT2000
  v84.05") is `v84.05.json` in `../ddt-db/ecu.zip` (this entry said it was not
  in `../ddt-db`: wrong, corrected 2026-12-22), not in `../decode`, `../pyren-web/data` or the
  repo. Sending on CAN A is against the listen-only rule as it stands.
- **2026-11-30 — oil level (`0x715` byte 3, bits 2-5) over all 13 capture
  sessions of mo-4580: 1 or 2 of 15, never more; not compared with the
  cluster.** Raw byte `0x04` (level 1) in 11 sessions; `0x08` (level 2) from
  144 s of session 0927 to 1306 s of session 0991, then `0x04` again; all
  three changes with the engine stopped. One frame each of `0xC8` (0991,
  360 s) and `0xC4` (1183, 1246 s): the top two bits, the `SIG_MIL`
  hypothesis row, the level untouched. A colleague with the same formula sees
  a different value after each engine start on his car. Item 12 of
  `docs/car-test-can-signals.md` (compare with the cluster) is still open, so
  whether 1-2 of 15 is a true reading is unknown.
- **2026-11-25 — the car cannot update from GitHub (owner: "an error while
  downloading", over WiFi and through the app).** mo-4580 boots 297-298 are
  still 1.11.0 (no 1.12.x ever reached the car). Two installs of
  `megaopen-t2can-1.12.5.bin` broke at the start: `gh_broke 24693 1852768`,
  mbedTLS `read error -0x7180` / `-0x0001`. Internal heap: 64 kB at setup's
  end, 20-35 kB while driving, `[hb] min=1900` and `[win] min=2044
  big=1524` at 313 s with no job running; the install started at 37.9 kB,
  14.1 kB after TLS, min 8.0 kB. The bench does the same download from
  89 kB and never goes under 67 kB. So in the car the TLS connection costs
  ~24 kB internal where `NetBudget.h` counts ~10 kB, and something takes
  ~35 kB between setup and the drive (suspects, unmeasured: the Companion
  on BLE with "net offered", the CAN recording at 690 fps, the log push,
  RSSI -76..-84). 1.12's NetBudget would have refused at under 20 kB and
  let this one start. Way round, told to the owner: the page's «або файлом
  .bin» (plain HTTP, no TLS). OPEN: read the heap lines of the first drive
  on 1.12.x; if the car still idles at 20-35 kB, find the taker before
  touching the budget's numbers. Where: `src/net/GhOta.cpp`,
  `src/net/NetBudget.h`, `docs/design/stabilisation-1-12.md`.
- **2026-11-30 — v1.12.13-rc2 (df16fe8) verified on the bench; the car's USB
  failure is NOT reproduced there, so its fix is unproven.** The asset went in
  through the USB link itself (`/ota/upload` in 1 kB HTTP_REQ frames from the
  PC: 1836 frames in 23.5 s, the longest write 136 ms), `[ota] CONFIRMED`,
  rc_smoke 63/0, `usb_link.py cable 25`: GOOD, four release-list checks
  through the link (163 kB each): `bad 0`. But 1.12.12 passed the same before
  the change (eight checks, `bad 0`), so the bench with a PC as the host does
  not show what the car shows. What differs in the car: the host is the
  tablet's app, the board is loaded (CAN 800 fps, the capture, the panel, the
  push), and `bad` there grew before any long download (boot 308: 0 -> 2910
  between 181 and 421 s, with `fails=1`: an app request to the board that
  failed). Second suspect, in the app: `UsbLink.kt` `write` gives up after 2 s
  (`bulkTransfer` cannot say how much of the frame went out), and the board
  stops reading USB while a request waits for its web server (`reqWaiting`);
  a write cut there leaves half a frame in the stream. The board's `txWaitMax
  1940` in boot 308 is that 2 s. Not changed yet: needs the tablet.
- **2026-11-30 — the first `/ota/start` after a quiet spell is not answered, a
  third time, now through the link.** Bench, 1.12.12, up 20 min: `link FAIL:
  timeout`; four more right after: 200 in 0.0 s. Not the WiFi then (the
  request came over USB to 127.0.0.1): the web server or the route itself.
- **2026-11-30 — the USB link's lost packets: a cause found by reading, a fix
  in 1.12.13-rc2, NOT reproduced and NOT verified.** `UsbPipe::kick()` re-armed
  OUT with a zero-byte read whenever the FIFO was empty; usbd clears the
  endpoint's busy flag before it copies a finished packet into the 64 B FIFO,
  so a kick between the two armed OUT for a packet the FIFO then had no room
  for (the non-overwritable FIFO drops it). Fits the evidence: only long
  app-to-board streams fail, `bad` grows by whole frames, the JSON arrives
  with holes (`InvalidInput` 20 ms to 1 s after the head). The fix waits 3 ms
  of "unarmed, empty, no packet in between" before the re-arm. To prove it:
  `tools/usb_link.py` as the app on the bench, a long NET_DATA stream, `bad`
  before and after. TinyUSB's sources are not in the toolchain (prebuilt): the
  order "busy = 0, then xfer_cb" is upstream usbd.c as remembered, not read.
  Also open there: the app's `bulkTransfer` with a 2 s timeout cannot say how
  much of a frame went out before it gave up (`UsbLink.kt` `write`), and
  GhOta does not log why a body read through the app ended.
- **2026-11-30 — the panel menu "works badly" (the owner, the car, 1.12.9 and
  1.12.12): nothing in the log to say how.** Keys inside the menu were not
  logged. 1.12.13-rc2 logs each step (`[menu] next -> 3/9 top 2 ..`). The
  encoders gave no steps that day, so the menu was driven by the panel's keys
  (SrcNext / SrcPrev / Load). The engine's sequences pass their tests; the
  heap was near zero in those boots (boot 311: min 2088 during the menu
  session at 41-126 s).
- **2026-11-29 late — v1.12.13-rc1 (cfe7db3) is published and NOT verified on
  the bench.** The rings on 81 00 / 81 01 (the entry below). CI and the Release
  workflow are green, the asset's sha256 matches; the bench board answered
  neither on WiFi (192.168.100.110: host unreachable) nor on USB (no VID 303A
  device), so no `[ota] CONFIRMED` and no rc_smoke for this asset. Never seen
  with a head unit either (the bench has none).
- **2026-11-29 — the board loses power 4-5 min after the ignition goes off.**
  Boots 292, 303, 305, 307, 313: the last log line is 241-302 s after the
  panel's first `nobody ACKs`; the head unit's clock and the car CAN (420 fps)
  run to the last line and no `[usb]` line precedes it: the board and the head
  unit lose their supply together.
- **2026-11-29 20:13 — the car runs 1.12.12 (boot 316, 62b4251).** megaopen-logs
  `mo-4580/boot-00316`: `[ota] CONFIRMED (healthy 60s)` at 70 s;
  `[sync] mo-4580/config/car.json: 16338 bytes up, e6bcf07` at 141 s (real
  GitHub, over WiFi); the app back on USB (`mounted=1 sof=1`, `bad=0`).
- **2026-11-29 — DUDU says `81 00` at ignition-off and `81 01` at wake, and
  keeps sending its clock in between, so `ledHuSleep` never fires.** Boot 316:
  `R 81 00` at 998.572 s, then `R 9D 14 ..` at 1050, 1110, 1170, 1230 s (every
  60 s), `R 81 01` at 1247.617 s; no `[knobs] lights dark` line. The rule
  "N s of silence" (1.12.11) cannot work on this head unit; the sleep source
  must be 81 00 / 81 01. Where: `src/app/HuLink.cpp` (`quietMs`), `src/main.cpp`
  (the sleep source).
- **2026-11-29 — the internal heap hits 612 bytes at start on 1.12.12.** Boot
  316: `[mem] low min=1484 big=1012 at=7931`, `[hb] min=612`, `alloc failed
  n=11 task=wifi` in the first 10 s (WiFi joining, the trial image, the app on
  BLE/USB coming up); later lows of 19 kB with `ctx=job`. Boot 312 (1.12.9):
  min 4220. Where: `src/app/Housekeeping.*`, the start order in `src/main.cpp`.
- **2026-11-29 — the encoders: the expander answers, no step or click in 33
  min.** Boot 316 status at 33 min: `knobs_ok`, `addr 63`, `i2cErrors 0`,
  `right 0 left 0 clicks 0 lineErrors 0`, `encSteps 0`. The I2C side is alive;
  if the owner turned them, the break is between the encoders and the
  expander. Not confirmed that he turned them in this boot.
- **2026-11-29 — `[key] n=0` in every line of boot 316 while `[panelkey]` shows
  9 presses and `[hb] keys=18`.** The latency line does not count the panel's
  keys, or is reset before it prints. Where: `src/app/KeysTask.*`.
- **2026-11-29 night — the car, boots 308-312 (1.12.9): the update did not go
  through the USB link.** megaopen-logs `mo-4580/boot-00308`. (a) 290 s: the
  GitHub check through the app answered `UnknownHostException` (the tablet had
  no internet yet). (b) 1883-1943 s: a page upload ran 60 s and ended with no
  flash; WiFi was off ("the app is on USB"), so the page came through the app;
  `[sup] late task=net_svc`, back after 23 s; the link's `txWaitMax` 2 -> 1940.
  (c) 2046 s: `[ota] github: through the app (usb, api.github.com)` then
  `gh_json: InvalidInput`. The link's `bad` counter steps with each of these
  (0 -> 2910 by 421 s, 12610 by 1922 s, 13580 by 2102 s) while the small log
  pushes pass: a large reply through the USB link arrives damaged. Not
  reproduced on the bench. Where: `src/link/LinkSession.cpp` (`_parser.bad()`),
  `src/net/GhOta.cpp` (`runCheck`), the app's net relay.
- **2026-11-29 night — the board sees no USB host since 19:14.** Boot 308,
  2164 s: `[usb] host: bus reset or unplugged`, `no SOF`; boots 309-312:
  `[usbbus] mounted=0 sof=0 addr=0 busUps=0`, the app comes over BLE
  (Companion 1.12.12 from boot 309). No SOF is below the app: the port or the
  cable. Asked of the owner: was it unplugged.
- **2026-11-29 night — the internal heap runs out with the app on BLE and WiFi
  on.** Boot 311: `[hb] min=2088`, `[mem] alloc failed n=13 task=wifi`; boot
  312: `[mem] low min=4220 ctx=ble1`, `[push] held: heap free=14480 big=0 need=20480`.
  With the app on USB the WiFi is switched off and the heap stays at 60 kB.
- **2026-11-29 night — the owner: the gear shown is wrong** (3 -> 4 not shown;
  a shift to 1st shown as 6). His own rule `gear` fired 53 times in boot 308;
  the 10 s `[drive]` lines show no gear above 3 and no ratio above 300, so the
  log does not hold the moment. Suspect, unproven: rolling with the clutch up
  and the engine at idle before 1st goes in (30 km/h / 750 rpm = ratio 400,
  inside 6th's band 431) with `neutral` not set. The captures of the drive are
  in `mo-4580/cap`. Where: `src/vehicle/Derived.cpp` (`gear`, `gearFor`).
- **2026-11-29 night — the owner confirms: DUDU's «78 %» next to the tank is
  the coolant temperature; «135» is still not identified.**
- **2026-11-29 evening — `/ota/start` got no answer a second time.** OTA of
  v1.12.12-rc1's asset to the bench: the first `/ota/start` (curl, 15 s)
  returned nothing, and so did the `GET /api/status` 90 s later; the board
  had not rebooted (uptime 617 s) and the smoke run right after passed 62/0
  (63 normally: one check did not answer either). The retry minutes later
  took, CONFIRMED, smoke 63/0. Same shape as 2026-11-26: the board had sat
  about 8 minutes with no HTTP request before it. So the first request after
  a quiet spell can go unanswered; Companion's three tries cover the app, the
  page's own update does not retry. Not looked into. Where:
  `src/net/WebUi.cpp` (httpd), WiFi power save is the first thing to check.
- **2026-11-29 evening — the bench came back; 1.12.11-rc1's asset OTA
  CONFIRMED, rc_smoke 63/0; the sync ran on the bench against a stand-in for
  the contents API** (a test build with `-D CFGSYNC_BASE`, plain HTTP, the
  script kept nowhere in the repo): first upload (404 then PUT, the board's
  sha equal to git's), upload a minute after a rules save, an edit on the
  other side seen as newer and taken by the button, both sides changed =
  conflict with nothing written until «Залити», a copy with a bad rule and
  one that is not JSON refused with the board's file kept, «брати
  автоматично» taking the copy 51 s after a reboot. NOT covered: real GitHub
  (TLS, its real answers), the path through the app on the link
  (`AppLink::netOpen`), a head unit's frames for the `[hu] R` lines and the
  rings (the bench has no head unit). The bench is left with a dummy token,
  log push off and the sync off. The entry below was written before this.
- **2026-11-29 — 1.12.12 (master, NOT tagged): the config sync is written and
  has never talked to GitHub.** Host-tested: the blob sha against git's own,
  who-is-newer. In the simulator: the card. Not run: the GET, the PUT, a copy
  coming down through `WebUi::carFromText` on the network worker. The bench
  board was not on the network or on USB on 2026-11-29 (no VID 303A device on
  the PC at all), and it has no token. A bench build can point the sync at a
  stand-in for the API (`-D CFGSYNC_BASE`, `src/net/CfgSync.cpp`); do that
  before a tag. Known limits: a part missing from GitHub's copy (no `decode`)
  leaves the board's part alone instead of going back to the factory's, as the
  settings file's import does, and the board then uploads its own; rows naming
  a signal this firmware does not know are dropped on the way in, so the
  normalised upload loses them on GitHub too; the page's "newer" is by sha
  against the last agreed one, a board that never synced and differs from
  GitHub shows a conflict. `v1.12.11-rc1` is published and NOT OTA-verified
  for the same reason (no bench).
- **2026-11-29 — 1.12.11: (2) and (3) of the entry below are in, (1) is not.**
  The rings: setting `ledHuSleep` (seconds of head-unit silence, default 90),
  not `0x81 00`: nobody has seen DUDU send it. Inbound frames are now logged
  at INF (`[hu] R ..`), so the first ignition-off in the car on 1.12.11 says
  what the unit sends; if `0x81 00` is there, the rings could go dark at once.
  Not tested with a head unit: the bench has none (the setting only acts
  after a first frame). «Restart» is the menu's last row, so one step back
  from «< Exit» lands on it: a wrong click reboots (5 s), as «Power off»
  there darkened the panel before. `g_cfg.s().ledHuSleepS` is read on the
  knob task without the settings lock (one uint16). Where:
  `src/app/HuLink.cpp` (`huSayFrame`, `quietMs`), `src/knobs/KnobService.cpp`,
  `src/main.cpp`, `src/ui/MenuEngine.cpp`.
- **2026-11-29 — the owner's asks at the end of the session, none started.**
  (1) Config sync through GitHub, decided: the car file goes up after every
  change; coming down is a button «Взяти з GitHub» plus a switch «брати
  автоматично», which checks at start. Compare by the file's blob sha the
  board last saw, not by date (the board has no clock of its own); changed
  on both sides = show a conflict, overwrite nothing. The file is
  `/cfg/car.json` (`src/cfg/CarFile.h`, no secrets in it); the PUT exists
  in `src/net/LogPush.cpp`, a GET of a repository file does not. (2) A
  restart item in the menu (the panel menu, `src/app/PanelMenu.*`, has
  none; he did not say which menu, the panel's is the likely one). (3) The
  encoder rings stay lit long after the head unit goes off. The spec has
  `0x81 [00]` "end of communication" from the head unit
  (`docs/raise-protocol.md` §3); whether DUDU sends it when it sleeps is
  not recorded anywhere: inbound frames are not logged at INF, so nothing
  of it is in megaopen-logs. What the logs do show: `[hu] clock from head
  unit` once a minute while it is up, so "no frame from the head unit for
  ~90 s" is a usable sleep sign whatever `0x81` does. To do first: log
  each inbound `0x81` at INF and look at one ignition-off in the car.
- **2026-11-26 night — the car on 1.12.9: three open things from the
  owner's photos.** (1) No log has reached megaopen-logs since 19:47 (the
  last 1.11.0 boot); the owner updated at about 19:58, the page works, he
  was on WiFi and on USB since. Not known why: nothing to read. First look:
  the log push's state and error on the car (`GET /api/cloud` now, `conn`). (2) DUDU's status bar
  shows «67%» beside the range where `fuel_pct` is 51.7 % (31 L, the
  cluster's needle at a half), and it grows while driving: 67, 70, 75, 76;
  on 2026-11-22 it stood at 95 after a drive. So it is not the tank. The
  engine temperature fits (not checked against `eng_temp` yet); the
  owner's guess is the average speed. If it is the temperature, this DUDU
  build reads `0x7D 04`/`0x7D 09` differently from 260929
  (`docs/hu-decoder.md`). (3) The range on the tablet, 119-134 km, is
  `range_calc = fuel_level * 100 / cons_avg` with `cons_avg` since boot:
  26 L/100 km after idling, where the cluster says 300 km. Offered: keep a
  long average across boots. From 1.12.10 the pushed status has every value
  and what each field is sent (`car`), so (2) can be read from home once
  (1) works.
- **2026-11-26 — a failed build was pushed to master (78dd2aa).** The
  check command joined its steps with `;`, so the commit and push ran
  after `pio run` had failed: "1.12.10" made `MEGAOPEN_VERSION_WIRE` 17
  characters. CI caught it, no tag was put on it; fixed in 5754d74 (the
  wire string has no pad when the version fills the field). From 1.12.100
  or 1.100.0 the string will not fit at all: the field is 16 bytes.
- **2026-11-26 evening — the car, boots 299-301 (still 1.11.0), owner:
  "glitchy, cannot get on the WiFi, cannot update".** Three things in the
  pushed logs. (1) Boots 299 and 300 never joined: `STA disconnected
  reason=201` (no such AP) on every try for "MegaYozh" and "Yozhik", the
  board stayed on its own AP; boot 301 joined "MegaYozh" in 10 s. The
  phone's hotspot was not on the air for the board (off, asleep, or 5 GHz
  only); not a board fault as far as the log shows. (2) Boot 301: the app
  came up on USB for the first time in the car (`usb: the app said HELLO`,
  `mounted:true`), but the board hears it for an instant only: `app via
  usb` for exactly `ALIVE_MS` (3 s), then `via ble` or `none`, then usb
  again 2 s later, 42 switches in two boots; status: usb rx 28 frames, tx
  168. The app pings once a second, so its frames stop reaching the board
  right after each open. Each USB open makes the app stop BLE (one link at
  a time) and makes the board switch WiFi off (`off: the app is on USB`),
  so all three ways in flap together. (3) The board's own GitHub update,
  through the app on USB, broke at 341293 of 1855120 when the link went
  (`gh_broke`); heap was fine (58-62 kB with WiFi off). No `[ota] page
  upload` line: the app's new «Оновити плату» was not used, or the app is
  still the old one. OPEN: why the app's frames stop on USB in the car
  (`docs/design/usb-link.md`, the 2026-10-28 car USB findings); whether
  the board should drop WiFi for a USB link that is not alive for longer
  than a HELLO. Told the owner: set the app to Bluetooth or WiFi only, or
  pull the USB cable, then update over WiFi.
- **2026-11-26 — bench, 1.12.7 → 1.12.8-rc1: the first local OTA failed, the
  heap is lower than the figure the car was compared with.** `/ota/start`
  answered with an empty body and the upload with «Failed to write chunked
  data to free space»; the same two requests a minute later went through
  (CONFIRMED, smoke 63/0). Before it `/api/status` gave heap 40 kB; on 1.12.8
  two minutes after boot `board_heap` 48 kB, `board_heap_min` 27 kB, where
  the 2026-11-25 entry says the bench idles at 89 kB. Not looked into: what
  ran at the time (a smoke run and a GitHub check had just been there), and
  whether the 89 kB still holds. The new signals make it readable on
  «Мапа › Сигнали» › «Плата».
  **Looked into the same day (the owner asked):** the board's log of that
  boot (34, `/api/logs/file?n=1`) has no line for the failed attempt:
  neither `[ota] page upload` (written by `/ota/start`'s hook before
  `Update.begin`) nor `[web] refused`. So the first `/ota/start` never
  reached a handler; curl (`-s -m 10`, its exit code unread) printed
  nothing, and the upload then failed only because no update had been
  begun. The board had had no request for 42 minutes (heap 41 kB, loop gaps
  under 20 ms, RSSI -60..-66, WiFi sleep on for BLE coexistence). Not
  reproduced: 9 requests after it, 6 of them with the PC's ARP entry
  cleared, connected in 30-70 ms. Cause below HTTP, unknown; the suspect
  is the first packet to a sleeping radio after a long quiet. Done about
  it: Companion asks `/ota/start` up to three times. Left: the release
  check's own command should read the HTTP code of `/ota/start` before it
  uploads (it is typed by hand from CLAUDE.md).
- **2026-11-26 — the bench heap, corrected: 41 kB idle on 1.12.7, 82 kB at
  the end of setup.** Boot 34's `[hb]` gives heap 41012, min 18456 with
  nothing running, the GitHub check at 80 s took it to 34 kB and `[mem]
  low min=18596` followed; `[mem] ble.begin` alone costs 84 kB. The "bench
  idles at 89 kB" in the 2026-11-25 entry was a figure from an earlier
  build or a moment right after boot, not checked then. The same board in
  the car (identical hardware) at 20-35 kB is therefore not far from the
  bench: the gap to explain is ~10-20 kB, not ~55 kB.
- **2026-11-26 — DUDU's status bar, the owner's photo (2026-11-22 17:32, car
  standing).** He switched every icon on and asks where each number comes
  from. Ours for sure: «134 km ▬ 95%» (range `0x21`, per cent `0x7D 04`
  D4-D5), the lights icon beside it, «☼ 1.0°C» (outside, `0x28` D5), the
  speed tile. The unit's own: 13.5 V (`0x7D 0B` is not decoded, we send no
  voltage), the weather, 4G, GPS, the «Waiting for Data» trip tiles. Silent
  and unmapped: «-°C» (first in the row), «-%» with a thermometer, «-%»
  with a pump, «-°C» (last). Which syu code each one reads is not known:
  `docs/hu-decoder.md` covers `com.syu.ms`, the launcher's dex is packed
  (Legu). Open: the coolant goes out as `0x7D 09` and was seen on the
  tablet as "oil temp" on 2026-10-25, yet no temperature shows here: engine
  off, the field switched off, or another widget; not checked.
- **2026-11-26 — Companion updates the board (1.12.7), untested on a device.**
  The owner's ask after the entry above: the app downloads the image and
  uploads it (`update/BoardFlash.kt`, `/ota/start` + `/ota/upload`). No
  Android device or JDK on the dev PC: CI compiles it and runs the unit
  tests (asset choice, the multipart body); the download, the choice of the
  WiFi address over the link and the upload itself were never run. An rc and
  its final carry one version and the board does not tell its tag over the
  API, so the app offers the image whenever a release has one and shows both
  versions instead of deciding "newer".
- **2026-11-25 — the rules editor (owner: "a mess").** Three things under
  it, all FIXED in 1.12.6: every rule was drawn as a whole card at once; the
  «when» field took `input.in.code` (the hex-code field: 62 px wide, upper
  case), so a formula showed as five capital letters; typing in it threw
  (`checkFormula` looked for the field's `td`, a rule card has none), so the
  live check never showed for a rule. Now: one row per rule («when → do»),
  one open at a time, the switch saves at once. Where: `web/js/72-map.js`,
  `web/app.css`.
- **2026-11-25 — an event rule's popup, 1.12.6.** The pending popup was
  shown only if the rule "still holds" once the glass is free; an event is
  true for one evaluation, so `changed(gear) and speed > 5` lost its popup
  as soon as the speed moved while the menu was up. FIXED: an event's popup
  is owed for 4 s (`EVENT_POPUP_TTL_MS`), then dropped as old news; an
  event's pause may be 1 s (`RuleRow::pauseMin`), a state's stays 5 s.
  Bench cannot show it (no car bus): `test_an_event_rule_may_pause_one_second`
  covers the pause, the 4 s window is untested.
- **2026-11-25 — gears on the car (owner: "gear 0 all the time", the popup
  comes once, the tablet shows no window).** From mo-4580 boot 294 (1.11.0,
  90 `[drive]` samples): every "gear 0, clutch up, moving" sample has ratio
  90..94 = 1st, the table said 80 (band ±12 %). FIXED: default 91; the car's
  NVS still holds 80 (Config saves every key), the owner sets it once. The
  rule engine fired an event rule only on false -> true, so `changed(gear)`
  on two shifts in a row fired once (`test_a_pulse_rule_fires_on_every_pulse`
  failed before the fix): FIXED, `Expr::Program::pulsed()`. The gear went
  through 0 on every clutch press: now kept through a shift (`Derived::gear`).
  OPEN: the car's own rule `gear` is not in the pushed logs (only its name,
  14 fires in 100 min), its text must be read from `/api/rules`; a 5 s
  minimum pause (`RuleRow::PAUSE_MIN_S`) still swallows two shifts within
  5 s; the Companion shows an alert as an Android notification only
  (`Reminders.show`, needs «Сповіщення» on and the permission), there is no
  window over other apps, and no record of what was agreed; the owner calls
  the rules editor a mess (no specifics yet).
- **2026-11-24 — the heap corruption of boot 190 came back once (bench, boot
  20, 1.12.0 + the main.cpp split, 1dc0ad3).** `multi_heap_free` assert in
  `esp_http_client_cleanup` ← `GhOta` `done()` ← `runCheck()` on netjob, the
  check over WiFi, during the first `rc_smoke` run ~70 s after an OTA (right
  after CONFIRMED). The same signature as boot 190. Not again in: a second
  smoke run, a smoke run with six checks forced in parallel (1.12.1, 67009b1;
  `[mem] low min=15188 … ctx=job` there), three checks through the USB
  gateway. Coredump on the bench: `/crash/00019.cdmp`. Whether the split
  changed the odds is unknown; the trap is still the HEAP_SENTINEL build.
- **2026-11-24 — the release check through the app fails: the body's buffer
  holds one byte less than the app's credit.** Car mo-4580, boot 294 (1.11.0),
  five checks, each `[ota] github: through the app (usb, api.github.com)` then
  `gh_json: IncompleteInput` ~220 ms later. `Session::netOpen` allocates
  `NET_WINDOW + 1` bytes but creates the buffer with
  `xStreamBufferCreateStatic(NET_WINDOW, …)`; a static stream buffer stores
  size − 1, so 16383. The app sends a full 16384 before the first ack
  (`LinkSession.kt` `room()`), the last byte does not fit, `netFail("window")`,
  the reader sees the end mid-JSON. `releases/latest` is 19.7 kB since the
  APK asset (1.11.0); a smaller reply fitted. **The cause is not proven:** on
  the bench (1.12.0) `tools/usb_link.py gateway check` with the old 16384
  passed (16.9 kB reply; the PC sends 1 kB pieces and the reader kept up), and
  1.12 rewrote the link's send path since the car's 1.11.0, so the car's
  failure may be something 1.12 already removed. Done in 1.12.1 (1dc0ad3):
  `NET_WINDOW + 1` in the create (same in `BlePipe` `RX_BUF`), 16383 in the app
  and `tools/usb_link.py`. Open until the car on 1.12.1 with the new app
  shows a check through USB that ends in `latest v…`. `src/link/LinkSession.cpp`, `src/link/BlePipe.cpp`,
  `android/…/link/Frames.kt`.
- **2026-11-24 — review of 1.12.0 (read only, nothing measured).** No crash
  race, leak or overrun found; the ownership rules hold. FIXED the same day
  (ef565c7 and the WebUi split after it; host tests for the silent bus, the
  row without `byte`, the saved rules, the popup cut; bench CONFIRMED +
  rc_smoke): the stale car values (a bus silent for 5 s zeroes speed and rpm
  and drops the rest), `netOpen`, the NVS writes (net_svc stores), the
  `/api/map` row, the hand-set rate, `_mdns`, the saved rules, the log-push
  rewind, `mapToFile`'s Strings, `hex[24]`, the popup cut, `K_CLOSE`; the OTA
  verdict now also wants the web server to take a connection (it still does
  not know whether a route works, and key-off in the first 60 s still
  reverts). Then (bfabfd1): the ANCS callback only copies, ble_svc logs and
  folds the rows; the car task sleeps a tick after 16 full drains; a gesture
  carries its rule set's `gen`; a rolled-back update is a warning once; the
  simple 200 replies are streamed. STILL OPEN: BleHub's and HidRole's own
  lines on the NimBLE host task (one per connect or subscribe, with
  addresses: left as they are), `String` replies with another status code or
  a few dozen bytes, `cfg/` including every module, WebUi's ~25 `attach*`.
  What it found:
  - *Stale car values go to the head unit for ever.* `State::has()` is "ever
    decoded" and never expires; the emitter asks it through `FieldView`. CAN A
    silent (key off, a connector, an autobaud search) leaves speed, rpm and
    doors frozen, and the rules keep running on them. The panel menu and the
    car screen do apply `STALE_MS`. `src/vehicle/VehicleState.h`,
    `src/proto/canbox/FieldView.h`, `Rav4Emitter.cpp`.
  - *`netOpen` can wait for ever.* The link dropping between its
    `netAvailable()` check and `_netSt = Send` is seen by `down()` as Idle;
    the wait loop times out only in `Head`. netjob then never returns: no log
    push, no update check, over WiFi too, until a reboot.
    `src/link/LinkSession.cpp`.
  - *NVS writes on the car task.* `odoKeep()` and `svcKeep()` run from
    `frame()` (about once a minute at speed): the cache is off on both cores
    for the write, and the slack is the chip's 32-frame FIFO, not the 256 ring
    (the comment in `Mcp2518Source.cpp` says 170 ms). Against "nothing blocks on
    flash in a hot path". `can2Detected` shows the way: publish, net_svc
    stores. `src/app/CarTask.cpp`.
  - *One bad `/api/map` row switches all decoding off.* `intOf()` returns its
    default (−1 for `byte`) without the range check, the row is stored as
    byte 255, `CanDecode::load` refuses the whole table, and the next boot
    discards the saved file. The page always sends `byte`; a script or the
    app need not. `src/vehicle/DecodeTable.cpp`.
  - *Diag can go Normal on a hand-set bitrate no frame confirmed.*
    `Mcp2518Source` takes a manual rate as locked, `CarDiag` reads "bus alive"
    from a frame time that survives the rate change: error frames on the car
    bus until the TEC check. Gate on frames at the current rate.
    `src/bus/Mcp2518Source.cpp`, `src/app/CarDiag.cpp`.
  - *The OTA verdict asks "is it running", not "can the next OTA arrive".* An
    image with a dead httpd confirms after 60 s; key-off inside the first 60 s
    after an OTA returns the old image without a word.
    `src/app/Housekeeping.cpp`, `OtaVerdict.cpp`.
  - *`LOGI` and `queueRows` on the NimBLE host stack* (the ANCS callback,
    `BlePipe::onSubscribe`): 320 B + ~416 B of locals on a stack we do not
    size, the `arduino_usb_eve` class. Unmeasured: read `[stk] nimble_host`
    under an ANCS burst. `src/ble/BleService.cpp`, `src/app/UiTask.cpp`.
  - *`WifiManager::_mdns` is a `String` the ui task reads* (`addressText`)
    while net_svc reassigns it; `curSsid()` has the `_snapMux` copy, this
    getter does not. `src/net/WifiManager.h`, `src/app/NetHooks.cpp`.
  - *Saving any rule re-fires every level rule that holds*, pause ignored
    (`apply()` resets `seen`/`fires` for all rows), key and frame actions
    included. `src/vehicle/Rules.cpp`.
  - *The log push's settings POST rewinds the CAN push* to what NVS holds (`load()` on
    httpd over the job's RAM progress). `src/net/LogPush.cpp`.
  - *Whole replies as `String` on httpd*, worst `mapToFile` for `/api/config`
    (four parts, tens of kB each, beside a streaming `Writer`).
    `src/net/WebUiMap.cpp`, `WebUi.cpp`.
  - Small: `/api/can/ids` serialises an unset `hex[24]` for a DLC-0 frame
    (`WebUi.cpp`); popup text cut mid-codepoint at 47 bytes (`Rules.cpp`); a
    dropped `K_CLOSE` leaves the menu drawn up to 45 s (`PanelMenu.cpp`); the
    car task has no pacer when `more` (`CarTask.cpp`); gestures and rules are
    staged apart and joined by a row index (`WebUiRules.cpp`); `cfg/` includes
    every module it stores (the registry knows the modules, not the reverse).
- **2026-11-08 — WifiManager's boot scan probably always "fails".**
  `WifiManager::start()` scans with `WiFi.scanNetworks(true, false, false, 120)`
  when two networks are saved. arduino-esp32 2.0.17 (`WiFiScan.cpp:63`) sets
  the async timeout to `max_ms_per_chan * 20` = 2.4 s, and `scanComplete()`
  returns -2 once it passes; a 13-channel scan takes longer. Seen on the bench
  with the same call in Improv: `scan ended with -2 after 2419 ms`. Then
  `pickFromScan(0)` sees neither network and always picks home first, so the
  "second network when home is absent" choice at boot never happens (the AP
  retry still alternates). Fix: 300 ms a channel (6 s), as ImprovSerial does.
- **2026-11-07 — the USB serial is write-only: no command input.** The web
  installer (`installer/`, ESP Web Tools) has «Logs & Console» with an input
  line; our CDC port shows the log (`src/main.cpp:196`) but nothing in `src/`
  reads `Serial`. Owner's ask: a small command handler on the CDC — the API's
  verbs (`status`, `health`, `logLevel DBG`, `reboot`, `dl` = reboot into
  download mode), one line in, one line out.
- **2026-11-07 — the web installer cannot put a running board into download
  mode.** t2can's USB is TinyUSB (`ARDUINO_USB_MODE=0`, `platformio.ini:135`),
  so the port the browser opens is the app's (PID 80C3); esptool-js's DTR/RTS
  reset makes it re-enumerate as the ROM's USB-JTAG (PID 1001) and the
  install fails «Failed to initialize». BOOT+RST works, but the T-2CAN's two
  buttons carry no labels (owner fumbled it 4 times on the bench). The
  Arduino core already reboots into download on a 1200-baud open of the CDC
  (`USBCDC.cpp` `_onLineCoding`). Options: a «у режим прошивки» button on the
  installer page (open at 1200, close, then Install on the new port), the
  `dl` command above, or one on «Плата». The installer page now has the
  1200-baud button. Left over: after such an install ESP Web Tools' reset
  boots into download mode again — the 1200-baud reboot sets
  RTC_CNTL_FORCE_DOWNLOAD_BOOT (`usb_persist_restart`), esptool clears it in
  its S3 `hard_reset` (arduino-esp32 #6762) and esptool-js 0.6 (inside ESP Web
  Tools 10.4.0) does not: no `RTC_CNTL_OPTION1` in its S3 target. Only a
  power cycle clears it, so the page says «replug». Fix upstream (esptool-js)
  or flash with esptool-js directly from the page and clear the register.

- **2026-11-07 — an OTA upload over the USB link left the USB addressed, never configured.**
  Bench mo-8428 on 1.9.0 (de349c5), WiFi down (AP only). Over the link from a
  PC (tools/usb_link.py's Link): `GET /ota/start?mode=fr&hash=…` answered
  only after >10 s (the client had given up: `91 timeout` on the channel, the
  late `OK` then arrived as the next request's reply); a second try's
  multipart `POST /ota/upload` (1.8 MB) stopped with the host's USB write
  timing out (2 s, then 30 s); from then on no HELLO was read for 14 h.
  Read over its AP on 2026-11-08: the board was fine (uptime 14 h, heap
  49 kB) and **usblink was alive** (its age a few ms in every `[task]`
  line). `/api/status` `usb`: `mounted:false addressed:true sof:true
  unmounts:2 cut:1 dropped:1 txWaitMax:3001`. So the host reset the bus
  mid-transfer, addressed the device again and never configured it. Windows
  kept listing it OK; COM7 would not open ("a device attached to the system
  is not functioning"); DTR/RTS, a 1200-baud touch and a libusb reset did
  nothing; `pnputil /restart-device` needs admin. `POST /api/reboot` over the
  AP fixed it (mounted again at boot). Also: the next `/ota/upload` over WiFi
  failed "Failed to write chunked data to free space" until that reboot, the
  aborted session's Update still open (`GhOta.cpp:656`). Two items: a
  board-side way out of "addressed, never configured" (re-attach the USB
  after N s of it), and closing an Update no upload follows.
  `src/link/UsbPipe.cpp` (watch), ElegantOTA / `src/net/WebUi.cpp` (gateOta).
- **2026-11-07 — the head unit's hotspot drops to 5 GHz, the board loses it.**
  Owner: the tablet switches its hotspot to 5 GHz by default, and then the app
  does not connect (the S3 is 2.4 GHz only). Nothing on the board says so: the
  station just never joins. The BLE link (feat/ble-link) carries the app and the
  board's internet meanwhile; the board could still name the cause (its scan
  sees no `megayozh` on 2.4 GHz while the app says the head unit has a hotspot).
  `src/net/WifiManager.*`.
- **2026-11-07 — "NO HU TEXT" on the panel reads as "no head unit".** Owner: the
  panel lies, it is not clear whether the head unit is connected, yet it shows
  NO HU TEXT. `HuMediaSource::statusText()` says `HU: NO TEXT YET` when frames
  do arrive (the UART link is fine) but DUDU's own player never sent a title:
  the words mix "link" and "content". Candidates: say the link and the content
  apart (e.g. `HU OK, NO TRACK`), or show the app's media (feat/ble-link) and
  keep the HU status for the health page. `src/media/HuMediaSource.cpp:156`,
  `src/app/UiTask.cpp` (the `!linkUp` branch).
- **2026-11-07 — when the app retries is not visible.** Owner: "не зрозуміло
  коли реконект". The Companion's connection loop retried USB, then WiFi, with
  no word on the screen of what it tried or when it tries next; the BLE work
  adds a "next try in N s" line (android/, feat/ble-link). The board side has
  no such line either: `/api/health` chain `app` now says the link
  (`app_usb`/`app_ble`/`app_none`).
- **2026-11-04 — the bench fell off WiFi and cannot rejoin.** This was not a
  hang. mo-8428 (boot 204, 1.9.0 de349c5) pushed its last part at 2026-11-03
  23:34 UTC (up 67 min, `rssi=-85`). It then ran 17 h 36 min with every task
  alive (flash log read over `tools/usb_link.py` after a power cycle). It was
  on its own AP. "Yozhik" answered every join with `reason=2` (AUTH_EXPIRE:
  the AP did not answer the open-system auth frame, before any key, so this
  is not a bad password, which would be 15). Then `did not join; AP`, retried
  every minute. Boots 205 and 206 behave the same. 206 ran with BLE off
  (heap 110 kB), so it is not BT coexistence and not memory. The board sees
  "Yozhik" at -75 dBm right next to the router, and the PC does not see it on
  2.4 GHz at all: the router's 2.4 GHz side is the suspect. `netjob age=58801
  s` is not a stuck job. The push only posts while STA is connected
  (`NetHooks.cpp` LogPush::tick), so with WiFi gone nothing ran. The minutes
  around the loss are lost: the flash log keeps 8 x 256 kB, and boot 204's
  first 11 h rotated out. Lesson: the bench is read over USB and over WiFi
  before anything is said about it.
- **2026-11-04 — the heartbeat hook applies settings.** net_svc's 10 s beat
  (`hkBeat`, now `src/app/NetHooks.cpp`) also pushes the reminder speeds and
  gear ratios into the car task every pass and saves a newly detected CAN A
  rate to NVS. Settings work in a log hook: a setting applies up to 10 s late
  and only while net_svc beats. Seen moving it in the main.cpp split.
- **2026-11-04 — `[stk]` repeats `[task]`.** Its own comment says it is a
  subset of `[task]`, "kept until Step 6 retires it" so old and new logs
  compare. `src/app/NetHooks.cpp` hkBeat.
- **2026-11-04 — comments point at main.cpp code that is gone.**
  `Settings.h:104` "the BUS_OFF circuit breaker in main.cpp",
  `MediaPane.h:23` "the double buffer in main.cpp", `MediaScreen.h:56`
  "main.cpp's repaint gate": none is in main.cpp (before or after the split);
  the render policy is `UiTask` since Step 4.
- **2026-11-04 — a check_rules rule could never fire (fixed in the split).**
  "the emitter is the hu task's" matched `g_emitter.x` on a pointer, so no
  call through it was ever caught. The rule moved with the glue and now
  matches `->`; it finds nothing today.
- **2026-11-03 — older blob layouts are still read.** Not NVS keys but the
  layout versions inside a blob: `Knobs::Config::fromBlob` reads v3/v4
  (`BLOB_SIZE_V3`, the retired potentiometer fields stay in the layout),
  `Rav4Emitter::Tuning::fromBlob` reads v1 and clears a saved "MegaOpen X.Y.Z"
  (builds up to 1.7.0). Dropping a reader resets that board's knob or
  head-unit tuning settings if its blob is the old layout; whether the car's
  is, is unknown. Also legacy JSON: `bluetooth.cpp` top-level AMS keys and
  BleHub's "legacy" mode names. `src/knobs/KnobConfig.*`,
  `src/proto/canbox/Rav4Emitter.cpp`, `src/bluetooth.cpp`.
- **2026-11-03 — the notification popup's default disagreed with itself.**
  `Settings.h` says `ancsPopup` is off by default (a popup covers
  now-playing), but the schema step v2 turned it on for every fresh board.
  Since the migrations moved (`cfg/Migrations.h`) a fresh board takes the
  documented default, off. Existing boards keep their stored value.
- **2026-11-03 — the radio code's key sequence is unverified.** RollUp per
  digit, Load to the next, Load held to confirm comes from one line of
  MeganeCAN's notes; whether the radio accepts `pressKey(…, Wire)` from a
  passive board beside the real panel is unknown. `src/display/RadioCode.*`;
  check in the car: the extension role, a code, battery off, read `[code]`.
- **2026-11-03 — what the extension role draws over the radio is not
  decided.** In the extension role the ui task renders as always, so our
  screens fight the radio's (the CODE prompt, volume popups). Which screens
  should yield is open. `src/app/UiTask.cpp`, `app/StockRadio`.
- **2026-11-03 — `dispType` "updatelist_menu" is no longer converted.** The
  schema step for it was dropped with the old migrate(): a board that still
  stores it reads as Carminat (the registry's first row). Both known boards
  store `carminat`.
- **2026-12-12 — P03: BoardFlash tells no phase.** `flash` is one call
  (start, upload, wait); UpdateRunner learns the send / write / reboot /
  confirm steps by wrapping the Board and watching its requests
  (`UpdateRunner.Watched`). An `onPhase` callback in BoardFlash would be the
  plain way. `update/BoardFlash.kt`, `update/UpdateRunner.kt`.
- **P04: 2026-12-12 — `ChoiceRow` in `ui/Rows.kt` cannot go without a
  label.** A row of chips with no title (the repeat chips under each phrase)
  draws an empty Text line, so AlertsVoicePage has its own FlowRow of chips.
- **P02: 2026-12-12 — the shell's stage contract and FilamentCarView disagree
  on "stop drawing".** `AppShell` composes `stage` only while the slot is not
  None, but `FilamentCarView` destroys its engine on every detach
  (`carview/FilamentCarView.kt` `onDetachedFromWindow` → `stopScene`), so a car
  drawn inside `stage` would rebuild on every pass through a None page
  (Settings list → car look). MainActivity works around it: the view lives
  under the shell (`StageLayer`), follows the stage box, and is moved off
  screen and paused on None. A `paused`-only contract (stage always composed,
  told its slot) would let the view live inside the shell.
- **P02: 2026-12-12 — `LinkSessionTest.aSilentBoardEndsTheSession` failed once
  under load** (several Gradle builds at once): `expected:<[no answer from the
  board]> but was:<[]>` at `LinkSessionTest.kt:159`; it is timing-bound
  (`Frames.Times`). `android/app/src/test/.../link/LinkSessionTest.kt`.
  2026-12-13 (orchestrator): failed again on an idle machine (feat/companion-v2
  ca37634). Cause: a race in the test, not load. `LinkSession.close` sets
  `done` first (`LinkSession.kt:160`) and calls `ended(why)` last (:167); the
  test waits on `s.closed` and then reads `why`, which can still be empty. Fix
  in the test: wait until `why` is set (or `closed` and `why` both).
  FIXED 2026-12-13 (owner's OK): the test waits for the why, then checks closed.
- **G0: 2026-12-13 — the app has no way to drop a DataStore key.** The only
  migration is `CarLook.migration` (SharedPreferences "car_view" → DataStore,
  2026-12-11; `settings/Settings.kt` `produceMigrations`). Graphics G0 removed
  `car_quality` unmigrated (owner: no compatibility layers), so the old value
  stays on every head unit's disk, read by nothing; so will every key dropped
  later. Harmless today; a `DataMigration` that removes a list of dead keys
  would be the app's counterpart of the firmware's `src/cfg/Migrations.*`.
- **G0: 2026-12-13 — `CarStage.kt:28` still says "colour and quality live".**
  The look no longer carries the graphics (G0: `LookApplier.Part.Gfx`, params
  per surface); left for G3, which rewrites `CarStage*.kt`, to avoid a merge
  conflict. `android/app/.../car/stage/CarStage.kt`.
  (Fixed by G3, 4fab0ec.)
- **G4: 2026-12-13 — the `dest` deep link to a settings page opened the
  Overview at 1280×720 landscape** on emulator-5574 (it worked at 1280×800).
  Seen by G4 while taking shots; not reproduced or traced. Shell: `ui/shell/AppShell.kt`
  links / `MainActivity` `--es dest`.
- **G1: 2026-12-13 — the car stays blank on a cold start of CarActivity on
  the emulator, on G0's APK as well.** `am force-stop` + `am start -n
  …car.CarActivity` on emulator-5574: the engine, env and shadow lines are
  logged, but no frame reaches the screen (no backdrop, only the overlays);
  a recreation of the activity (a config change) draws it. G0's APK
  (`out/gfx-g0`) cold-started 3 times: blank 3 times. Not seen on a device
  yet; the skip/`SETTLE_FRAMES` comments in `carview/FilamentCarView.kt` are
  about the same family. Worth a look on the DUDU before G7.
- **G1: 2026-12-13 — an APK went onto the shared emulator while another
  package held `emulator.lock`.** G1's shot loop photographed another
  package's app (`dumpsys package ua.megaopen.companion.dev`:
  `lastUpdateTime` 12:53, versionCode 12100, during G1's session). Check
  `lastUpdateTime` before trusting shots; `D:/mo-build/companion/COMMON.md`.
- **S1: 2026-12-13 — three copies of "one GitHub request, over WiFi or the
  app".** `LogPush.cpp` (`putLink`/`putWifi`), `CfgSync.cpp`
  (`requestLink`/`requestWifi`) and now `Cloud.cpp` (`getLink`/`getWifi`, the
  devices' list) each carry the esp_http_client and `AppLink::netOpen` pair
  with the same headers, roots and buffer sizes. One helper in `src/net/`
  would hold them.
- **S3: 2026-12-13 — the simulator's five cloud states are a copy of
  `test/fixtures/cloud/*.json`, not the files.** `web/sim/mock.js`
  (`CLOUD_FX`, `CL_DEV`) rebuilds them by hand, because the simulator is one
  HTML file and `tools/build_sim.py` embeds only the catalog and the decode
  map. A fixture change does not reach the simulator. Fix: build_sim.py
  embeds the directory as `window.SIM_CLOUD` (as `SIM_CATALOG`), mock.js
  reads that; not done here (build_sim.py is outside S3's files).
- **S6: 2026-12-13 — `tools/car_report.sh` leaves out the health chain
  `app`.** Its summary loops `panel media clock keys ancs hu knobs lights
  phone`; CLAUDE.md's `/api/health` list has `app` (Companion: USB, BLE or
  none) too, so a car report says nothing of the Companion link unless
  health.json is read by hand. `tools/car_report.sh` (`for c in …`).
- **S6: 2026-12-13 — the old route names stay in two files outside S6's.**
  `src/net/WebUiCloud.cpp:10` (a comment: "It replaced" the two routes) and
  `docs/design/cloud-sync.md` (§1, §2.2, the S1/S6 rows) name the log push's
  and the config sync's old routes, so S6's done-when grep outside
  CHANGELOG.md is not empty. Both say what was replaced; reword or accept as
  history.
- **S6: 2026-12-13 — `megaopen-logs` root: one file that is not a board
  folder, and a second board.** `gh api repos/Barbedx/megaopen-logs/contents`:
  `README.md` (59 B, "MegaOpen board logs (pushed by the device)"), `mo-4580`
  (the car: 170 boot folders, `cap`, `config`), `mo-8428` (129 boot folders,
  no `config`, last commit 2026-11-06: the bench board, likely). Neither has
  `device.json` yet (they write it after the update). The README is
  harmless (`Cloud` lists `mo-*` folders only); `mo-8428` will show in the
  devices' list as its id.
- **S5: 2026-12-13 — `cats.app.sha` does not follow a `PUT` of the app file.**
  `Cloud.cpp` reports `CfgSync::View.local`, which `CfgSync.cpp` sets only in
  `publish()` during a sync check; `appPut()` → `changed(File::App)` only
  marks a check due, and `tick()` runs it only with a token, online and
  `onApp` on (off by default). So with the switch off (or offline) the sha
  stays at the last check (or "") after the app sends a new file. The app's
  AppSync takes it as a hint only (a mismatch means "GET the file"), so
  nothing breaks, but `/api/cloud` shows a stale sha.
- **G2: 2026-12-13 — the design names filament-utils' GPU filter, which cannot make 512.**
  `companion-graphics.md` §2.3/§7 G2 say `IBLPrefilterContext` (filament-utils);
  its Java API (1.74) has only `run(Texture)`, and the native default output is
  256 px (`libs/iblprefilter/src/IBLPrefilterContext.cpp`: `width(256)`,
  `max(256, 1 << (levels-1))`). G2 uses core Filament's
  `Texture.generatePrefilterMipmap` (CPU, Filament's job threads) instead; no
  filament-utils dependency. The doc's §2.3/§6/§7 wording is left as is.
- **G2: 2026-12-13 — scenes.json is read by two caches.** `FilamentCarView`
  (G1's) keeps `sceneTable` for the first scene, `SceneRig.scenes` the same
  file for scene changes (`CarScene.apply`). One should go when G1 and G2 are
  merged (FilamentCarView could call `SceneRig.scenes`).
- **G2: 2026-12-13 — a gradient backdrop has no second colour in the schema.**
  `SceneDef.Background` has `color` and `tall` only; G2 reads a gradient as
  `color` straight up → `tall` at the horizon (a tall slot lifts the top). An
  explicit `horizon` key in `Scenes.kt` (G0's) would say it plainly.
- **G3: 2026-12-13 — the parked door window's Filament engine keeps a core busy.**
  Emulator, the car page in demo: `top -H` showed two `FEngine::loop` threads at
  ~105 % each (the main stage and the door window, which is parked: 1 x 1 px,
  `paused`, no frames posted), and the car drew 1-2 fps
  (`gfx level=0/8 fps=1/30`). Not judged on a real unit; it may be the
  emulator's GL translator draining queued work. If the DUDU shows it too, the
  parked window should destroy its swap chain or its engine. `service/DoorWindow.kt`
  (`park`, `PARK_AFTER_MS`), `carview/FilamentCarView.kt` (`paused`).
- **JOIN: 2026-12-13 — the app reads gfx.json and scenes.json twice.**
  `ui/gfx/GfxState.kt` `GfxTables` (G4) keeps its own `Presets`/`Scenes`, and
  `car/gfx/GfxController` (G3) loads the same two files (`presets`, `scenes`);
  carview has a third copy of scenes.json in `SceneRig.scenes`. The pages could
  take `graph.gfx.presets`/`.scenes` and drop `GfxTables`. Not changed at the join.
- **JOIN: 2026-12-13 — at a few fps the governor never gets a p90.**
  The GPU times come one fence at a time (`FilamentCarView`: a new fence only
  once the last one is read, so at most every other frame), and `FrameWindow`
  wants `MIN_FRAMES` 8 in `windowS` 2 s. Emulator, car page and graphics page:
  1-5 fps, `gfx level=0/8 … p90=-` in every line, so no step down ever (the
  status line shows the last frame's ms instead). A unit that slow is the one
  that needs Auto most. `carview/FilamentCarView.kt` (`fence`, `pollFence`),
  `carview/gfx/Governor.kt` (`FrameWindow.MIN_FRAMES`), gfx.json `windowS`.
  FIXED 2026-12-13 (fd3e1cc): with 2-7 measured frames in the window
  the governor goes by the fastest of them (`FrameWindow.judged`, used by
  `GfxTuner.frame`): over only when every frame was slow, so a spike and a
  scene asleep between quick frames stay forgiven; hold, 20 s up, the pin and
  heat unchanged. Tests: `GovernorTest.twoFpsStepsDownAndKeepsStepping`,
  `GfxTunerTest.twoFpsStepsDownAndComesBack`.
- **S4: 2026-12-13 — the same `dest` miss also at 720×1280 and 800×1280.**
  `am start -S … --es dest settings/cloud` logged `dest: settings/cloud ->
  settings/cloud` and showed the Overview; one later start (not `-S`) at 800×1280
  went straight to the page. The emulator was starved (host CPU 100 %), so it may
  be about timing. Same place as G4's entry.
- **S4: 2026-12-13 — CompanionService can miss Android's 10 s `startForeground`
  deadline and the app crashes.** logcat on emulator-5574, starved (graphics HALs
  and systemui at 392 % sys): `FATAL EXCEPTION: main … ForegroundServiceDidNotStartInTimeException:
  Context.startForegroundService() did not then call Service.startForeground()`
  (14:17:39, pid 3307). `CompanionService.start/mic` (`startForegroundService`,
  :205-206) → `startForeground` (:224, :230). A slow head unit at boot could hit the
  same thing. Not traced: it is not known what runs before :224 in `onStartCommand`.
- **G5: 2026-12-13 — the car view's loop blocks the main thread while the GPU
  compiles.** After 10 frames Filament skips (`beginFrame` false),
  `FilamentCarView`'s loop calls `engine.flushAndWait()` on the main thread. On
  the emulator, opening «Порівняння» (three views, new material variants) the
  backend thread sat in `glLinkProgram` for minutes and the main thread waited in
  `Engine.nFlushAndWait` from `FilamentCarView$frame$1.doFrame` the whole time
  (`debuggerd -j`, 14:51 → 15:03: no app log line, then the pictures came). On a
  weak unit a first visit with new variants could freeze the UI the same way.
  `carview/FilamentCarView.kt` (the `skipped >= 10` branch).
- **S2b: 2026-12-13 — ArduinoJson 7.4 keeps a `const char[N]` by pointer
  (as a literal), so `doc["k"] = constStruct.charArray` dangles once the struct
  dies before serialisation.** Bench 1.21.0 (3ea5fd7): GET /api/cloud answered
  `cats[].sha` with stack garbage; fixed in `src/net/CloudModel.h` (`str()`),
  test `test_build_copies_every_string`. Not swept: other JSON writers in `src/`
  that assign a char-array member through a const struct/reference
  (`ArduinoJson/Strings/Adapters/RamString.hpp`: `StringAdapter<const char (&)[N]>`
  sets `isStatic`). A `(const char*)` makes it copy.
  Swept 2026-12-13 (orchestrator, read-only audit): no other dangerous site in
  `src/`. Only a CONST `char[N]` is kept by pointer (a non-const array and a
  mixed-size ternary are copied). Left: `src/app/CarRules.cpp:175,178`
  (`o["sig"] = e.rule; o["text"] = e.text;` through `const AlertEntry&`) is safe
  today because both callers (`LinkSession.cpp:458`, `WebUiMap.cpp:940`)
  serialise in the same scope, and becomes the same bug for a caller that does
  not. `WebUiMedia.cpp:226-228`'s comment says `pn["bits"]` is kept by pointer;
  the cast makes it copy. `CarFile.cpp:22 copied()` and `CloudModel.h:58 str()`
  are the same helper twice.

## Open

### The writes of «Діагностика» (#661): off in the release, conditions to turn them on

The owner, 2026-12-27: only the safe goes out (faults, the engine's `11 FF`, tests). The rest is written and tested, `release.writes`
(`android/renscan/src/diag/release.ts`) and `RenScanHost.changeAllowed` keep it off. Before it is turned on, by the review of `cf15af26`:

- **The way back takes foreign bits from the block's present record, not from the copy** (blocker Н1, `ecuViews.ts` `wayBack` / `restore`,
  `keepRest`): only the command's own bits come from the copy. A copy left by a write the block refused must not stay the first one.
- **«Back» during the VIN and the injectors' codes** (Н2): the screen is held from the press, the plan is made before anything is sent.
- **Commands closed for a wrong reason** (Н3): the UCH's `VP003`, `VP010` and the airbag's `VP006` / `VP007` can be read under other numbers
  (`21 61` / `21 6F`, `21 6B`, `21 02` ET073); `CF002`, `CF003`, `CF005`-`CF007`, `VP006` of the UCH are steps of a procedure. `readersOf` / `blind`
  give the wrong reason for them. DDT's coding of the wheels (`3B 62`, `3B 63`) with them.
- **Tests for two changes nothing catches**: `keepRest(..., null)` (N6), DDT's way back without `exact` (N8).
- **Small**: the same number of `21` and `3B` is not always the same data (USM `3B 02`); the time limit of `slow()` runs outside the queue.
- **Stays closed whatever else is opened** (the owner, form #648): DDT «RAZ EEPROM» (`3B 92`); «Code APV»; requests for a key.

Could be added, the owner decides:

- **The roof: not now** (the owner, 2026-12-27: «Ні ладно поки не будем»; the button is, by the owner's memory, «здається» the one used). pyren
  has it in its DDT mode, not in its menus: block 10037 «UCT E84» (0x74B) > «DDT : DDT screens» (the DDT base beside pyren, file
  `UCT_E84_SERIE_3.xml`) > Settings > «Expert Mode» (without it nothing is sent) > After Sales > «Manual Control» > «Hydraulic»: «Roof»
  `30 03 20`, «Stop» `30 03 11`, «Trunklid» `30 02 20`. Not known: the file is of versions 0000-0002 and this car's block is 0004; the
  request has no direction; whether the block checks its own conditions (speed under 3 km/h, the boot closed, the blind closed, the roll bar
  down) under it. No log has it: the car's whole CAN record and pyren's session of 2026-08-09 only read this block. pyren's usual menus
  have the windows, the boot's locks, the buzzers and the cluster's messages of the block; its macros and scenarios have no roof either.
- **Stop for the windows' test: in a next build** (review of `126a9fc9`; not in rc12). `30 04 11 00`. Proof: DDT `UCT_E84_SERIE_3` names `30 04 20 01`
  Wind Open, `30 04 20 02` Wind Close (byte for byte pyren's AC004 / AC005) and `30 04 11 00` Wind Stop, the «Stop» button of «Manual Control»;
  in the same block pyren itself stops other outputs so (`30 05 20 ..` -> `30 05 11 ..` the buzzer, `30 06 20 ..` -> `30 06 11 ..` the messages).
  Limits: the file is of versions 0000-0002, the car's block is 0004; never tried on the car. How: the button must work while the test runs
  (after the start pyren waits 6 s and the page lets nothing else through); the words about hands stay; no promise that it stops before it is
  seen on the car.
- **The OBD tests' longest time** (the base: 35 min the catalyst, 20 min the sensors) is not shown, the screen waits without an end.
- **No test for the second check of a DDT button** (`ddtViews.ts` `send`, mutation P9); the two checks under it have theirs.
- **Reading scenarios** (`ssppx91`, `ct1carte`, `ctchoc`, `dent1`) are off with the rest; the owner asked back only the OBD tests (rc11).

### Architecture (accepted 2026-11-04, fixed in this order)

The owner's call on the 2026-11-04 sweep: all five are real and are fixed one
after another, each researched, planned, then implemented.

1. **main.cpp is still the glue for every task.** 2867 lines, ~165
   file-scope globals, `setup()` about 800 lines, 133 `#if`. It holds work
   that belongs to the task modules: the head-unit UART glue (`huDrainSerial`,
   `onHu*`, `huLastFramesJson`), the rule actions (`performAction`), the keys
   task's objects and hooks (`keys*`, the matrix and ladder GPIO), the panel's
   tap and trace, net_svc's hooks (`hk*`, `addressText`, `logPushSnapshot`),
   the BLE service task, crash and boot-reason logging. Plan:
   `docs/design/main-split.md`.
2. **WebUi.cpp is 2559 lines, 64 routes.** The split files (`WebUiMap`,
   `WebUiRules`, `WebUiKnobs`, `WebUiGhOta`, ...) exist, yet settings, health,
   status, display, logs, keys and wifi routes all stay in one file; ~25
   `attach*` calls hand it raw pointers. `src/net/WebUi.cpp`.
   SPLIT 2026-11-24: the file is the server and the core routes (506
   lines); the routes moved by topic (`WebUiSettings`, `WebUiDisplay`,
   `WebUiMedia`, `WebUiCan`, `WebUiStatus`, helpers in `WebUiKit.h`), a move
   only. Left: the ~25 `attach*` raw pointers, and every route file still
   includes the whole old include list.
3. **State has two writers' paths by build.** With no car task (no vehicle
   source in the build) `loop()` runs `App::Car::service` and
   `g_sniffer.applyRequests()` itself; with one, the car task does. One job,
   two homes chosen by `#if`. `src/main.cpp` loop(), `src/app/CarTask.*`.
   OWNER 2026-11-24: env:direct, the matrix, the resistive keys and the
   ladder output STAY (another car may have no keys on CAN). This item does
   not need them gone: both envs build a vehicle source, the loop's branch is
   the fallback for a car task that did not start (`!App::Car::running()`,
   `src/app/LoopTask.cpp`). Note: the matrix and the resistive sink compile
   only in env:direct today (`FEATURE_MATRIX=0`, `FEATURE_RESISTIVE_KEYS`
   default 0 on t2can).
   DONE 2026-11-24: the car task starts in every build, with no source too;
   `Car::service`, `Car::running` and the loop's branches are gone. With them
   went the panel-bus feed of the per-ID table, which no env built (it needed
   a display and no car source: the old devkit env).
4. **BLE lives in two places.** `src/bluetooth.cpp` and the
   `apple_*_service`/`current_time_service` files sit in `src/`'s root beside
   `src/ble/`; `bluetooth.cpp` serves "legacy top-level keys" in its status
   JSON. The stack is MeganeCAN's byte for byte (diff against it before
   touching behaviour). MOVED 2026-11-24: the five files are in `src/ble/`,
   contents untouched but their include lines.
5. **"macro" names outlive the macros.** Since 1.7 the key macros are rules
   (gesture rows); the runtime is still `Keys::MacroEngine`, `MacroTable`,
   and main.cpp's `g_macroCfg`, `macroFilter`, `macroFire`. RENAMED
   2026-11-24 (5c28cf8): `Keys::GestureEngine`, `GestureTable`, `Gesture`,
   `test_gesture`; the API, the car file and the log words are as they were.

### Hardware (T-2CAN)

- **CAN A listen-only in hardware (security review P5): REJECTED by the
  owner 2026-10-21.** The CAN A TX path stays wired: transmitting there may be
  wanted later (KWP diag polling, writes). Firmware keeps the MCP2518FD in
  listen-only until a feature needs TX. The research (TD501MCAN has no silent
  pin; lift MCP2518FD pin 1 + 10 kΩ pull-up) is in git history, 341ae94.

- **iPhone diag proxy (KWP on CAN A): v2.0, owner 2026-10-21.** Design on
  origin/held/diag-design (docs/design/diag-proxy.md, 10 owner questions);
  DTCs first, reads only. Not before v2.0.

- **Swap the LCD backpack for an Adafruit 5545 (STEMMA QT PCF8574), noted
  2026-10-19.** It is the same PCF8574, with STEMMA QT (= Qwiic) on both ends,
  so a stock cable from QWIIC 2 plugs straight in, and P0-P7 are labelled
  pads. That removes the side-mounted Qwiic adapter and the two wires per
  leg on LCD pins 1 and 2. No firmware change: keep the bits (P0-P2 right
  CLK/DT/SW, P4-P6 left), and the address is found by the 0x20-0x27 probe.
  P3 becomes a usable input (there is no backlight transistor). Kamami
  ID 1181302, 28.91 zł, about 4 weeks to arrive.
- **ADS1015 on QWIIC 2 (ordered 2026-10-15, after the CAN capture).** Car
  voltage and the 0-12 V dash dimmer. Chains with the PCF8574 (0x48, no clash);
  the knobs task owns the bus and reads one channel ~every 50 ms. Each input:
  100k/22k divider (14.4 V -> ~2.6 V, 18 V -> ~3.2 V), 100 nF at the pin, a
  3.3 V clamp; never 12 V on a pin; ADC ground = car ground, not the isolated
  CAN ground; +-4.096 V range. PWM-dimmed lighting (unknown on the Megane)
  wants ~1 uF. Bonus: a falling voltage at ignition off can flush the log and
  capture before power is lost (plan Q7). Skip it if the capture shows the
  voltage and dimmer on the bus: both are decoded now as hypotheses (battery
  `0x625` b3, 0.0625 V; dash backlight `0x645` b2), checked by step 8 of
  docs/car-test-can-signals.md.
- **CAN A runs unterminated: desolder RZ2** (fixed 120 R, channel A). Keep RZ1
  (panel). See hardware/schematic/t2can-wiring.artifact.html.

### Display (Carminat panel)

- **Car data on the head unit: decoded, not yet seen on the tablet
  (2026-10-20, owner; rewritten 2026-10-21).** Fuel litres (`0x5C5` b8,
  `0x715` b5), battery volts (`0x625` b3) and the low-fuel lamp are decoded
  from the X84 broadcast matrix (daa4580); gear, consumption and range are
  derived from `0x551` and speed/rpm (daa4580); coolant `0x7D 09`, fuel in
  `0x7D 04` D4-D5 and the computed trip fields go out behind switches that
  are off (88c6b9e). Left:
  - every row is a hypothesis until docs/car-test-can-signals.md is run;
  - what each field that starts off shows on the tablet (coolant 0x7D 09,
    tank % in 0x7D 04 D4-D5, the PRND probe 0x7D 06), one at a time;
  - battery volts on the tablet: protocol 112 has no field for them, so
    another field takes them («Звідки» → batt_v ÷10 on range 0x21, tank %
    0x7D 04 idx 5 or the 0x23 bar). Left: which one the tablet shows
    (docs/car-test-can-signals.md).
- **Track position, duration, play state from the head unit.** Protocol 112
  never sends them (com.syu.ms is a platform-signed system app, patching it
  needs root). Path: a user app with a NotificationListenerService reading
  MediaSession, sending to the board over WiFi.

- **Info list: 8 characters — MEASURED 2026-10-25.** Declared 9 to 16 cells
  (one row and all three) all showed 8 on glass: 8 is the width, not a
  library default. The sweep route `/api/display/inforaw` and `Op::InfoRaw`
  are gone (1.5.2); AffaDisplay 1.4.1 records it.
- **Column widths — MEASURED 2026-10-25** (docs/glass-sweeps.md, results).
  Fullscreen rows hold 22 of anything, W and lowercase included, so no pixel
  budget is needed. The menu's rows hold 20 (big font) under a 26-wide header:
  the panel menu and the media menu layout lay rows on 20 since 1.5.2.
- **Right pane seen blank for a while after a notification** in one capture
  (2026-09-27, ~20 s), fine in the next. Observe before acting; could be the
  carousel on an empty scene.

- **Info layout: scroll arrows and row 1.** The panel draws its own scroll
  arrows beside the pane and the byte that hides them is unknown; whether row 1
  (the clock) is visible beside the pane was never answered. Ten minutes on
  `/api/display/raw` with the camera. Where: `MediaScreen` info layout.
- **Never checked on glass:** the `flow`, `tape` and `typewriter` styles,
  `paneSpeed`, the `tape` and `tunnel` scenes, and the fourteen-scene
  `pane: auto` carousel. Host-tested and drawn in the simulator only.
- **Auto-detect the panel family and the head unit — researched 2026-10-21;
  the passive half DONE (see Done: the panel bus watch, the head-unit
  dialect), the switching half not started.** The owner wants more glass time before the board sends
  anything it is not sure of. Findings:
  - `displayType` (carminat | updatelist) is already a runtime NVS setting
    (Settings.h, SettingsRegistry, AffaPort.cpp builds the object, reboot to
    apply); both families are compiled into t2can.
  - A passive (listen-only) check cannot tell Carminat from UpdateList: before
    registration the panel sends the same `0x3CF` ping and `61 11 01` either
    way, and the bench panel is universal (it opened both `1C1 70` and
    `0A9 70`; archive/bench-notes `docs/BENCH-VERIFIED.md`). The family is set
    by who opens the handshake (`0x3AF` vs `0x3DF`), not by the panel.
  - Passively detectable: a cluster (only `3CF` DLC 1 `69`, never `61 11`),
    and a foreign master (an OEM radio's `0x3AF`/`0x3DF`) on the panel bus.
  - Proposed `displayType=auto`: listen ~1 s; foreign master → stay silent and
    say so in health; cluster → say so; else try Carminat, and if no `1C1 70` /
    registration ACK in ~250 ms rebuild as UpdateList (the display object is
    heap-allocated in AffaPort, cheap). Remember the winner in NVS like
    `can2Detected`. App-side only, no library change. For this universal panel
    it almost always ends at Carminat.
  - Head unit: only the RAV4/Toyota emitter exists. The incoming command set
    names the profile (Toyota `0x81/0x83/0x84/0x90/0x9D`, VW `0xC0..0xC4`,
    `0xF3` = not supported, raise-protocol.md), so a health warning "head unit
    speaks VW, firmware speaks Toyota" is cheap; switching needs a second
    emitter first.

### Keys / input

- **(Stale, DevKit era) The left (bare) encoder has never run.** Owner 2026-10-28: both encoders and the rings work in the car on the T-2CAN; kept here only as history. Wired on 32/33/36 with R1 2k on
  GPIO36; watch `/api/knobs/live` while it turns. Where: `knobs/KnobSource`.
- **A refused web key goes unlogged when more than 4 are in flight.** The
  verdicts are matched to their tickets in `KeyVerdicts::SLOTS` = 4 slots; a
  fifth key posted before the first is answered still goes out, but a refusal
  of it is not logged. Fine for the console's one-at-a-time keys; raise SLOTS
  if a web macro ever posts bursts. Where: `display/KeyVerdicts.h`.

### Web UI

- **The diagnostic page from the logs (`web/diag`, owner 2026-12-16).** Plan,
  hosting question and what is checked: `docs/web-diag/PLAN.md`; its own
  backlog (W1..W20): `docs/web-diag/BACKLOG.md`. Run it on the PC:
  `py -3 tools/webdiag_serve.py <megaopen-logs checkout>`; tests:
  `node --test "web/diag/test/*.test.mjs"`.

- **Physical presence for the dangerous routes (security review P3):
  REJECTED by the owner 2026-10-21** as over-engineering for a board in a car
  with a weak AP. origin/held/presence is not merged; the AP password is
  changed on «Плата» (default `megaopen`), so held/ap-pass is not merged either.
- **Signed OTA images (security review 2026-10-21, P4).** Secure boot v2 or
  app-signature verification with the key a CI secret, so only our releases
  flash. Key management and the factory flash change: a project.

- **`/api/knobs` stays out of the settings registry (decided 2026-10-21).**
  Slice 7 folded `/api/cap/settings`, `/api/loglevel`, `/api/routing`,
  `/api/messages/enable` and `/api/canbox/tuning` into `/api/settings` (9
  routes off the 112-route table). `/api/knobs` was left on purpose: its GET
  carries the board's pins, pull-ups and which knobs are fitted, and its POST
  the key bindings (Keys::Binding per turn/click/hold) and eight colours per
  LED zone, none of which is a registry shape (Bool/Int/Enum/Table/Str); the
  scalar parts (lights on, brightness, react/idle/colour preset per knob) are
  already registry entries. Folding the rest would free no route and would
  need a binding type and a colour type first. Revisit only if the knob page
  is redesigned.

- **New UI (owner, 2026-10-16): show the board's IP on the display when WiFi
  connects — WRITTEN 2026-10-21, not yet on glass.** On the home network:
  `IP 192.168.x.y` / `megaopen.local` (the mDNS name, when mDNS is on); on
  the board's own AP: `AP MegaOpen-XXXX` / `192.168.4.1`. A fullscreen for
  6 s through the notification path, polite: it waits out the panel menu,
  a switched-off panel and a glass hold (`App::Ui::queueNotice`). Once per
  connection: a link back within 30 s with the same mode and address says
  nothing; a new address, a mode change or 30 s down does
  (`src/net/IpNotice.*`, `test_ipnotice`; fed from net_svc in `main.cpp`
  `hkWifi`). In the car that means one `AP …` notice per drive; a switch
  for it is open if that turns out to be noise.
- **Firmware updates over the internet from GitHub Releases (owner,
  2026-10-19) — WRITTEN 2026-10-21, not yet run on a board.** Плата → «З
  GitHub»: Перевірити reads `releases/latest` (public repo, no token; finals
  only, prereleases are skipped), compares the tag with `MEGAOPEN_VERSION`
  (an rc orders below its final); Оновити downloads
  `megaopen-<env>-<ver>.bin` into the free slot while hashing it, and sets the
  boot partition only when the SHA-256 matches the release's `SHA256SUMS`;
  then it WAITS: the reboot into the usual OTA trial comes from the page's
  «Перезавантажити», or by itself once the speed is fresh and 0 (a power-off
  boots it too). Never automatic; install and reboot refused in AP mode and
  while the car's speed is fresh and above 3 km/h. One OTA owner: the local
  upload (`/ota/*`) answers 409 while a GitHub job runs or waits, and an
  install clears a local session idle for 60 s. Every URL, first and after
  each redirect, must be https on a GitHub host (`GhRelease::trustedUrl`). `src/net/GhOta.*` (task, TLS),
  `GhRelease.*` (decisions, `test_ghota`), `GhRoots.h` (the trusted roots,
  chains checked 2026-10-21), routes `/api/fw*`. `FEATURE_GH_OTA` is on for
  the T-2CAN envs, off for `direct` (no PSRAM for the handshake). Still to
  measure on the board: internal heap during a download (`[ota] github: …
  heap min`, also in `/api/fw`). Known limit: the API allows 60 unauthenticated
  checks an hour per public address, and the page says so on a 403.
- **Remote logs to GitHub (owner, 2026-10-25) — WRITTEN 2026-10-25, not yet
  run on a board.** The board is in the car on the head unit's hotspot
  (`megayozh`, mobile internet); the owner reads its log from home. Every
  line the flash log keeps also goes to a 1 MB spool in PSRAM; once a minute
  on STA, with the switch on and a token set, a job PUTs what came since the
  last push as one file through the contents API:
  `Barbedx/megaopen-logs/mo-XXXX/boot-NNNNN/PPPP.log` (`sys/boots`, the part
  number this boot). Offline (the garage) the spool fills and the next push
  sends it, 64 kB a file 3 s apart; a spool that wraps first loses its oldest
  lines and the next file says how many bytes. 401/404 stop it until the
  page saves new settings; the rest back off 1 → 10 min. The token
  (fine-grained, Contents read/write on that one repo) is in NVS `logpush`,
  never sent back. One job at a time with GhOta, on the network worker
  (`src/net/NetJob.*`: both move mbedTLS to PSRAM, a global). Плата → «Логи в GitHub»;
  `src/net/LogPush.*`, its route (`WebUiLogPush.cpp`; `/api/cloud` since 1.21), `[push]`
  lines. `FEATURE_LOG_PUSH` on the T-2CAN envs. Open: a token per board does
  not scale to other people's boards (owner's plan); that needs an ingest
  service that issues per-board keys. The previous boot's flash log is not
  pushed (only what the spool holds), so a crash shows up only up to its
  last pushed minute plus the flash log read locally.
- **AffaDisplay: the menu's widths — DONE in v1.4.0/v1.4.1 (2026-10-25).**
  `menuRowChars` 20, new `menuHeaderChars` 26, `kMenuRowCols`/`kMenuHeaderCols`;
  MegaOpen pins v1.4.1 and static_asserts its own widths against them
  (`src/display/PanelOps.cpp`).
- **BLE pairing vs a phone on the board's AP, on the S3 (2026-10-16).** On the
  T-2CAN the iPhone could not pair while it was joined to `MegaOpen-4580`; off
  that WiFi it connected. Same symptom as the 2026-08-07 DevKit bug, fixed then
  by coex prefer-BT and conn params after auth. Not yet confirmed with a
  log: three of the failed tries overlapped board resets caused by opening COM4.
  Re-test with the log over WiFi (no COM4), read `disconnected reason=`.

### USB link

- **The link stopped taking data once (bench, 1.6.5, 2026-10-28), not reproduced.**
  During the first `tools/usb_link.py cable` run (pings of 4..1024 bytes, 4 in
  flight, right after an HTTP-over-link request that the board counted as a
  `fails`), the board stopped accepting host writes after 13 frames: every
  write timed out, through `clear_halt` and a USB reset, while `usblink` kept
  beating and `/api/status` said `mounted: true, rx: 13`. Only a reboot
  brought it back. Fifteen runs after, burst and edge sizes included, never
  did it again. If it comes back: the `[usb]` lines, `/api/status` `usb`, and
  whether `tud_vendor_n_available` stays 0 (the OUT endpoint not re-armed).

- **gs_usb (candleLight) for CAN, after 2.0 (owner, 2026-12-14).** 2.0
  carries CAN frames on the MO link (`docs/design/megaopen-2.0.md` §14,
  decision 8). Later: a second USB interface speaking gs_usb, so a Linux PC
  sees the board as `can0` with no driver and the app's driver also works
  with off-the-shelf adapters (CANable); the board's tx firewall stays.
  ~32 h board + app.

### Companion: PiP dashboard (owner 2026-12-10)

Plan and order: `docs/design/pip-dashboard.md`. Each item one task.

- **PoC first.** The 3D car page from BoardLauncher (its author's
  permission, 2026-12-10; `android/app/src/main/assets/car/`, see its
  `AUTHORS.md`) in a Companion screen that can go to PiP. Answers: smooth,
  fast, good-looking on the DUDU7? Measure FPS, first frame, memory, heat.
  BUILT 2026-12-10 on Filament instead of the WebView: module
  `android/carview`, Companion `car/` (CarActivity with PiP, CarFeed from
  the canbox via com.syu.ms + the board, settings). Left: the car test
  (checklist in the plan), lighting tuning. (Checked against v2.0.2's code
  2026-12-16: the boost graph is the item below.)
- **Renderer: three.js (WebView) or Filament.** The author reports the page
  hangs on weak head units. First: the model to 50-70k tris, fewer
  materials, the page's `HU.setGraphics` (fps, scale, reflection) lower;
  Filament (native, the same .glb) if still slow, 3-5 evenings.
- **Lights on the model**: dipped, main, indicators, hazards (both
  indicators), front/rear fog, position, brake — from CAN (the board's
  signals). Check `steer` units and the indicator latch on the car.
- **Doors and boot** open/close on the model (`door_*`, `boot`).
- **Roof** (CC): the board decodes `roof_pos` from `0x684` b1.0/3 (0 closed, 1 stowed,
  2 closing, 3 opening; DF_HYPOTHESIS: **not measured in the car yet**, test sheet step 7
  in `docs/car-test-can-signals.md`; the canbox has no roof, so it needs the board).
  The CC body (Settings › Body) now follows it: closed → the sedan model, stowed → the CC
  model, with a dip to black between (a fade, not a fold; moving/no signal keeps the model).
  To do: (1) measure `roof_pos` on the car (values, and whether `0x684` is the CC's roof at
  all; the old note said "not on CAN, from the ESP32 LINK"). (2) the real fold: DONE by
  v2.0.2 (the bought CC model's roof steps in `carview/models.json`, animated by
  `CarScene` with `roofFoldSeconds`/`roofRaiseSeconds`); only (1) is left.
- **Road marks** at the sides move with the speed and bend with the steering.
- **Speed** in figures, **boost** as a graph. DONE 2026-12-16 (branch
  `feat/pip-boost-graph`): the source is the engine ECU's `21 A0` (2.0.2,
  Companion's engine watch -> `boost`); PiP shows the speed at the top and the
  boost's last 30 s at the bottom (`PipHud`), the full-screen «Машинка»
  (CarActivity and the menu's section) the same graph under the chips
  (`BoostGraph`); `CarHistory` keeps 30 s, the small graphs still show 15 s.
  Seen in the emulator (demo drive); not yet on the DUDU.
- **Touch**: the car turns with a finger (orbit, zoom, reset).
- **Status icons beside the car**: lights, handbrake, heater (ТЕН), tyres.
  DONE by v2.0.2: CarHud's chips (lights, fog, handbrake, reverse, a door,
  the heater's watts), the overview's blocks beside the car (coolant,
  battery, heater, boost; the tyres set), tyre alerts (`TyreAlerts`).
- **Settings screen** for the mode (what shows, colours, graphics level,
  graph span, PiP size).
- **Mégane II CC phase 1 model** (next after Filament): full parity, roof
  folded and up, animated; Claude finds the references. Before it, other
  ready models (a hatch, a Mégane III) selectable for an experiment.
- **Number plates** with the owner's text on the model.
- **Filament driving scene**: done 2026-12-10 (skyline, lanes, edges, chase
  camera; no traffic by the owner's call). Steering sign to check in the car.
- **3D model**: PoC on the author's Grand Tour (estate); later the CC body
  (draw in Blender over the hatch, adapt, or buy the Swan3DStudios CC).
- **Data without the board**: the head unit's own canbox (Raise via
  `com.syu.ms`) as the first source, the board/LINK only for what the
  canbox lacks; so other Mégane owners can use it with no board. Research
  how an app reads `com.syu.ms` without root (`dudu7-lab`).
- **BoardLauncher with the author**: the launcher mode stays (for other
  Mégane owners); take canbox data when a canbox is there, work with no
  board at all. Needs the launcher's source from its author.
- **iTPMS review**: what it can tell, wheel slip from the wheel-speed
  spread, tyre pressure estimate; show it on the dashboard
  (`src/vehicle/Itpms.*`).
  STARTED 2026-12-11 in the app (owner: no calibrate button, learn by itself,
  spare the board): `car/ItpmsAuto.kt` + tests, run by CompanionService from
  the board's raw `wheel_*`: steady straight windows of 2 km, normal learnt over
  30 km (median), yellow at +0.35 % for 3 windows, orange at +0.7 %, relearn when
  two wheels jump; saved in SharedPreferences `itpms`. Shown in the car screen's
  telemetry panel. Left: thresholds checked on real drives (the logs), the
  board's own Itpms (manual calibration) retired or kept as a fallback. The
  alert is DONE by v2.0.2 (`alerts/TyreAlerts.kt`, voice). Needs the board: the canbox
  has no wheel speeds (Raise RAV4 0x25 only carries the TPMS screen out).
- **Telemetry panel** (2026-12-11): small graphs (speed, rpm, throttle,
  boost, coolant, battery, lateral g) and the wheels; boost has a source
  since 2.0.2 (the engine watch's `21 A0`).
- **Door window over every app** (2026-12-11, `service/DoorWindow.kt`):
  checked in BlueStacks; left to check in the car.
- **Door window and the bonnet** (2026-12-11): reacts to the four doors and
  the boot (`Door.BOOT`, view from behind). The bonnet, as of v2.0.2: the
  model side is DONE (`Door.HOOD`, the CC model's `HOOD` hinge in
  `models.json`, the manual page's button); left: the source. The car has
  none (`bonnet` signal exists, no factory row; bind by hand if a contact
  exists, `docs/hu-decoder.md` §2a), and `CarFeed` never sets `Door.HOOD`
  (the canbox's door code 0 = bonnet is read by `SyuCanbus` but not mapped).
- **Telemetry graphs without a source** (2026-12-11). Have and drawn: speed,
  rpm, throttle, coolant, battery, lateral g, yaw rate (ESP, 0x2A0), wheel
  spread (ABS wheel speeds 0x284/0x285, the iTPMS's input), and boost since
  2.0.2 (the engine ECU's `21 A0`, not a CAN broadcast frame). Missing: **ABS / ESP
  intervention flag** (no bit decoded in 0x284/0x285/0x2A0: needs a capture
  of an ABS stop on a gravel / wet road to find it); per-wheel iTPMS deviation
  graph (the numbers are on the panel, the history is not kept: `ItpmsAuto`).
- **Test bench**: BlueStacks (Android 9, 1920x1080, adb 127.0.0.1:5555) runs
  one app + one PiP only; the launcher + 3 PiP layout needs the Android 14
  emulator (freeform) or the DUDU.
- **Handbrake / lights warnings**: on the intent to drive (gear, clutch,
  throttle, engine running), not on speed; lights at once. See Findings
  2026-12-10. The warnings exist by v2.0.2 (`alerts/Alerts.kt`
  `drive_no_lights`, `drive_handbrake`).
- **Heater (ТЕН) signal**: DONE by v2.0.2: the power the UCH commands,
  `heater_w` (0x35D), shown as the heater chip and the overview's block.

### Build / code health

- **Heap corruption on the bench, boot 190 (1.7.3-rc1, 2026-11-01): cause
  unknown.** `multi_heap_free: head != NULL` on the 32-byte http_parser
  block right after the esp_http_client struct, during the log push's
  cleanup, with a GitHub check queued and rc_smoke running; the heap is not
  in the coredump, so the overwriting bytes are unknown. 1.8.0 removed the
  structure around it (the per-job task stacks churning that hole, the
  String replies on httpd, the Settings Strings) and bounded the parser's
  recursion; the trap is the HEAP_SENTINEL build
  (`PLATFORMIO_BUILD_FLAGS=-DHEAP_SENTINEL=1`, `src/utils/HeapSentinel.h`):
  on a hit it logs the address, the step, the task and the bytes around it
  before the coredump, which the next boot pushes to megaopen-logs. Loop on
  the bench: reboot, let the past log push, run `tools/rc_smoke.sh` across
  it, watch `/api/logs` for `[heap] CORRUPT`. The October httpd corruption
  (HEAP_HUNT) was the same class. Watch the car's `[crash]` lines on 1.8.0.
- **Internal heap, two levers not taken yet** (audit 2026-10-21; the log ring
  and request-only statics already moved to PSRAM). Both need a board soak,
  and the first a phone:
  - *NimBLE host memory in PSRAM*, ~8-12 kB: `-D
    CONFIG_BT_NIMBLE_MEM_ALLOC_MODE_EXTERNAL=1` (NimBLE-Arduino 2.5.1,
    `esp_port/exp_nimble_mem.c`). Moves msys (12 × 256), ACL from the
    controller (12 × 255), the event buffers (30 × 70 + 8 × 257) and the host
    pools; the controller stays internal. Held back: BLE is the riskiest path
    (the 0x208 drops). Test pairing, AMS/ANCS and key latency; read the
    `[mem]` marks around `ble.begin`.
  - *The malloc threshold*, ~3-10 kB (uncertain):
    `SPIRAM_MALLOC_ALWAYSINTERNAL=4096` keeps every malloc/new of 4 kB or
    less internal (String, std::function, NimBLE-Arduino and PsychicHttp
    objects, ArduinoJson pools). `heap_caps_malloc_extmem_enable(512)` first
    thing in setup() lowers it. Risk: a plain-malloc buffer used by DMA or
    with the cache off; check before trying, then compare `[hb]` idle and
    soak.
  - Fixed by the prebuilt sdkconfig, not ours to change: no
    `EXT_RAM_BSS_ATTR` (BSS in PSRAM is off), no task stacks in PSRAM, WiFi
    static RX buffers, the BT controller (`BLE_MAX_ACT` 6), mbedTLS internal
    allocation, the coredump stack.
- **`AFFA_ENABLE_TASK=0` on purpose.** The loop task owns `poll()` and sleeps
  in `TwaiLink::waitRx()` paced by `affa::WakePacer`, the same wake `AffaTask`
  has. It stays the loop because the same pass
  samples the TWAI status, drains the frame trace, publishes `PanelStatus` and
  beats the task registry the OTA trial watches; `AffaTask` has no per-pass
  hook, and an owner loop on `waitRx()` + `WakePacer` is the supported shape.

## Done

- **2026-12-15 (full CAN bench): a stop-frame waiting out the minute was read
  after its flag had gone** (57 00 into a blackbox slot, the next real rise
  waiting another minute for it; checkinj on -> no 17 FF 00 in 15 s). bd921dd:
  dropped when its flag falls (test_diag). Bench after it: checkinj on ->
  17 FF 00 in 15-69 ms at engine 150/250/500 ms.
- **2026-12-15: the 1.23.7 cantest's BDIAG1 decode** (bits 0-7 read as
  NBIT0.., they are EFMSGCNT). dd5ebcf: `CanWire::bdiag1Text`, flags from bit
  16, used by the probe, test_canwire with the bench's readings.
- **2026-12-15 (full CAN bench): the engine stop-frame starved by the app's
  engine poll.** Check Injection with Companion's engine watch on (every 1 s):
  `[diag] engine stop-frame (flag 181, 3 of 8)` logged, then no `17 FF 00` on
  the bus for 45 s+: the app's port came first and its hold on 0x7E0 (10 s
  after each request) never ran out. Fixed: the stop-frame is `urgent` (the
  hold does not stop it) and first in CarDiag's order (test_scheduler
  `test_the_stop_frame_goes_first_through_an_app_polling_the_engine`).
- **2026-12-15 (full CAN bench): negative signal ages.** `/api/map?live=1`
  ages 4294967293 for values the car task stamped after the reader's `now`;
  the glass's `ageMs <= STALE_MS` read them as stale. `State::since` clamps
  at 0 (test_vehicle `test_a_value_stamped_after_the_readers_now_is_fresh`).
- **2026-12-15 (owner): Companion's engine watch from 150 ms.** Intervals in
  ms (`PollConfig.intervalMs`, the file's `intervalMs`; the seconds' file is
  read once and written back), chips 150/250/500 ms + seconds, the interval a
  floor from a reply to the next request, never two out; «Моніторинг» shows
  req/s and the last reply's ms (PollConfigTest, PollClientsTest,
  PollSchedulerTest `aClimateReadLandsOnItsPaceBesideA150MsEngineWatch`).
- **The recovery image hung for good after a broken USB OTA** (finding
  2026-12-15, bench/canprobe 25e8767; cause still open, see Findings). The
  hang now becomes a restart into recovery (docs/design/megaopen-2.0.md §14
  1b): task WDT 5 s with panic on the loop task, IDLE0 and IDLE1; liveness
  probes through `usbd`'s queue and httpd's work queue; the AP checked; the
  OTA session's 30 s idle timeout also restarts the image; an unfinished
  transfer erases ota_0's first sector (`main` false across the reset). All
  of it lands in recovery again with its `why`; main's crash counter never
  sees it. `src/boot/RecoveryGuard.h` (tested in `test_boot`),
  `src/recovery/RecoveryWatch.cpp`, `OtaFlash.cpp`, `RecoveryLink.cpp`.
  Built (env:recovery, env:t2can), host-tested; not yet on a board.
- **The rc main's first boot after an OTA panicked: ipc0 overflowed**
  (finding 2026-12-15, boot 1979; `41d31e2`). Root cause: the car task's
  first `attachInterrupt` (ACAN2517FD::begin, from Mcp2518Source::begin)
  installs IDF 4.4's GPIO ISR service through `esp_ipc_call_blocking`
  (gpio.c:541): `esp_intr_alloc` and its poisoned heap allocation run on
  ipc0's 1 kB stack (CONFIG_ESP_IPC_TASK_STACK_SIZE 1024, baked into the
  prebuilt SDK: espressif32@6.13.0 / Arduino 2.0.17 has no custom_sdkconfig,
  raising it means rebuilding the framework's libraries), and an interrupt
  frame landing there runs it past the end. The coredump writer then ran on
  the same stack (the DoubleException, the second fault). Same signature in
  13 of mo-4580's 1.23.4 dumps (`dist/diag/mo-4580-2026-12-14-crash/`,
  DebugException = the stack-end watchpoint, ipc0 at priority 4 = the car
  task's, the car task in `gpio_install_isr_service`). Measured with a probe
  build: ipc0 156-236 B free after that install, 204-268 B with the fix.
  Fix: `src/board/GpioIrq.cpp` replaces the core's weak attachInterrupt
  family with one GPIO interrupt allocated on the caller's own stack (no
  IPC); `gpio_install_isr_service` is no longer linked; check_rules fails on
  IDF's GPIO ISR service in src/. Board (mo-4580, OTA through the recovery,
  first boot read over the link): five cycles of the fix build (boots
  1995-2003) and five of the rebuilt rc main `867ff06` (boots 2006-2014),
  reset `sw`, crashes 0 every time; ipc0 204-268 B free after the car's begin.
- **mo-4580's recovery was `642434e-dirty` / fw 1.23.7** (finding
  2026-12-15 (8)): the rc recovery (`867ff06`, fw 2.0.0) written at 0x10000
  with esptool (MAC checked, hash verified, nothing else written); its HELLO
  says 2.0.0. NVS read back after: kmC 263462, svO 263323, svB 26400, svS
  26250, svK 1, as before.
- **`usb_link.py` died on an old main's HELLO, the re-enumeration after OTA
  and its own exit** (finding 2026-12-15 (1); `f9f3fdd`): lenient JSON,
  retries on USBError while the board comes back, the reader stopped before
  libusb frees the device (that was an access violation / exit 127 on every
  run), a cp1252-safe stdout; `crash [prefix]` saves last words + coredump.
- **The app's polls were refused with the OBD adapter off** (finding
  2026-12-15 (3); `b851fe7`, `64900a9`): decision 9b, the read tier on a pair
  goes for DIAG_REQ whatever the switch; ELM, 0x7DF and the modify tier stay
  behind it. The app shows `refused` and the code on the client in
  «Моніторинг».

- **HELLO_ACK's `name` was garbage** (finding 2026-12-15; `722ec31`,
  feat/bench-avd): `main.cpp` setup() built the name in `char name[40]` on
  its stack and `Link::Session::begin` kept the pointer, so HELLO_ACK sent
  whatever later reused that stack. The session now owns a copy
  (`Link::BoardName`, 40 B; `test_board_name_is_a_copy`). Audited: the other
  stored `const char*` (task names, the recovery's `Facts::ssid`) are
  literals or static storage. `tools/usb_link.py` and the app
  (`Mo.helloJson`, `MoTest.aHelloWithABadNameStillReads`) read a name that
  is no UTF-8 with replacement characters instead of failing.

- **The app crashed on its first poll: `ddt/x84.json.gz` not in the APK**
  (finding 2026-12-14; `05f9c0e`, feat/bench-avd): the build unpacks a `.gz`
  asset and drops the extension. The asset is `ddt/x84.json.gzip` end to end
  (`tools/gen_ddt_subset.py`, `Ddt.ASSET`); the unit tests get the build's
  merged assets (`mo.packagedAssets`) and `DdtPackagedTest` fails when the
  package lacks the file the app opens. AVD + fake board: the engine watch's
  `21 A0` goes out every 10 s, no crash.
- **A pipe dying during the HELLO wait stopped the connection loop for good**
  (finding 2026-12-14; `05f9c0e`): `LinkSession.close` now fails the wait with
  an IOException and `open()` returns null, so only that attempt ends (USB,
  and `BleLink.once` the same). `BoardConnectionTest` runs the real loop over
  the bench's socket: a pipe cut after HELLO, and the link closed during the
  wait, both come up on the next try; both fail on the code before.
- **The 2.0 main image's boot loop on mo-4580 (and 1.23.4's): `Screen::load`
  built a 53 kB `Profile` on net_svc's stack** (finding 2026-12-14; `f8acf96`).
  The board's screenMode is street, so at boot net_svc loads the built-in
  "street" profile (ScreenStore refresh); `p = Profile();` made a 53,540-byte
  temporary on a 6 kB stack and its memset ran from 0x3fcaa1c8 up over the
  knobs/hu/ui stacks and TCBs and the panel's CarminatDisplay (the zeroed
  vtable in `Panel::pump`). The bench never loads a profile at boot. Proof:
  the panic text kept in the RTC last words by a diagnostic image, "Stack
  canary watchpoint triggered (net_svc)", PC in ROM memset, A2=0x3fcaa1c8,
  A3=0, A4=0xd124, caller `Screen::load` (ScreenProfile.cpp:568); a store
  watchpoint on the vtable never fired (the zeroing came from the memset in
  net_svc's overflowed frame on core 0) and the end-of-stack watchpoint
  fires only when the memset reaches it, after the damage. Fixed: built in
  place (frame 672 B); `test_loading_a_profile_fits_net_svcs_stack` measures
  load()'s stack, 56,208 B before. The knobs blob lead was not it: 116 B is
  `Knobs::Config::BLOB_SIZE`, and `Preferences::getBytes` refuses a longer
  blob. On the board after the fix: main up 296 s and 216 s, the street
  profile drawn at 0.9 s, `crashes` unchanged. Also: the recovery image no
  longer overwrites the main image's last words (its RTC no-init now
  reserves them at 0x50000000; before, the IDF's `s_rtc_last_ticks` sat on
  their header), so a main boot after recovery sends them (seen: `lw` 4029);
  recovery's own `lw` stays 0 (it sends none).

- **No capture of an engine start at power-on** (finding 2026-12-13; 1.23.5):
  `Capture::begin()` no longer reads /cap in `setup()`; capwr does it first,
  while frames queue in the RAM ring from the car's first one. Bench
  (mo-8428, 1.23.4): `[can2] MCP2518FD listen-only` at 4.14 s with 67 files
  (scan 2.4 s); the car's 122 files took 6.9 s (9.2 s). Measured on 1.23.5:
  see its CHANGELOG entry and the release note.

- **The OBD adapter's own ISO-TP beside `Diag::Exchange`** (2026-12-13): both
  are wrappers over `Diag::IsoTp` now (`cb0e9e1`, before 1.22.2). Not yet seen
  against a real ECU since.

- **Cloud: `LogPush::View::name` holds a whole name** (2026-12-13, S2
  c096101): `NAME_BYTES + 1` (24 UTF-8 characters, up to 96 bytes), not
  `NAME_CHARS + 1`. Closes the S2 finding «S-NAME's `View::name[25]`».
- **Cloud: `Cloud::NAME_MAX` renamed `NAME_CHARS`** (2026-12-13, S2 c096101):
  it met `<limits.h>`'s `NAME_MAX` macro after `Arduino.h`; the include-order
  workaround in `WebUiCloud.cpp`/`Cloud.cpp` went at the S1 merge. Closes the
  S1 finding.
- **Cloud: only the file being sent says busy** (2026-12-13, S2 9bb44a4):
  `CfgSync::view` compares `s_running` with the file
  (`src/net/CfgSync.cpp`), so `/api/cloud` no longer shows all three
  «sending» while one runs. Closes the S1 finding.
- **Cloud: `e.sync_no_token` points at «Хмара»** (2026-12-13, S3 1f7ce8a):
  en/uk name the card «Хмара» on «Плата», not «Логи в GitHub». Closes the S1
  finding.
- **Companion: the old screens are gone** (2026-12-13, P07 on
  `feat/companion-v2`): HomeScreen, MoreScreen (with its second copy of the
  update, `UpdatesSection`, and the `upd_*` strings), VoiceScreen,
  ItpmsSettings, CarSettingsSheet, Telemetry, CarControls deleted; `showFps`
  and the `car_doorWindow` read dropped; 67 unused strings removed (lint
  `UnusedResources` 0). Closes the P03 finding «MoreScreen.UpdatesSection is a
  second copy of the update».
- **Companion: CarLook's KDocs** (2026-12-13, P07): `doorOpacity` has its own
  comment again (it sat on `doorCarOnly`), `pageOpacity` says the overview's
  cards over the car in portrait («Прозорість карток»); the old
  `car_page_opacity` string is gone. Closes the two P04 findings.
- **Companion: comments pointing at deleted files** (2026-12-13, P07):
  `Sig.WHEEL_SPREAD` names `withDerived` in `Measures.kt`; the "copied from"
  notes say "the old …" for the screens that are gone.
- **Companion: the app waits for the board's confirm** (2026-12-12, P03 on
  `feat/companion-v2`): `BoardFlash.flash` is Ok only once `/api/status` has
  the release's tag and `ota.trial` false (`BoardFlash.confirmed`), so the app
  never installs itself while the board's image can still roll back
  (`UpdateRunner` Step.BoardConfirm; BoardFlashOtaTest, UpdateRunnerTest).
- **Companion: the car code tidied** (owner's «бардак», 2026-12-11; done on
  `feat/companion-v2`, P01–P07): one `CarFeed` in `AppGraph` (the service and
  every screen share it), the look in DataStore `Settings` (`CarLook`, no
  `CarPrefs`), the scene in `car/stage` (`CarStage`, `CarHud`,
  `LookApplier`), `CarActivity` down to PiP and the launcher's slot (211
  lines), the settings in Settings › Машинка: вигляд / поведінка, the hand in
  Service › Машинка вручну; no `carOverride` hook, no `car_test_*` strings.

- **Companion: door window closes** (2026-12-11, `service/DoorWindow.kt`
  `ShutTimer`): the 2 s close timer starts once, on open → shut, not on every
  frame (`ShutTimerTest`); BlueStacks: gone within 4 s of «Car data».
- **Companion: board link badge** (2026-12-11, `car/LinkBadge.kt`): way (USB /
  BLE / WiFi / no board) + age of the last answer, green ≤ 3 s, yellow, red
  at 60 s or no board; on the car screen, in PiP and on Home (`LinkBadgeTest`).

- **Nothing older firmware stored is kept or read** (1.9.0): schema v4 turns
  `funcReg` into `panelRole` and removes it, the car screen's index keys,
  `gr1..5` and 1.6.x's tables in the same step; the 1.6.x import (CarStore,
  Config, DecodeTable/FieldMap blobs, the alert/macro blob readers,
  `sigFromSaved`) is deleted, and `check_rules` has no legacy exception left.
  Migrations leave no old key (`Migrations.h`, CLAUDE.md).
- **Health says when the head unit speaks the VW canbox profile**
  (547753c, v1.2.0): `Canbox::HuDialect` counts Toyota-only and VW-only
  inbound commands (the profiles are disjoint) and the 0xF3 NACKs; health
  `hu` carries `dialect` and `notSupported`, and `hu_dialect_vw` when the
  unit is wired right but set to VW. Switching profiles still needs a second
  emitter.

- **The panel bus watch** (715d886, v1.2.0): `MegaOpen::PanelBusWatch`
  listens (never transmits) for another bus master (0x3AF/0x3DF syncs) and a
  lone cluster (0x3CF `69`, no `61 11`). The panel TX gate opens 3 s after
  the first poll, and only with no foreign sync in the last 3 s (one is
  enough to keep it shut); two syncs within 3 s make a foreign master, and
  the stack goes passive, TX-gated and listen-only until 30 s pass without
  one (fixed after review in the commit after 715d886). Health
  `panel_foreign_master` / `panel_cluster_only`. Replays in test_panelwatch;
  the foreign-master path is still to be seen on a bus with an OEM radio.
  Since 1.5.1 only with FuncsReg on: off (passive), MegaOpen draws over the
  radio and the watch only reports (`panel_beside_radio`), as designed.
  **Since 1.9 the watch decides nothing:** the role (`panelRole`, emulator |
  extension, display/PanelRole.h) is the owner's setting, and the watch only
  reports when the bus disagrees (`panel_foreign_master` in the emulator role,
  `panel_no_radio` in the extension role, one `[panel]` line per change). The
  silence loop, the 3 s listen window and our TX gate are gone.

- **A menu knob commit is no longer lost under a web save** (review,
  2026-10-21): closed by the settings lock (3ad4450). The /api/settings
  handler and every other web route hold it for the whole request, and the
  menu's applyPending() for each commit, so the POST's config() ...
  setConfig() and a menu commit cannot interleave. Written down in
  `knobs/KnobService.h`.

- **A menu Bool pressed twice toggles twice** (review, 2026-10-21): the
  engine writes each commit into the menu's own copy at once, and the copy
  is re-read only once the commit queue is through (refusals included).

- **No automatic screen over a live popup** (2026-10-21): every now-playing
  layout, the car screen and the track splash wait for the popup's deadline
  (`display/PopupGate.h`, one gate in `UiTask.cpp`) and go on the first pass
  after it; a volume popup now lives its full `keyPopupMs`. Not seen on glass
  yet.

- **DDT-derived names kept in the public repo, owner's decision 2026-10-21.**
  `docs/signal-glossary.*` and `tools/can_corr.py` keep the Renault DDT ECU
  file names, field encodings and French parameter names; nothing stripped.

- **A DNS name for the board** (owner, 2026-10-19): `megaopen.local`
  resolves at home, checked 2026-10-21 (`cfg` `mdns`/`mdnsOn`, default
  `megaopen`). A fixed DHCP lease stays the fallback for phones without
  `.local`.
- **Car CAN from the X84 broadcast matrix** (2026-10-20/21): 39 rows (fuel,
  battery, pedals, belts, roof, climate, dynamics...) with Renault's
  positions, gear/consumption/range derived, verified/age per signal
  (daa4580); the live page `#live` and panel alert rules (52ea045, alerts in
  `/api/settings` since be88f5b); head-unit experiments (88c6b9e). Review
  fixes: steering centred on 0x7FFF, the 2-bit states' invalid values no
  longer read as yes (`DF_STATE2`), belts and seat read 1 = yes
  (`DF_STATE2_INV`). Car checks: docs/car-test-can-signals.md.

- **OTA trial is a health check, not the display** (owner's call): any OTA
  image is confirmed after 60 s up with WiFi seen once and >20 kB heap; a crash
  before that, or 180 s unhealthy, rolls back. Verified on the board: trial
  true at 20 s, confirmed by 68 s.

- **Head-unit text goes through the mailbox** (was a direct setText): counted,
  and held against the media repaint like any other posted screen.

- **`sendFullscreen` takes a `CarminatDisplay&`**; other panels fall back to
  the library's fullscreen. ResistiveMap initialisers match `loadDefaults()`;
  `hybrid_batt` capped at 8 bars; bus-off log and probe comment corrected.

- **CAN pad routes** (`/api/can/pintest`, `/pads`) test the NVS pins the bus
  runs on, and say which. `/api/can/listen` and `/timing` keep refusing in
  the display role (it would drop the panel session) but no longer blame the
  library for it.

- **Rav4Emitter on-change** hashes the whole payload (was the first 4 bytes):
  byte 4 of 0x1E/0x28/0x31/0x58 now goes out at once. Test added, failed
  before the fix.
- **Board V reports real bus errors** (`twai_status_info.bus_error_count`).

- **`?` on glass**: typographic apostrophes (U+2019/U+02BC — every "п'ятий"),
  quotes, dashes and the ellipsis are mapped, emoji dropped, before the
  library's toAscii (`display/TextFold.h`, host-tested). Titles and
  notifications both. Seen on camera: "Vi: p'yatij test ok".
- **Long notifications** wrap at word boundaries and end in `..`.
- **Test hooks**: `/api/display/notify?title=&body=` (the phone's path),
  `/api/display/clear` (back to the media screen), and a web popup now closes
  itself after 3 s (`ms=0` keeps it). All seen on camera.

- **Macro windows now expire on devkit/c3**: `g_macros.tick()` runs from
  `loop()` when there is no scan task. Builds; not exercised live (no macro is
  enabled on the bench board).

- **setText's 8 characters are the panel's limit**, not a length byte: declared
  lengths 0x0E..0x20 all showed "ABCDEFGH" on glass. Long text needs the
  marquee or a fullscreen.
- **Next-track latency, measured**: iPhone ~1.0-1.3 s from the AMS command to
  the new title; firmware paints it ~65 ms later. What looked like 3-4 s was
  the camera (~1.5 s lag) plus the marquee opening mid-string.
  Fixed the marquee (restarts at the first character, holds 1.2 s) and cut
  SPLASH_SETTLE_MS 700 -> 300.

- **No key popup for track keys** (SrcNext/SrcPrev and the wheel) while the
  track splash is on: the splash is the feedback (owner's call). Volume keys
  keep their popup. Seen on camera: next track, no popup, splash at ~4 s.

- **Notifications are a fullscreen, not a one-row popup** — sender on row 1,
  body word-wrapped over rows 2-3, 6 s, then the media screen comes back.
  Seen on camera with two real notifications back to back.
- **Popup icons**: the default popup icon byte 0x09 lit i(TRAFFIC), AF-RDS and
  LIST on glass; 0x55 lights none (seen on camera). Default changed.
- **The Text-layout marquee wrote into an open popup's frame** (seen on camera):
  the Text layout no longer repaints while a popup is up.
- **Track splash** uses the OEM fullscreen geometry: three full rows.

## Log reviews

Which board logs (`Barbedx/megaopen-logs`) have been read, so the next review
starts after them. Newest at the bottom.

- **2026-12-11** (repo at `d0257f5`, last push 2026-12-09 17:03). Board
  `mo-4580` (the car), uploads 2026-12-01 .. 2026-12-09: `boot-00316`,
  `00318`, `00320`, `00322`, `00323`, `00325`, `00327`, `00329`
  (`coredump.bin`, not decoded), `00330`, `00331`, `00332`, `00334`,
  `00336`, `00338`, `00339`, `00340` (all `NNNN.log`, `flash-NN.log`,
  `status-NNNN.json`); `config/car.json`, `config/settings.json`; captures
  `cap/0607`, `0991`, `1183` (2026-11-29), `1311`, `1503`, `1631`, `1695`,
  `1759` (12-01/02), `2079`, `2143`, `2271` (12-03), `2335`, `2527` (12-07/09,
  up to `r2576.bin`). For the menu only: `[menu]` lines of every older boot.
  Not read: `mo-8428` (bench, last push 2026-11-07). Next review: `mo-4580`
  from `boot-00341` and captures after `r2576`. Findings: the 2026-12-11
  entries above (#292 menu, tyre check, crash, smaller things).
- **2026-12-11 (boost / PTC)**: the same captures again (`mo-4580/cap/0607`
  .. `2527`, up to `r2576.bin`), plus the climate sweep lines of `boot-00195`
  (2026-10-28). Nothing newer than `d0257f5` was in the repo.
- **2026-12-15 (Companion's settings lines)** (repo at `a48a929`, last push
  2026-12-15 20:18). Board `mo-4580` (2.0.1, Companion 2.0.1 on the DUDU7):
  `boot-02150` (`log-000000`, `log-end`), `boot-02151` (`log-000000` ..
  `000021`), only the `[app]` lines (544); `config/app.json` (first upload,
  19:55, `30cb534`), `config/settings.json` and `car.json` looked at for their
  dates only. Everything arrived from 19:55 on: the token was entered then.
  Not read: the board's own lines, `can-*.bin`, the blackbox dumps (seq 6, 7,
  8), `hu-*` (none yet: the branch with the app's own log is not installed).
  Next review: `boot-02151` after `log-000021`, `boot-02152` on.
- **2026-12-15 (engine diag / block poll, Companion 2.0.1)** (repo at
  `a48a929d`). `mo-4580`: `boot-02150` (log-000000, log-end), `boot-02151`
  (log-000000..021 whole; can-000157..226 = 18:54:48-19:14:42 UTC, decoded
  for 7xx ids only), `bb/000008-eng551-boot02151` (17:58:19-18:00:00 UTC,
  7xx ids), `bb/000006`, `000007` (7xx ids: none); every `cap/*` searched
  for 7E0-7EF only. Not read: the ring segments' other ids, `mo-8428`, the
  Companion's own log (none in the repo). Next review: `mo-4580` after
  `boot-02151` / `bb/000008`.
- **2026-12-15** (fix/companion-light-hold, the scene's flicker). Board `mo-4580` `boot-02151`
  (fw 2.0.1, poweron, ~86 min): `log-000000..000021.txt` read for `[link]`, `[app]` settings
  and gfx/lamp lines; the `can-000157..` captures not read. Next review: `mo-4580` after boot 2151.
- **2026-12-16 (#447 handbrake warning)** (repo pulled 17:24 local, last push
  `boot-02157/log-000001`). `mo-4580`: `boot-02151` (log-000000..021 grepped
  for `[drive]`/`[rule]`; can-000157..226 decoded for 0x5C5, 0x354, 0x181,
  0x215, 0x60D), `boot-02153` (log-000000 lines 1-220; can-000000..012, same
  ids), `boot-02155` (log-000000; can-000000..077, same ids), `boot-02157`
  (can only, same ids; logs not read). Seven rises of the old
  `drive_handbrake`, each at a standstill with the gas released. Not read:
  other ids, `before.txt`, `log-end`, `hu-851907/2026-12-16` (Companion's
  runs: grepped for «ручник» only, none), `mo-8428`. Next review: `mo-4580`
  `boot-02157` logs on.
- **2026-12-16 (the diagnostic page, `web/diag`)** (repo at `3abb293e`, the
  raw files up to 2026-12-16 17:26; later commits there are `LATEST.md`
  only). Read as data, not line by line: board `mo-4580`, capture sessions
  `cap/4383` .. `cap/5215` (boots 360..373, 1.23.x) and ring boots
  `02151`, `02153`, `02155`, `02157` (2.0.1 / 2.0.2), each with its log
  (`02150`: its log only);
  `hu-851907/2026-12-16` (both runs); `config/car.json` (its head only);
  the names of everything else. Not read: `bb/*.bin` (`MOBB1`), `coredump.bin`
  files, `status-NNNN.json`, captures before `cap/4383`, `mo-8428` (bench).
  Findings: the two 2026-12-16 entries above (the logs as data; the key rows).
  This was not a fault review: the next one still starts where the
  2026-12-16 reviews before it ended.
- **2026-12-17** (log audit #458, sizes and volumes only, not a fault review).
  Board `mo-4580`: `boot-02155` `log-000000`, `log-000005`, `log-000010`
  (tags tallied), `can-000040.bin` (decoded with `tools/can_dump.py`: ids,
  rate); the file sizes of every 2.0 boot folder (`boot-02121` .. `02157`)
  and `bb/`. `hu-851907/2026-12-16`: file sizes only. Not read: the other
  segments of those boots, `bb/*.bin`, the hu logs' text, `mo-8428`. Next
  review: as the 2026-12-16 one left it; for #458, the first 2.0.4 drive
  (the engine watch's share of the CAN ring).
- **2026-12-17** (#467, after 2.0.4/2.0.5 in the car). `hu-851907`: runs
  `2026-12-16/run-20261216-160353`, `-165233`, `-172826` (journal and codes
  lines only) and `2026-12-17/run-20261217-122114` `log-000..002` (to
  12:23:21). `mo-4580`: `boot-02155`, `02157`, `02159` (`0x5C5` b7 fuel,
  `0x715` b3/b4 only), `boot-02163` `can-000000..4` whole (engine reads
  4.3 Hz; `14 FF 00` at 12:23:10 answered `54`, then `17 FF 00` → `57 00`;
  `0x551` b3 `04` 12:22:42 → `00` at the restart). Not read: the board logs
  of those boots, `boot-02161`, the GPS CSV (none uploaded yet). Next: the
  2.0.5 run's later pieces and the drive's `gps-*.csv`.
- **2026-12-17 (the page's body events, `web/diag/js/body.js`)** (the local clone at
  `9b45cb4c`, pulled 12:49). Board `mo-4580` `boot-02163` (2.0.5), `can-*` whole, read as
  data: ids 0x60D, 0x35D, 0x625, 0x551, 0x1F9, 0x651, 0x354 field by field against the X84
  matrix, and the first and last frame of every id. The end of the drive: stop 12:44:48.8,
  START pressed 12:44:49.6, +APC off 12:44:49.9, engine off 12:44:51.1, the card gone
  12:44:51.1, ABS/ESP's last frame 12:44:55.9, SERV off and the driver's door open
  12:44:55.96, door closed 12:45:00.7, boot and doors locked 12:45:03.2 / 03.4; the engine
  ECU, UCH, UPC and the cluster still sending at the ring's end (12:49:03), with the app's
  reads on 0x7E0 / 0x7E8 to the last frame. Not read: the board's and the app's logs of that
  boot, the engine replies' content, other boots. Not a fault review.
- **2026-12-17** (#469, fault review: misfires, codes, the motorway; method in
  `docs/diag/METHOD.md`). `mo-4580`: `boot-02151` log (the `[diag]` lines),
  `02155`, `02157`, `02159`, `02161` CAN rings whole (0x7E8 replies, 0x551,
  0x181), `02163` CAN ring to `can-000033` (12:33:50) + `log-000000..2`
  (`W`/`[diag]`/`[obd]` lines). `hu-851907/2026-12-17/run-20261217-122114`
  `log-000..002` (to 12:23:21). Found: 16.12 16:25:16 and 16:26:29 MIL
  blinking ~16 s each at warm idle (750 rpm, 0 km/h, no request to 0x7E0
  then), stored `0300`/`0301` (`DB`, `FF`), cleared 16:29:35; 17.12 `2502`
  back at 12:25:23 (27 s after the start that followed the 12:23:10 clear),
  `0638` not back; no `A6` flag, MIL off, no limp flag to 12:33. Not read:
  `bb/*.bin`, `boot-02151` ring (no engine reads then), GPS (no `gps-*.csv`
  in the repo yet). Next: `boot-02163` from `can-000034`, the run's
  `log-003+` and `gps-*.csv`.
- **2026-12-17** (#469, wake / sleep of the bus, the owner's "ESP does not
  fall asleep"). `mo-4580` CAN rings `boot-02151` (from uptime 3949 s),
  `02153`, `02155`, `02157`, `02159`, `02161`, `02163` to `can-000107`
  (12:49:02): per-second frame counts from STATS, `0x60D` acc/on/doors/lock,
  `0x551` state, the diagnostic ids; the boots' first and last log lines and
  `*-end.txt`. Found: every power-on boot starts with the engine already
  running (nothing before the unlock is recorded); ESP frames (`0x284`,
  `0x285`, `0x2A0`, `0x0C2`, `0x354`, `0x374`, `0x244`, `0x684`) stop 1–3 s
  after `0x60D` acc goes 0 and stay up while acc is 1 (16.12 16:34:29 →
  16:47:20); the polls go on after locking (Findings above). Not read: the
  `hu` logs' screen/sleep lines, `bb/*.bin`. Next: the first boot after
  12:49 today (does `02163` go on or a power-on boot come).
- **2026-12-18** (#469, A/C and demisting). `mo-4580` CAN rings `boot-02151`,
  `02153`, `02155`, `02157`, `02161`, `02163`, `02165`, `02167`, `02169` whole
  (A/C request, command, UPC state, pressure, evaporator, outside only;
  `docs/diag/METHOD.md` section 7). Found: the compressor ran on 16.12
  17:16:48-17:20:36 and 17.12 12:25:51-12:44:49, at 3-5 C outside; no request
  in the other boots. Not read: the engine and the codes of 18.12, `02159`.
  Next: the fault review of `boot-02163` from `can-000034` and of 18.12.
- **2026-12-19** (#469, outside temperature against the A/C, every capture).
  `mo-4580/cap/0260` .. `5215` (the v1 pieces `-01`.. joined to their `-00`)
  and the rings of every 2.0 boot: `0x60D`, `0x35D`, `0x374`, `0x625` only;
  `status-NNNN.json` `out_temp`. Found: lowest outside -6 C (first
  2026-11-29 19:37:22, again 12-13 19:38:38); lowest request and compressor
  (`0x625`) -5 C, 2026-12-01 20:47:36-20:47:46 (`cap/1311/1385`), two bursts of
  3-4 s; no request at -6 C. This corrects the 12-18 entry's "3-5 C", which
  covered 15-18.12 only. Not read: the other ids, 51 captures have no clock.
- **2026-12-19 (cabin temperature, checkout 0a15008d0).** `mo-4580`
  `boot-02171/can-000000..000017.bin` replayed through the page, inspecting
  0x744/0x764, speed, ignition, rpm, temperatures and trip bounds.
  Searched this boot's log-*.txt only for poll/diagnostic mentions.
  No other boots, captures, HU runs, GPS or blackbox reviewed here.
  Next for this check: boot 02171 after can-000017 or later boots.
  The general fault review remains open.
- **2026-12-20** (#469, Check Injection of 2026-12-19). `mo-4580`
  `boot-02165` .. `02177` CAN rings (0x7E8 replies, 0x551, 0x181, 0x625, 0x60D)
  and their `[diag]` lines; every capture since 22.11 for engine stops only
  (`0x551` b3 bit 2, `0x181` b5 bit 7, requests to 0x7E0); the app's log of
  19.12 around 18:04 and 18:15. Found: `0638` (DF079). 18:04:19, 0.5 s after
  the engine stopped, the ECU stored status `E1` (springs check); the next
  start (18:15:21) ran in limp mode, `21 A7` byte 13 bit 1 «Flag lié à panne
  ressorts» = 1 (DDT: "permits the degraded mode at key on"); gone at the start
  of 18:18:05. The same fault at a stop: 9 more since 25.11, 6 of them in the
  captures of 1.x, 7 with no request to 0x7E0 within -5..+10 s. Not recorded:
  18:04:52-18:15:21 (no key-on, no crank of the faulty start). Not read: the
  `bb/*.bin`. Next: the first drive after 2026-12-19 19:18.
- **2026-12-20** (#488, second opinion by Codex / Astra on the throttle, 0638).
  All 40 engine stops since 22.11 (9 with positions) and every 0x7E8 reply of
  boots 2155-2177; reports `D:/mo-build/astra488/work/report.md`, `report2.md`.
  It corrects the entry above: at 19.12 18:04 the flap (it OPENS to its rest
  position) had not reached the rest band 0.94 s after the stop, first seen
  there by 2.84 s; clear stops from the same start were there by 0.39 s and
  0.17 s; 18.12 20:20 (0.36-0.64 s) overlaps the clear ones. "Sticks" and
  "carbon" are not shown. The flag came before limp mode in every new case
  (10 of 10), E1 10 min 50 s before the limp start. MAP, boost and pedal show
  no lasting fault. The motor's voltage and current and the 5 V feeds are not
  in any reply. Not read: the `bb/*.bin`. Next: the first drive after
  2026-12-19 19:18.
- **2026-12-21** (#515, the alternator, for the page's health panel). `mo-4580`:
  all 61 units with CAN (22.11 - 20.12, 53 drives) for `batt_v`, rpm and the
  charge lamp; the last 14 units (16.12 - 20.12) for every 0x7E8 `57` reply
  and `21A0`; `hu-851907` 16-20.12 for the `poll: blk_engine codes` lines.
  Found: the Findings entry of 2026-12-21. Not read: `bb/*.bin`, 0x215, the
  drives after 2026-12-20 16:35. Next: the first drive after that.
- **2026-12-21** (one cause for 2502, 0638 and the network message?). `mo-4580`: every record with
  CAN, `cap/0260` .. `5215` and `boot-02151` .. `02184` (to 21.12 20:11:53), for 0x215, 0x625, 0x551,
  0x181, 0x354; every ISO-TP message on 0x7xx of the 2.0 rings (all ECUs, 16.12 16:09 on); the
  `[can2]` lines of the 2.0 boots; `hu-851907` for the `poll:` lines only. Found: the Findings entry
  of this date. Not read: `bb/*.bin`, the 7xx ids of the 1.x captures, 51 captures with no clock, GPS.
  Next: the first drive after 2026-12-21 20:12.
- **2026-12-22** (the media rows and the cover; a blobless clone at `8b778fa`,
  last push 2026-12-21 20:16). `mo-4580` `boot-02150` .. `02184`: every
  `log-*.txt` grepped for `[media]`, `[ui]`, `splash`, `[app]`, `art`,
  `cover` (found: only `[media] source:` / `hu frames`, and which screens
  were up); `hu-851907` 16-21.12, every run's `log-*.txt` grepped for media,
  cover, track, spotify (found: nothing, Companion logged none of it);
  `config/settings.json`, `app.json`. Not read: the CAN rings, `bb/*.bin`,
  GPS, the lines of other tags. Not a fault review. Next for this topic: the
  first drive with the branch's builds, the `media:` and `[media] track` /
  `cover` lines.
- **2026-12-22** (diagnostic audit: who is polled, what is recorded; clone at
  `8b778fa`). `mo-4580` `boot-02151` .. `02184`: every CAN ring whole, bus 0,
  ids 0x700-0x7FF reassembled (requests and replies per ECU and service,
  rates, gaps over 3 s, every `57` reply), `0x551` state, `0x354` speed; the
  first three segments' unclocked part; `can-end.txt`, `before.txt` of 02163,
  the `[boot]`/`[usb]` head of 02183. `hu-851907/2026-12-21`: the `poll:`,
  `renscan:`, `stop-record`, `cloud:` lines. `config/app.json` and its
  history. Found: the Findings of this date. Not read: `bb/*.bin`, GPS, the
  board logs' other tags, `cap/*` of 1.x, the hu logs of 16-20.12 beyond the
  `poll:` lines. Not a fault review. Next: the first drive after 2026-12-21
  20:12.
- **2026-12-22 (2502 with the engine stopped)**: Companion's own log only,
  `hu-851907/2026-12-22`, runs `195900`, `201908`, `205925`; only the `poll:`,
  `stop-record` and `renscan:` lines. Stops about 20:12:26, 20:52:31, 21:09:12:
  2502 = `6E` at 20:12:27, 20:52:37, 21:09:26; running, `4E` at 20:34:35,
  20:58:18, 20:59:26. After the clear at 20:56:31 it was back as `6E` at
  20:57:18. Not read: the board's logs, the CAN rings, the other lines of
  these runs. Next review: these runs' other lines, then the runs after
  `205925`.
- **2026-12-22 (the silent blocks)**: mo-4580 boots 2155, 2188, 2190, 2192, 2194
  (the last one as far as segment 30: still being sent), only 0x742/762, 0x74D/76D,
  0x745/765, 0x744/764, 0x74B/76B, 0x60D and 0x551 of the CAN rings;
  hu-851907 of the day: `poll:`, `coverage:`, `renscan:`, `start:`. Found: the
  Findings of this date. Not read: the other ids, the board logs' other tags.
  Next: the first drive on the release with `fix/silent-block-session`.
- **2026-12-23 (the climate's sun sensor)** (repo at its last push, 2026-12-23
  23:26). `mo-4580`: every capture with a `61 C1` reply (`cap/2143`, `2271`,
  `boot-02151` .. `02204`), only `clim_sun`, `cabin_temp`, `sun_lux`, `out_temp`,
  `clim_air_set`, `clim_evap`. `hu-851907` 21-23.12: the `blk_climate` lines only.
  Not read: everything else. Next review of this sensor: the first records in
  daylight after `boot-02204`.
- **2026-12-24 (the refuel «not noticed»)** (repo at its push of 15:48).
  `hu-851907/2026-12-24/run-20261224-153950` (`log-000` .. `009`: `journal:`,
  `update:`, `usb`, `poll:` lines), the `update:` / `journal:` lines of 22-23.12;
  `mo-4580` `can-*.bin` of `boot-02151` .. `02206` (up to `can-000198`), only 0x5C5
  byte 8 and 0x181's rpm. The refuel was found: stop 15:41:57 at 27 L, start
  15:45:23 at 59 L from the first frame, card at 15:46:23 (the settle minute),
  confirmed by the owner at 15:48:08. Fixed: a rise of 20 L or more is said 10 s
  after the start (`journal/Detector.kt`). Replayed over these boots (6.1 h with
  the engine running): this refuel only. Not read: the other ids and lines.
- **2026-12-28 (does the car's board fall off USB as the bench's does)** (repo at `2cce4a0`, push of 21:07). `mo-4580` `log-*` of boots 2188 ..
  2224 (19, even numbers only, 2.0.15; 11.6 h of uptime logged), `hu-851907` 22-28.12 (26 runs, 13761 lines, 11.4 h with the link up): only
  the `usb`, `usb link:`, `board HELLO`, `[usb]`, `[link]` lines and what stood around each loss. 18 losses ended with a new boot: each came
  with the head unit going to sleep (radios off about 6 s before) and nothing in the app's log until it woke: no sign of the bench's hang.
  9 losses with the head unit awake, the same boot after, back by itself in 0.3-2.9 s: the bus itself gone about 2 s on 22.12 20:33:59, 23.12 19:05:32,
  24.12 14:56:52, 27.12 20:26:47 (two bus resets, then a new address); only the link opened again on 22.12 20:01:53, 20:52:46, 22:03:13,
  24.12 15:46:06, 27.12 20:28:13. Cause of the nine not looked for. What the logs cannot tell: a hang while the head unit sleeps (the board
  loses power too), and the board's last lines before a power loss. Not read: every other tag, the CAN rings. Next: boots after 2224.
- **2026-12-30 (tilt, #741)** (repo at `b177fcb9f`, 2026-12-29 22:18). Board `mo-4580`: the last 1100 CAN files, 2026-12-27 12:55 .. 2026-12-29 22:13 (from `boot-02212` `can-000252.bin`), only
  0x2A0 and 0x354; every fourth CAN file of all boots and captures, only for 0x75E. `hu-851907`: the GPS tracks of 2026-12-20 .. 12-29. Not read: the logs themselves. The next general review is not moved by this one.
- **2026-12-31 (the evaporator, form #743)**. `mo-4580`, `boot-02153` .. `boot-02244` (16-30.12), `can-*.bin` only, ids 0x374, 0x551, 0x625, 0x744, 0x764.
  Not read: the text logs, the other ids. Finding: the 2026-12-31 entry on `clim_evap` above. Next review of this question: a drive in warm weather with the A/C on.
- **2026-12-30 (#744, the head unit's brightness)** (repo at the push of 2026-12-29 22:18). `mo-4580` `boot-02206`
  (from `can-000212`) .. `boot-02238`: ids 0x645, 0x625, 0x60D, 0x35D only; `hu-851907` 2026-12-20 .. 12-29: the
  `settings set` lines of brightness and day/night only; both searched whole for `bright:` (none). Not read: the rest.
  2026-12-31: the same, extended to the push of 2026-12-31 16:11: the `settings set` lines, 0x645, and every `61 C1`
  reply of 2026-12-15 .. 12-31. Next review of the brightness: the `screen:` lines of the first drives with «Яскравість екрана».
