# Changelog

Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Versions follow
`MEGAOPEN_VERSION` in `src/Version.h`.

## [Unreleased]

## [2.1.5] - 2026-12-31

Companion only: the board stays on 2.1.1 (no board image in this release). In short: the head unit's screen by the light outside, and the evaporator's temperature beside the A/C's gas pressure.

What was checked: unit tests on recorded drives (a dull day, the lamps on by day, a tunnel, dusk, night, the dimmer turned) and the emulator with a stand-in board. **Not run on the head unit yet.**

### Added
- **The evaporator's temperature in the A/C's row** of the small picture with the car (the launcher's slot, the portrait overview, PiP), beside the gas pressure. While the compressor works it falls to about 3° in half a minute and stays; it rises within seconds once the compressor is off. In the cold it may be low without the compressor too, so read it together with the blue row. No value or an old one: «—». The climate unit sends it by itself: no new requests to the car.
- **The head unit's screen by the light outside** (Settings › «Яскравість екрана», on by default): by day at the full whatever the lamps do, by night by the dash dimmer, slowly from one to the other at dusk. Day is the climate's sun sensor or the sun's height by the clock and GPS. A brightness set by hand stays until dusk or dawn, a turn of the dimmer at night, or the next drive. No board, or nothing known: the screen is left alone. Needs the permission «Зміна системних налаштувань» once (Settings › Дозволи); until it is given, the board's own «Екран ГУ за реостатом приладів» works as before.
  Known: a short touch of the brightness slider in the first 20 s after the board appears, or within 8 s of the position lamps switching, is taken for the head unit's own write and put back; dragging the slider, or setting it again later, stays.

## [2.1.4] - 2026-12-31

Companion only: the board stays on 2.1.1 (no board image in this release). In short: the board's settings are on GitHub again, both ways.

What was checked: unit tests with a stand-in board and a stand-in GitHub. **Not run with a real board, nor in the car yet.**

### Added
- **The board's settings are on GitHub again, both ways**, through Companion (no board update needed): `<board>/config/settings.json`. A change on the board or in the app goes into the file; an edit of the file reaches the board when it is on USB (at the connection, then every 10 min), only the keys that were edited. The first run writes the board's own settings over the old file. The same key changed on both sides: the board's value stays, and the log says so. An edit made while the app writes the file is merged, not overwritten. A broken file is left as it is, nothing is synced until it is mended, and «Хмара» says so. An unknown key or a wrong value is dropped with a log line. Not in the file: the radio's code, the USB page's address, the recovery WiFi's password, and what needs the board's restart (the panel's type and role, the head unit's protocol and speed). The switch in «Хмара» is the same as for the app's settings.

## [2.1.3] - 2026-12-30

Companion only: the board stays on 2.1.1 (no board image in this release). In short: the car's tilt in the small picture with the car.

What was checked: unit tests and the emulator with a made-up sensor (level, a climb, a descent, both sides, no data). **Not run in the car yet, and that this head unit has the sensor's chip is not confirmed**: its firmware has the driver (LSM6DSL / LSM6DSO), which does not prove the chip.

### Added
- **The car's tilt** in the launcher's slot, the portrait overview and PiP: the car from the side and from behind on its slope, the degrees under each. Drawn twice as steep as it is, the number is the true one. From the head unit's own accelerometer, less what speeding up, braking and turning do (the board's speed and yaw rate). No sensor, no readings, or moving with no yaw rate: dim and «—».
- **«Тут рівно»** (Settings › Огляд, or a tap on the tilt): the zero, taken standing on level ground. No angle before it. The car's axes are found from the driving.
- **In the app's log**: the head unit's sensors (name, vendor, type), whether readings come, and a tilt line a minute on the move.

### Changed
- `yaw_rate` is no longer a hypothesis: + is left, proven against the GPS course (board source only; it goes with the next board image).

## [2.1.2] - 2026-12-29

Companion only: the board stays on 2.1.1 (no board image in this release). In short: what may stand behind the UCH's code 9500.

What was checked: unit tests and the page with made-up data. **Not run in the car yet**, and where the signs are in the reply is **not confirmed** for this UCH's program: they are by DDT's file for its version (`UCH_84_J84_05_00`), but no such reply of the car was seen yet.

### Added
- **The steering lock's eight signs in «Діагностика»** (UCH › «Несправності» › «Замок керма»): position unknown, antiscan, the lock and the UCH not knowing each other, major and minor internal fault, the actuator, the supply voltage, an inconsistent message. The UCH has one code, 9500, for 59 signs; these are the eight the app did not read. Read only. The app also reads them by itself after the UCH's codes (at the start, while 9500 is there and once after it) and logs their names. A reply of another length than DDT's is not decoded.

### Security
- **The key's code in the same reply goes nowhere**: the signs are cut out as the reply arrives and the rest is wiped, so the code is not on the screen, in the log or in the uploads. The board blanks that reply in its records since 2.0.4; an older board is not asked. Any other request for that reply is refused as before.

## [2.1.1] - 2026-12-28

Board and Companion: both change (the board in the car is on 2.0.15; Companion updates it over USB). In short: the front fogs' test (two buttons), the board voltage beside the picture in place of the track's time, the air conditioning in the small view of the car.

What was checked: unit tests; the fog test's board part also on the bench with a simulated car. **Nothing of this release was run in the car yet**: whether the fogs light, the look of the voltage on the real display and the air conditioning's row are to be seen there. The fog test is for a standing car only.

### Added
- **The air conditioning in the small view of the car** (the launcher's slot, the portrait overview, picture-in-picture; #697): asked for (the snowflake), the compressor switched on, the gas pressure in bar. Blue while the compressor works, a yellow frame while it is asked for and stands, «—» with no data. The board gives the signals, the pressure is from the engine's `21 A0` the app reads already.
- **The board's version in the panel menu**: Service › Firmware, read-only.
- **«Тест протитуманок»** in Service: the front fogs on for 20 s on a standing car, two ways to compare: the UPC's own output test, and the board repeating the UCH's 0x60D with the fogs asked for (needs board 2.1.1; the owner's exception to «the board only listens», form #688). Both write the frames to the log. The OBD adapter's switch goes back as it was, after a lost link or a killed app too. Not yet run on the car.

### Changed
- **The street screens show the board voltage left of the picture** (`13.4V`) in place of the track's time; the time stays on the picture «media» and on «box_media_time».

### Fixed
- **No text over the picture on the street screens**: the track's length («/2:31») was drawn into it.
- **The indicators' raw currents (`ind_cur_l` / `ind_cur_r`) were on the wrong sides** in Companion: on the owner's car the UCH gives them crossed against DDT's names. The arrows and the indicators' faults are unchanged.

## [2.1.0] - 2026-12-27

Companion only: the board stays on 2.0.15 (no board image in this release). In short, against 2.0.19: actuator tests and resets in «Діагностика», a new 3D view with graphics settings, the street map, «Гра», the refuel window.

What was checked: unit tests and the emulator. On the owner's head unit rc3 ran and its graphics test was read («Низька» and «Середня» hold 30 fps in the test's small picture; «Середня» over the whole screen gave 7-12 fps in dark scenes); «Авто» was corrected after that and has not been there yet. **No test and no reset of «Діагностика» was run on a real block yet.** Not in it: the roof, writes to blocks, a stop for the windows' test.

### Added
- **Actuator tests in «Діагностика»** (rc3): a block's «Тести виконавчих механізмів», as in pyren; the engine's has the motorised throttle (AC027, `30 25 00 05`). Armed and standing, the ignition on, the engine stopped; the block's answers are shown while the test runs. Not yet run on a real block.
- **Resets in «Діагностика»** (rc10): the fault memory of every block and the engine's learned values («Запрограмовані значення», `11 FF`), armed and standing. The confirmation says that `11 FF` erases everything learned at once and cannot be put back; the throttle's stops, the pedal, the idle, the mixture and the flywheel are read before it, kept, and compared after. Not yet run on a real block.
- **The engine's OBD tests of the catalyst and the oxygen sensors** (rc11): SC006, SC007 as pyren runs them, with the block's conditions, phase and result. For S3000 10088 the start is from its DDT file. Not yet run on a real block.
- **DDT screens in «Діагностика»**, to read only: 1213 screens of the Mégane II's blocks, the file picked by the block's version (a warning when it is not exact), live values. Buttons that change something are off, with the reason beside them.
- **Nothing else is written** (rc10): configuration, the VIN, injector codes, cards, the airbag, pyren's other scenarios, DDT's writes and the other resets are off (what a scenario shows is in the block's lists of states and parameters). The page does not offer them, and the app lets out only reads, the exact clears (`14 FF 00`; `14 40 00` and `14 FF FF FF` where the block has them; since rc11 no `14` that wipes a gearbox's learned values), the engine's `11 FF` and the tests' requests exactly as the base has them (`docs/BACKLOG.md`, «The writes of «Діагностика»»).
- **A refuel is noticed at once** (rc2): 20 L or more is asked about 10 s after the start; the window stays 15 s, a tap on it opens that refuel's card in the car journal (#640).
- **Twelve effects, each with its own switch** in Settings › Graphics › Manual and its own pair of pictures in «Тест графіки» › «Ефекти»: the asphalt's grain, its relief, its uneven gloss, ambient occlusion, soft shadows, light scattered in lamp glass, the reflection in the wet road, the light of water, the light round the outline, light cones in the haze, the glow, the film tone mapping.
- **Scenes «Нічний дощ» and «Набережна»**: rain, puddles with rings, street lamps; water beside the road and its light on the car.
- **The car's lamps and the street's light the road**: headlamps throw two beams with a cut-off, the tail and brake lamps redden the asphalt, streaks in puddles. By the car's real state, in every dark scene; simpler lamps on «Низька» and «Середня».
- **Paint with metal flakes**, darker where it turns away, clear lacquer over it.
- **A light model of the car** (about half the triangles) for «Низька» and «Середня»; «Модель авто» in Manual.

- **A world beside the road** while the car drives: a town, a suburb, a motorway or a wood by the speed; with the street map's file and GPS, by the road's class, its houses, bridges and tunnels. «Світ обабіч дороги» in Manual, a pair of pictures in «Ефекти».
- **The real town in 3D**: with the street map's file and GPS the houses, streets, kerbs, lawns, lamps and trees round the car are the map's own; the car keeps to its lane between the fixes (`CityWorld.kt`).
- **«Гра»**, a section of its own: three laps against three cars on twelve made-up tracks in the owner's car, by touch, with the scenes and graphics of Settings › Graphics; best times kept (`docs/design/game.md`).
- **Scenes «Тунель», «Синтвейв», «Зима»**: lamps running over the car, a neon grid with a striped sun, falling snow.
- **The street map** (`docs/design/street-map.md`): a round map over the 3D car and a big one, tilted, with houses in 3D, turned the way the car goes; dark with the lights on. Mazowieckie, without the internet: the 143 MB file comes once, by Settings › «Карта», or from a USB stick.

### Changed
- **Russian texts of the diagnosis** (rc3): the tests' condition said «ignition off»; it is on, as in the English text.
- **Texts** (rc2): the car journal says the app itself sends the entries to GitHub; the misfire hint gives today's reading pace. An rc's Android version code is its own, so rc2 goes over rc1.
- **«Авто» raises quality by itself** where the head unit has room, remembers what it found, and gives a step to the heat. A parked car in a living scene (rain, water) draws 20 frames a second after a minute.
- **The car is loaded once**: its mirror image is the same model.

### Fixed
- **«Авто» gave away the picture for nothing** on the owner's head unit: it took the wait in the GPU's queue (50 ms at a steady 30 fps) for load, went to the lowest level in every scene and never remembered one. It goes by whether the frames come in time now, stops at the first level that holds 30 fps, remembers it, and lowers the resolution down to half before it takes effects away. A level it settled on still gives way to a new load (navigation beside, a heavier scene) and comes back when the load is gone. The `gfx` log lines carry `late=`: the late frames of the last two seconds.
- **«Вулиця вдень» looks like a day**: a blue sky, sun on the houses, far less haze; the headlamps hardly show in it.
- **The turned view no longer goes into trees, houses or a tunnel's wall**: the camera comes closer to the car and slowly goes back (`world/Solid.kt`).
- **No old streets round the car** when GPS has been silent for 15 s, and none of the demo's after the demo ends.
- **«Експозиція» in Manual went the wrong way**: more is lighter now. A value already chosen is turned over, so the picture stays as it was.
- **«Налаштування» in the side menu is one word again.**
- **An rc put on from a file over an older release took itself for the final** and would not have been offered it.
- **Side lights lit the car from the wrong side** in four scenes.
- **A stopped «Тест графіки» lost its report.**

## [2.0.19] - 2026-12-24

Companion only: the board stays on 2.0.15 (no board image in this release). Checked by unit tests and in the emulator; **not yet checked in the car**.

### Added
- **The sun sensor and the climate's setpoint on the overview** (Companion): the sun (`clim_sun`, W/m²) under the cabin and outside temperatures over the car (portrait, the launcher's slot); a swiped page «Клімат» there: the cabin, the setpoint, outside, the sun, the engine's temperature, the heater; in the wide overview a set «Клімат»: the cabin, the setpoint, outside, the sun, each with its graph. The set is on by default; with a choice of sets already stored it is switched on in Settings › Overview. Both values were read already (`21 C1`, `21 90`): nothing new on the bus. No value reads «—», the dark reads 0.

### Fixed
- **The coolant's degree sign was cut off from 100 °C** over the car (portrait, the launcher's slot): «120» instead of «120°».

## [2.0.18] - 2026-12-23

Companion only: the board stays on 2.0.15 (no board image in this release). Checked by unit tests and on the car's records; **not yet checked in the car**.

### Fixed
- **The steering, the UPC and the UCH were not read**: they are silent outside a diagnostic session. A silent block is now read again inside its own `10 C0`. After the engine stops the UPC, the roof and the ABS are asked first, the steering last; a block that had no turn is said as "not read" and goes first the next time. Whether the steering answers with the ignition on before the start is still to be seen.
- **The UCH's stored faults were seen nowhere** (DF027, the outside temperature sensor's circuit): this block tells faults by flags. They are now on its page in «Діагностика», in the block list and on the overview.

### Added
- **The UCH's outputs to the cabin heater's relays in the log** (`21 12`, once a second from a cold start until the heater is off): which of CTP 1-3 is on at 300, 600 and 1000 W. These are the UCH's outputs, not the relays' contacts. No new screen; `tools/drive_chart.py` draws them.

## [2.0.17] - 2026-12-22

Companion only: the board stays on 2.0.15 (no board image in this release).

