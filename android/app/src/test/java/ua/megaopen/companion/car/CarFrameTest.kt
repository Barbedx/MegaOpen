package ua.megaopen.companion.car

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door

class CarFrameTest {
    @Test fun theBoardsDippedBeamIsLightDip() {
        // The board's name (src/vehicle/Signals.cpp): its value lights the model.
        assertTrue(CarFrame.state(mapOf(Sig.LIGHT_DIP to 1.0), false, false).lamps.dipped)
        assertEquals("light_dip", Sig.LIGHT_DIP)
    }

    @Test fun nothingKnown() {
        assertFalse(CarFrame.known(emptyMap()))
        val s = CarFrame.state(emptyMap(), false, false)
        assertEquals(0f, s.speedKmh, 0f)
        assertTrue(s.doors.isEmpty())
    }

    @Test fun bothIndicatorsAreHazards() {
        val s = CarFrame.state(emptyMap(), leftOn = true, rightOn = true)
        assertTrue(s.hazard); assertFalse(s.indicatorLeft); assertFalse(s.indicatorRight)
    }

    @Test fun theBoardsValuesMapToTheView() {
        val board = mapOf("speed" to 49.5, "door_fl" to 1.0, "boot" to 1.0, "steering" to -12.5, "fog_front" to 1.0,
            "light_dip" to 1.0, "light_pos" to 1.0, "light_main" to 0.0)
        assertTrue(CarFrame.known(board))
        val s = CarFrame.state(board, leftOn = true, rightOn = false)
        assertEquals(49.5f, s.speedKmh, 0f)
        assertEquals(setOf(Door.FL, Door.BOOT), s.doors)
        assertEquals(12.5f, s.steeringDeg, 0f)   // the board's -12.5 (left) is the view's +12.5 (left)
        assertTrue(s.lamps.fogFront); assertTrue(s.lamps.dipped); assertTrue(s.lamps.position); assertFalse(s.lamps.main)
        assertTrue(s.indicatorLeft); assertFalse(s.hazard)
    }

    @Test fun roofGoesWhereTheBoardSaysItIsGoing() {
        fun roof(p: Double?) = CarFrame.state(if (p == null) emptyMap() else mapOf("roof_pos" to p), false, false).roofUp
        assertEquals(true, roof(0.0))
        assertEquals(false, roof(1.0))
        assertEquals(true, roof(2.0))      // closing: raise now
        assertEquals(false, roof(3.0))     // opening: fold now, not at "stowed"
        assertEquals(null, roof(null))     // no signal
    }

    @Test fun latchHoldsThroughTheBlink() {
        val l = IndicatorLatch(800)
        assertTrue(l.update(true, 1000))
        assertTrue(l.update(false, 1300))    // the off half of a blink
        assertTrue(l.update(false, 1800))
        assertFalse(l.update(false, 1801))
    }

    @Test fun theLiveAnswerByName() {
        val live = JSONObject("""{"t":1234,"v":{"speed":[12.34,10],"door_fl":[null,null],"heater_w":[600,40]}}""")
        assertEquals(mapOf("speed" to 12.34, "heater_w" to 600.0), CarFrame.live(live))
        assertEquals(emptyMap<String, Double>(), CarFrame.live(JSONObject("{}")))
        assertTrue(CarFrame.query().startsWith("/api/live?names=speed,"))
        // the board's server refuses a longer URI whole (CONFIG_HTTPD_MAX_URI_LEN): the car would have no data at all
        assertTrue("${CarFrame.query().length} characters", CarFrame.query().length <= 512)
        assertEquals("/api/live?names=ac_request,clim_ac_sel,ac_comp_upc,clim_evap,backlight", CarFrame.query(Sig.FEED_AC))
    }

    @Test fun theEvaporatorIsShownOnlyWhileTheClimateUnitSendsIt() {
        fun evap(row: String) = CarFrame.live(JSONObject("""{"v":{"clim_evap":$row,"ac_comp_upc":[1,60000]}}"""))
        assertEquals(mapOf("clim_evap" to 3.0, "ac_comp_upc" to 1.0), evap("[3.0,50]"))
        assertEquals(mapOf("ac_comp_upc" to 1.0), evap("[3.0,10001]"))      // the unit fell silent, the bus did not
        assertEquals(mapOf("ac_comp_upc" to 1.0), evap("[null,null]"))      // its «no data» (0xFF)
    }

    @Test fun aReminderReadsOnlyAFreshBoardFrame() {
        val f = CarFeed.Frame(CarState(), mapOf("drive_no_lights" to 1.0), "board")
        assertEquals(true, CarFeed.boardOn(f, "drive_no_lights"))
        assertEquals(false, CarFeed.boardOn(f, "drive_handbrake"))          // no value: off
        assertEquals(null, CarFeed.boardOn(f.copy(source = "none"), "drive_no_lights"))   // stale: can't tell
        assertEquals(null, CarFeed.boardOn(f.copy(source = "demo"), "drive_no_lights"))
        assertEquals(null, CarFeed.boardOn(null, "drive_no_lights"))
    }