### Fixed
- **«Діагностика» hid fault codes** (Companion): a code its base does not have (the engine's 2502, the alternator) was dropped, so the page said "no faults" while the overview counted one. Every code the block gives is shown now: named by the base, else by DDT, else by its number with «назви в базі нема». A known code whose status byte the base has no wording for, and several faults under one code, are shown too. «Несправностей немає» only on a reply that is an empty list; a failed or broken read says it was not read.
- **The overview's fault line names the code**: «Двигун: збережено 2502, генератор», with several the first and «і ще N». A code only stored, with no lamp, comes after the permissions, the journal, the scan and the update, and no longer hides them.
- **2502 with the engine stopped is not a fault present now**: an alternator that does not turn does not charge. The overview says «збережено»; «Діагностика» keeps the block's own status with a note. With the engine running it is shown as before.
- **920F of the UPC is said as what it is**, a wake-up record and not a fault (DDT), in «Діагностика»; the overview has no line for it.
- «Фонове читання», the journal and LATEST.md name every block's codes and say when there is no name; the log page no longer says "no codes" on a line with a count but no list.
- **The oil level was shown of 15; the cluster's scale is 8** (Companion, DDT `DisplayedOilLevel_84`, 0x715): the compact overview says «/8», 0 is a warning («! 0», yellow), 15 is «no data» («—»). The car's journal and LATEST.md take 15 for no reading too, not for a top-up.

## [2.0.16] - 2026-12-22

Companion only: the board stays on 2.0.15 (no board image in this release).

### Added
- **The roof block (UCT, 0x74B) by its own DDT file** (`UCT_E84_SERIE_3`), in Сервіс › «Фонове читання» › «Дах (UCT)»: each fault code by name, there now or stored; the conditions of a roof movement that are not met; the block's mode and its global error; the roof's cycles without an error. Read twice a drive, at its start before the car moves and after the engine stops: `17 FF 00`, `21 0F`, `10 C0`, `21 04`, reads only. The conditions, the mode, the global error and the cycles are marked «ще не перевірено на машині»: the car's block is version 0004, the file describes 0000-0002.
- **The roof's read in the log**, with the raw replies of `21 0F` and `21 04` (`poll: blk_roof read: ... raw 210F: ...`), to check the values after a drive.

### Fixed
- **The roof's fault codes were not read in the car** (2.0.15, 22.12 20:12:29: `17 FF 00` refused with `7F 17 80`, not in this session): the read is asked again after a plain `10 C0`.

## [2.0.15] - 2026-12-22

Board and Companion: both change (the board in the car is on 2.0.9; Companion updates it over USB). In short:

- **The car's blocks are really read in a drive.** The engine, the climate and the UCH all the time, moving too; ABS / ESP, the steering, the roof and the UPC at the start of a drive and after the engine stops. The cluster and the airbag stay off.
- **The cabin temperature stays on the climate screen** the whole drive: it no longer comes and goes.
- **When each fault code came and went**, for every block, with the time; the engine's codes every 5 s.
- **«Що записано за останню поїздку»** in Сервіс › «Фонове читання»: after each drive, what every block gave and where the gaps were.
- **Reading never waits for a standing car**; only clearing faults, writing and commands do.
- The media screens: no doubled rows, the cover shows on the profile screens.

After the update switch «ABS / ESP» on in «Фонове читання» if it is off (a stored switch is not overwritten).

### Fixed
- **The temperature on the climate screen came and went** (owner, 2026-12-22): the climate's values are the app's reads (`cabin_temp`, `clim_set`: no such value on the bus), the board hides one 30 s after its last update, and the app stopped updating 30 s after its last good read, so they went about a minute into every stretch of driving and came back at the next stop (mo-4580, 19.12: nine times in 36 min). Now the read goes on moving, and the last known value is held steadily for 2 min through refusals, silences and the ECU's "no value" (never cleared and shown again); it goes once only when the read has really been away that long.
- **The climate's session storm** (mo-4580, 21.12 19:58:34-20:11:15: 8 700 `10 C0` / `10 81` pairs, 11 a second): when the car moved off between the cabin read and the panel read, the app opened and closed the climate's session without end; the blocks after it in the queue waited. The pending step ends now.
- **«Діагностика» opened on the move stopped the engine's record** (21.12 19:37:24, 21 s): on the move the engine's reads go on beside the tab and its scan.
- **The page's codes lane did not read the app's `codes N, now M` lines** (since 2.0.9).
- **The same words on two rows of the media screens** (owner, 2026-12-22): a single's album is its title, so `box` ran the title on rows 1 and 3 and `street` ran «artist - title» over «title». The three texts now reach every media screen distinct (`src/media/TrackFields.h`): an artist that repeats the title and an album that repeats the title or the artist are dropped, the row is empty. The street screens' first row is `{media.sub}`: «artist - album» or the one there is, no bare « - ».
- **The board no longer writes its flash in the middle of a USB transfer** (#456): settings, the odometer, the quick power-on count and the blackbox wait for a pause on the link (30 ms), at most 1 s (a blackbox record at most 10 s in all), so a power cut costs no more than that. The heartbeat's `[usbbus]` line counts the waits.
- **The climate's and the UCH's DDT files were opened anew on every pass** of the background reading (Companion, about 0.5 s each on a head unit): once now (#442).
- **The cover never showed on the screens the car uses** (the profile screens `street`, `box`, …): no built-in screen named `scene:cover`, and a profile's own pane never got the cover's bits (only the firmware's pane, which those screens replace). `box` and `box_media_time` now start with the cover over the cassette while the track has one; without one, the cassette as before.

### Added
- **No read waits for a standing car** (owner, 2026-12-22: "the check for a standing car is only for a write"): values, fault codes, freeze frames and the plain `10 C0` session a read needs go at any speed, in the app's poller and in «Діагностика» (its «Сканувати авто» is no longer greyed on the move). The board never held a read back (its gate asks for a standing car only for a clear, a write and commands: unchanged, now pinned by a test).
- **The climate all the drive**: its session is kept open moving too, so the cabin temperature and the panel's state are read every 5 s (mo-4580: this ECU answered 2 of 382 cabin reads on the move without the session, 373 of 373 with it on 15-16.12). A refused session is asked again after 30 s, doubled up to 5 min.
- **Every block's fault codes in a drive** (the diagnostic audit). The climate's and the UCH's are asked `17 FF 00` once a minute, all the drive. ABS / ESP, the steering, the roof and the UPC are asked by event, never on a schedule in the drive: once at the drive's start (the first link after the board's power-on, the engine running or not; if the car already moves at that moment, not then: the drive's table says so), when the ignition is on with the engine not started, and once after it stops (the poller's own schedule opens no session in the steering or the ABS on the move; «Діагностика» reads them at any speed as before). The board has a `dtc_climate` signal for the climate's count (one user signal slot fewer: 51). Reads only; first with no session, `10 C0` only for a block that asks for it and whose DDT file names it the plain diagnostic session; a new code of the ABS or the steering is followed by its freeze frame (`12 00 04 <code>`, DDT). The UCH's codes are asked by its DDT file's `17FF00` (the car's scan names none). The cluster and the airbag stay off (their own switches in «Фонове читання»). A block that refuses or is silent is asked again later (the interval doubled, 10 min at most): none leaves by itself.
- **When each code came and went**: every change of any block's codes is a line (`poll: blk_abs code 5013 … appeared (E1)`, `gone`, `present now`, `stored only`) with its time, in the app's log, the drive's journal (with the block, the status and the read before) and the page's codes lane. The last read is kept over a restart, so a code that came while the car slept is still news. The engine's codes are read every 5 s (was 30 s).
- **What a drive recorded**, by itself after the engine stops or the key goes off (the counts are kept on disk every 30 s, so a head unit that sleeps first or a killed app loses no table: it is shown at the next start; the drive ends at its last request, the parking is in no gap): Сервіс › «Фонове читання» › «Що записано за останню поїздку», the same table in LATEST.md and the drive's page, and `coverage:` lines in the log (the page's «Companion» lane): each source's answers of its requests, their real rate, the longest time without an answer, when and why («Діагностика» had the block, the key was off, the block was silent); whether the engine's start is in the record.
- **The start's marks**, once a link session: `start: board power 19:58:12.400 (boot 2184, poweron), link … (+3.9 s), first engine answer … (+4.0 s), rpm then 789 (the engine already ran: its start is not recorded)`.
- **The drive's end in the CAN record**: the open segment of the board's CAN ring goes to the Outbox when the engine stops and when the key goes off, not at the next 10 s pass.
- **Where a cover stops, in the logs.** Companion, once a track: `media: Spotify: "title" / "artist" / "album"; picture: ALBUM_ART 640x640 -> cover 1a2b3c4d` (or `none (the session gives no bitmap, only ART_URI)`), then `media: cover 1a2b3c4d sent to MegaOpen-4580` or `refused`. The board: `[media] track (app): title … cover 1a2b3c4d` and `[media] cover 1a2b3c4d: on the pane`.
- **«Читати постійно» in Сервіс › «Діагностика»** (#444): a tap on a parameter or a state offers it; the app then reads that value by itself in the background (reads only: `21` / `22` requests; up to 6 values). It is shown in «Фонове читання» and its replies are in the logs.

### Changed
- **The climate, its panel and the indicators' faults are read by the DDT database's own fields** (#442), not by byte numbers in the code; the values are the same. The indicators themselves stay on the car's broadcast.
- **Сервіс › «Фонове читання» in place of «Моніторинг»** (#441): each block's switch and pace, its identities switch (VIN, part numbers; off by default), and the values read constantly with their pace and «Не читати».

### Removed
- **Settings › «Опитування блоків»** (owner, form #535): its switches («читати», the identities) are in Сервіс › «Фонове читання», with each block's state and pace; what was set there is kept (the same stored settings).
- **Сервіс › «Параметри DDT»** (#445): reading a value is «Діагностика»'s, its «Взяти в спостереження» is «Читати постійно».
- **RenScan's phone parts in `android/renscan`** (#443): the ELM link, the BLE / TCP / Web Serial transports with the Capacitor packages, the terminal, the adapter settings, the log upload. The page in the APK is 75 kB (was 110 kB and two Capacitor chunks).

## [2.0.14] - 2026-12-21

Companion only: the board stays on 2.0.9 (no board image in this release).

### Changed
- **A code there now without the lamp is yellow, «present, no lamp»** (owner, form #514; 21.12: `2502` alternator network came and went by itself, 19:29:40-19:40:35 driving, again at the stop): the overview's line is red only with the engine's lamp on (0x551 MIL on or blinking) or a code there now in every read for 2 min; only stored codes stay grey.

### Fixed
- **The drive's end lost when the head unit sleeps** (form #514; 20.12 16:35: the head unit cut the board's power in the middle of the board's own sleep dump): with the key off (0x60D) the app sends the open CAN segment at once and every 20 s while it grows, not only once the bus is quiet.
- **The start's record began again at the stop** (21.12 19:45:19: the engine running down through 522 rpm with the key off started it twice over the stop's record): no start record after the ignition goes off until it is on again, nor while the stop's runs.

### Added
- **Why the app's last run ended**, a line at each start (`app: the run before ended ...: low memory (killed by the system), ...`; Android's own record): 21.12 19:30:25 the app started again 76 s after the first start with no crash line, cause unknown.

## [2.0.13] - 2026-12-21

Companion only: the board stays on 2.0.9 (no board image in this release).

### Fixed
- **Home Assistant saw the car unlocked after a drive** (#471, 19.12 18:57: «не замкнено» while it was locked): LATEST.md went only during a drive and at its end, so the lock and the doors after it never reached the logs repository. Now a change of the lock, a door, the boot or the key sends it ~10 s later, drive or not, while the head unit is up (it sleeps ~4 min after locking).

### Added
- **A machine's line at the end of LATEST.md** for Home Assistant (#471): `<!-- mo-state {"t":"2026-12-21T15:12:25+01:00","locked":3,"doors":[0,0,0,0],"boot":0,"key":0,"batt_v":12.5} -->`, the keys always in this order; `locked` the board's 0x60D lock (0 open, 3 locked), `doors` driver's, passenger's, rear left, rear right (1 open), `boot` 1 open, `key` 0 off / 1 accessories / 2 ignition, `batt_v` volts; null when the board has no value.

## [2.0.12] - 2026-12-21

Companion only: the board stays on 2.0.9 (no board image in this release).

### Added
- **The engine's start read closely** (owner, form #510: the Check Injection shows at the start, and the full rotation of the engine's frames needs a minute or two): for 10 s from the first reply that says the engine runs (the board and the app come up with the head unit, after the crank), the same reads as the stop's record at the same rates: throttle `21A2` 8 a second, `21A1` 3, the spring and learning bits `21A7` and `21A0` 2 each, the codes `17FF00` 1; each reply a line `start-record +0.125 ... 21A2 rtt 9: 61A2...` in the app's log, a start and an end line with why. Once a run; a stop inside it hands over to the stop's record, a restart or a new link with the engine running records again; the same safeguards (slower twice on failures or slow replies, then over). `diag/poll/EngineRecord.kt` (the stop's record, `StopRecord.kt` before, is its other kind).

## [2.0.11] - 2026-12-20

Companion only: the board stays on 2.0.9 (no board image in this release).

### Fixed
- **«INJECTION: fault codes 4» with no fault there** (the car, 2026-12-20: «чого помилки показує, хоч нема ніяких?»): the line counted the records of `17 FF 00`, and the S3000 gives `0638` as three stored records (DE, C1, CA) beside `2502` (6E). It now counts different codes and splits those there now (status bit 0x20 «panne présente», DDT S3000_A791 StatusDTC; UDS: bit 0 testFailed) from those only stored: red «faults now N», grey «stored codes N». «Моніторинг» says both; the log line gives each code's statuses; LATEST.md's table gets the real status byte (was always 0x00).

## [2.0.10] - 2026-12-20

Companion only: the board stays on 2.0.9 (no board image in this release).

### Added
- **The engine's stop read closely** (#488, the throttle's 0638 "spring check" is stored within half a second of the stop): from the ignition off to 5 s after rpm 0 Companion reads only the throttle (`21A2`, 8 a second), the ignition and relay (`21A1`, 3), the spring and learning bits (`21A7`, 2), volts, rpm and pressures (`21A0`, 2) and the codes (`17FF00`, 1); everything else waits. Reads only. Each reply goes whole to the app's log (`stop-record +0.257 ... 21A2 rtt 9: 61A2...`), with a start line and an end line that says why. On a failure or slow replies the pace halves twice, then it stops; a restart, the key off, a lost link or a tester ends it at once. `diag/poll/StopRecord.kt`. Companion only, no board change.

### Fixed
- **The last seconds of a drive never reached GitHub** (#488): the board closes a CAN segment only when it is full, the app took closed ones only, and the board loses its power minutes after the car falls asleep (boots 2171, 2175, 2177: the stop itself missing). An open segment that stood still for one pass goes as it is, and is replaced when it closes (`cloud/BoardLogs.kt` `tail`).

## [2.0.9] - 2026-12-17

### Added
- **The body's and the power's moments in the CAN ring** (#470): each change of the accessories, the ignition, the lock, a door or the boot lid (`0x60D`, docs/diag/METHOD.md §6) and the bus falling quiet (2 s without a frame) or coming back is a MARKER record (`acc 0`, `ign 0`, `lock 3`, `door fl 1`, `bus quiet`, `bus alive`), read by `tools/can_dump.py` as any marker.
- **The ring kept when the car goes to sleep** (#470): the accessories and the ignition off, then the bus quiet, the board copies its CAN ring into a blackbox slot (event 5 `sleep`, once until either comes back). The board loses its power with the head unit minutes later and the PSRAM ring with it; the app takes the slot at the next start, as any blackbox event.

## [2.0.8] - 2026-12-17

### Fixed
- **The diagnostic polls kept the car awake after locking** (#469): with the ignition off and the car locked the app still sent ~33 requests a second to the engine and one to the UCH every ~5 s; the ECUs answered, so the bus never fell quiet (the only stop was 2 s of silence) and the network could not sleep. Now `0x60D` decides: accessories and ignition both off, the board refuses every request of the app and of an ELM session (`obd_key_off`, code 13, nothing goes on the bus), and the app sends none; they come back with the accessories or the ignition. The engine's session starts over as after a silent bus.

## [2.0.7] - 2026-12-17

### Changed
- **Uploads while driving come every minute, not every 15** (#467, the owner: a 14 min drive ended with nothing of it sent). The app's own log and the GPS track go to GitHub each minute while they grow (`HuLog.PERIOD_MS`, 15 min since 2.0.2), and at once when a drive ends (the engine stops, before the head unit loses power); the board's growing log segment each minute (was 5 min); LATEST.md and the drive's maps every 5 min during a drive (was 15) and at its end. The board's CAN ring goes as before, a segment as it fills (~10 s). One a minute, not sooner: the CAN ring already takes ~360 commits an hour and GitHub refuses past 500 content writes an hour. Whatever has not gone when the power drops is in the app's files and goes at the next start.

## [2.0.6] - 2026-12-17

### Fixed
- **The engine's code `2502` had no name** (#469): the car file (pyren) leaves it bare, and the app's DDT base had lost the engine's `ReadDTC 17FF00` (its `MoreDTC` send item made the cut drop it), so DDT's names were never there. `17FF00` is kept now; a code the car file does not name takes DDT's (`2502` «Alternateur», `S3000_A791` FirstDTC), in the log's codes line and LATEST.md.
- **Fault codes that outlived a clear** (#467): LATEST.md's «Коди помилок» and the drive's code lines came from the board's last engine stop-frame, a snapshot kept until the board restarts; cleared at 12:23:10, the page still listed `2502` and `0638`. The current codes are now the app's own reads (every 30 s, with their time); the stop-frame is shown under its own heading with its time, as a snapshot of that moment.
- **The journal found refuels and oil top-ups nobody made** (#467): the tank's raw level swings 46-59 L while driving, and one reading before the stop against one after the start found 50→55 and 51→55 L; each side is now the median of a minute of readings. The oil level's one step (hot at the stop, cold after the night) is no top-up; two steps or more are.

## [2.0.5] - 2026-12-17

### Fixed
- **Companion 2.0.4 stopped at every start** (#467, «постійно зупиняється» in the car): the drive page's publisher (LATEST.md) was started while the app was still being built and read the engine poller before it existed (a NullPointerException in `AppGraph`). It is started once the app is built. The board's image is 2.0.4's, only the version changes.

## [2.0.4] - 2026-12-17

### Added
- **«Опитування блоків»** (#419): one config in Companion for which of the car's blocks are read and whether their identities are (VIN, part numbers; off by default); a block is switched only by the owner, no read leaves the rotation by itself. Every reply of the engine, climate and UCH stays raw in the board's CAN ring (the car's site decodes them all by DDT), the misfires online in «Моніторинг». The key's and immobiliser's secrets (the APV code, also inside `21 08`, «VSC PSWTag», «Code verrou», `21 6F`) are never read or written. The old switches of `poll.json` move to the settings once.
- **Two more pages of the compact overview** (#421): swiped from its right column, «Мотор» and «Поїздка й динаміка».
- **Misfires and the engine's lamp** (#452): the board reports the ECU's MIL from 0x551 (`/api/diag` `mil`, `milBlinks`, `milBlinkMs`); the app reads the misfire flags by cylinder (`21 A6`, every third engine cycle). Each misfire and each change of the lamp is a line in the car's journal and a pin on its map, and the drive counts them by cylinder (only the ECU's flags are counted: the S3000 keeps no misfire counter).
- **The app records the head unit's GPS track** next to its own log, for matching a fault to the stretch of road and replaying the drive: a row a second while moving, one in 15 s on a stop (time on the same clock as the board's lines and the CAN, place, accuracy, GPS speed, course, altitude), to the private logs repository only (`hu-XXXXXX/<day>/<run>/gps-NNN.csv`, format in `docs/design/gps-track.md`). The location permission is asked once at the first start; without it nothing is recorded and nothing else changes. Settings › Permissions has a «Location» row.
- **The car's page on GitHub**: the app keeps `LATEST.md` in the board's folder of the private logs repository: the last drive (map, charts, summary), the engine's fault codes, the journal (lamps lit and gone, alerts, oil level, refuels, voltage dips, codes appearing and going, start and end; each with its pin on the map and the raw log; earlier drives as links to their own pages) and every value of the car with when and where it came from. Each drive also leaves `track.geojson` / `events.geojson` (GitHub draws the map) and `charts.svg`. Sent every 15 min while driving and when a drive ends; nothing public (`docs/design/latest-page.md`).
- **Plugging the board into a PC offers the car's page**: with a GitHub token for a private logs repository (and the logs on), the app sets the board's new setting `usbPage` to that car's `LATEST.md`; Chrome's notification on the PC then opens it (from the next plug-in). No token, the logs off, or a public repository: the project's page as before. Only the address goes to the board, never the token (`src/link/UsbPage.*`, served by the link's one wrap of the core's vendor request, #428's; the recovery image keeps the project's page).
- **The car's diagnostic site from its logs** (`web/diag`, not in the board or the app): timeline, pivot, log, the GPS track on OpenStreetMap, fuel from the engine ECU's counter, and Companion's `app.json` edited from it; deployed to Cloudflare Pages by `tools/webdiag_deploy.py`. `tools/latest_from_logs.py` builds the car's page from the logs already in the repository.

### Changed
- **The engine's fast values at 4 Hz** (#458): `21 A0`, `21 A1`, `21 A2` every 250 ms, the rest of the engine's reads as before.
- **One copy of each thing in the logs** (#458, the log audit): the app's read values are no longer written to its own log (they are raw in the CAN ring, the site decodes them), the blackbox no longer copies CAN segments the cloud already has, the board's `[task]` line comes once a boot and then only near a limit, the head unit's settings snapshot once a run, the app's lines only in its own log with one line per connection to the board.

### Fixed
- **The key's secrets never reach a log** (#458): the app never asks the UCH's key-secret reads (`21 08`, `21 0A`, `21 0B`, `21 0C`, `21 6F`, `21 AA`), and the board blanks such replies of the UCH (0x745 / 0x765 only) before every ring and the sniffer's table, should anything else ask them.
- **"No value" is no longer shown as a reading** (the car's rings of 12..16.12): a field of all ones is the sender's "no value" on the coolant, outside and intake temperatures, the climate's blown air and evaporator, the steering angle and the PTC's power (31); the board's table (new flag `none`, `DF_NONE`) clears the signal there, so the board, the app and the car's page show «—», not 215 °C, 87.5 °C or 3276.8°. The same for a temperature byte of 0xFF in the climate ECU's `61 C1` in the app. The backlight's 0xFF ("off") and the fuel counter's 255 stay readings. A car file row the owner edited keeps its own flags.
- **Updating the board over USB from Windows** (#428): the recovery image keeps the new image in PSRAM and writes the flash only at the end (a flash write during the transfer wedged the link); a link wedged under a transfer is freed by leaving the bus for 2 s, and the transfer goes on from what the board already has instead of starting over; REBOOT's answer is no longer lost; ClearFeature(HALT) on the link resets its data toggle. Bench: 26 updates out of 26, the rare break on the bus (about 1 in 26) now costs a reconnect.

## [2.0.3] - 2026-12-16

### Added
- **The boost as a live 30 s graph** in PiP and on the full-screen «Машинка» (#437); one line says so when the engine gives no boost.
- **The compact dashboard (PiP) in fixed slots** (#421): steady readings at the right, the engine speed under the speed, the lamps as telltales above the action line, the chips in a column at the right, the heater only while it heats; nothing appears or shifts, the car never jumps, the values never cut at a larger font.

### Changed
- **The engine is read in its `10 C0` session** (#419): this S3000 answers `21 xx` and `17 FF 00` only there (car, boot 2155). Companion opens it always, reads only, keeps it with `3E 01` and never closes it; when the engine refuses it backs off and in the end stops by itself, then asks once every 5 min; the board's stop-frame sends `10 C0` before `17 FF 00` and nothing more.
- The «Діагностика» page's source is in this repo (`android/renscan/`, moved from the separate RenScan repo) with its own build (`npm run assets`) and a CI job for its tests; the page in the APK is the same code (its files have new hashed names, as a build with its own packages gives them).

### Fixed
- **«Зніміть з ручника» on a stop and on a start, not when driving** (#447): the handbrake warning fired on a gear going in with the handbrake up (#317), so it went off at every stop in gear with the clutch down when the handbrake went up (boot 2155, 124.6 s), and at reverse before the lever went down (boot 2153, 9.5 s, the board just up). It now warns only when the car is driven with the handbrake up, known and fresh (heard in the last 2 s): moving at the reminder speed (5 km/h by default, off under half), or the gas past 5 % for 0.5 s with the engine running. Replayed over the CAN of boots 2151-2157: the old row rose 7 times (every one at a standstill, gas released), the new one never. A car file whose handbrake row is the factory's old one takes the new one (car file version 5); an edited one stays.
- **The car's headlamp beams light the road only, not the car** (#446: bright spots on the model).

### Rollback
- 2.0.3 marks the car file version 5; going back to 2.0.2 keeps it as it is (2.0.2 reads it and runs the new handbrake row, which uses only what 2.0.2 has). Nothing to do on a rollback.

## [2.0.2] - 2026-12-16

From the first drive with 2.0.1 (boot 2151) and the owner's asks. The main image and the app come through the app as usual; the recovery's new entry (three quick power cycles) reaches a board only with the `-factory` parts over USB.

### Fixed
- **After a restart the PC could lose the board until it was replugged** ("Unknown USB Device (Device Descriptor Request Failed)"; once in twenty restarts on the bench, the board running all along): a restart caught the PC enumerating it and nothing ever made the PC try again. The board now lets go of USB for 50 ms before every restart and once when its link starts, so the PC always sees an unplug and a new device. Main image and recovery.
- **The recovery could stay deaf on USB for good**: it took the PC's frames and answered none (8 minutes on the bench, until a 1200-baud touch), and none of its watchdogs saw it. A link that keeps an answer waiting with nothing leaving, or whose packets never reach the reader, for 10 s now restarts the recovery (`wdt`: `usb: link deaf, ...`). Recovery: reaches a board only with the `-factory` parts.
- **"Restart into recovery" could lose its answer**: main restarted 200 ms after answering, sent or not; a busy PC saw no answer though the board went. Main now restarts once the answer has left (5 s at most) and logs how long it waited. `tools/usb_link.py ota` and the app's board update (Оновлення) check a restart whose answer they missed by what comes back, and start a transfer the USB link broke again (3 tries, each in the log).
- **Plugging the board into a PC with Chrome offered a dead page**: the WebUSB descriptor named the GitHub Pages site, which is off (404). It names the repo page now. Main image and recovery.
- **The engine's fault codes at a Check Injection were not read**: the stop-frame `17 FF 00` went out the instant the engine started and was never asked again. ISO-TP frames are now padded to 8 bytes (the S3000 answers no short frame), and a failed read goes again 5 s later, then every 60 s while the lamp stays on.
- **Climate on the glass showed `--`** between the app's reads: the app's values stay while the app is on the link (10 min at most), 30 s once it is gone.
- **Box pages switched with a flicker**: `box_trip` and `box_drive` are drawn like the other boxes; a screen chosen with the knob shows at once (it waited up to 250 ms).
- **With the key out (the panel unpowered) the panel link transmitted into the empty bus every 30 s** and logged `nobody ACKs` each time: AffaDisplay v2.2.1's gate no longer takes an empty probe for a listener (it stays shut, its retry doubling to 30 s), and the board says a silent panel bus once, with a count when it answers again.
- Companion: the car keeps the board's last values (night, lamps, doors, speed) for up to 10 s while the board is late; late answers are logged.
- The boot line's `crashes=` counts since the running image (`abnormal=` is the lifetime count).

### Added
- **Recovery without the app or a knob**: three power-ons in a row, each cut within 10 s, start the recovery image and its WiFi AP (`MegaOpen-XXXX`, `megaopen`); the next normal power-on is the main image again.
- **The board voltage** under the tryzub on the media picture (`13.4V`, the last known) in place of the drawn clock.
- **Two readings a row** on the general picture with four or six readings (a smaller font).
- Companion: its own log to GitHub (masked, in new pieces), every settings change logged, the update offer over the car screen and as a notification.
- Companion: the engine watch around the start, `boost` (bar), the engine codes' names; the blocks' codes polled with no session while moving.
- Companion: the launcher's slot (DUDU) is always the dashboard; the tyres fit.
- **Companion: «Сервіс › Діагностика» is RenScan** (pyren, in the app): scan the car once, then every block's faults with their texts, parameters, states and identification, by the dealer's base for the Mégane II (in the APK, no download). Texts in English, Russian or Ukrainian, switched on the screen (the Ukrainian is a machine translation, to be corrected in `assets/renscan/lang/UK.json`). It reads, and clears faults: «Стерти несправності» only after «Дозволити» (10 min, standing), greyed with the scan while the car moves. Commands (actuator tests, resets, configuration, the VIN write) are not in the tab in this release. K-line blocks are out of the board's reach. `docs/design/renscan-in-companion.md`.
- Companion: one tester at a time (the tab or an app on the ELM port 35000; the other is told `BUS BUSY`), and the app's own polls leave the tester's ECU alone.
- Companion: Overview says when a block has fault codes (a tap opens «Діагностика» on it) and when the car is not scanned yet.

### Changed
- **Companion reads the blocks' fault codes only after a scan** in «Діагностика» (the engine's too): the scan's file says which blocks the car has, how their codes are asked and what they are called. Until then Overview asks for the scan; the board's own stop-frame does not depend on it. The UCH's code count is no longer polled (the base gives it no code list; its faults are in the tab).
- Companion: the DDT page is «Сервіс › Параметри DDT», without its fault codes.

### Removed
- Companion: the Bluetooth and WiFi ways to the board (the connection choice,
  the Bluetooth board, the board address), the board's internet through the
  app (NET frames) and the Bluetooth and location permissions. The board is on
  USB only (2.0). Old connection settings are dropped on the first start.
- The board's web page (`web/`, but the bench emulator's) and its tools and CI
  jobs; Companion's Settings › Board is native: the board's status, its parts
  (`/api/health`) and every setting.
- Firmware: what was left of the iPhone (the `ancs` and `phone` health chains,
  the clock's phone codes, the AMS/HID key routes, «Notifications» popups, the
  track source «iPhone»), the `wifi_rssi` signal, the menu's Network level,
  the page's dev-mode switch.

### Added
- `GET /api/settings/meta`: how to draw every setting (Companion), with the
  settings' words in the app (Ukrainian and English), every signal of the
  car rows' lists (and `boost`) included; `test_catalog` fails on a row with
  no words.
- Factory reset from the app (Settings › Board, after a confirmation): MO
  `FACTORY 04` wipes the stored settings and restarts the board.
- `tools/usb_link.py save`: several GETs in one session;
  `tools/car_report.sh` uses it over USB.

### Changed
- Settings schema v16: `ancsPop`, `rtAms`, `rtHid` go; a track source of
  `ams` becomes `hu` (also the default now). «Clock by phone» is «Clock from
  HU», «Log to page» is «Log to app».

## [2.0.1] - 2026-12-15

Fixes for what the 2.0.0 bench found. The main image comes through the app as usual; the recovery image's two changes reach a board only with the `-factory.bin` over USB (the recovery is never updated by OTA).

### Fixed
- **USB link dead until a reset while the board's console was read.** Arduino 2.0.17's USB driver left the CDC console's transmit FIFO at its power-on place, outside the FIFO RAM; with the console port open (DTR) the link's replies stopped for good (every `HELLO_ACK` dropped). The board now sets all four IN FIFOs itself on every connection and logs them once (`[usb] IN FIFOs ...`). Main image and recovery.
- **Check Injection events lost for ~17 min after the app took a blackbox dump.** An ack erased the whole 4 MB slot, one sector a second; now only the sectors the dump wrote (a 200 kB dump: about 50 s).

### Added
- **The recovery keeps why its watchdog restarted it** (which probe, after how long, the transfer open or not) over the restart: `[wdt] the last restart: ...` at the next start, `wdt` in its HELLO and on its page.
- **Bench emulator (BenchSim):** the engine answers J1979 (`0100` and friends on 0x7DF / 0x7E0: modes 01, 03, 07, 09 with the VIN), so the ELM test runs end to end; the page shows the climate panel's real state (it showed fixed 20 °C / 21.5 °C, so `Set 27.5C` on the glass looked wrong while it was right) and `clim` prints it.

## [2.0.0] - 2026-12-15

The board is a USB gateway now; the app does the rest. One-time step: flash the `-factory.bin` over USB (the NVS settings are kept); after that the board is updated only from Companion.

Coming from a 1.23.x Companion: if a board address is typed in its connection settings, clear it before pressing «Update» (the old app keeps asking that address for the board, fails, and never offers the new APK), or install `megaopen-companion-2.0.0.apk` by hand.

### Changed
- **The board is a USB gateway** to the head unit's Companion. It keeps what must work without the app: the panel (AFFA3, its screens and menu), the canbox UART to the HU, the knobs and the rings, CAN A and the firewall in front of every transmit. The poller, the rules, the journal, the logs and GitHub live in the app.
- **No WiFi, web page, Bluetooth, TLS or flash file system in the main image.** Settings, screens and the UART fields are built into the firmware (a change is a build and a flash); the small settings stay in NVS.
- **Updates only through the app** (Companion, the board's card): the app downloads the release from GitHub (the token lives in the app) and writes the board over USB. There is no rollback to a previous slot.
- **GitHub from the app only**: board logs, the coredump, CAN captures, the car file, the journal and releases.
- **CAN A is fixed at 500 kbit/s** (autobaud is gone); the board transmits only on a bus it hears and with no latched fault.
- **The poller and the ELM port are in the app**: climate, UCH, engine and DDT polls (one request in flight, through the firewall) and `127.0.0.1:35000` for pyren / RenScan / Car Scanner on the HU. ISO-TP stays on the board. The engine stop-frame on a Check Injection stays on the board, with or without the app.
- **App values on the glass**: what the app reads (cabin temperature, DDT values, engine codes) goes into the board's state as signals and shows on the panel's screens for 30 s after its last update.
- **Knobs**: the board always does what the knob does (volume, track, menu, keys on the UART); every event also goes to the app, which may recolour the rings for a while.
- **Task watchdog on** in the car build (all hardware tasks and both IDLE tasks); our sources build with `-Wall -Wextra -Werror`.
- **A shared route opens in Waze first** (its `https://waze.com/ul` link), Google Maps when Waze is missing, then `geo:`.
- **iTPMS learns more gently**: 30–140 km/h, steering under 25°, 5 km in 1 km windows (was 10 km); a stored 10 km is moved to 5 once.
- **The engine watch from 150 ms**: Monitoring offers 150 / 250 / 500 ms besides 1–60 s (intervals in ms; an old file in seconds is read once and rewritten).
- **The app's polls go with the OBD adapter off** (reads to the X84 pairs); the switch keeps the ELM sessions, functional 0x7DF and the modify tier.

### Added
- **Recovery image** (frozen, about 0.5 MB, in the factory slot): the USB link to the app and a WiFi AP `MegaOpen-XXXX` (password `megaopen`) with one upload page and «start the main image». No CAN, panel, knobs or UART there. It is never updated by OTA.
- **Three-crash guard**: three panic / task-WDT resets within 60 s of boot start the recovery image, and it stays until a new image is written or «start the main image» is pressed. Power-on and brown-out (cranking) neither count nor clear the counter.
- **«Recovery mode» in the panel menu**: works with no HU and no app; a manual entry returns to the main image on the next power-on.
- **PSRAM rings**: CAN 4 MB (change-only, about 10 min) and the log 512 kB hold data while the app is away; the app pulls them in pieces and acks; a hole is marked with its time. The last words before a reset (4 kB in RTC RAM) come with the first HELLO.
- **Blackbox**: on an engine fault flag, «Save CAN» or the app's command the ring is copied into a 4 MB flash slot (page programs only, erased ahead, nothing scanned at start); the app pulls it.
- **Live CAN in the app**, its own CAN record and the board's status card (build, boot, reset reason, last words, restart buttons).
- **A factory door rule** (`door_open`): a popup "Door open!" once per open while the engine runs or the car moves (pause 10 s); car file v4 adds it to a saved rule set.
- **Recovery watchdogs**: the recovery image has its own task watchdog (its loop, both IDLE tasks) and probes for the USB stack, the web server and the AP; a hang restarts the recovery (it stays in recovery, with its reason), and an unfinished transfer erases ota_0's first sector so a half-written image never boots.
- **Companion › Service › Microphone and voice**: inputs, the routed device, who records, level / noise / spectrum, a WAV clip, a one-press voice-assistant snapshot.
- **Bench tools** (never in a car image): the CAN wire probe (`env:t2can_canprobe`, `tools/canprobe/`) and the bench emulator for a second T-2CAN (`env:benchsim`, `docs/design/benchsim.md`), which plays the car and the panel toward the board under test.

### Fixed
- **Boot loop with the street screen** (mo-4580, since 1.22.0): `Screen::load` put a 53 kB temporary profile on `net_svc`'s 6 kB stack and zeroed the heap under it. The profile is built in place now. The 1.23 line still has the bug.
- `HELLO_ACK` name: the session owns a copy (the ACK sent a reused stack buffer).
- **The engine stop-frame goes first on CAN A**: it no longer waits behind the app's poll and its 10 s hold on 0x7E0 (a Check Injection under a 1 s engine watch got no `17 FF 00`); a read waiting out its minute is dropped when its flag goes off, so it no longer takes a blackbox slot and delays the next real rise.
- **ipc0 stack overflow at boot** (mo-4580, 1.23.4 coredumps and 2.0.0-rc1): the GPIO interrupt is allocated without IDF's ISR service, which ran on the 1 kB ipc task.
- Live values stamped just after the reader's clock read as stale (age 4294967293 ms).
- **Companion's board update through the recovery**: the image's chunks are written strictly in order (one writer; only the waits for their answers overlap). They were sent from parallel coroutines and reached the board out of order, which refused them until the update stopped at "chunk: 33 resends".
- Companion's CAN record no longer uses an Android 8 call on Android 7 head units.

### Removed
- WiFi (station and AP) and the web UI with its editors, mDNS, Bluetooth (BLE, AMS, ANCS, BLE keys), NetJob, LogPush, Cloud, CfgSync, GhOta, TLS, ElegantOTA, littlefs (the flash log, the CAN recorder, the car file, the screen file), the board's own TCP 35000 server, CarDiag's polls with their NVS keys (migration v15), autobaud.

## [1.23.7] - 2026-12-14

### Changed
- **On by default** (owner, 2026-12-14): the climate read with its 10 C0 session (`diag` on, `diag/ses` on; this car's climate answers nothing without the session) and «Двигун: наживо», the engine watch (`diag/engw`). Every other block stays off. A board that already has its switches saved keeps them.

### Added
- **The other blocks in «Моніторинг»** (owner, 2026-12-14): ABS/ESP, power steering, the instrument cluster (with the warning that polling can reboot it), UCH codes, the roof, the fuse box (UPC), the steering lock, the airbag, the parking brake, the automatic gearbox and LPG, each with its switch (all off) and its pace (10–3600 s, 60 by default). A block that is on is asked its identification (`21 80`) once a boot and its fault codes (`17 FF 00`) every interval, one request at a time after the climate's, never while the starter turns or in the first 3 s of a start; reads only, no session, no clear. The count goes into the signal `dtc_<key>` (State, so the dashboard, the glass and the rules see it), the codes and raw replies into `[diag] block` lines (the log, megaopen-logs). Three unanswered requests in a row or a refused `17 FF 00` stop a block until it is switched on again. Eleven signal ids come from the user slots: 53 formulas' signals now, not 64. `src/diag/Blocks.*`.
- **Each block its own pace** in Companion › Сервіс › «Моніторинг»: the indicators (UCH) every 5–600 s (`diag/uiv`, 30 by default) and the engine watch's cycle 1–60 s (`diag/ewiv`: A0 every N s, a read every N/3 s; 1 by default), beside the climate's 2–60 s. `GET /api/sources` gives each row's `interval`, `intervalMin`, `intervalMax` (and `warn`, a warning key the app shows beside the switch); `POST /api/sources {id, intervalS}` sets it.

## [1.23.6] - 2026-12-14

### Fixed
- **Companion's «Update» flashed the board on every press and never reached the app.** The images 1.23.0–1.23.5 carried no release tag (the local release script did not set `RELEASE_TAG`), so a board updated by the app reported `tag: ""`: the app never saw the new tag confirmed (it waited two minutes, then "late") and, with the board's tag unknown, offered the board's image again on the next press, with the app's own step behind it. The app now takes the board's release from `tag`, or from `fw` when the tag is empty, and the release script sets `RELEASE_TAG`. To get the app from 1.23.4 or older to this one, install its APK once by hand; later presses update both.

## [1.23.5] - 2026-12-14

### Fixed
- **The car bus is heard from about 1.5 s after power, not 9 s**: the CAN recorder read its ~120 files on flash in `setup()` (about 60 ms each, 7 s in the car) before the car bus started, so the crank and the first seconds of every start were in neither the log nor the CAN recording. capwr now reads them in the background; frames queue in the 1 MB RAM queue (~25 s of the car's bus) from the first one and are written once the files are read. Until then deleting, protecting or reading a recording answers "failed" (a second or seven). `src/capture/CanRecorder.cpp`; the `[cap] flash read in N ms, M frame(s) queued meanwhile` line says how long it took and how much waited.

## [1.23.4] - 2026-12-14

### Added
- **Car journal** (Companion › Сервіс › «Журнал авто»): refuels, oil top-ups and services. The app compares the tank (`fuel_level`), the cluster's oil level (`oil_level`) and the km to the service (`service_km`) before the engine stopped and 20 s after it started, and shows a card to confirm: what changed, how long the engine stood, the odometer; a refuel takes the litres and the price a litre, a top-up the millilitres. A jump after less than 2 min standing is marked as maybe the gauge's own. Entries can also be added by hand, edited and deleted. The overview's action line points to a card waiting.
- **The journal on GitHub**: each confirmed entry goes through the board as one new file, `<device>/journal/<yyyy-MM>/<yyyyMMdd-HHmmss>_<kind>_r<rev>.json`; an edit is the next `r<rev>`, nothing is rewritten. Without a board, or with «Логи плати» off, they wait in the app. The board's `PUT /api/cloud/upload` takes `journal/<month>/<name>.json` beside `gfx/`.

## [1.23.3] - 2026-12-14

### Removed
- **mDNS** (`megaopen.local`, the `mDNS` setting): about 6 kB of internal RAM back. Reach the board by its IP (the panel menu's Network row, the router, `192.168.4.1` on its own AP) or over USB; Companion on WiFi finds it by scanning the network.

## [1.23.2] - 2026-12-14

### Changed
- **More internal RAM free** on the T-2CAN: the GitHub worker's 12 kB stack goes back 15 s after the last trip (it was kept until a reboot); the unused USB mass-storage and DFU classes are out of the image (8 kB); `/api/live` and `/api/alerts` work in PSRAM (5.5 kB).

### Fixed
- `tools/usb_link.py`: several requests in one run timed out or got the previous request's answer; it now numbers its requests (protocol 2).

## [1.23.1] - 2026-12-14

### Changed
- **The board's page is English only**; the Ukrainian dictionary and `GET /i18n/en.json` are gone. The t2can image is 53 kB smaller.

### Removed
- From the page: «Display console», the glass sweeps, the display probe card (`/api/display/probe` stays, for the CAN log), the signal binding editor (a binding changes through the config file, `/api/config`), and, in an image with neither the key matrix nor the ladder, the direct-wiring screen.
- `POST /api/display/{power,menu,highlight,popup,notify,confirm,msgbox,selectbutton,styled,info,fullscreen,abort}`; `text`, `raw`, `clock`, `release`, `clear`, `key`, `resync` and `probe` stay.

### Added
- **«Test: text offset»** (panel menu › Service): a test screen on the glass, the street screen with two full 15-cell rows beside a picture whose 2 px bar is 0, 1, 2 or 4 px in from its left edge (the right knob held and turned steps them); chosen again it goes, a left-knob step leaves it.

## [1.23.0] - 2026-12-14

A new CAN architecture (one request queue for the bus, one value registry, a web server that never waits on the bus), and in Companion «Моніторинг» and «Діагностика» by the DDT database.

### Changed
- **One scheduler for CAN A** (`docs/design/can-architecture.md`, steps 2–9). Every request that leaves the board goes through `Diag::Scheduler` (`src/diag/Scheduler.*`): one on the bus at a time, by priority (the app, the engine, the UCH, the climate, the DDT watch; the sweep alone), the one ISO-TP (`Diag::IsoTp`), the token bucket over all our frames, the gates (an image's trial, a bus fault, a quiet bus, a controller that will not transmit), and normal mode as leases instead of five `setTransmit` decisions; an ECU the app talks to is held for 10 s. `Diag::Exchange` and `Obd::Transfer` are gone; the climate, UCH and engine reads keep their requests, order and log lines.
- **`/api/obd/req` and `/api/obd/elm` never hold the web server** (step 5): POST answers `202 {id}`, `GET ?id=N` answers `202 {state:wait}` until the result (handed out once; `404 obd_gone` after, or 30 s uncollected). The ELM task runs the HTTP sessions too. Companion's bridge and RenScan poll; older builds of both lose `/api/obd/*` (same release line).
- **Where a value came from** (step 6): each signal records its origin (a frame's id, a diagnostic read's ECU, a formula, Derived, the board, NVS); `/api/map?live=1` rows carry it as a 7th element (`"A 0x354"`, `"A diag 0x744"`).

### Added
- **Diagnostic reads as signals** (step 7): `ind_fault_l`/`ind_fault_r` (bit 0 open, bit 1 lamp out), `ind_cur_l`/`ind_cur_r` (the UCH's raw counts), `eng_dtc_n`, `eng_batt` (V x100); not sent to the head unit by default. The car screen repaints as soon as a signal it shows changes (within its 1 s floor).
- **The sources of CAN A** (step 8): `GET /api/sources` (broadcast, climate, indicators, engine stop-frame, engine watch, DDT watch: ECU, state, age, signals), `POST /api/sources {id, on, intervalS}` through the switches they always had; Companion › Service › «Моніторинг» shows and switches them.
- **The DDT watch** (step 9): up to 6 parameters from the DDT database polled by the board into signals of their own (`SIG_DDT_0..5`, named by the rows), from the car file's new `watch` section (`GET/POST /api/watch`; CfgSync carries it); reads only, never armed, its own switch (`diag/ddtw`, `/api/sources` `ddt_watch`), which does not open TCP 35000; a refused or thrice-unanswered row parks.
- Companion: **Service › «Діагностика»** by the DDT database (the Mégane II files, read services only): the car's six ECUs, identification (`21 80`), each file's read requests decoded, fault codes (`17 FF 00`), and «Взяти в спостереження» to add a value to the DDT watch.

## [1.22.2] - 2026-12-13

### Added
- **The board as an OBD adapter, step 1** (owner, 2026-12-13, form #325; Авто › «OBD-адаптер», `diag/obd`, off by default; `docs/design/obd-adapter.md`). An app sends one diagnostic request, `POST /api/obd/req {tx, req}`, and the board does ISO-TP both ways (up to 4095 bytes; replies longer than 64 bytes, multi-frame requests paced by the ECU's flow control) and puts it in the same queue as the climate, indicator and engine reads: one request on the bus at a time, and an ECU the app talks to is left alone by the polls for 10 s (no read, no session of ours, no `10 81` closing the app's). The gate (`src/diag/ObdGate.*`) lets out only the Mégane II pair table (0x740–0x7E2, from the DDT files) and functional 0x7DF for modes 01/03/07/09; reads whenever the adapter is on; clear, write, actuators, reset and security access only after «Дозволити запис» (10 min, standing, `POST /api/obd {arm}`), each one logged `W [obd]`; ECU flashing (34–37), programming sessions, 28, 85 and `11 40` never. At most 100 frames a second of ours. While the adapter is on, the board's WiFi stays on even with Companion on USB. `GET /api/obd`: switch, arm, counters, pair table. RenScan's «MegaOpen board» transport uses it.
- **The OBD adapter as an ELM327** (step 2): pyren, RenScan and Car Scanner connect to the board as to a WiFi ELM327, TCP 35000 on the board's AP (192.168.4.1) or its station IP, while the adapter is on; Companion's bridge reaches the same ELM through `POST /api/obd/elm {sid, cmd}`. The ELM (`src/diag/ElmEngine.*`) speaks both framings: CAF1 (the ELM does ISO-TP, `0:`/`1:` lines) and CAF0 (raw frames, pyren's way); a multi-frame request from the app is collected and goes to the gate whole, so the tiers check the full request. A refused request reads as the ECU's `7F <sid> 22`, an id outside the table as `NO DATA`, a silent bus as `CAN ERROR`; K-line and 29-bit answer `?`. One session at a time (TCP or one bridge client): the other way in gets `BUS BUSY` / 409 until the first is idle 30 s; a second TCP client waits until the first disconnects. The reply ends as soon as the ISO-TP message is complete, no ELM timeout wait.
- Companion: **OBD bridge**, an ELM327 on 127.0.0.1:35000 for the head unit's own apps; each command line goes to the board's `POST /api/obd/elm`, one client and one command at a time. Settings › Connection, off by default.

### Changed
- **One ISO-TP core** (`src/diag/IsoTp.*`): the climate, indicator and engine reads (`Diag::Exchange`) and the OBD adapter (`Obd::Transfer`) are thin wrappers over it, each with its own allowlist; nothing changes on the bus (`docs/design/can-architecture.md`, step 1).

## [1.22.1] - 2026-12-13

### Added
- **The engine's stop-frame** (owner, 2026-12-13, after a Check Injection with limp mode; Авто › «Стоп-кадр двигуна», `diag/eng`, on by default). The board reads the engine ECU (S3000, 0x7E0 → 0x7E8), reads only and in the default session: `17 FF 00` (fault codes, with DDT's names) and every read DDT lists for this ECU, the identification `21 80/81/82` and the 15 trames `21 A0…D1`, 442 values written to the log by DDT's names (`src/diag/S3000.*`, a table generated from the DDT file by `tools/gen_s3000.py`). Once per boot, and at once when the ECU raises its limp flags on the bus (`0x181` byte 5 bit 7, `0x551` byte 3 bit 2 with the engine running), at most once a minute and 8 times a boot; 200 ms between requests, never while another read owns the bus. The engine's start (crank time, rpm over the first 3 s), stop, stall and both flags are logged from the bus with no request. `[diag] engine` lines; `GET /api/diag` `eng`.
- **The engine watch** (`diag/engw`, off by default): the same reads in a loop, one every 333 ms (21 A0, 21 A2, then the next of the rest), so A0 and A2 refresh about once a second and the rest every ~15 s; no session, no tester present. The controller stays in normal mode while it runs. Pauses for the climate, the indicators, the sweep and an OTA trial; three unanswered reads in a row stop it. Raw replies in `[diag] engw`, A0/A2 by name every 10 s, the codes when they change; `GET /api/diag?live=1` gives every read's last reply by name, and «Авто» shows A0 and A2 live.

## [1.22.0] - 2026-12-13

Companion v2 (four sections, one shared car stage), «Хмара» (one place for everything on GitHub, the app's settings through the board), graphics settings (presets, Auto, lighting scenes, compare), «Маршрут з телефону» (a route shared on the iPhone opens on the head unit).

### Added
- **Screen profiles from the screen editor on the glass** (`docs/screen-profile.md`, schema 1). The board stores the editor's file (`POST /api/screens`, `/cfg/screens.json`; a file outside the schema is refused with the editor's own words, the field named) and draws the profile chosen (`POST /api/screens?active=<id>`, empty = the firmware's screens) in place of its own: text, street, info, box, full, message box, menu, list, speller, code and clock screens, car values and now-playing in placeholders (`{eng_temp:row}`, `{batt_v:5}`, `{media.title}`, `{clock}`), lines that scroll left, right or back and forth and blink, the picture from OEM pictures, our icons and scenes in layers, a popup. The same profile on the same values gives the editor's bytes exactly (`test_screens`: 160 profiles the editor produced). `src/display/ScreenProfile.*`, `src/app/ScreenStore.*`, `UiProfile.cpp`.
- **The track's time as «1:26/3:45»** on the street screens (`street`, `street_progress`): the position in the picture's caption, the length drawn into the picture right after it, on the caption's cells (`scene:pos_tail`).
- **The knobs held and turned** (#371): the left one held and turned steps the display (the firmware's screens, then the stored profiles), the right one the display's picture (the pane's scene); the right one held still opens the menu. A held turn never reaches the head unit.
- **«Хмара»: one section for everything the board keeps on GitHub** (`docs/design/cloud-sync.md`). `GET /api/cloud` is one answer for the web page and the app: the connection (state, the way out: WiFi, the app or none, the repository, whether a token is stored, never the token itself, the board's folder and name) and five categories, each with its own switch and state: the board's settings, the car config, the app's settings, the logs, the CAN recording. `POST /api/cloud` sets the repository, token, name and any category's switch (`autoPull` for the car config, `limitMB` for CAN); `POST /api/cloud/act` runs a check, pull or push for one file, or `sync` for everything switched on. The examples in `test/fixtures/cloud/*.json` are the contract, read by the board's tests and the app's. `src/net/Cloud.*`, `CloudModel.h`, `WebUiCloud.cpp`.
- **A switch per synced file**: the board's settings, the car config and the new app file each go on or off alone (they shared one switch). The app's file: `GET|PUT /api/cloud/file/app` keeps Companion's settings as `<device>/config/app.json` beside the board's; the board checks only that it is one JSON object of at most 16 kB and does not read it.
- **The board has a name** (up to 24 characters, set in «Хмара»; none = its folder `mo-XXXX`) and writes `<device>/device.json` (`{name, env, fw, boots, seen}`) once a boot and after a rename. `GET /api/cloud/devices[?refresh=1]` lists the boards in the repository (its `mo-*` folders and their `device.json`, 8 at most), for show only: a board writes into its own folder alone.
- The web page: one card «Хмара» on «Плата» (`cCloud`) with the connection, this device, the devices in the repository and the five categories; «Авто» keeps the CAN recording's chip, which leads there.
- The home settings editor (`installer/settings.html`) lists the devices in the repository by name (their `device.json`), instead of a field for the folder's id.
- `tools/car_report.sh` saves `/api/cloud` as `cloud.json` and puts the connection's state, way, folder and name in `summary.txt`.
- Companion: **«Хмара» page** (Налаштування › Хмара), the same contents as the board page's card; and **the app's settings as `config/app.json` through the board** (`cloud/AppSync`): a change reaches the board in about a minute, a newer GitHub copy is taken; device keys (board address, Bluetooth board, update tags, graphics class, the route topic) stay on the device. The app never writes to GitHub itself.
- Companion: **graphics settings** (Налаштування › Графіка, `docs/design/companion-graphics.md`): engine GLES or Vulkan, presets Низька / Середня / Висока / Ультра and **Авто** (a governor on the GPU frame time and the heat, one level at a time), «Ручні параметри» (scale with FSR, anti-aliasing incl. TAA and adaptive, shadows, AO, reflections, bloom, tone, exposure), **lighting scenes** Студія, День, Сутінки, Ніч, Гараж and «Як надворі» (Poly Haven CC0 panoramas filtered on the device), a scene chip and **«Порівняти»** (A/B with one model in memory, a grid of pictures) in «Машинка»; Сервіс › «Тест графіки» runs every preset × scene and writes a report. Picking a preset drops the manual values. The old quality setting is not carried over: graphics start on Авто.
- Companion: **«Маршрут з телефону»** (Налаштування, `docs/design/share-route.md`): a link shared on the iPhone (Google Maps incl. `maps.app.goo.gl`, Waze, Apple Maps, `geo:`, coordinates) goes through an ntfy topic and opens by itself in the chosen navigation app; the page shows the iPhone Shortcut with the topic filled in.

### Changed
- **Bluetooth is off on the T-2CAN** (owner): Companion runs over USB; off frees internal memory. iPhone now-playing (AMS), its clock and notifications, and the BLE link are gone with it.
- The knobs: a click (the left one's Mute, the right one's Ok) goes on the release, not the press: a press can still become a held turn.
- **Settings schema v12** (NVS `cfgsync`): the shared switch `on` (both config files) becomes `onCar`, `onSet` and `onApp`, each taking the old value, so what was synced still is; `on` is removed. A board that never stored it gets the new defaults (settings and car on, the app file off).
- **Companion: a new structure** (`docs/design/companion-architecture.md`). Four sections on a rail (landscape) or a bar (portrait): «Огляд» (the 3D car with block sets beside it, or the cards over it in portrait with their own opacity «Прозорість карток»; an attention line naming the most urgent thing and where to fix it; the track), «Машинка» (the car full size), «Налаштування» (every app setting, one page per topic: connection, alerts and voice, tyres, the car's look and behaviour, the overview's sets, updates, permissions, the board's page) and «Сервіс» (link, media, beat, CAN, alert test, the car by hand with the scene's fps in developer mode, the settings snapshot). One 3D scene moves between the pages without being rebuilt. Home, More, Voice, the car settings sheet and the car screen's pages are gone; any page opens from an address (`--es dest settings/updates`).
- Companion: **the update survives navigation**: it runs in the app's scope, so leaving Settings › Оновлення or the app stops nothing, and coming back shows the step it is at.
- Companion: the setting «Показувати fps» is gone (developer mode shows the fps); 1.20.2's door-window on/off switch is no longer read (1.20.3–1.20.6 turned it into the door window's mode on the next save of the car settings; an app that had it off and saved nothing since gets the default «Завжди»).

### Removed
- `/api/logpush` and `/api/cfgsync` (404 now; `/api/cloud` replaces both, no shims), and the board page's cards «Логи в GitHub» (`cPush`) and «Синхронізація» (`cSync`).

### Fixed
- Companion: **the app updates itself only after the board has confirmed its OTA**: it used to install as soon as the board reported the new tag, while the image was still on trial and could still roll back. Now it waits for the tag and no trial left; a rollback stops the update with the board's reason.
- The board rebooted in a loop as soon as it pushed to GitHub over HTTPS: the `netjob` task's stack ran out in the TLS handshake (verifying GitHub's ECDSA certificate), because the log push's step functions were inlined into one 2.6 kB frame. They run in their own frames again (`src/net/LogPush.cpp`). That was not enough for the push over the board's own WiFi: one PUT used 7.1 kB of the 8 kB stack, and a later one ran past its end into the heap (a heap assert under `esp_http_client_cleanup`). The `netjob` stack is 12 kB now (`src/app/TaskPlan.h`). Through Companion the push uses ~4.3 kB.
- `/api/cloud` carried garbage in `sha`, `err`, `repo`, `device` and the device list's fields: the JSON kept pointers into a snapshot gone before the reply was sent (ArduinoJson takes a `const char[N]` as a literal). Every string is copied now.

## [1.20.9] - 2026-12-13

### Changed
- **The panel gets the OEM's bytes, and nothing else** (docs/oem-audit.md, section 2; AffaDisplay 2.2.0). The `74` popup and the street screen's two rows stay as they were: not in the captures is not a reason to switch them off. Two-row menu `[35]` 00 → 01, `[62]` 01 → 00, 13 frames (was 14); "no arrows" `00` → `0F`; boxes (notifications, rules, confirm) always three rows centred in 22, each ended by `0D` (were left-aligned, empty rows skipped, body space-filled); `setText` 8 space-padded cells, nothing past the declared length (were 14 NUL-padded); `selectMenuItem` `05 29 01 idx glyph thumb`. Each pinned against the OEM captures in the library's `test_oem_bytes`.

## [1.20.8] - 2026-12-13

### Added

- Авто › «Діагностика клімату»: «Читати поворотники (UCH)», off by default (owner,
  2026-12-13). Every 30 s `10 C0`, `21 14`, `21 15`, `10 81` to the UCH (0x745): the
  indicator faults DF012 / DF013 (byte 6: right 0x40 open/short, 0x80 bulb; left 0x08,
  0x10; byte 22 stored: right 0x40, left 0x08), the raw currents and the battery;
  reads only, the UCH's allowlist in `src/diag/ClimDiag.*`. The raw replies in
  `[diag] uch` lines. The belts' raw 2-bit fields from 0x651 byte 2 in the same card
  and in `[diag] belts` (passive).

### Changed

- Сервіс › «Проби дисплея (AFFA3)»: only probes whose frames the OEM sent stay on (owner,
  form #304). 30 of 42 are off, not deleted (`PB_OFF` in `web/js/89-probe.js`, the
  reason on each row): 77 text longer than 8 cells, with 0D/10 or another loc (T2-T11),
  other first bytes on 0x151 (C), 76 info rows with loc 40/20/21/24 (I), the street
  past 14 characters or with a '3' prefix (S3, S6, S7), 29 0B / 21 0B mode 1 with a
  number (X1, X3). Evidence: the 24 OEM captures and RENAULT_SH1_6.0.4.img
  (FUN_090f72ae, FUN_090f878e, FUN_090f76d8).

## [1.20.6] - 2026-12-12

### Added
- **The task watchdog's trace.** The IDF watches IDLE0 alone, so `reason=task_wdt` means core 0 ran tasks for 5 s without a break, and it names the starved task on the USB console only. The board now keeps its own: an idle hook on each core, and the watchdog's user hook (`esp_task_wdt_isr_user_handler`) writing into RTC memory the uptime, each core's idle age and running task, and every task's age, passes in the last second and longest pass. The next boot logs it as `W [wdt]` lines (flash log, log push). `src/app/WdtTrace.*`. For the car's boot 366 (BACKLOG «Findings»): the next one says which task held core 0.

### Fixed
- Companion: full screen in portrait lost the way to the menu (1.20.5 showed the car alone in any tall window): the car alone is for a small tall window only (PiP, the launcher's slot); full screen keeps the page's buttons, the car page has a Menu button, a tap on the car in the slot opens the menu (e2208d9).
- Companion: the note under «Якість» no longer says Low draws a smaller picture (full size since 1.20.4); it names what Maximum does (ad15cd7).
- The media screen's car data left out the outside temperature: the panel shows it in its own cell under the rows (the glass: «Outside -3C» above -3°C). The other rows move up (`MenuUi::withoutPanelCells`).

## [1.20.5] - 2026-12-12

### Added
- Companion: a window taller than wide (PiP, the launcher's vertical slot, split screen) shows the 3D car alone: no pages, dots, speed, chips or buttons; a wide window keeps today's layout, a wide PiP the compact one.

### Fixed
- The value in the picture's right cell kept its unit only when it fitted: the battery read a bare «13.62» (the V cut off by the five cells). A value too long with its unit now loses decimals, rounded: «13.6V» (`MenuUi::signalValue`, everywhere it is short on room).
- The media screen with no beat drew the chosen scene even when it was still or wrote times (the car: a still tryzub; TryzubClock's "0:59" beside the right cell's "0:59"): a scene that does not move, or draws a time or a clock, gives way to the VU while playing (the pause sign when paused).
- Companion: the beat never reached the board from the service while the Home check heard the music: Android gives a background app's Visualizer only silence unless its foreground service is of the microphone type. The service now takes `connectedDevice|microphone` when RECORD_AUDIO is granted (and right after the Home check grants it); Android 14 refusing it from the background falls back to the old type and says so in the board's log.
- Companion: the beat says why there is none into the board's log, on each change: `beat: sending via Usb`, `no RECORD_AUDIO`, `visualizer refused: …`, `only silence from the Visualizer`, `the board did not take it`.

## [1.20.4] - 2026-12-12

### Added
- **The media screen** (`street`, «Медіа: 2 рядки + картинка в такт музиці; без музики — дані авто»): two rows (title, artist), the panel's own clock and outside temperature under them, the track's position in the right cell. **The picture moves in time with the music**: Companion hears the head unit's output (Android's Visualizer, RECORD_AUDIO) and sends the level and 8 bands ~15 a second over the link (new frame `BEAT` 0x20 on USB/BLE, `POST /api/app/beat` on WiFi); the board draws eight bars with falling peaks and the level strip, the picture alone as `21 0B`. No Visualizer, no permission or silence: the chosen scene or play/pause, a second after the last beat.
- **No music, car data**: 3 s after the music stops (the Auto screen's rule), the media screen shows the car screen's first two rows (Display › Car), the first row's picture and the third row's value in the right cell; the music back, the media screen back. Log `[ui] street: car data / music`, `street: beat on/off`.
- Companion: **HDR light on the car** (a photographed studio, Poly Haven Studio Small 08, CC0, cmgen-prefiltered KTX with its SH) instead of the ray-cast room; MSAA 4x + FXAA, nothing drawn below the screen's size; new quality «Максимальна (суперсемплінг)» (2x supersampling) in the car settings.

## [1.20.3] - 2026-12-12

### Changed
- Box screens: rows are 15 cells (were 16): the preview agent saw the 16th touch the picture's frame line on the owner's photo.
- Companion: the door window has three modes in the car settings: «Завжди» (default), «Авто: коли сторінку авто не видно», «Вимк». For «Авто» the car screen counts as on screen only while it is resumed, or in PiP and not stashed at the edge (`onPictureInPictureUiStateChanged`); onStart/onStop alone said "on screen" for a tucked-away PiP or a launcher slot on another page. 1.20.2's on/off switch is read once (off stays off).

## [1.20.2] - 2026-12-12

### Changed
- **The screens are one list** (docs/design/screens.md, the owner's screens audit): what the panel shows is the one setting «Що показує щиток» (`screenMode`), the same on the page, in the panel menu (Display › Screen) and on the right knob. The box screens are screens of that list (`box`, `box_engine`, `box_trip`, `box_fuel`, `box_climate`, `box_drive`) and so is the new `street`; 1.20.1's side switches «Екрани-бокси» and «2 rows+clock», which overrode it, are gone (settings schema v11 carries a board's choice over: boxes on = the `box` screen, the street on = `street`).
- **The right knob turned while held steps that list** (in its order, Clock and Auto left to the menu, a car page with no value skipped) and stores the choice, so the page and the menu show it. Auto no longer throws the knob's page back.

### Added
- **The `street` screen**: two rows of now-playing (title / artist, then the album) beside the picture, the panel's own clock and outside temperature cells under them, and our text in the right cell: the clock, the track's position or, new, a car value («Текст на картинці» = «Авто: значення рядка 1»). The picture is the chosen scene, or play/pause.

### Fixed
- Box screens: the values ran under the picture's frame line ("80C" read "80(", the V of "12.43V" hidden): rows are 16 cells now.
- Switching screens: the old screen's full-width box is taken down first, so it no longer swallows or garbles the next screen.
- Companion: the door window shows also while the car screen is up (it never came while the car sat in PiP); the board's log says why it is not up (off, no overlay permission, demo doors, moving), the car settings say plainly when the overlay permission is missing; the service is restarted when its process dies.
- Companion: a Visualizer refusal is written into the board's log.

## [1.20.1] - 2026-12-12

### Fixed
- **An update could die at its end and leave the board on the old firmware** (the car, rc2 → rc3, boots 356/357): the car task kept reading the car bus over SPI while the image was written, and as the upload ended (`page upload over: core 0 idle watchdog back on`) the task watchdog rebooted the board with the car task stuck in `SPIClass::beginTransaction` (coredump: `Mcp2518Source::service` → `errorCounters`). The app then said "the board has not come back".

### Added
- **The update mode**: from the first byte of an update (the page, the app over USB/BLE/WiFi, or the board's own GitHub download) the car task stops reading the car bus and the climate read, and the screens, the pane, the animations and the media stop; the glass shows only "Updating 37%", then "Update OK / Rebooting..." or "Update FAILED / <why>" (shown 10 s, then everything resumes). An upload that breaks off without an end counts as failed after 30 s.
- On the first boot of a new image nothing goes on the car bus (the climate read) until the image is confirmed.
- `/api/status` `ota`: the update's state and percent, whether the image is on trial, and the last update that did not stay with why (`hung`, `crashed`, `power_cut`, `low_voltage`, `no_start`, `reset`).
- Companion: while the image goes to the board, the percent the board has written; when it went back, "The board went back to v…: v… did not stay, it hung at start / lost power in its first seconds …" instead of "has not come back".

### Changed (after rc3)
- The box screens move faster: B (default, «Анімувати лише картинку») sends the box again only when its text changes (a value at most every 500 ms) and the moving picture alone (`21 0B`, type 10), as fast as the wire takes it (~8 a second on the car: 1.12.9's logs; the 1-a-second cap rested on a stale bench figure and is gone); A (the switch off) sends both together, at most every 150 ms. Probe P3 shows whether the panel keeps the box under a picture alone.
- Companion: «Перевірка Visualizer» on Огляд › «Музика з планшета»: does the head unit let the app hear the music (the bands move or only silence). Nothing goes to the board.

### Added
- **Box screens** (Екран › Картинка › «Екрани-бокси», panel menu Display › Picture › Box screens; on by default): now-playing and the car pages as the OEM's `21 05` box with the picture (seen on glass in rc2, probes P1/P2): a title with a line under it, two rows of 17, the 48x48 picture beside. Pages: now-playing (title / artist / album or the position; the picture the chosen scene, else play or pause), ENGINE (coolant, battery), TRIP (average consumption, range), FUEL (fuel left, consumption now), CLIMATE (outside, cabin), DRIVE (speed, rpm); a car page is offered while the car has one of its values. A page changes at once, values and a moving scene at most once a second (`21 05` has no partial update). Car or now-playing chosen by the screen mode as before.
- **The right knob turned while held pages the box screens** (`PageNext`/`PagePrev`); held and let go without a turn opens the menu, now on the release (a turn may follow the hold); a short press is still OK. A turn while the menu is open scrolls it either way.
- Display › Picture in the panel menu: the box screens, the two-row street screen («2 rows+clock»), the line beside the picture and its text, the same settings as on the page.

### Changed
- The two-row street screen (`B3 52`, the panel wraps it 15 a row and keeps its clock and temperature; rc2 S6/S7) is a separate choice, off by default, now also for the Text layout; row 2 takes turns between the artist and the album.
- TryzubClock shows the track's position (moving), play or pause and the progress while a track has one, the clock otherwise; the text on the picture shows the position where the panel draws its own clock.
- No track splash over the box screens (their rows hold the whole title).
- `/api/health` media: `media_no_source` when the chosen source (app, head unit, iPhone) is silent; it said `media_no_phone` with the app playing.
- The log says each change of the track source (`[media] source: app -> hu`) and each track splash (`[ui] splash:`).
- Probes: another ▶ without a verdict is allowed, and no «Pnn RDY» on the glass before a probe.

### Removed
- rc2's «Текст біля картинки (OEM-бокс)» and «3-й рядок» (replaced by the box screens); settings schema v10 drops their keys and "longSt" (its meaning changed).

### Changed
- «Картинка + текст» (the Info layout and «Дані авто + картинка») is two rows beside the picture in the street line (`B3 52`): the title and the artist, or two car values, each in pages of 15 at words; row 1 is padded to 15 because the panel wraps the street by characters, 15 a row (seen on glass in rc2, probes S6/S7). The panel's clock and temperature stay. The info rows of 8 are not sent then. On by default («Картинка + текст: два рядки біля картинки», `paneLongStreet`); the `21 05` box (`pictureText`, it covers the whole glass) stays an option, off.
- Сервіс › «Проби дисплея (AFFA3)»: another ▶ without a verdict is allowed: the last probe is logged as skipped, the new one goes at once.

## [1.20.0] - 2026-12-12

### Added in rc2 (AffaDisplay 2.1, #335; nothing of it seen on glass yet)
- «Картинка + текст» (now-playing's Info layout, and «Дані авто + картинка») can draw its rows as the OEM firmware sends them outside route guidance (FUN_090f76d8): rows of 17 in the picture variant of the `21 05` box, then the picture with type 10 (`showTextBesidePicture`). Two rows by default (title and artist; two car values), the third slot empty. Екран › Картинка: «Текст біля картинки (OEM-бокс)» (`pictureText`) and «3-й рядок» (`pictureRow3`), both OFF until the probes P1/P2 show it on glass.
- The line beside the picture whole: up to 63 characters in one `B3 52`, which the panel wraps at a word (an OEM radio's photo), instead of 15-character pages: «Довгий рядок біля картинки» (`paneLongStreet`), OFF until the probes S6/S7 show the wrap.
- Сервіс › «Проби дисплея (AFFA3)»: P1/P2 (the box with 2 and 3 rows, then the picture type 10), S6/S7 (a long street with prefix "3" and ">"), X4 (the picture with "300m" in its header, mode 1). Only bytes the OEM firmware builds; the arrow without the capture's "OFF ROAD" pixels; each writes its bytes to the log.

### Fixed in rc2
- An update is confirmed as soon as the new image has started (setup done, every critical task running: seconds after boot); it is rolled back only when it did not start within 15 s or crashed before that. A later crash no longer throws the image away (on rc1 a reboot during the probes rolled the board back).
- The guidance screen and the probes send the street before the picture, as the OEM firmware (FUN_090f76d8) and the navi start capture.
- Every one-key setting held its own ~600-byte copy of the defaults in RAM (a `static const Settings` per field of Config's table, ~28 kB): one copy now. env:direct linked again (DRAM 37.9 % → 29.3 %).

### Added (AffaDisplay 2.0, the OEM navigation screen; not yet seen on glass)
- A line beside the picture (`B3 52`, 15 characters the panel wraps over two rows): Екран › Картинка › «Рядок біля картинки» (`paneLine`: off / track / car row 1; default track). Long text goes in 3 s pages. Wherever a picture is on the glass: a scene beside now-playing's narrow rows, and «Дані авто + картинка».
- Text on the picture itself (its header, then `29 0B` alone, 2 frames instead of the picture's 44): «Текст на картинці» (`paneValue`: off / clock / track position; default clock, not while a clock is drawn already; the rows then drop their clock).
- The panel menu draws a Bool as the OEM toggle list does: its check box (`kGlyphBoxOn/Off`), then the name, instead of "On/Off" at the end; the log writes [x] / [ ].
- The panel menu rewrites a changed row in place (`29 01` with its text, `setMenuRow`) instead of the whole screen and its highlight; `menuRowEdit` (web, on by default) turns it off.

### Changed
- The car file's decode map keeps only the owner's differences from the factory, by signal (`rows`, `consts`, `off`); a signal it does not name takes the factory's binding, so a new factory row is live without «Заводські прив'язки». «Back to factory» for the rules drops the file's `rules`, as it does for the map and the formulas.
- Settings: each NVS setting is one table line in `Config.cpp` (key and field), the default the field's own; the car file's parts saved, dropped and read one way.
- AffaDisplay v1.4.1 → v2.0.0 (breaking): the pane goes out as `showNavPicture` with a header from the OEM firmware (layout guidance 0x12 with the line, plain 0x10 without) instead of 1.x's boot header (`00 25 "ABCDEF" 01`).

### Removed
- Service › AFFA3 probes: group B (text inside the `B3 52` field: the reverse showed the text goes after the 15-byte field; S1-S5 send it that way).

## [1.12.18] - 2026-12-12

### Changed (breaking: the app and the board of 1.12.18 go together)
- Companion takes the car from the board alone: the head unit's canbox (com.syu.ms) is no longer a source (it only echoed what the board sends over the UART; the CAN screen still shows it beside the board's frames). The live feed asks only the signals it reads, by name (`GET /api/live?names=…`, `Sig.FEED`) instead of all 242 positionally every 400 ms; a request is given up after 2 s and a board answer older than 1.5 s is shown as no data, not as the last values. `/api/signal` is gone (the reminders read the feed).
- Companion: every board signal name the app reads lives in `Sig.kt`; a test checks each against the board's table (`src/vehicle/Signals.cpp`).
- Companion: one Update button takes the app and the board from one release: the board first (over the link, or its own address on a shared WiFi), then the APK once the board answers with the release's tag. Without the app the board still updates itself from GitHub.
- Companion: the car view is drawn with Filament only; the WebView engine and the «Renderer» setting are gone. The three.js page with its test panel is the PC viewer now (`tools/ccview`).
- Companion: the car screen's test bar, demo drive and fps counter only in the new «Developer mode» switch (off).
- The head unit stream: a value the car stopped sending is not sent on (10 s after its last frame; a climate read three intervals + 2 s; pinned values and the odometers never go stale).
- Alerts: one shape over USB, Bluetooth and WiFi; after a reconnect the board sends the last 30 s again and the app says each once.
- Companion: the car feed passes a frame only on a change; the link badge has its own clock.
- Link protocol 2: HTTP frames carry the app's request number (a late answer to an abandoned request is dropped); the app refuses a board on another protocol and ends a session with no frame for 5 s.
- Companion: no old-board paths (the 16383-byte net window, the page chosen by firmware version).
- The code: one fixed-point formatter (`utils/Fixed.h`); one value/age writer in WebUiMap (a pinned value's age is null everywhere).

### Removed
- The `[stk]` log line (`[task]` has the same; the low-stack warning stays).
- Companion: the board tyre values (`tyre_*`, boards before 1.12.16) in the tyre panel; the app's own check is the only one.

### Fixed
- A formula's value (Trip › Range, own signals) read "--" on the panel while current: a formula runs only when an input's value changes, so with steady inputs its timestamp aged past 5 s. On each formula tick a target now takes the timestamp of its oldest input (`State::restamp`), without counting as a change.
- The verified marks were rewritten false-then-true for every formula target on each map edit, pin or test; the head unit's task on the other core could read the false one (the 0x28 climate bytes). They are worked out first and each written once, only when it changes.
- After the car bus went silent, the odometers stayed blank until the car sent them again (the next km): the last known ones (NVS) stand in again, as at start.
- Companion: the road style chosen in the car view was applied only when changed, not when the screen opened.
- Companion: the door window's car (Filament), parked at 1 x 1 px between doors, kept drawing on the main thread for the whole drive when the last state was moving; it stops while parked (`FilamentCarView.paused`), and a prewarmed one after its first frames.

## [1.12.17] - 2026-12-11

### Changed
- The car screens (#330): the driver's words instead of signal ids («Coolant», «Battery», «Fuel», ...; at most 8 characters, also in the panel menu's Live data; a signal with none keeps its name); no «?» after an unverified value on the car screen (Live data and the page keep it); Car+icon's first row beside a battery or a thermometer is the value alone.
- One clock per view: the pane's carousel no longer stops on the clock face, and the rows drop their clock while the pane shows one (Clock or the tryzub clock, picked by hand).
- The panel menu: Display › Music › Text style steps through five styles (classic, minimal, bigtitle, plain, tape; the page keeps all fifteen); Scene, Carousel and Scene speed read «hidden» and do not edit while the layout covers the pane (fullscreen, menu); the Екран page says so on the picture card.
- The panel menu (hold the right knob), after the owner's audit: `< Exit`, Display (Screen; Music: layout, style, scene, carousel, splash; Car: preset and rows; Popups: key popup, its time, notifications), Sources (track source, clock by phone), Lights, Live data (was «Car data»), Network (its header is the address; «Show address», «Join WiFi»), «Screen off (knob on)» (the glass only, was «Power off»), Service (log level, «Reboot board», which asks «< No» / «Yes, reboot»; was «Restart» at the root).
- What the display shows is one choice, Display › Screen: music, car, car+icon, clock (nothing of ours). Car+icon sends the car rows as the info screen (three rows, 8 characters, beside the pane) and puts a picture of the first row in the pane: a battery for volts, a thermometer for degrees, else a clock face with the time (the trip preset too); the shapes are AffaDisplay's bench icons, drawn larger (`src/display/CarIcon.*`). It replaces the two switches «Audio screen» and «Car screen › Show», where the car screen won whatever the other said. Settings schema v8 carries them over (car on = car, else music on = music, both off = clock) and drops `mediaScr` / `carScr` from NVS; `/api/settings` has `screenMode` instead of `mediaScreen` / `carScreen`; a settings file exported before is read the same way (its two switches become `screenMode` by the same rule). `/api/media` `auto` still works: off = clock, on = music unless a car screen is chosen. The Екран page has one «Показувати» choice instead of two switches.
- Companion's car view: the road while driving is a style, by default two faint still lines on our lane's side (the owner's pick, «C»); the others in the car view's settings.
- Companion's car view: the CC's roof folds as soon as the board says it starts (`roof_pos` 3 opening, 2 closing), over 20 s (about the car's own fold, `models.json` `roofSeconds`); the head unit launcher's slot opens the car at once when the app runs embedded (another display, multi-window, PiP or a small window), switch «the slot opens the car» (on by default); the slot's figures go to the board's log.
- The code, no behaviour change (architecture audit steps 8-10): the web takes its pointers and hooks as one `WebUi::Deps` (`g_web.attach`) instead of 21 `attach*` calls; the car task is split into `CarRules.cpp` (rules, popups, the alert ring), `CarKeep.cpp` (odometer and service edge) and `CarLearn.cpp` (the gear learner); the ui task into `UiMedia.cpp` (the now-playing rows) and `UiPanelWatch.cpp` (the panel's counts).

### Fixed
- The car screen stayed under a track splash's fullscreen until its next change or its 10 s refresh; it now repaints when the splash ends.
- The low-fuel warning came often in a low tank: the cluster's lamp flickers as the fuel sloshes in turns, and the rule fired on each rise (`rises(fuel_low)`, at most every 5 min). It now waits for a steady lamp: the lamp averaged over a minute, on once it has stayed at 0.8 or more for two minutes, off again only below 0.2 (a refill), said at most once per 30 min (`RuleSet::FUEL_LOW_WHEN`, `latch()`/`held()`/`avg()`). A saved car file goes to version 3 once at boot: the factory's `fuel_low` row takes the new formula (and 1800 s for the factory's 300 s); a rule the owner changed is kept.
- Companion: reversing looked like driving forwards in the car view; the road and the wheels now run backwards in reverse.
- Companion: the car view's steering turned the wrong way (the board's angle is negative to the left, the view's positive).
- The board said only its version (`1.12.16`), never which rc it runs, though the image knows its tag (since 1.12.16): `/api/status`, `/api/health` and `/api/fw` give `tag` (`v1.12.16-rc2`; the image's own, else the last GitHub install's of this version; "" when unknown), the Плата page and the footer show it, and Companion shows it and offers the board's image only when it is newer by the full tag (rc1 < rc2 < final). A board without `tag` (1.12.16 and older) is offered the image as before.

### Added
- Сервіс (developer mode) › «Проби дисплея (AFFA3)»: the hunt for a longer or two-row radio text beside the picture as buttons (docs/affa3-protocol.md §3.5): first the street beside the picture as the Carminat firmware sends it (the guidance picture, then `B3 52` + a 15-byte field with `3E 00` = ">" + the name + NUL; also with the owner's own text) and the picture's caption without the bitmap (`29 0B`), then the plain `77` text with other lengths, separators and `loc` bytes, its neighbouring commands, the OEM's `B3 52` field, the info rows without a highlight, the picture's two headers. A session holds the glass for the page and records the panel bus: every frame both ways into a ring the page shows and into the capture as bus 1 (`Capture::PANEL`, never change-filtered), for 20 minutes at most, renewed by each step; off, nothing is recorded. Each probe puts `Pnn RDY` and `Pnn END` on the glass around it, reads `registered` after it, and marks every step in the log (`[disp] probe …`) and the capture. One route, `POST /api/display/probe` (arm, mark, the frames after `since`).
- Display › Screen › `auto` (#330): music while something plays, the car screen 3 s after it stops, 5 s of music on a new track (a head unit's title with no play state counts as playing).
- Display › Popups › Track splash: `off`, `music` (over now-playing's narrow layouts only) or `always` (also over the car screens, any layout), and «Splash time» (1-20 s, moved from Music). Settings schema v9 keeps each board as it was: a 0 length = off, a narrow music layout (info, text, where the splash also covered the car screen) = always, else music. `/api/media` `splashMs` 0 still means off. A settings file from before is read the same way.

### Removed
- The «Пошук екрана навігації» card and `POST /api/display/sweep`: replaced by the probe page (its picture rows never reached the glass: the 302 bytes went without the first frame's PCI).

## [1.12.16] - 2026-12-11

### Added (rc3)
- The handbrake warning on the intent (#317): handbrake up, engine running and a gear going in (reverse, or out of neutral with the clutch down) for 0.4 s warns before the car moves, as well as the speed band.
- The formula language's `latch(set, reset)`: on from when `set` holds until `reset` holds (a hysteresis).
- Companion's car view (#316/#321): one car model table for both engines (`carview/models.json`, `CarModel.load`); the CC with its roof folding in the view, doors, hood and side windows, lamps per node; number plates (Settings of the car view, CC); the road and a chase camera while driving. The bought CC model is not in the public APK (the free `cc_open` is shown instead).
- Companion PiP and the launcher's slot (#315): always upright; swipe between the clean car, the tyres and the graphs (pages translucent over the car, own opacity); status chips as lamp symbols; an R chip in reverse; a tall slot frames the car closer. The door window is built once and kept parked (no ANR when a door opens), sizes 70/85/100 %, a «car only» switch.

### Removed
- The board's own tyre check (`src/vehicle/Itpms.*`): its calibration, its warning, its pressures to the head unit's tyre panel (`0x25`), the `tyre_*` signals, Settings › Tyres (`tyreThr`, `tyreBarF`, `tyreBarR`, dropped from NVS by settings schema v6) and the calibration in NVS (`odo` tyK, ty0..ty3, dropped once at boot). The tyre check is the Companion app's (`ItpmsAuto`), from the raw wheel speeds the board passes on (`wheel_fl` .. `wheel_rr` in `/api/map?live=1`, over USB, Bluetooth or WiFi). The car page keeps a «Колеса» card: the four raw counts live and «Додати колеса в мапу» (`POST /api/tyres {"bind":true}`).
- Settings › Reminders (`remindLightsKmh`, `remindBrakeKmh`): settings schema v7 carries the two speeds into the car file's reminder rows (0 = the row off) and drops `rmLights` / `rmBrake` from NVS. A saved `/cfg/car.json` goes to version 2 once at boot: its `formulas` gain the two rows (a row of that name already there is kept). A settings file exported before this and imported later does not get them added.

### Fixed
- An rc put on by hand never saw the next rc (1.12.15-rc1 did not offer rc2): the image's version is the final's, and only a GitHub install wrote which rc it was. The release workflow now bakes the tag into the rc it builds (`RELEASE_TAG` -> `tools/version.py` -> `MegaOpen::releaseTag()`), and the update check uses it first (`GhRelease::runningTag`): 1.12.16-rc1 < rc2 < 1.12.16.
- Companion: the dipped beam is the board's `light_dip` (was read as `light_dipped`): the board's value lights the model's dipped lamps and the CAN view's cell matches.

### Changed
- The panel menu (#292): one op on the panel at a time (`src/ui/MenuSender.*`): nothing new goes out until the last screen or highlight is answered, then the cursor as it is now, so a screen never overtakes highlights still queued (the library coalesces a menu screen at the old one's place; broken since the panel's highlight, f079b6f). Every step reaches the glass at once (the keys wake the ui task), the cursor stops at the first and last rows instead of wrapping (the Carminat's own menus), «WiFi: connect» reads "WiFi: joining.." (or "WiFi off: app on USB") on its own row. Log: each `[menu]` step says `knob` or `panel/web`, the closing line counts steps and lost ones, and `[knobs]` gives the knobs' totals every 10 s when they changed.
- The driving reminders (`drive_no_lights`, `drive_handbrake`, with the handbrake's intent of #317) are two factory formula rows on «Мапа › Формули» instead of C++ in `Derived`: the speed band is the new `latch(set, reset)` (on at 10 / 5 km/h, off below half), the intent `held(..., 0.4)`. The owner edits them like any row; the rules' popups are unchanged.
- Companion asks the board for its values once: the CAN view and the reminders read the car feed's last `/api/map?live=1` while it is fresh instead of polling it again.
- The T-2CAN envs share one flag list in `platformio.ini` (`[t2can_common]`).



## [1.12.15] - 2026-12-01

### Changed
- The web page's editors no longer open inside their list: a rule, a head-unit field («Поля ГУ») and a signal's binding («Сигнали») open in a window over the page (from the bottom on a phone, in the middle on a wider screen such as the head unit's), with a dimmed page under it; a tap outside, ✕ or Esc closes it. The list stays one row a record. A closed rule's name reads as text and opens it; the rule's window has its own «Зберегти» (saves all rules and closes on success).

### Added
- **The board's settings on GitHub** (`<device>/config/settings.json`, next to the car file; `src/cfg/SettingsSync.*`, `src/net/CfgSync.*`). Every registry setting except the WiFi password, the radio code and the WiFi auto-join goes up as a file with its own description (`meta`: type, range, unit, the options of an enum), and a copy edited on GitHub (by hand, or on the new page `installer/settings.html`) comes down BY ITSELF when only GitHub's side changed: at the first check after the link is up (45 s), then every 10 minutes. A setting that is read once at boot reboots the board 3 s after taking the copy, moving or not (the owner's call). The CAN speed, the panel's role and type, the head unit's protocol and baud are on a TRIAL: the old values are kept, and 2 minutes into the next boot every bus the change could break must show life (CAN frames, the panel registered, head unit frames) or the old values go back and the board reboots again (up to 5 boots with no bus alive at all, then back). Both sides changed is a conflict, as for the car file: shown on «Плата», two buttons. `/api/cfgsync` answers for both files (`settings` object, `do` + `file`).
- `installer/settings.html`: one static page (GitHub Pages root, or a file) that reads the settings file with the owner's fine-grained token (kept in the browser's localStorage only), draws every setting with its Ukrainian words, and saves with a commit.
- The Плата page's update section shows, once a check has found a newer release, the image's direct link and the release page, for a phone to download and upload by hand.
- The head unit's screen follows the dash dimmer (`0x645`, the instrument illumination). Settings «Магнітола»: `huBright` (off by default), `huBrightGain` (%), `huBrightMin`, `huBrightMax` (0-100); the instruments unlit = the max. The board sends the level to MegaOpen Companion as a link event (`{"t":"bright","v":n}`, USB or Bluetooth, at most every 300 ms); the app sets it through the DUDU7's `com.syu.ms` toolkit (command 10, the level of the day or night mode the unit is in; its range is the unit's own, about 60-100 % of the backlight). Found in the decompiled `com.syu.ms`; never run on the head unit. Log `[app] bright: ...`.
- Companion: the head unit's Android settings (System, Secure, Global) into the board's log: what changed since the last connection on each connection (everything the first time), every row on «Знімок налаштувань у лог плати» (Діагностика), and each change as it happens (`[app] settings set <table> <key>: old -> new`). To find what the DUDU7's own modes (its «deep dark») write, without adb.
- Companion: one queue for every line it puts into the board's log (`board/BoardLog.kt`), since the board takes one line every 300 ms and dropped the rest.

## [1.12.14] - 2026-11-30

### Added
- A signal `starter` (the starter is cranking): `0x1F9` byte 0 bit 4, from Racelogic's file for the Mégane II; in the car's recordings it rises only at 0 rpm. A hypothesis until checked in the car.
- «Авто» › «Шини» › «Показати пробну»: the head unit's tyre panel for 30 s with made-up values (the set pressures, the rear left at half, the alarm), to see whether the tablet draws it; no calibration or driving needed.
- A tyre check from the wheel speeds (an indirect TPMS). The four wheels are on the car's bus (`0x284` front, `0x285` rear, 50 frames a second; new signals `wheel_fl` .. `wheel_rr`). No pressure is measured: a tyre that lost pressure is smaller and its wheel turns faster, about 0.15 % for a quarter of the pressure. On a straight road at a steady speed from 40 km/h the board compares the wheels in blocks of 30 s against a calibration and names the wheel that is off two blocks in a row (`tyre_state`, `tyre_low`, `tyre_fl` .. `tyre_rr`; log `[tyre]`). «Авто» has the card: the wheels and the steering live, «Калібрувати» (after pumping or changing tyres; a minute of steady driving), «Поміняти лівий і правий» (which bytes are the left wheel is not checked in the car yet). To the head unit it goes as the tyre panel (`0x25`): the pressure set in the card for a wheel that is fine, a lower estimate and the alarm for the low one; pressure 0 sends nothing. Settings `tyreThr`, `tyreBarF`, `tyreBarR`. Tested on three recorded drives of the owner's car (no warning as recorded; each wheel named when made 0.3 % faster); never run in the car. A map saved before this build has no wheel rows: the card offers «Додати колеса в мапу».

## [1.12.13] - 2026-11-29

### Fixed
- The knob rings stayed lit after the ignition went off: the head unit (DUDU7) says `81 00` and then keeps sending its clock every minute, so the «Radio asleep» silence never came. The rings now go dark at once on `81 00` and come back on `81 01` (or on any frame but the clock). The silence time stays as the second way, for a unit that says nothing; 0 still means never dark. Log: `[hu] head unit says it is off (81 00)` / `is back on`.
- USB link: a long reply from the app (the release list, a firmware image) lost packets on the way in, so an update through the app on USB failed with `gh_json: InvalidInput` while small exchanges passed. The board re-armed its receive endpoint a moment before the previous packet was stored, and the next one found no room. Written from the car's logs and the code; not reproduced on the bench.

### Added
- The panel menu writes each step to the log: `[menu] next -> 3/9 top 2 depth 0 "Lights"`.

## [1.12.12] - 2026-11-29

### Added
- The car config (`/cfg/car.json`: signal bindings, the head unit's fields, formulas, rules) is kept as a copy on GitHub, in the log repository and with its token: `<repo>/<device>/config/car.json`. The board uploads it a minute after a change and once after boot. «Плата» › «Конфіг авто в GitHub»: which side is newer, «Взяти з GitHub», «Залити на GitHub», and the switch «Брати автоматично» (at start, takes a copy only GitHub's side changed). Changed on both sides is shown as a conflict and nothing is overwritten. A copy coming down is checked whole first; the file it replaces stays as `/cfg/car.prev`. `GET/POST /api/cfgsync`, log tag `[sync]`.

## [1.12.11] - 2026-11-29

### Added
- The head unit's frames are in the log at the normal level: `[hu] R 81 01`, with the text column when it is text. A frame with the same bytes as one printed in the last minute is counted and not printed again. The pushed log now shows what the unit sends, also when it switches off.
- Lights › «Radio asleep» (`ledHuSleep`, 90 s by default, 0 = never, the least is 70): the knob rings go dark after that long without a frame from the head unit and come back with the next one. A board that never heard a head unit keeps its lights.
- Signal `hu_quiet`: seconds since the head unit's last frame, for a formula or a rule.
- Panel menu: «Restart», the last row.

## [1.12.10] - 2026-11-26

### Added
- The status file the board pushes to GitHub every 10 minutes has a `car` part: every signal with a value, what each field of the head unit is sent now, and the fields that take another signal. The same object is `GET /api/car`. A wrong number on the head unit can be traced from home.

## [1.12.9] - 2026-11-26

### Added
- Companion tells the board what the head unit is on every connection (`POST /api/app/info`): model, Android, the firmware build and its date, the versions of the launcher and of the canbox decoder. The board writes it as `[app]` lines, so the pushed log names the head unit's firmware.

### Fixed
- Companion's «Оновити плату» asks `/ota/start` up to three times: one such request on the bench got no answer and the upload after it failed.

## [1.12.8] - 2026-11-26

### Added
- The board's own numbers are signals: `board_heap`, `board_heap_min`, `board_psram` (kB), `board_uptime` (min), `wifi_rssi` (dBm). A field of the head unit, a formula or a rule takes them by name; on «Мапа › Сигнали» they are the class «Плата».

### Changed
- «Мапа › Поля ГУ», «Звідки» → «інший сигнал»: first where the signal is from (CAN ✓, CAN ?, computed, the board, own, constants), then a signal of that class with its value now. It was one list of every signal.
- The class of computed signals is «Розрахунок»; «Плата» now means the board's hardware.

## [1.12.7] - 2026-11-26

### Added
- Companion, «Ще › Оновлення»: «Перевірити» also looks for the board's firmware, and «Оновити плату» downloads the image on the head unit (checked against `SHA256SUMS`) and hands it to the board over plain HTTP, straight to the board's WiFi address when the head unit reaches it, else over the USB or Bluetooth link. For a board in the car, whose own GitHub download breaks for lack of memory.

## [1.12.6] - 2026-11-25

### Changed
- «Мапа › Правила»: each rule is one row (the switch, the name, «when → do», its state); ▾ opens one for editing, the others stay rows. The switch saves at once, so a talkative rule is off in one touch.
- A rule on an event (`changed`, `rises`, `falls`) may pause 1 s instead of 5: two gear shifts 2 s apart are two popups. A rule on a state keeps the 5 s floor.

### Added
- Templates under «when»: with a signal's name typed in, «on every change», «when it appears», «when it goes» wrap it into the event and set the pause to 1 s.

### Fixed
- The «when» field of a rule was 62 px wide and showed the formula in capitals (it had the hex-code field's style); its live check («= value» under the field) threw instead of showing.
- An event rule's popup is shown once the glass is free (within 4 s) even if its formula no longer holds by then; it was dropped when anything the formula reads had moved while the panel menu was up.

## [1.12.5] - 2026-11-25

### Fixed
- 1st gear is recognised: its ratio is 91 (the car's log of 2026-11-23: 90..94, 298 s), not the guessed 80, which never matched, so the car drove in "gear 0". A stored 80 (the old guess, saved with the other settings) is dropped on the first boot, a value you set yourself stays (settings schema v5).
- A rule on an event (`changed(gear)`, `rises(...)`, `falls(...)`) fires on every event. Two changes in a row counted as one condition that "still holds", so a gear popup came once and then never again.

### Added
- Companion: an alert as a window over whatever is on the screen (the map, the player) for 2.5 s: the three warnings and every popup of your own rules, a gear on each shift, said or not. «Голос › Вікно поверх інших програм», on by default; Android asks once for "Display over other apps" (the button under the switch).

### Changed
- Companion: your own rules are no longer said aloud unless «Голос › Озвучувати власні правила» is on (it was on by default, so every gear popup was spoken). Lights, handbrake and fuel are said as before.
- The gear holds through a shift: with the clutch down, or the ratio between two gears, it stays the last gear matched (3 -> 4, no 0 between). 0 is neutral, a standstill or no engine speed.

## [1.12.4] - 2026-11-24

### Changed
- The car task runs in every build, with no bus source too: the commands, the staged maps and the test expiry have one home, and the loop's fallback for a build without a car source is gone. With it went the panel-bus feed of the per-ID table (`/api/can`), which no build used; the panel's frames stay in the raw frame ring.

## [1.12.3] - 2026-11-24

### Fixed
- A gesture seen while the rules are being saved can no longer fire another rule's actions: it carries the save its row belongs to, and the car task drops one of another save (`[rule] gesture for row N of an older rule set: dropped`).
- A notification from the phone is logged and folded into its popup rows on ble_svc, not on the NimBLE host task's stack; the BLE link's subscribe lines go through the queued log.

### Added
- `[ota] the last update did not stay`: a warning, once, when the bootloader went back to the previous image (the new one was unhealthy, or it was reset in its first 60 s: key off counts).
- `[car] ... paced=N`: the car task sleeps one tick after 16 full drains in a row, so a babbling bus cannot starve the web server and the log.

### Changed
- `Keys::GestureEngine` (was `MacroEngine`): the names follow the gesture rules; the BLE service files moved into `src/ble/`. No behaviour, API or stored-data change.
- More replies are streamed instead of built as one `String` (`/api/display`, the stalk map, the formula check, the config import).

## [1.12.2] - 2026-11-24

### Fixed
- **Car values no longer freeze on the head unit when the car's bus goes silent.** After 5 s with no frame (key off, a connector, a rate search) speed and rpm read 0 and the other decoded values are dropped, so the head unit and the rules stop running on the last ones (`[car] bus silent`). Pinned signals stay.
- **A pending request through the app could hang the board's GitHub jobs for good** when the link dropped at the wrong moment: no log push and no update check until a reboot, over WiFi too.
- **One `/api/map` row without `byte` switched all decoding off** (and the saved map was discarded at the next boot). The row is refused now.
- **Saving the rules no longer fires every rule that already holds.** A saved set learns the level; the next crossing fires as before. A rule true at boot still fires once.
- **The climate read never transmits at a hand-set bitrate until a frame has been heard at it.**
- Saving the log-push settings no longer rewinds the CAN push to what was last stored.
- A popup text cut at its length never ends inside a character; a `K_CLOSE` lost to a full queue no longer leaves the panel menu on the glass; `/api/can/ids` for a frame with no data.

### Changed
- `WebUi.cpp` is the server and the core routes (506 lines, was 2689); the routes live by topic in `WebUiSettings`, `WebUiDisplay`, `WebUiMedia`, `WebUiCan`, `WebUiStatus`, the shared helpers in `WebUiKit.h`. `check_rules`, `check_nav` and `check_i18n` read every `WebUi*.cpp`.
- `GET /api/config` streams the map, the head-unit fields, the formulas and the rules straight into the reply (each was a whole `String` first).
- The odometer and the service edge are written to NVS by net_svc, not by the car task between frames.
- The OTA trial also wants the web server to take a connection before it confirms: an image whose server never came up is rolled back.
- The mDNS name is read through a locked copy (the panel menu's address row read a `String` another task rewrites).

## [1.12.1] - 2026-11-24

### Changed
- `main.cpp` is the wiring only (510 lines, was 2931): each task's glue lives beside it (`app/NetHooks`, `KeyPath`, `HuLink`, `Media`, `LoopTask`, `RuleActions`, `BootLog`, `LogSetup`, `ble/BleService`). No behaviour change intended.
- WiFi comes back 10 s after the app leaves USB (was 30 s; with «No WiFi on USB»).
- From the AP the board retries the saved networks every 15 s (was 60): the hotspot is dual-band and moves to 5 GHz once a phone joins first, so the board has to get in while it is on 2.4.

### Added
- **Panel menu: «WiFi: connect»** below the address row: scan and join the saved networks now (`[wifi] join now`). The menu stays open; the address row above shows the result.

### Fixed
- **The update check through the app failed («gh_json: IncompleteInput»).** The board's buffer for a reply fetched through the app held one byte less than the app was allowed to send ahead, so any reply over 16 kB (GitHub's release list since 1.11.0) was cut. The board holds the full window now; the app (and `tools/usb_link.py`) sends one byte less, so a board up to 1.12.0 can be updated through the new app.
- **Panel menu: the cursor is the panel's highlight, the window slides.** The menu drew a `>` into the row and kept the cursor on the top row, the panel's highlight never moved. Now as MeganeCAN: two rows, the highlight (`29 01`) moves inside them, the text scrolls by a row only past an edge; no down arrow on the last row. A step inside the window sends only the highlight; the header lost its `2/6` counter so it does not redraw on every step. The highlight goes FIFO, so it can never overtake a newer screen.


## [1.12.0] - 2026-11-23

Stabilisation after the car's 2026-11-22 drive (boots 282–292): panics on a USB replug, the app's USB link that never came up, heap dips, panel stalls from flash writes. Plan and evidence: `docs/design/stabilisation-1-12.md`.

### Fixed
- **Panic on a USB replug.** The USB event handler logged on the core's 2 kB `arduino_usb_events` stack and overflowed it (car boots 289/290). It now only counts; applink says it.
- **The app over USB never got the board's HELLO answer.** A 128-byte reply ended on a full 64-byte packet with no short packet, and Android's read never completed. A frame of a multiple of 64 bytes now carries one filler byte (the APK, WebUSB page and `tools/usb_link.py` skip it).
- **The USB link stopped taking data under load.** applink and TinyUSB's `usbd` task raced to arm the endpoints; applink re-arms them every pass (`Pipe::kick`).
- **applink blocked for seconds.** Non-blocking loopback sockets and resumable writes: one pipe never stalls the other, control frames go first.
- **Flash writes froze both cores ~21 ms every ~2 s.** CAN capture keeps its data in RAM and pushes it from there; warnings flush the flash log at most every 5 s.

### Added
- **CAN capture v2** (`MOCAP2`): ~4.9 B a record instead of 18, self-contained 64 kB / 60 s segments, a 2 MB RAM ring (`cap.ramMB`), pushed from RAM while online; flash only when standing (`cap.spill`: `standing` | `paced`), «зберегти» refused while moving (`e.moving`). `tools/can_dump.py` reads v1 and v2 (`pack` converts).
- **Heap budget for network jobs** (`NetBudget`): background pushes wait (`[push] held`); a user's check/install runs or answers `e.heap_low`. Failed allocations counted (`allocFail` in `/api/status`, `[mem] alloc failed`).
- **Diagnostics:** `[link]`/`[usbbus]` status lines; `W [link] HELLO_ACK not sent`; supervisor `W [sup] late task=`; `[stk]` with the core's tasks; `[win]` with `at=`/`ctx=`; `W [mem] low` / `W [stk] low`; `LOGQ` for foreign contexts (`logq drops` in `[hb]`); `tools/check_rules.py` rejects logging in event handlers and `tud_*_cb`.
- `env:t2can_wdt`: the task watchdog path (off in the release builds).

### Changed
- `ble_svc` waits 200 ms with no peer; `net_svc` sleeps to its next deadline; the heap window is sampled by a timer.

## [1.11.0] - 2026-11-08

The web installer, and WiFi from it (Improv).

### Added
- **Web installer.** <https://barbedx.github.io/MegaOpen/> (ESP Web Tools, Chrome/Edge) flashes the Latest release, or a newer pre-release, over USB with no Python. A running board goes into download mode from the page («Перевести в режим прошивки», a 1200-baud open of its USB port; no buttons). The image is written around the `nvs` partition, so settings and WiFi survive. GitHub Pages builds the site after every release (`tools/stage_installer.py`, `.github/workflows/pages.yml`); the WebUSB page stays at `/usb/`.
- **WiFi from the installer (Improv).** The firmware speaks Improv Wi-Fi on its USB serial (`src/net/Improv.*`, `ImprovSerial.*`): «Встановити» on a running board → «Connect to Wi-Fi» lists the networks it sees, and the board joins the chosen one at once, no reboot, and answers with its address. The network is saved as the first one only after it joined; a wrong password leaves the old one in place. Host test `test_improv`.

### Fixed
- **README's first flash wiped the settings.** The whole `-factory.bin` at `0x0` pads over `nvs` with 0xFF; README and the release notes now say so and point at the installer.

## [1.10.0] - 2026-11-07

MegaOpen Companion over Bluetooth, and now playing from the head unit's apps with the cover.

### Added
- **MegaOpen Companion over Bluetooth.** The app reaches the board over BLE as it does over USB: one GATT service (`4d4f0100-…`) carries the same frames (the settings page, the alerts, the board's internet). It runs in every Bluetooth mode but «Вимкнено»; the new mode «Лише апка на ГУ» (`bleMode` `app`) is the link alone. The first write bonds (an encrypted link only). WiFi is not touched by it: the log push and the GitHub update go through the app over BLE only when the board's WiFi is offline (the head unit's hotspot gone to 5 GHz). docs/design/usb-link.md «Over Bluetooth LE». In the app: «Підключення» Авто (USB → Bluetooth → WiFi) / only one, the board picker, the next retry on screen.
- **Now playing from the head unit's apps.** Companion reads the playing media session on the head unit (Spotify, YouTube Music, a radio app, DUDU's player when it publishes one) and posts it (`POST /api/app/media`, `POST /api/app/art`): title, artist, album, the player's name, play state and position, and the cover as a 48×48 one-bit picture. «Джерело треку» has «апка на ГУ»; «авто» takes the app first while it plays, then the head unit's own text, then the iPhone. The pane's new scene «обкладинка» shows the cover (the Media scene until there is one); the glass preview on «Екран» shows it too. Host test `test_appmedia`. docs/design/companion-media.md.
- `/api/health` chain `app` (`app_usb`, `app_ble`, `app_none`, `app_none_ble_off`, with `mediaPosts`, `mediaAgoMs`) and its row «Апка на ГУ» on «Огляд»; `/api/status` `linkVia` and `ble` beside `usb`; log tag `[link]`.

### Changed
- The link's code is one session over two transports: `src/link/LinkSession.*` (HELLO, the channels to httpd, the events, the app's internet), `UsbPipe.*`, `BlePipe.*`, served by one task `applink` (was `usblink`) in `AppLink.*`; `UsbLink.*` is gone. The frame buffers moved from DRAM to PSRAM: 3.5 kB less static DRAM than 1.9.0.
- `/api/status` `usb`: the session counters as before, plus `up` and `lastRxAgoMs`.

### Fixed
- «Перевірити» and «Встановити» (GitHub update) refused with `fw_ap` whenever the board's WiFi was not connected, even with the app on the link offering its internet: now any way out counts (WiFi, or Companion over USB or Bluetooth). Its words say so.

## [1.9.0] - 2026-11-03

The panel role (radio emulator or radio extension) and the clean-out of what older firmware left behind.

### Changed
- **The board's role on the display bus, named.** «Реєструвати щиток» (`funcReg`, a switch read in seven places) is now one setting with two values, `panelRole`: **Емулятор магнітоли** (`emulator`, no stock radio: the board is the radio) or **Доповнення магнітоли** (`extension`, the stock radio stays and the board draws over it). Екран → Панель → «Роль на шині», applied by a restart; the update turns the old switch into the role (on = emulator, off = extension) and removes the old key. The role is applied in one place (`App::Panel::begin`: the library's passive mode for the extension), and the extension role's own work lives in one module (`app/StockRadio`).
- **The radio code exists in the extension role only.** In the emulator role `radioCode` is not sent by `GET /api/settings`, not shown, and a `POST` is refused as `radioCode: role`; nothing about a stock radio runs.
- **The bus watch reports, it no longer decides.** The emulator used to go silent (passive, TX off, listen-only) for 30 s windows whenever another master synced, then probe again, and held its TX gate shut for a 3 s listen window at boot. Now the board does what its role says, and the watch only tells when the bus disagrees: health `panel_foreign_master` (emulator, another radio syncs) and the new `panel_no_radio` (extension, no stock radio heard), one `[panel]` line per change. The library's own TX gate (nobody ACKs) is unchanged.

- **Stored settings migrate in one place.** `src/cfg/Migrations.*` rewrites what older firmware stored into today's NVS keys before Config reads any, one numbered step per format change (the recipe is in `Migrations.h`); Config itself reads and writes only today's keys, and `tools/check_rules.py` fails on a key it reads but never writes. A step removes the keys it replaces in the same step: nothing is left behind for later (a rollback finds those settings at their defaults). Schema v4: `funcReg` becomes `panelRole`; removed with it everything older firmware left in NVS (`funcReg`, the car screen's index keys `carSig0..2`/`carSigV`, 1.6.1's `gr1..5`, 1.6.x's tables `decode`/`huFmap`/`alerts`/`macros`). Host test `test_migrations`. The old steps v1/v2 only set defaults on fresh boards and are gone: a fresh board's notification popup is now off, as `Settings.h` always said.
- **Findings go to the backlog.** `docs/BACKLOG.md` → «Findings» collects every inconsistency, bug or suspicion an agent sees, for the owner's sweeps (CLAUDE.md says so).

### Removed
- `POST /api/display` (it wrote `displayType` and `funcReg` beside the registry): both are registry entries, `POST /api/settings`. `GET /api/display` has `role` instead of `funcReg`.
- **The 1.6.x import.** A board updating straight from 1.6.x no longer carries its decode map, head-unit field map, alerts and macros into `/cfg/car.json` (every board is past 1.7, where that happened): gone are CarStore's import, Config's readers of those NVS tables, `DecodeTable::pack/unpack`, `FieldMap::pack/unpack`, `Rules::fromAlertBlob/fromMacroBlob` and `Vehicle::sigFromSaved`. A board with no car file starts from the factory's.

## [1.8.0] - 2026-11-03

The stabilisation release: the review of 2026-11-03 (the architecture behind the heap corruptions) implemented, plus the stock radio's code.

### Added
- **The stock radio's code, typed for you.** With «Реєструвати щиток» off (the OEM radio drives the panel), the radio asks for its four-digit code on the panel after the battery was off. Плата → Система → «Код магнітоли» (`radioCode`, NVS; empty = off): when the prompt appears (`"  CODE  "` on 0x151, then the entry field with the 0xB0 cursor, as the car's captures show), the board types it on the bus as the stalk would, one key frame every 160 ms — the wheel up per digit, the bottom button to the next place, held to confirm. One attempt per prompt and never two within a minute (the radio waits longer after every wrong code); the screen's verdict goes to the log, tag `code` (typed, accepted, rejected, skipped). The logic is pure (`src/display/RadioCode.*`), host-tested against the captured frames.
- **The heap diagnostic build.** `PLATFORMIO_BUILD_FLAGS=-DHEAP_SENTINEL=1` (`src/utils/HeapSentinel.h`) walks the heap at every network step, around every web route and every 500 ms, and on a hit logs the address, the step, the task and the bytes around it before the coredump. It replaces HEAP_HUNT (2026-10-19). Not in the release image.

### Changed
- **One network worker.** The log push and the GitHub update each created a task per job (10 kB and 8 kB of internal stack, every minute for the push) and deleted it after, serialised by a mutex and a 100 ms poll (TlsJob). The bench's heap corruption of 2026-11-01 sat in exactly the hole those stacks churned. Both jobs now run on `netjob`, one task for the whole boot with a queue; its 8 kB stack is taken from the internal heap once, at the first job, and kept (a static one moved the heap under the OTA trial's floor: rc1 never confirmed). A check or install pressed during a push waits its turn as before (`queued`); the push's heap floor is 30 kB now that the stack is already there (it was 40 kB with the stack still to take). The error code `tls_busy` is gone; `push_busy` says the worker's queue was full.
- **Settings hold no Strings.** Every text in Settings is a fixed `Cfg::Text<N>`: a copy is a copy, and a reader on another task can never find a freed buffer behind a field (the car task's `resolveCarSigs` read one while httpd's `save()` reassigned it; WifiManager read `mdnsName` on net_svc). The settings lock is for the writers now.
- **Web replies stream.** 28 routes built the whole reply as a String on httpd (2 kB realloc steps in internal heap, under the settings lock) and 59 documents took their pools there: a document now goes straight into the chunked reply (`replyDoc`), every document on httpd allocates in PSRAM, and the head-unit ring (`/api/canbox/last`) streams too.
- **The formula parser caps nesting.** Brackets, calls and chains of nots recursed with no limit (127 brackets in a rule were 12–40 kB of recursion on the car task's 4 kB stack): past `Program::MAX_NEST` (about five levels) a formula is refused as `expr_deep`. The car task never takes the blocking settings lock (tryLock, retried next pass), its stack is 6 kB, and `tools/check_rules.py` checks its functions in main.cpp. The stacks that lived outside `TaskPlan.h` (logbus, capwr, bt_begin) are in it.
- **One of each.** `utils/PsHeap.h` is the one "PSRAM, else internal" allocator (ten copies before); `utils/Hex.h` the one hex digit (five); `utils/JsonEscape.h` the one JSON string escape (three, two of which let a control byte through into `/api/catalog` and the head-unit ring). `LogFile::path` fills the caller's buffer instead of handing one static buffer to every task; the pane copies its Custom picture, so the web's copy of it is whole; the request gate uses the boot's mDNS name without a lock (nothing renames it: it is not in the registry); the log push can no longer spin on a flash-log stretch with no line end.

### Removed
- Functions with no callers: `WebUi::addRoute`, `Registry::enumName`, `Keys::laneName`, `Log::statusInterval`, `Rav4Emitter::msgEnabled`, `LogFile::requestFlush`; `src/net/TlsJob.*`; HEAP_HUNT.

## [1.7.3] - 2026-11-02

### Removed
- **The GitHub update's gate on a moving car.** Once the image is written and its SHA-256 matches, the board reboots into the trial at once, as after a file upload: no waiting for a standing car, no «Перезавантажити» button, no `POST /api/fw/reboot`, no `fw_moving` / `fw_nothing` refusal. The owner's call: he updates on the move, and the trial runs anywhere.

## [1.7.2] - 2026-11-02

### Added
- **The climate panel on the head unit.** The climate ECU answers `21 90` in the `10 C0` session (the car, 2026-10-28: `61 90 0A 00 …` = AUTO, 20.0 °C; not in the DDT file of our software version, in its sister's), so «Читати клімат» now asks it right after `21 C1`, every interval: six new signals on «Сигнали», source «діагностика» (`clim_set` °C, `clim_blower`, `clim_dist`, `clim_recirc`, `clim_ac_req`, `clim_clear`, the ECU's codes). Eleven factory formulas (`ac_on`, `ac_compressor`, `ac_recirc`, `ac_auto_hi`, `ac_vent_up/face/floor`, `ac_fan`, `ac_temp_drv/pass`, `ac_defog`) turn them into the head unit's climate fields, so the mapping is on «Формули», editable in the car; a car file from before keeps its rows until «Заводські» is pressed there once. `/api/diag` and the card on **Авто** show the setpoint; the log says `[diag] climate 2190: …` once a minute. A refused `21 90` leaves the pass for the run; `21 C1` refused still stops the polling.

### Changed
- **One `0x28`.** The two forms (`raise.cmd28`: the outside temperature in 12 bytes, or the A/C panel in 5) are one 12-byte frame, as the head unit's own decoder reads it (docs/hu-decoder.md §2d): D5 the outside temperature, D0-D4 the panel when one of its fields is measured or pinned, else zeros as before. The setting `raise.cmd28` is gone (its blob byte stays 0, the temperature form, for a rollback); `ac_temp_drv` / `ac_temp_pass` are °C now (x10), the emitter writes the unit's table (LO, 15-32 by 0.5, HI; no value = "NO"); D4 follows the unit, not the vendor sheet: b7 front demist, **b6 the heated rear window** (the car's `rear_defrost`, a new field, sent whenever it is measured or pinned, panel or not), b5 AQS, b4 ECO.
- A signal read from an ECU (`cabin_temp`, `clim_sun`, `clim_*`) counts as measured (✓) and sits on the «Авто» side of «Сигнали» (it was «Лише ГУ»: the side knew CAN rows, Derived and formulas only).

## [1.7.1] - 2026-11-02

### Added
- The display console (Сервіс) has `raw`: any message on a function id the panel registers (`151` the text, `1F1` the navigation pane), the bytes as typed, segmented by the library (up to 320 bytes through its long-payload pool). The tool for the screen on the photo from 2026-11-02: the guidance text in the small font over two rows with the clock kept. What is known about that screen, what the OEM navigation captures hold and the hypotheses to try, in order, are in docs/nav-text.md; `tools/affa_capture.py` reassembles such a capture. On **Сервіс**, «Пошук екрана навігації» runs them without typing: every hypothesis is a row with **▶** and four verdict buttons (✓ ~ ✗ ⚡), the format byte is a timed sweep with the value written into the text on glass, the panel's link is watched after each frame with «Відновити зв'язок» at hand, and each verdict goes to the log (`[disp] sweep …`, `POST /api/display/sweep`) and stays in the browser.

### Changed
- **«Сигнали» in two sides.** «Авто» is what the car gives: every signal a CAN row, a computed value (Derived) or a formula makes. «Лише ГУ» is the rest: fields of the head unit's protocol the Mégane has no data for (the parking radar, the tyres, the amplifier, its settings, the A/C panel, the hybrid, the selector, the unit's own trip computer), settable with a constant or a formula. The side is computed from the signal's source by the firmware (`Vehicle::fromCar`; the live row's sixth element), never declared, so a new signal cannot land on the wrong side and a signal bound to a CAN row moves to «Авто» by itself. The tab filters by side, by group and by class, and is laid out like «Формули» and «Правила»: what it is, the filters, the table, the action at the end. The groups come by id (`sigGroups` in `/api/catalog`, words `k.grp.<id>`): one table for the page and the panel menu.
- **«Поля ГУ»** holds fields only: «Напруга АКБ», the one row protocol 112 has no field for, is gone with its mechanism (`fw` / `why`); the car's volts are on «Сигнали», the head unit measures its own. An intro row says what the tab is, and every protocol setting (`raise.*`) has a **?** with what it changes on the unit (`k.set.<id>.h`: a hint any setting may have now).
- The head unit is «ГУ» in every Ukrainian text; «магнітола» stays for the stock radio on the panel bus alone.

### Fixed
- **«Версія коробки»** stayed at the version of the build that first saved the protocol settings: the string the head unit shows under «CANBUS Info» never followed an update. Empty now means the firmware's own version (the default), so it follows every update; a text typed there stays. A saved default («MegaOpen X.Y.Z») is cleared once. A text setting's placeholder says what empty means (`empty` in the catalog).

## [1.7.0] - 2026-11-01

### Added
- **Rules** («Мапа» › «Правила», docs/design/rules.md slice 4): one mechanism for what the panel alerts and the key macros did. A rule is «when → do» with a pause and a switch. By signal: a formula over the car's signals that fires when it becomes true (`rises(fuel_low)`, `speed > 100 && !light_dip`; true at first sight counts), again no sooner than the pause (5 s at least). By gesture: a key combination MacroEngine detects on the keys task (together, several presses, a hold), with an optional «only if» formula. Up to three actions in order: a popup on the display (text with `{signal}` placeholders, or the signal and its value), three rows of text, a pane scene, a key through the routing matrix, a literal head-unit key code, a raw head-unit frame, a head-unit message. The popup keeps the alerts' manners: one pending, never over the menu, dropped if the rule no longer holds by the time the glass is free; the apps read the shown ones from `/api/alerts` as before (`sig` is now the rule's name). No «set a signal» action and no ELSE: a state a rule would keep is a formula. The rules live in the car file (`/cfg/car.json` `rules`, by signal name); 1.6's NVS alert rows and macros are carried over once, on the first boot (`[car] rules: N row(s) from NVS alerts/macros`), and the NVS keys are erased after the OTA trial. `GET/POST /api/rules`, `POST /api/rules/test?id=N`; the `🔔` beside a signal starts a rule on it; the settings file (`/api/config`) carries `rules` with the decode table, the field map and the formulas. The log says each fire under `[rule]`. 8 host tests (`test_rules`).

### Removed
- The panel alert table (`/api/settings` `alerts`, the «Сповіщення» tab, `AlertRules`/`AlertEval`), the macro card on «Клавіші» with `/api/macros`, and the NVS keys `alerts` and `macros`: all of it is rules now. A settings file from 1.6 still imports; its `alerts` rows are skipped (the rules came from NVS on the update).

### Fixed
- The car file could lose a part it held: ArduinoJson keeps a `const char[N]` by pointer (it takes one for a string literal), so a formula row (since 1.6.9) or a rule row written from a struct that was gone by the next save went into `/cfg/car.json` as garbage, and the next boot refused that part (`formulas in /cfg/car.json refused (...)`: the factory's ran). Every string is copied into the document now (`test_carfile`: the document owns its strings). A board that ran 1.6.9 and logs such a refusal: save that part once from its page (or its «Заводські»), the file is whole again.
- A settings file that carried formulas but neither the CAN map nor the head-unit fields was checked, answered ok, and then not applied. Every part the file carries is applied, and the import preview names them (the CAN bindings, the head-unit fields, the formulas, the rules).
- The update's carry-over of the 1.6 alert table read a version-1 blob (saved up to 1.6.3) as sixteen rules on `service_calc`: an empty row there is the saving build's signal count, not 0xFF. It reads as 1.6.9 read it, and a carried set that would not check goes nowhere (the factory's instead, with the reason in the log).

### Changed
- «Напруга АКБ» on «Поля ГУ» says what is so: protocol 112 has no voltage field and the head unit reads none from a canbox, the volts on its screen are its own measurement. It no longer suggests sending the battery in another field's place. The guide says where «Бак, %» shows (`0x7D 04` bytes 4-5, the head unit's status bar beside the range) and that it starts off.

## [1.6.11] - 2026-11-01

### Added
- The page's own errors reach the board's log: a screen that fails to open, or an uncaught error, is sent to `POST /api/page/error` and written as one `[page]` line at WARN (the screen, the text, the request that failed), so the flash log and the push to GitHub carry what the owner saw. Until now such an error lived in the phone's browser alone («невідоме значення…» on «Сигнали» in the car, 2026-11-01, no trace anywhere). At most one a second on the board, one in 10 s from a page.

## [1.6.10] - 2026-11-01

### Added
- The boot number, the N of the log's `[boot] ... boots=N` and of the pushed log's folder `boot-00N`: on the panel with the address after a connect (`IP 192.168.1.15 / megaopen.local boot 204`, and on Select of the panel menu's address row), in the page's footer and «Плата › Оновлення», and in `/api/status` `boots`. Say it when reporting.
- USB link diagnostics that do not depend on TinyUSB's events (docs/design/usb-link.md «Diagnostics»): `/api/status` `usb` says whether a host drives the bus at all (`sof`: a start-of-frame in the last 2 s, read from the S3's DSTS register; `sofAgoMs`, `busUps`), whether the host gave the device an address, i.e. read its descriptors (`addressed`), and `suspended`. The log says when SOFs start and stop and when the host addresses the device. In the car on 1.6.9 (boots 196-204) every TinyUSB counter stayed at zero for days and could not tell a dead cable or port from a host that talked and refused the configuration.

### Changed
- A page that fails to open names the request that failed (method and path) under the error, and a request that gets no answer says «немає зв’язку з платою» instead of the browser's «Failed to fetch».

## [1.6.9] - 2026-10-29

### Added
- Formulas («Мапа» › «Формули», rules 1.7 slices 2-3): a signal can be computed from others by a formula typed on the page, `fuel_level * 100 / 60`, `held(speed > 5, 3)`, checked as you type (what is wrong and where). A new name is a signal of your own (group «Свої», its unit and decimals), usable anywhere a signal is: the car screen, another formula, the head unit's fields. A built-in's name computes that signal. The language: + - * / %, comparisons, and/or/not, min max abs clamp if has round lookup age, and over time delta changed rises falls rate integral avg held. In the car file and the settings file. `POST /api/expr` checks and evaluates one on the car now.

### Changed
- `fuel_pct` and `range_calc` are factory formulas now, not C++, and can be edited or put back («Заводські формули»). The range rounds to the nearest km (277.8 -> 278; it was cut down to 277). The average speed, trip, gear and the 0x551 consumption stay in the board's own math.
- The car screen's three rows are saved by the signal's name, not its number (they move when signals are added); the old keys are read once.
- A settings file may be up to 64 kB (was 16 kB); the CAN rows in it leave out keys at their default, half the size.

### Fixed
- The USB link could lock up for good in the car ("USB: failed, write", no log push for 12 min, boot 192): when the app went without an unplug, the board waited 3 s for every frame it still had for it (alerts, responses) and did not read the next app's HELLO meanwhile, whose write timed out. Frames for an app gone quiet (no frame in 3 s) are now dropped at once, a host writing to the board is read first, and alerts wait for a live app. `/api/status` `usb` counts what the host did (`mounts`, `unmounts`, `suspends`, `resumes`) and the frames dropped; the log says each bus reset or suspend. Companion tries the USB again twice, 2 s apart, before it looks for the board on WiFi.

### Changed
- The car's tables live in a file, `/cfg/car.json` in LittleFS, not in NVS (rules 1.7, slice 1a): the CAN decode map (rows and constants) and the head-unit field map, every signal by NAME, so a firmware that adds or reorders signals reads the same file and a name it does not know is skipped, never taken for another signal. The first boot builds the file from 1.6.x's NVS; the NVS copies are erased only on a later boot that is not on an OTA trial, so a rollback during the trial still finds them. Going back to an older firmware after that starts from the factory map (measured on the bench, 1a → 1.6.8: `[car] decode map: factory, 63 rows, 0 constants` and no field rules).
- A settings file carries the map the same way (`decode` and `hu` as objects by name). A 1.6.x file's base64 `decode` / `hu.fields` is refused (`decode: not_object`); its other settings still import.
- An image without LittleFS (env `direct`) keeps the factory tables and does not save edits to them.
- The CAN decode map is no longer capped at 96 rows and 16 constants: it grows as the car needs, in PSRAM, up to 512 rows and 128 constants (slice 1b). On the bench the internal heap after boot went from 43 kB to 52 kB.

## [1.6.8] - 2026-10-28

### Added
- MegaOpen Companion: a USB tester in «More» › diagnostics: every USB device the head unit sees (name, VID:PID, classes; the board marked), and a log of what was plugged in and unplugged, with the time. A phone or a flash drive in the same cable and port says whether the port carries data; an ESP32-S3 seen as 303A:1001 means the board's own USB never came up.
- «До ТО, км» (`service_calc`) to the km: the car's frame (0x715) says the km to the service only in steps of 150 km, cut down (27578 on the cluster reads 27450). When the step goes down the board knows the cluster is at its edge and counts the km the cluster's odometer adds from there; the edge is kept in NVS, so a reboot keeps it. Until the first step after a service: the step. The step itself stays as «До ТО, крок 150 км» (`service_km`).

### Fixed
- An update could roll back at random with the log push on: each push took internal heap below the OTA trial's healthy line (20 kB) for a moment, and each dip started its 60 s again (on the bench: one image "never became healthy", another confirmed at 118 s of 180). The log push now waits until the trial has confirmed (`[push] held until the OTA trial confirms`); the lines wait in the spool and the flash.

### Changed
- The head-unit protocol is a module of its own (rules 1.7, slice 0; docs/design/rules.md): what goes out, what comes in (clock, requests, keys) and the track text all live in `Canbox::Protocol` (Raise 112 today). Nothing changes on the wire: all 24 messages byte-identical on the bench. The protocol's settings moved under `raise.*` (`raise.titleCmd`, `raise.artistCmd`), a new setting `huProtocol` chooses the protocol, and «Мапа» › «Поля ГУ» draws the protocol's settings from the settings registry.
- The two «закріпити команду назви/виконавця» rows left «Сервіс»: they are `raise.titleCmd` / `raise.artistCmd` on «Мапа» › «Поля ГУ». A 1.6.7 settings file still imports; its `huTitleCmd` / `huArtistCmd` are skipped (a pinned command is not carried over, the board learns it again), `hu.units` comes back through `raise.fuelUnit` / `raise.tripUnit`.
- The Raise settings are stored in a new layout (34 B; the old one still reads). An update that rolls back to 1.6.7 or older reads them as invalid and starts from the Raise defaults: units, the 0x28 form and the steering would need setting again then.
- 1.6.1's migration of the old head-unit experiment switches (`huExp`, a file's `hu.exp`) is gone.

## [1.6.7] - 2026-10-28

### Changed
- «Оновити з GitHub» (check or install) pressed while the log push is uploading a part no longer answers «інше завантаження ще триває, спробуй за хвилину»: it queues («у черзі»), goes next (the push cannot take TLS again before it) and starts by itself, at most a minute later (`TlsJob::reserve`).

### Fixed
- «Мапа» on a wide screen (900 px and up: the head unit, a PC): the tabs and the table were scattered over the page's columns, the table squeezed into a strip on the right. Each tab's card now spans the full width.

## [1.6.6] - 2026-10-28

### Added
- An icon: the page's favicon (the board no longer answers a browser's `/favicon.ico` with 404) and MegaOpen Companion's launcher icon, one picture (`art/icon.webp`) cut by `tools/gen_icons.py`.
- A USB cable test from a PC: `python tools/usb_link.py cable [seconds]` sends pings of every size up to 1024 bytes over the board's USB link and checks each echo byte for byte; it counts lost and wrong echoes, CRC errors and drops (reconnecting), prints the speed and latency, and ends GOOD or BAD. No firmware change, no WiFi. On the bench: 4861 echoes in 30 s, none lost, ~143 kB/s.

### Changed
- One page for the head-unit mapping: «Мапа» (`#map`, a card on «Авто») with three tabs, Сигнали | Поля ГУ | Сповіщення (`#map:fields`, `#map:alerts`). Сигнали is the old «Авто — наживо» table (source chips, ✓, 🔔, «Заводські прив'язки»), and each signal row now names the head-unit fields that take it («→ поле ГУ», a link to the field). Поля ГУ is the old RAV4 card from «Авто» (protocol, «Слати в ГУ», units, «Звідки», test ▶, «Прогін селектора»); «змінити в таблиці сигналів» and the other signal's name open that signal's source editor on Сигнали, without leaving the page. Сповіщення is the alert rules table; 🔔 lands there on the new row. `#live` is gone. Web only (docs/design/map-page.md).

### Fixed
- «Авто» no longer shows «нема зв'язку» after leaving it for another page while its gears or climate-diag values were still loading.

## [1.6.5] - 2026-10-28

### Added
- The pictures are back on the panel, as scenes on «Екран»: «тризуб», «тризуб + годинник» (a smaller tryzub with the time, HH:MM, under it, live) and «Renault» (the losange). They were AffaDisplay's bench console's pictures (the tryzub its default), gone with those examples (AffaDisplay 8e0d7ae); the bitmaps are copied from its examples/shared/nav_images.h (src/display/PaneImages.h). Still pictures, so not carousel stops, like «свій малюнок».
- The settings file carries the panel's own picture («свій малюнок», `picture`, 576 hex) when one is drawn: a reset or another board no longer loses it. An import checks it with the rest and the preview says it is there.

## [1.6.4] - 2026-10-28

### Added
- A status snapshot to GitHub: `/api/status` and `/api/health` as one JSON (`{uptimeMs, status, health}`), `boot-N/status-MMMM.json` (uptime minutes) right after the boot's first push and every 10 min, for tools to read without regexes (docs/design/logging.md §5).

### Changed
- Where a car signal comes from (a CAN row, a constant, nothing) is edited in one place, the signals table (Авто — наживо): its source chip opens the editor, «Запам'ятати / показати зміни» included, for every signal, not only the ~60 a head-unit field has (`POST /api/map` takes any signal's name; `GET /api/map?sig=<name>` gives one signal's binding). The head-unit map's editor keeps «Звідки» only; under «свій сигнал» it says where that signal comes from, with «змінити в таблиці сигналів», which opens it there (step 4 of docs/design/hu-mapping.md, first half).
- «Заводські прив'язки» (the signals' factory bindings) moved from the head-unit card to the signals table, the page where bindings are edited; it leaves the head-unit field map alone.
- The head-unit protocol is one interface (`Canbox::FieldProtocol`, step 5 of docs/design/hu-mapping.md): its fields and their defaults; the field map, `/api/hu/fields`, `/api/map` and the catalog (`proto`) read the active one, and the page shows «Протокол ГУ: Raise 112 (Toyota RAV4)». A stub protocol in the host tests runs the map unchanged.

### Fixed
- After the update to 1.6.3, empty alert rows and an empty car-screen slot came back as `fuel_pct` (Бак, %), and the live page could not add a rule («all 16»). An empty row was saved as the build's signal count, which moves each time a signal is appended; 1.6.3 appended `fuel_pct`. Saved, an empty row is now a fixed 0xFF (the alert table's format 2, `carSigV` for the car screen); a table or slot saved by 1.6.3 or before reads its old marker, and a `fuel_pct` there, as empty. Checked on the bench: saved on 1.6.2, wrong on 1.6.3, right on this build.
- A status snapshot GitHub keeps refusing no longer stands in front of the log parts: the next one waits 10 min either way.
- The head-unit field map takes at most 29 rules of the owner's (`rows_max 29`): the protocol's defaults share the 32-rule map, and the last rules were dropped silently. The 1.6.1 switches' migration keeps them in NVS if the map is full.
- A settings file exported when the board had no memory for the field map left `"fields":""`, which its own import refused; the key is left out now.
- The status snapshot reads the settings under their lock, as the web routes do.
- Signals page: a second source chip closes the open editor and opens its own (it did nothing); «Запам'ятати» starts over each time an editor opens.
- A coredump pushed to GitHub could not be decoded when the redaction had blanked a secret in it (`Invalid core dump CRC`): its CRC-32 is written again over the redacted bytes. Checked on the bench's redacted dump of boot 122 (re-sealed offline, then decoded).

## [1.6.3] - 2026-10-28

### Changed
- The head-unit experiments are field-map rules now (step 2 of docs/design/hu-mapping.md, finished): the switches «Експерименти ГУ» and «Напруга АКБ у полі ГУ» are gone. The fields they fed start off and are switched on in the map table's «Звідки» like any other: coolant (0x7D 09), the PRND probe (0x7D 06) and «Бак, %» (0x7D 04 D4-D5, F2 08 while off) → «свій сигнал»; the battery → another field's «Звідки» → `batt_v` ÷10 (rounded); the board's range and consumption → «Запас ходу» ← `range_calc` etc. On the first boot the old switches (NVS `huExp`) become those rules once (`W [hu] experiments 0x.. -> field map: saved`); a settings file from before brings its `exp` the same way and a new one carries `hu.fields`. A test send of a field that is off answers «поле вимкнене».
- The tank in per cent is a car signal, `fuel_pct` (x10, `fuel_level` over 60 L, derived).
- `[stk]` also shows `httpd`, the web server's stack left.

### Fixed
- A crash of the web server (`task=httpd`, a stack overflow, two coredumps on the bench): the head unit's settings, now with the field map, were copied onto httpd's 4 kB stack by every map route and the settings file, and the file's field-map buffers sat there too; they are per-request (PSRAM) now. And httpd has 6 kB (`HTTPD_STACK`, TaskPlan.h): a settings-file import, the deepest route, left 256 B of the 4 kB, and in 1.6.2 it overflows. With 6 kB, 2.3 kB stay free after every map and settings route; about 1.7 kB less heap.

## [1.6.2] - 2026-10-28

### Added
- `[drive]` also carries the fuel: litres (0x5C5, and the cluster's 0x715 copy) and the low-fuel bit, after a low-fuel alert with a full enough tank (2026-10-27).
- Авто › «Передачі»: live once a second, how the board takes the gear: speed, rpm, the ratio, the gear it reads, clutch and neutral; the table (editable) next to what the learner collected near each value, and «Це N-та» to put the current ratio into the table while driving steadily in that gear. `GET /api/gears`.

### Changed
- The log, step 1 of docs/design/logging.md: the level (`logLevel`) is saved and survives a reboot; per-tag levels (`logTags`, e.g. `hu=TRC knobs=DBG`, tags register themselves on first use); and per sink, the lowest level each takes (`logWeb`, `logFlash` at most DBG, `logPush`, `logSerial`). The LOGx macros look a tag up once per call site and format nothing for a line that will not be written.
- The log, step 2: every line the firmware writes goes through LOGE..LOGT with a level and a tag (212 calls converted, the rest by hand; the text after the tag is unchanged, so `[ota] CONFIRMED` still reads the same, now as `I [ota] CONFIRMED`). `tools/check_rules.py` refuses a `LogBus::printf` outside the logger; `LogBus::line` remains only in the three line builders steps 3 and 4 replace.
- The log, step 3: the counters each task writes every 10 s (`[hb] [win] [task] [stk] [can] [panel] [stall] [loop] [hu] [key] [car] [can2] [cap] [ble] [media] [ui] [drive] [net]`) are status lines (`LOGS`): at INF once per «Рядки стану кожні» (`logStatus`, 10 / 60 / 300 s, 60 by default), every window when the tag is at DBG. About six times less text in a pushed log.
- The log, step 4: the head unit's UART is in the CAN recording as bus 2, every frame both ways (records of 8 bytes; `tools/can_dump.py hu FILE...` prints the frames back). In the text log a head-unit command is a DBG line (`D [hu] R cmd=...`) and the per-frame echo TRC only; a key or detent is DBG (`D [key] ...`). The head unit's `0xFF` after each of our frames is its ACK, now counted (`acksIn` in the `[hu]` status) instead of logged as junk. ESP-IDF lines keep their own level (`E [idf] ...`). The sinks filter by level only: the text filters (web-only `[kev]`/`[hur]`, the echo's flash ban, the push's per-command dedup) are gone.
- The log, steps 5 and 6: Плата › «Журнал», one card: the level, the status interval, each sink's level, and single tags at their own level (rows of tag ▾ level ▾, the tags the board has written since it started, `GET /api/logs/tags`). `tools/logscan.py` reads a pushed boot from GitHub (`--gh mo-4580 --last`) or files, by tag (`--tag hu,key`), level (`--level D`), text (`--grep`), or counts lines per tag (`--tags`).
- The head-unit mapping, step 2 of docs/design/hu-mapping.md: a field the head unit gets can come from another signal (× ÷ +), a constant, or be off, without touching the signal itself. On Авто › мапа ГУ the editor starts with «Звідки» (свій сигнал / інший сигнал / константа / вимкнено); the button shows the rule (`← fuel_level`, `= 90`) and the value column what is sent. `GET/POST /api/hu/fields`, saved in NVS (`huFmap`, up to 32 rules); with no rules the bytes on the wire are unchanged.
- WiFi that is "connected" and carries nothing (the head unit's hotspot after its own uplink dropped) is left and joined again: after 3 log pushes in a row with no answer at all (DNS, TCP, TLS; an HTTP refusal counts as an answer), `W [wifi] ... leaving and rejoining`. The next try waits 5 min, then twice as long each time up to an hour, so a hotspot with no internet (the garage) costs a few seconds an hour. Pushes through the app on USB do not count.
- Six gears: the owner's car is a six-speed, and the computed five-speed table read its 6th (431) as N and its 2nd and 3rd at the edge. The defaults are now the ratios the 1.6.1 learner measured on a drive, 147 207 275 359 431 for 2nd..6th (1st, 80, from their progression), and Settings › «Передачі» has a 6th. The table moves to new keys, so a 1.6.1 board takes these defaults once.
- The head-unit map names a field the board fills itself «плата → ГУ» (it is sent over the UART like the rest), not an empty binding, and it can be bound like any other: a CAN ID or a constant feeds it and the computation stands down; «плата → ГУ» in the editor brings it back.
- Everything that goes to GitHub is one card, Плата › Логи в GitHub (the log, the CAN recording, the daily limit); the car page's recording card links to it. The live page's recording is «CSV сигналів у браузер», not a second «Запис».

### Fixed
- The head unit's odometer was empty for a drive: 0x5FD did not come once (1.6.1 `[drive]`, two drives), so the field now takes the cluster's odometer (0x5C5, always on the bus) whenever 0x5FD is silent, not only under the 7D 04 experiments.
- «Без WiFi, коли є USB» turned WiFi off for any client on the USB link, the WebUSB page too, which carries no internet: the board then had neither. It now goes off only for a client that carries the board's internet (MegaOpen Companion).

### Removed
- The live page's «CSV сигналів у браузер» recorder: the board's own CAN recording, `[drive]` in the log and the log push cover it, and it only ran while the tab was open.

## [1.6.1] - 2026-10-26

1.6.0 and everything after its rcs, as one version both the board and MegaOpen Companion see as newer than any 1.6.0 (an rc1 put on by hand took itself for the final).

### Added
- `[drive]` every 10 s while the car runs: speed, rpm, the gear ratio and gear, clutch, neutral, reverse, the three lights, the handbrake and the two reminders' signals, so a whole drive can be read from the pushed log.
- The gear learner: steady speed/rpm ratios with the clutch up, binned; once a minute `[gear] steady ratios seen: …` lists the peaks (one a gear) next to the table in use.
- Settings › «Передачі»: the table (km/h per 1000 rpm x10, 1st..5th), live. The defaults were computed, not measured: copy the learned peaks here.
- The odometers (0x5FD, and the cluster's 0x5C5) come rarely, at ignition and then per km: a board that started or rebooted after that frame showed none for the drive. The last values are kept in NVS (on a change, at most once a minute) and stand in after a boot until the car sends its own; `[drive]` shows the odometer and its age.
- The head-unit map shows «рахує плата» instead of «+ прив'язати» on a field the board computes itself (average speed, trip time, gear, consumption): it needs no CAN binding.
- Авто — наживо › правила: «Додати заводські правила» puts the low fuel, no headlights and handbrake rules into empty rows (switches them on if present) and saves; your own rules stay.

## [1.6.0] - 2026-10-26

The USB link (docs/design/usb-link.md) and the app rebuilt (docs/design/companion-app.md).

### Added
- **The USB link.** The board's USB-C port, plugged into the head unit, is a composite device: the console (CDC) and a vendor interface for MegaOpen Voice. Frames carry HTTP to the board's own web server (every route, the request gate and the settings lock as over WiFi), the panel alerts as events, and pings. `/api/status` `usb`; `tools/usb_link.py` talks to it from a PC (Windows needs no driver on `t2can`).
- **MegaOpen Companion over USB.** Plugging the board in opens the app; the alerts come as events, with no WiFi and no address. «Відкрити сторінку плати» shows the board's own page inside the app, over USB or WiFi alike (the page's calls, downloads and the firmware upload go through `window.MOLink`).
- **The app as the board's internet.** On the link, the board's update check and download and the log push go through the app's network (Android TLS, GitHub over https only, 16 kB credit), over WiFi otherwise. The board composes the requests as before, token and all. Bench: v1.5.4 installed through it, 1.67 MB in 24 s.
- **The settings page in the apps.** MegaOpen Companion carries its own copy of the board's page (the same web/ files, `tools/export_page.py`), shown when the board runs the same firmware or has no page; the WebUSB page (`web/usb/`, Chrome on a PC, GitHub Pages) brings the board's page over USB.
- `FEATURE_WEB_PAGE` (on by default): off, the board serves no settings page, 83 kB less flash; "/" is then a rescue page (`src/net/RescuePage.h`) with a firmware update from a file and the WiFi network, so nobody is locked out.
- **Reminders that keep reminding.** In MegaOpen Companion each alert has a repeat (once, every 15, 30 or 60 s; lights and handbrake every 30 s by default): while its condition lasts the phrase is said again, and an Android notification (the alerts channel, no chime over the voice) stays until it is fixed. The app asks the board `GET /api/signal?name=…` every 2 s.
- Settings › «Нагадування»: the speeds the lights and handbrake reminders start at (10 and 5 km/h by default, each off below half of it; 0 switches one off), live.
- **The whole log reaches GitHub.** What a boot could not push (no internet, a power cut, a crash) is sent after the next boot from the flash log, from the line after the last one pushed, as `boot-N/flash-PP.log`; a boot that pushed nothing is sent whole. The first boot on this version sends the earlier boots still on flash once.
- **The crash itself.** After a panic or a watchdog the whole coredump is kept on flash (`/crash/`) and pushed as `boot-N/coredump.bin` (N: the boot that crashed); `esp-coredump info_corefile -t raw -c coredump.bin firmware.elf` shows every task's stack.
- The head unit's UART in the pushed log: each frame kind (direction, command and sub-command) the first time and again whenever its bytes change; the board's own telemetry to it at most once in 10 s per kind (its values are in `[drive]`). On 1.6.0-rc5 the key was the command alone, so every 7D frame went through: 90 % of the pushed log, 2.3 MB in 39 minutes.
- Авто › «Діагностика клімату» › «Перевірити всі варіанти»: one pass to the climate ECU (0x744), ~25 s, each step logged word for word with the bus around it (frames and distinct ids a second; a cluster that reboots drops its ids): the reads DDT lists, `21 80`, `21 C0`, `21 C1`, `21 C2`, `21 90`, `21 A0`, without a session; `10 C0` (extended session); the same reads in it with `3E 01` between; `10 81` back to the default session, always last. `21 90` (Clim_X84_SERIE's "trame déportée") is decoded in the log: the driver's setpoint, blower, distribution, recirculation, A/C, a hypothesis until our ECU answers.
- «Опитування в сесії 10 C0» (`diag.session`, off by default): the polling read opens `10 C0` first, keeps it with `3E 01` every 2 s and closes it with `10 81` when switched off; a refused session leaves polling without one.
- The allowlist (`src/diag/ClimDiag.h`) takes those nine requests to 0x744 and nothing else: no write, clear, routine, reset or IO control.
- **The car's CAN to GitHub** (Плата › Логи в GitHub › «Запис CAN авто», off by default): on, the board records the car bus (change-only) and sends each closed recording file in 512 kB parts as `cap/<session>/<file>-<part>.bin`, at most «МБ на день» (200 by default). `tools/cap_fetch.py` fetches and joins them for `tools/can_dump.py`.
- The board's date: MegaOpen Companion sends its clock with every alerts poll (`t`) and in the USB link's HELLO; the board sets its clock when it has none or is 5 s off (`[time]` line). The head unit sends hours and minutes only.
- Settings › «Без WiFi, коли є USB» (`wifiAuto`, off by default): WiFi off once the app has been on USB for 10 s, back 30 s after it is gone. 27 kB more heap while off.

### Changed
- The head unit's «Unknown Contact» (a Bluetooth source with no name, seen as «Unknown ContactE» on a DUDU) is not taken as a title or artist: the last real one stays on the glass.
- MegaOpen Voice is now **MegaOpen Companion** (MegaOpen Компаньйон), rebuilt as a product (docs/design/companion-app.md): Kotlin coroutines, Jetpack Compose screens (Home, Voice, Board, More), settings in DataStore, a foreground service of type connectedDevice, USB and WiFi behind one `Board` interface (the board's page in the app works over either), the repo and allowed hosts in one place in the build, unit tests and lint in CI. New package `ua.megaopen.companion`: an installed MegaOpen Voice 1.5.4 is a different app, uninstall it once. The release APK is `megaopen-companion-X.Y.Z.apk`.
- The T-2CAN builds use TinyUSB (`ARDUINO_USB_MODE=0`) with the board's own USB PID (`variants/t2can`, 303A:80C3) and a composite device descriptor. About 23 kB of DRAM at boot.
- The web server's sockets have TCP_NODELAY: a small reply no longer waits for a delayed ACK (over the link 250 -> 7 ms).

### Fixed
- The car rebooted 12 times in a row (1.6.0-rc5, the coredumps): the log push's TLS handshakes, a backlog sent every 3 s, kept IDLE on core 0 out for 5 s and the task watchdog fired; each next boot's backlog did it again. The push runs at IDLE's priority now (they take turns) and a backlog goes every 6 s.
- A coredump carried the GitHub token and could carry the WiFi passwords (it is the board's RAM): they are overwritten before it is pushed, with any other `github_pat_` / `ghp_` text. Revoke a token that went out with a 1.6.0-rc dump.
- MegaOpen Companion put on by hand (not through its own «Оновити») took itself for the final 1.6.0 and saw no newer rc («This is the newest» on an rc1 install). Every release APK now carries its tag (`BuildConfig.RELEASE_TAG`, from release.yml), used when no install tag is remembered.
- A firmware upload through the page (or the app's page over USB) could reboot the board on the task watchdog: httpd wrote the upload as fast as it came, each 64 kB erase stopping the cache, and IDLE on core 0 starved for 5 s. Found by the new coredump upload (bench boot 76: `httpd` → ElegantOTA → `Update.write` → `esp_partition_erase_range`), the same `task_wdt` in `httpd` as the car's on 1.6.0-rc1. A tick after every 8 kB chunk was not enough (the bench rebooted again, in `wifi`: the whole core is busy receiving): core 0's idle watchdog is off while a page upload runs, back on at its end or 60 s after its last chunk. The GitHub install was never affected.
- With Bluetooth off, `/api/ble` (the page's Overview) asked NimBLE for its bonds and the board rebooted on an assert in the stack's lock (the car on 1.5.3, `httpd`, `getNumBonds`). It now answers «no bond» while the stack is down.

## [1.5.4] - 2026-10-25

### Added
- **MegaOpen Voice** (`megaopen-voice-1.5.4.apk`, source in `android/`): an Android app for the head unit that says the panel's alerts out loud over the music (the music ducks, then comes back). No root, Android 7+. It finds the board itself (mDNS, then the hotspot's addresses; or type the IP), polls `/api/alerts` every 1.5 s, says each new alert once (not what came before it was listening) and starts with the head unit. Settings: on/off, Ukrainian, English or the system's voice, volume, per alert on/off and your own phrase (`{v}` for the value), other alerts with the board's text, and «Тестове попередження з плати» for the whole chain. It updates itself from the same GitHub releases as the board (Оновлення › «Перевірити», «Тестові версії (rc)»; Android asks to confirm each install). Every release APK is signed with one key, kept in the repository secrets; release.yml refuses to publish an APK signed with any other.
- For the voice app (Android, `android/`): `GET /api/alerts?since=N`, the panel alerts shown since number N (the last 16; `last`, `upMs` for a reboot), and `POST /api/alerts/test {sig}` for a test entry; the board announces itself as `_megaopen._tcp` over mDNS so the app finds it on the head unit's hotspot.
- Panel reminders: «Lights off!» when the car moves at 10 km/h or more with neither the dipped nor the main beam on, «Handbrake on!» at 5 km/h or more with the handbrake up. Two derived yes/no signals (`drive_no_lights`, `drive_handbrake`, each with a speed band so a crawl round the threshold does not flicker) and two factory alert rules on their rising edge. A board whose alert table is still the factory one gets them at once; a saved table keeps its own rules.
- The cabin temperature, read from the climate ECU: Авто › «Діагностика клімату», **off by default**. The board's first transmit on the car bus, for one request only: `21 C1` to the climate ECU (`0x744` → `0x764`, KWP2000 over ISO-TP), and the flow control `30 00 00` its multi-frame reply needs. No diagnostic session is opened (PyRen and DDT4all send `10 C0` first; the owner saw the cluster reboot when a tool opened diagnostics), no tester present, no other ECU, no write. «Спробувати один раз» sends one request and logs the reply (`[diag] climate 21C1: cabin … C`); «Читати салон» polls every 2-60 s (5 by default). New signals `cabin_temp` and `clim_sun` on «Авто — наживо». The controller goes to normal mode only on a locked bus rate and while the read is on, never on a quiet bus; a transmit error count past 96, error passive or bus off puts it straight back to listen-only and latches off (`W [can2] diagnostic read stopped`). A negative reply stops the polling; three timeouts back off for a minute. `/api/diag`; `tools/check_rules.py` fails on any other transmit path to CAN A. `CLAUDE.md`'s CAN A rule says so.
- Average speed and trip time for the head unit, which the car does not broadcast (its cluster computes them): the board's own, from the distance it already integrates for the fuel figures and the time with the engine on since boot. `avg_speed` (from 1 km) goes in `0x7D 03` D3-D4 and `0x21` D0-D1, `trip_elapsed` (minutes) in `0x21` D2-D3. The tablet showed 299 km/h with nothing sent.
- Signal `intake_temp`, the intake air: `0x061` (ECM_to_GCU) byte 8 − 40 °C, from the X84 broadcast matrix (v84.05), a hypothesis until checked in the car. A saved map shows it after «Заводські прив'язки».

### Changed
- «Експерименти ГУ» › «бак % у 7D04» (was «пальне в 7D04»): the tank in per cent ×10 (litres ÷ 60) in `0x7D 04` D4-D5, where DUDU draws «518 km ▬ 84%» in its status bar; the litres it sent read as a per cent there. Every canbox's `F2 08` is 229 %, which is why nobody sees it.
- `service_km` (`0x715` b5): 150 km a step, not DDT's 250. 184 × 150 = 27 600 against the owner's cluster 27 654; ×250 gave 46 000. Still a hypothesis.
- Lights › «Follow dash»: «Brightness» is the ceiling. The dash at full with «Dash gain» 100 % lights the rings at «Brightness», a dimmed dash proportionally less (brightness × min(dash × gain, 254) / 254); the gain can lift a dim dash up to it, never past. 1.5.3 put the dash level itself on the rings, ignoring «Brightness».

## [1.5.3] - 2026-10-25

### Added
- Panel menu: the board's address at the root, before «Power off» (`IP 192.168.234.46`, or `AP MegaOpen-XXXX` on its own hotspot). Choosing it closes the menu and shows the same full-size notice as on connect, with the mDNS name. It is no longer only once per connection.
- The settings file (Плата › «Налаштування у файл») carries the CAN map too: `decode`, the table exactly as the board keeps it (bindings, constants, the ✓ checks; base64), and `hu`, what goes to the head unit (send, units, the experiments). Loading a file checks both with the rest before anything changes, and the preview says the map will be replaced. An older file without them leaves the map alone.
- The last crash in the log: at boot, a coredump on flash becomes one `W [crash]` line (task, pc, cause, the image's ELF sha, the backtrace) and is erased. It reaches the flash log and the log push. The release run keeps each build's ELF as an artifact (`elf-vX.Y.Z-rcN`, 90 days) to decode it.
- Lights › «Follow dash» and «Dash gain» (menu and web): the knob rings dim with the instrument illumination off the car's CAN (`0x645` b1, the dash rheostat), times the gain (10-250 %). With the car's lights off (`0xFF`) or no fresh value, «Brightness» as before. Off by default; stored in the knob blob's two spare bytes, so older settings load unchanged.

### Changed
- `0x645` b1 (instrument illumination) is no longer a hypothesis: the owner saw it follow the rheostat in the car.
- 26 more factory rows are measured, as the owner ✓'d them on «Авто — наживо» in the car: speed, rpm, steering, odo_cluster, out_temp, eng_temp, handbrake, reverse, brake, rear_defrost, rear_defrost_req, wipers, fog_front, fog_rear, fuel_level, ac_request, ac_comp_upc, clim_ac_sel, oil_level, clim_fan_state, batt_v, clutch, neutral, reverse_upc, locked, belt_drv. «Заводські прив'язки» no longer turns them back into hypotheses.
- Panel menu › Lights › Brightness follows the knob: each step is applied (and stored) at once, not on the press that ends the edit. Settings marked `F_LIVE` in the registry do this.

### Fixed
- Log push: one file a minute, as meant. The lines logged during a push (a few kB) counted as a backlog, so the next file went 3 s later: a file every ~8 s, four times the commits. Only a backlog of 16 kB or more (a spool filled offline) drains fast now.
- Head unit, «t° ОР» experiment (`0x7D 09`): the tablet showed 199 at 95 °C. Its "oil temp" is (78 − D2) mod 256, not D2 − 40 (the owner's sweep: D2 0 → 78, 40 → 38, 78 → 0, 160 → 174); the coolant now goes out as D2 = 78 − T and reads right. Below 0 °C it shows 0.

## [1.5.2] - 2026-10-25

### Added
- The log to a private GitHub repository, for reading a drive from home: Плата › «Логи в GitHub». On a network with internet (the head unit's hotspot) the board puts the new lines into the repo as a file once a minute (`mo-XXXX/boot-NNNNN/PPPP.log`); without internet they wait in a 1 MB PSRAM spool (about an hour and a half) and go once the link is back. On by default: paste a fine-grained token (Contents read/write on that one repository) and it starts. The token is never shown back. `/api/logpush`, `[push]` lines.
- Плата › Оновлення: «Тестові версії (rc)». On, «Перевірити» takes the newest release on GitHub, an rc included (`/releases`, the ten newest); off (the default), the latest final as before. The board remembers which tag it installed from (NVS `fw/tag`), since an rc's image carries its final's version: rc2 is offered over rc1, and the final over its rc. `POST /api/fw/channel {pre}`, `/api/fw` `pre`.

### Changed
- AffaDisplay v1.4.1 (was v1.3.0): its geometry now says what the glass shows of the menu (rows 20, header 26) and records the info rows' 8; MegaOpen's own widths are checked against it at build time.
- One TLS job at a time: a GitHub update check refuses with `tls_busy` for the few seconds a log push holds the connection.

### Removed
- The glass-sweep route `/api/display/inforaw` and its steps 7-15 in Сервіс › Заміри скла: the info row showed 8 at every declared length, so 8 is the width.

### Fixed
- Panel menu: an item row is laid on the 20 cells the big font shows, not 26. A setting's value and a submenu's `>` stood past the glass's edge (Lights › Brightness showed no value). The header keeps 26. The media screen's menu layout scrolls title and artist in 20 columns too (it lost the last 2). Measured with Сервіс › Заміри скла: menu rows 20, header 26, fullscreen 22 for any glyph.

## [1.5.1] - 2026-10-21

### Changed
- Panel bus watch: with «Реєстрація функцій» off (passive, the OEM radio owns the handshake) MegaOpen draws over the radio again. The watch only reports it (health `panel_beside_radio`, state ok, one `[panel]` line) and the TX gate is open from the start (no 3 s listen). Going silent beside another radio is now only for FuncsReg on, where our registration would fight it.
- A failed GitHub update (`/api/fw` `err`) and a recording error (`/api/cap` `error`) are codes too (`gh_rate`, `gh_http 503`, `cap_full`…); the detail stays in the log in English. USER-GUIDE's health table shows the page's Ukrainian words for each code.

## [1.5.0] - 2026-10-21

### Added
- Web page in English: the EN / UA switch in the header (per browser; `?lang=en` in the address too). Words live in `web/i18n/uk.json` and `en.json`; the English file is fetched only by a viewer who picks it. Every screen.
- CI job `smoke`: `tools/rc_smoke.sh --sim` against the web simulator on every push (the checks only a board can pass are skipped by name). `rc_smoke.sh` checks codes, not wording.
- CI fails on Ukrainian text left in `web/js` or `index.html` outside the dictionaries (`check_i18n --strict`).
- The board's address on the panel, once per WiFi connection: `IP 192.168.x.y` / `megaopen.local` at home, `AP MegaOpen-XXXX` / `192.168.4.1` on its own access point, as a 6 s fullscreen that waits for the menu and a held glass. A link back within 30 s with the same mode and address is not announced again.
- GitHub update: each tenth of the download logs its lowest internal heap, its largest block and how long it took; `/api/fw` adds `stepMin` and `stepMs`.

### Changed
- `/api/health` chains carry only `code` (no English `why`): the page has the words in both languages. Огляд no longer tells you to turn the knobs or watch the rings.
- The catalog's names (settings, their choices, signals, Raise rows, layouts, styles, scenes, console) are in the page's dictionaries, so they follow the language switch. `/api/catalog` sends ids: no setting `label`, a `name` only where the id is not a word (`AF-RDS`, `125k`), enum lists name their kind (`dom`), Raise rows a section id and an English unit; `/api/map?meta=1` leaves the label slot empty. No Ukrainian text is left in the firmware outside comments. Signal lists show a name for every signal the Raise list names (they showed its id, `speed`), and doors and radar sensors say which ones.
- `/api/health` `keys.dest`: a destination that cannot take a key says why with a `code` (`uart_off`, `hu_silent`, `no_ams_role`…) in place of an English `why`.
- Error replies are codes, one refusal a line (`pulseMs: number`, `param exp`, `busy`), not English sentences; the page shows them in its language. A refused macro now marks its row again (the reply said `row 3: …`, the page looked for `3: …`).

### Fixed
- Плата › Усі налаштування: a number setting showed its unit twice ("Брязкіт, мс, ms"), and the canbox version (text) was a number box.

## [1.4.0] - 2026-10-21

### Added
- `tools/car_report.sh <board>`: after a drive, one folder and `.tar.gz` with status, health, settings, the settings file, the live map, the logs (ring, this boot, the boot before), the update state and the capture list, plus `summary.txt`. GETs only.
- «Авто — наживо»: «✓ підтвердити» / «↺ скасувати» on a hypothesis row. A confirmed signal loses its «?» everywhere (menu, car screen, alerts, the G-meter ring); «Заводські прив'язки» brings the hypotheses back. `/api/map` `{confirm:{sig,on}}`.
- «Авто — наживо»: a recorder for the car test (record/pause, markers, CSV), with no extra requests to the board.
- RAV4 page: the bonnet goes to the head unit (`0x24` D1 b7). The X84 broadcast has no bonnet contact, so it has no factory binding.

### Changed
- `/api/map`: the map part of a request is all or nothing. A refused confirm or a table that would overflow leaves the saved map as it was; «↺» restores each row's factory flag.
- RAV4 page: the battery row shows the live volts and says protocol 112 has no field for them, with a link to the head-unit battery experiment.

### Fixed
- `/api/health` `clock`: the head unit's clock (`0x9D`, once a minute) counts as a source. It used to say `clock_no_phone` while the head unit kept the panel's clock right. New codes `clock_phone`, `clock_hu`, `clock_no_source` (replace `clock_ok`, `clock_no_phone`), and `src`. With no phone the pane's clock face runs from the head unit's time (it stayed blank).
- CI: the phone-width audit no longer hangs on the live page (the recorder's leave-page warning is attached only while a recording is unsaved); a hung page now fails by name.

## [1.3.0] - 2026-10-21

### Added
- Pane scene G-метр: the felt force from 0x2A0 (left turn → right, braking → up) as a dot with a trail, a 0.5 g ring and a 3 s peak; the ring dotted while the decode is unverified, a still dotted ring with no fresh data. Not in the carousel.
- Car screen preset «Поїздка»: consumption now/average, range, trip distance (`--` with no data; the trip keeps its last value with `?` after the engine stops); Display › Car screen › Preset, `carPreset`, and a card on Екран.
- Head unit experiment: battery volts on the tablet (off by default). The RAV4 profile has no battery field, so the volts ×10 go in a borrowed one: the range of `0x21`, `0x7D 04` D4-D5, or the current value of `0x23`. A field another experiment uses is refused (400, in Ukrainian on the page).
- `/api/health` `hu.climateChanges`: changed `0x28` frames since boot, to compare with climate pop-ups seen in the car.
- CI job `ui`: the web app audited at phone width (390 and 360 px, light and dark) on every push. It fails on a page wider than the screen, text under 4.5:1 contrast, a control under 40 px, or a console error; findings show as annotations on the run page.

### Changed
- Panel menu: the car screen settings moved into Display › Car screen.
- AffaDisplay v1.3.0 (from v1.1.1). The dev-only `/api/display/inforaw` (glass sweep) sends through the library's `showInfoRow`: the same bytes as before, and the hand-built frame (`display/InfoRaw.h`) is gone. `rows=3` puts the ruler in all three info rows (sweep step 15).
- CI and release workflow actions on their current major versions (Node 24).

### Fixed
- AffaDisplay v1.1.2: urgent panel jobs (power on/off) go out in the order they were queued; two of them used to go out reversed.
- Head unit: the tablet's climate overlay no longer pops up by itself. The outside temperature in `0x28` changes only after a new reading has held for 60 s (a flickering degree changed the frame every 5 s), and the 5-byte A/C form goes out only from a measured or pinned signal, not a guessed one.
- Кнопки: the macro card fits a 360 px phone (it overflowed by 13 px with Linux fonts).

## [1.2.0] - 2026-10-21

### Added
- Settings to a file and back: GET/POST `/api/config` and a card on Плата; a dry run shows what changes before anything applies. Passwords never go in the file.
- SK6812 RGBW LED strips: a third strip type, white from min(r, g, b).
- Panel bus watch: the panel link listens 3 s from the first poll before it sends; any other radio's sync keeps MegaOpen silent (health `panel_foreign_master`), and it re-detects 30 s after the syncs stop. A lone cluster reads `panel_cluster_only`. First registration comes ~3 s later than before.
- Health: `hu_dialect_vw` when the head unit speaks the VW canbox profile instead of Toyota, with the 0xF3 "not supported" count.
- Glass sweeps: a 10-minute camera procedure (`docs/glass-sweeps.md`) with a step-through on Сервіс; a developer-only `/api/display/inforaw` row with a declared length.
- `SECURITY.md`: what is exposed and how to report; README and the user guide say to change the AP password at first boot.
- `docs/RELEASING.md`: how a release goes.
- `tools/rc_smoke.sh`: a release-candidate smoke test against a running board (reads and dry runs only).

### Changed
- Requests from other sites are refused: every change needs the header `X-MegaOpen: 1` and the board answers only to its IP or its own `.local` name. `/update` leads to the Плата page; a WiFi scan is a POST.
- POST `/api/settings` lists every refusal in its 400 and applies nothing; `?dry=1` checks without applying.
- Phone layout: 40 px touch targets, whole select labels below 560 px, 4.5:1 contrast in both themes.
- Errors and reasons on the page in Ukrainian.
- The page polls only what is on screen; Огляд every 2 s.
- The 32 kB log ring and request-only buffers live in PSRAM; idle internal heap ~99 kB (was ~58).
- AffaDisplay v1.1.1 (docs and examples only; same firmware).
- README: flashing and building from a clean machine (esptool 5 spelling, download mode, checksums, Windows path limit).

### Fixed
- `t2can_usbhid` builds on Windows again (the compile line passed the 32 kB limit).
- A web key sent while four others wait for the panel's verdict is logged as unwatched; before, its refusal went unlogged.

## [1.1.0] - 2026-10-21

### Added
- Firmware updates from GitHub Releases on the Плата page (T-2CAN): check, download the env's image, verify its SHA-256 against `SHA256SUMS`, reboot into the OTA trial from the page or once the car stands. Never automatic, never while driving.
- Media styles tape (a cassette with turning reels) and typewriter; pane scenes tape and tunnel.
- Volume keys fall back to the phone while the head unit is silent (not in the first minute after boot).
- Direct tier: web screens for the 3x3 key matrix and the KEY1/KEY2 ladder.
- Head unit: a PRND probe on 0x7D 06 behind a switch, with a web sweep.
- `uartBaud` in the settings registry: a list of canbox rates, applied at reboot; a stored rate outside the list can be repaired.
- User guide (`docs/USER-GUIDE.md`): first boot, the panel menu, live car page and alerts, media, keys, updates, health codes.

### Changed
- AffaDisplay v1.1.0: its fullscreen sends the OEM geometry; MegaOpen's own fullscreen sender is gone.
- Car screen and the media Fullscreen layout use the OEM fullscreen geometry (row 1 no longer indented, row 3 gets room).
- Media rows and the header fit the glass's 22 columns.
- Key routing knows what each sink can do; the AMS default no longer takes the phone class.
- AMS volume: commands per press measured from the phone's volume instead of a fixed 15.
- No automatic screen covers a live popup, in any layout.
- The generated web page is no longer tracked, so a build cannot mark the tree dirty.

### Fixed
- Steering angle centred on 0x7FFF, as the X84 matrix says.
- A Renault 2-bit state's invalid value no longer reads as "yes"; belts and the passenger seat read 1 = yes.
- AMS reads the whole of a long title, artist or album; a failed or short read never replaces the shown title.
- BLE: AMS long reads and ANCS attribute requests wait for idle keys; the AMS caches and bonds are cleared only on the BLE task.
- Panel menu: a Bool pressed twice toggles twice; a knob edit from the menu is no longer lost to a web save.
- Car screen: a "none" row stays blank in its place instead of moving the rows below it up.
- Simulator: GET /api/settings no longer fails on a text setting.

## [1.0.0]

### Added
- LilyGO T-2CAN firmware: AFFA/Carminat panel on CAN B, car on CAN A (listen-only), Raise/RAV4 canbox to the head unit over UART.
- iPhone over BLE: now playing (AMS), notifications (ANCS), clock (CTS).
- Two rotary knobs with WS2812 rings on QWIIC.
- Car CAN decode for the X84 broadcast rows, with gear, consumption and range derived.
- Live car page (`#live`) with per-signal age and verified state.
- Panel alert rules: a popup on the display when a signal crosses a threshold.
- Car screen: three CAN signals on the panel instead of now-playing.
- Panel menu: hold the right knob to browse settings and car data on the display.
- Settings registry: every setting described once, shared by the web app, the panel menu and `/api/settings`.
- Head-unit experiments behind switches.
- OTA trial: a new image confirms itself after 60 s healthy and rolls back otherwise.
- `env:direct`: ESP32 DevKit V1 without a panel (key matrix + resistor ladder).
- CI on every push and pull request; tagged releases with OTA and factory images per env.

### Changed
- The panel link is the AffaDisplay library's (`affa::TwaiLink`); renders go through it from any task.
- Capture settings, log level, key routing, head-unit message switches and Raise tuning moved into `/api/settings`; their own routes are gone.
- Panel alert rules moved from `/api/map` to `/api/settings`.

### Removed
- DevKit + board V setup, the runtime CAN role and the bench CAN diagnostics.
- CloudLink and `cloud/`.
- OTA password; the WiFi password protects the board.

[Unreleased]: https://github.com/Barbedx/MegaOpen/compare/v1.2.0...HEAD
[1.2.0]: https://github.com/Barbedx/MegaOpen/compare/v1.1.0...v1.2.0
[1.1.0]: https://github.com/Barbedx/MegaOpen/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/Barbedx/MegaOpen/releases/tag/v1.0.0