    @Test fun theNightSceneKeepsItsLastValueWhileTheBoardIsLate() {
        // boot 2151 (2026-12-15): a late answer made a "none" frame with no values, read as "lamps off",
        // and the «Як надворі» scene went day for a moment. Such a frame says nothing (null): GfxController keeps the last value.
        val lit = CarFeed.Frame(CarFrame.state(mapOf(Sig.LIGHT_DIP to 1.0), false, false), mapOf(Sig.LIGHT_DIP to 1.0), "board")
        assertEquals(true, CarFeed.night(lit))
        assertEquals(true, CarFeed.night(CarFeed.Frame(CarFrame.state(mapOf(Sig.LIGHT_POS to 1.0), false, false), mapOf(Sig.LIGHT_POS to 1.0), "board")))
        assertEquals(false, CarFeed.night(CarFeed.Frame(CarFrame.state(emptyMap(), false, false), mapOf(Sig.SPEED to 50.0), "board")))
        val late = CarFeed.Frame(CarFrame.state(emptyMap(), false, false), emptyMap(), "none")   // gone: no data
        assertEquals(null, CarFeed.night(late))
        assertEquals(null, CarFeed.night(null))
        // the car by hand and the demo speak for themselves
        assertEquals(true, CarFeed.night(CarFeed.byHand(late, lit.state)))
        assertEquals(false, CarFeed.night(late.copy(source = "demo")))
        // the sequence the scene sees: lit, late, late, lit -> never day in between
        var night = false
        val seen = listOf(lit, late, late, lit).map { f -> CarFeed.night(f)?.let { night = it }; night }
        assertEquals(listOf(true, true, true, true), seen)
    }

    @Test fun aLateBoardIsHeldAndOnlyAGoneOneDropsToTheDefaults() {
        val t = 100_000L
        val link = CarFeed.Link(up = true, lastMs = t)
        assertEquals("board", CarFeed.hold(link, t + CarFeed.FRESH_MS))
        assertEquals("held", CarFeed.hold(link, t + CarFeed.FRESH_MS + 1))      // late: the last values stay
        assertEquals("held", CarFeed.hold(link, t + CarFeed.HOLD_MS))
        assertEquals("none", CarFeed.hold(link, t + CarFeed.HOLD_MS + 1))       // gone: the defaults
        assertEquals("none", CarFeed.hold(CarFeed.Link(up = false, lastMs = t), t + 100))   // no board at once
        assertEquals("none", CarFeed.hold(CarFeed.Link(up = true, lastMs = 0), t))          // no answer yet
        // a held frame is not "now": the reminders and the tyre check still read only "board"
        val held = CarFeed.Frame(CarState(), mapOf("drive_no_lights" to 1.0), "held")
        assertEquals(null, CarFeed.boardOn(held, "drive_no_lights"))
        // but it does say the lamps: the scene and the model keep them
        assertEquals(true, CarFeed.night(CarFeed.Frame(CarFrame.state(mapOf(Sig.LIGHT_DIP to 1.0), false, false), mapOf(Sig.LIGHT_DIP to 1.0), "held")))
    }

    @Test fun lateAnswersAreLoggedAtMostOnceInTenSeconds() {
        val l = LateLog(everyMs = 10_000)
        assertEquals(null, l.answer(1_400, 300, 1_000))               // on time: nothing
        assertEquals(null, l.answer(2_000, 300, 0))                   // the first answer: nothing
        l.failed()
        assertEquals("car feed: late answer, 3100 ms since the last (this one took 2000 ms, 1 failed between)",
            l.answer(5_100, 2_000, 2_000))
        assertEquals(null, l.answer(7_200, 1_800, 5_100))             // late again, within 10 s: counted
        assertEquals(null, l.answer(9_900, 1_900, 7_200))
        assertEquals("car feed: late answer, 1600 ms since the last (this one took 1500 ms, 0 failed between); 2 more late since the last line, the worst 2700 ms",
            l.answer(16_000, 1_500, 14_400))
    }

    @Test fun theSameAnswerTwiceIsOneFrame() {
        // StateFlow passes a value only when it is not equal to the last: a parked car, no new frames.
        val a = JSONObject("""{"t":1,"v":{"speed":[0,10],"door_fl":[1,20]}}""")
        val b = JSONObject("""{"t":2,"v":{"speed":[0,410],"door_fl":[1,420]}}""")
        fun frame(j: JSONObject) = CarFrame.live(j).let { CarFeed.Frame(CarFrame.state(it, false, false), it, "board") }
        assertEquals(frame(a), frame(b))
        val flow = kotlinx.coroutines.flow.MutableStateFlow(frame(a))
        val first = flow.value
        flow.value = frame(b)
        assertTrue(first === flow.value)
    }

    @Test fun theHandOverridesTheStateNotTheValues() {
        val f = CarFeed.Frame(CarState(speedKmh = 50f), mapOf("speed" to 50.0), "board")
        assertEquals(f, CarFeed.byHand(f, null))
        val h = CarFeed.byHand(f, CarState(doors = setOf(Door.FL)))
        assertTrue(h.byHand)
        assertEquals(setOf(Door.FL), h.state.doors)
        assertEquals(f.values, h.values)
        assertEquals("board", h.source)
    }
}

class CarFrameReverseTest {
    @org.junit.Test fun reverseFromAnyOfItsThreeWords() {
        org.junit.Assert.assertFalse(CarFrame.reverse(mapOf("reverse" to 0.0, "gear" to 1.0)))
        org.junit.Assert.assertTrue(CarFrame.reverse(mapOf("reverse" to 1.0)))
        org.junit.Assert.assertTrue(CarFrame.reverse(mapOf("reverse_upc" to 1.0)))
        org.junit.Assert.assertTrue(CarFrame.reverse(mapOf("gear" to -1.0)))
        org.junit.Assert.assertTrue(CarFrame.state(mapOf("gear" to -1.0), false, false).lamps.reverse)
    }
}
