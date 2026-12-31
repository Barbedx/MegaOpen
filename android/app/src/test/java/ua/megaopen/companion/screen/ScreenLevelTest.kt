package ua.megaopen.companion.screen

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.diag.poll.Poller
import ua.megaopen.companion.diag.poll.SigBook
import ua.megaopen.companion.screen.ScreenLevel.Mode
import ua.megaopen.companion.settings.Settings
import kotlin.math.abs
import kotlin.math.roundToInt

/** The screen's brightness on the drives recorded in the car (screen-drives.csv) and on made-up ones. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreenLevelTest {
    private class Ev(val at: Long, val what: String, val value: Int)

    private val drives: Map<String, List<Ev>> by lazy {
        javaClass.getResource("/screen-drives.csv")!!.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split(",") }.groupBy({ it[0] }) { Ev(it[1].toLong(), it[2], it[3].toInt()) }
    }

    /** A head unit and the app on it: the screen, a tick every 250 ms, each write told back as Android does. */
    private class Rig(var screen: Int = 232, knob: Int? = null) {
        val logic = ScreenLevel(knob)
        var glide: ScreenGlide? = null
        var now = 1_000_000L
        var board = true
        var sun: Double? = 0.0
        var elevation: Double? = -30.0
        var dash: Int? = 244
        var writes = 0
        fun tick() {
            now += ScreenGlide.TICK_MS
            val want = logic.step(now, board, sun, elevation, dash)
            if (want == null) glide = null
            else (glide ?: ScreenGlide(screen).also { glide = it }).next(want)?.let { screen = it; writes++ }
        }
        fun run(seconds: Int, each: () -> Unit = {}) = repeat(seconds * 4) { tick(); each() }
        fun other(level: Int) {
            screen = level
            val g = glide ?: return
            if (logic.foreign(level, now)) g.hand(level) else g.again()
        }
        fun drag(vararg levels: Int) = levels.forEach { now += 20; other(it) }
    }

    /** The segment as it was driven, in and around Warsaw; [seen] each tick with the time. */
    private fun replay(name: String, r: Rig = Rig(), headUnit: Boolean = true, seen: (Long, Rig) -> Unit): Rig {
        val ev = drives.getValue(name)
        var i = 0
        var t = ev.first().at
        while (t < ev.last().at) {
            while (i < ev.size && ev[i].at <= t) {
                val e = ev[i++]
                when (e.what) {
                    "sun" -> r.sun = e.value.toDouble()
                    "dash" -> r.dash = e.value
                    "mode" -> if (headUnit) r.logic.lamps(r.now)
                    "hu" -> if (headUnit) r.other(e.value)
                }
            }
            r.elevation = ScreenLevel.sunElevation(t, 52.0, 21.0)
            r.tick()
            seen(t, r)
            t += ScreenGlide.TICK_MS
        }
        return r
    }

    // ---- the recorded drives ------------------------------------------------

    @Test fun byDayTheLampsNeverDimTheScreen() {
        // 31.12 10:16: the lamps on, and DUDU puts its night level, 1, 3.5 s later
        val ev = drives.getValue("day_31")
        assertTrue("the head unit did dim it", ev.any { it.what == "hu" && it.value == 1 })
        assertTrue("the sensor gave nothing for a part of it", ev.any { it.what == "sun" && it.value == 0 })
        val from = ev.first().at + 5_000
        var dark = 0
        replay("day_31") { t, r -> if (t > from && r.screen != 255) dark++ }
        assertEquals("ticks not at the full", 0, dark)
    }

    @Test fun aDullDayWithNothingFromTheSensorIsStillDay() {
        val ev = drives.getValue("dull_day")
        assertTrue(ev.filter { it.what == "sun" }.all { it.value == 0 })
        val from = ev.first().at + 5_000
        replay("dull_day") { t, r -> if (t > from && ScreenLevel.sunElevation(t, 52.0, 21.0) > 0) assertEquals("at $t", 255, r.screen) }
    }

    @Test fun theTunnelKeepsTheScreen() {
        // S2, 24.12 15:06-15:08, no GPS for 107 s, the lamps on
        val from = drives.getValue("tunnel").first().at + 5_000
        replay("tunnel") { t, r -> if (t > from) assertEquals("at $t", 255, r.screen) }
    }

    @Test fun atNightTheLevelIsTheDimmersAndHoldsStill() {
        val r = Rig(screen = 1)
        val from = drives.getValue("night").first().at + 10_000
        val seen = HashSet<Int>()
        replay("night", r) { t, x -> if (t > from) seen += x.screen }
        assertEquals("the dimmer stood at the top: its noise is not followed", setOf(ScreenLevel.NIGHT), seen)
        assertEquals(Mode.Night, r.logic.mode)
    }

    @Test fun turningTheDimmerAtNightTurnsTheScreen() {
        // 24.12 16:15:19: the owner turned it from the top down, up and to a fifth, in 3 s
        val r = Rig(screen = 64)
        var before = 0
        val turn = drives.getValue("knob").first { it.what == "dash" && it.value < 200 }.at
        var least = 255
        replay("knob", r, headUnit = false) { t, x -> if (t < turn) before = x.screen else least = minOf(least, x.screen) }
        assertTrue("before $before", before >= 60)
        assertTrue("least $least", least <= 4)
        assertTrue("after ${r.screen}", r.screen in 1..4)
    }

    @Test fun duskGoesDownBySmallSteps() {
        // 28.12 16:07-16:47, the sun from -5.6° on: the night already; an hour earlier the slope
        val r = Rig(screen = 255)
        val t0 = 1_798_467_300_000L     // 28.12.2026 14:15 UTC, 15:15 there: the sun still up
        var last = 255
        var most = 0.0
        for (s in 0..57 * 60) {
            r.elevation = ScreenLevel.sunElevation(t0 + s * 1000L, 52.0, 21.0)
            repeat(4) { r.tick() }
            assertTrue("never up again: $last -> ${r.screen}", r.screen <= last)
            if (r.screen < last) most = maxOf(most, (last - r.screen).toDouble() / last)
            last = r.screen
        }
        assertTrue("the night, but for the glide's dead band: $last", last in ScreenLevel.NIGHT..ScreenLevel.NIGHT + 2)
        assertTrue("the largest step $most", most <= 0.06)
        replay("dusk", Rig(screen = 1), headUnit = false) { t, x -> assertTrue("$t ${x.screen}", x.screen <= 68) }
    }

    // ---- losses -------------------------------------------------------------

    @Test fun aLostBoardLeavesTheScreenAlone() {
        for (e in listOf(30.0, -30.0)) {
            val r = Rig().apply { elevation = e }
            r.run(10)
            val was = r.screen
            r.board = false; r.sun = null; r.dash = null
            val n = r.writes
            r.run(120)
            assertEquals(was, r.screen); assertEquals("nothing written", n, r.writes)
            r.board = true
            r.run(5)
            assertEquals("back with no values yet", was, r.screen)
        }
    }

    @Test fun aSilentSensorOrDimmerChangesNothing() {
        val day = Rig().apply { elevation = 20.0; sun = 30.0 }
        day.run(30); day.sun = null; day.run(900)
        assertEquals(255, day.screen)
        val night = Rig(); night.run(20); val was = night.screen
        night.dash = null; night.run(60); assertEquals(was, night.screen)
        night.dash = 255; night.run(60); assertEquals("the lamps off at night: the dimmer's last place", was, night.screen)
    }

    @Test fun aClimateFallenSilentDoesNotKeepTheDay() {
        // the app's own book: it goes on telling the board the last value for two minutes with no new read, the board keeps it ten more
        val book = SigBook(holdOf = { SigBook.HOLD_MS })
        val r = Rig().apply { elevation = -10.0 }
        fun go(seconds: Int, silent: Boolean, each: () -> Unit = {}) = repeat(seconds) {
            if (!silent && it % 5 == 0) { book.now = r.now; book.put("clim_sun", 30) }
            r.sun = book.read("clim_sun", Poller.SUN_MAX_MS, r.now)?.toDouble()
            r.run(1); each()
        }
        go(60, silent = false); assertEquals(255, r.screen)
        go(100, silent = true)
        assertTrue("still told to the board", book.due(r.now).any { it.name == "clim_sun" })
        assertNull("but not a reading any more", r.sun)
        go(230, silent = true)                                  // 5.5 min: the hold and the reading's 10 s are over
        assertEquals(Mode.Night, r.logic.mode); assertTrue("${r.screen}", r.screen <= ScreenLevel.NIGHT)

        // the same by day, in a tunnel or a garage: not a write
        val d = Rig().apply { elevation = 20.0; sun = 30.0 }
        d.run(30); val n = d.writes
        d.sun = 0.0; d.run(120); d.sun = null; d.run(1_200)
        assertEquals(255, d.screen); assertEquals("not a flicker", n, d.writes)
    }

    @Test fun nothingKnownNothingDone() {
        val r = Rig(screen = 90).apply { elevation = null; sun = 0.0 }
        r.run(600)
        assertEquals(90, r.screen); assertEquals(0, r.writes); assertEquals(Mode.Unknown, r.logic.mode)
        r.sun = 30.0; r.run(10)
        assertEquals("the sensor alone says day", 255, r.screen)
    }

    @Test fun aStrayReadingAtNightDoesNotLightTheScreen() {
        val r = Rig(); r.run(20); val was = r.screen
        r.sun = 135.0; r.run(3) { assertEquals(was, r.screen) }
        r.sun = 0.0; r.run(60) { assertEquals(was, r.screen) }
    }

    @Test fun theLampsFadeIsNotTheHand() {
        // each switching on: 243, 128, 82, 63, 51 in 2 s
        val r = Rig(knob = 50).apply { dash = 255 }
        r.run(10); val was = r.screen
        for (v in listOf(243, 128, 82, 63, 51)) { r.dash = v; repeat(2) { r.tick(); assertEquals(was, r.screen) } }
        r.run(10); assertEquals(was, r.screen)
    }

    // ---- the owner's hand and the head unit's own ---------------------------

    @Test fun theHandStaysAndIsNotWrittenOver() {
        val r = Rig(); r.run(40)
        val n = r.writes
        r.drag(60, 55, 40, 30, 22)
        r.run(600)
        assertEquals(22, r.screen); assertEquals("not a write against it", n, r.writes); assertEquals(Mode.Hand, r.logic.mode)
        // a lamp switch: DUDU's own 232 goes, the hand's level comes back
        r.logic.lamps(r.now); r.run(3); r.other(232); r.run(1)
        assertEquals(22, r.screen)
        r.dash = 120; r.run(5)
        assertEquals("the dimmer turned: it rules again", ScreenLevel.night(120).roundToInt(), r.screen)
    }

    @Test fun aSmallMoveByHandStaysToo() {
        val r = Rig(); r.run(40); r.other(62); r.run(60)
        assertEquals(62, r.screen)
    }

    @Test fun theHandGoesWithTheDayAndWithTheNextDrive() {
        val r = Rig().apply { elevation = 10.0 }
        r.run(40); r.drag(200, 150, 120); r.run(60); assertEquals(120, r.screen)
        r.dash = 100; r.run(20); assertEquals("by day the dimmer has no say", 120, r.screen)
        r.board = false; r.run(20); r.board = true; r.run(20); assertEquals("a hiccup of the link", 120, r.screen)
        r.elevation = -10.0; r.run(20); assertEquals(Mode.Night, r.logic.mode)
        r.drag(50, 45, 40); r.run(20); assertEquals(40, r.screen)
        r.board = false; r.run(90); r.board = true; r.run(20); assertEquals(Mode.Night, r.logic.mode)
    }

    @Test fun theHeadUnitsLevelAtTheStartIsPutRightAtOnce() {
        val r = Rig().apply { elevation = 10.0 }
        r.run(5); r.other(1); r.tick()
        assertEquals(255, r.screen)
    }

    @Test fun aQuarrelEndsWithUsGivingWay() {
        val r = Rig().apply { elevation = 10.0 }
        r.run(5); r.other(1); r.run(60)
        repeat(20) { r.other(1); r.run(2) }
        assertEquals(1, r.screen); assertEquals(Mode.GaveUp, r.logic.mode)
        r.board = false; r.run(90); r.board = true; r.run(10)
        assertEquals("the next drive tries again", 255, r.screen)
    }

    // ---- the board's word («Екран ГУ за реостатом приладів») ------------------

    @Test fun theBoardsWordIsFollowedUntilThisOneMayWork() = runTest {
        val on = Settings.Values(loaded = true)
        assertTrue("on by default", on.screenAuto)
        assertTrue("no permission: as in 2.1.4", ScreenBrightness.boardRules(flowOf(on)) { false })
        assertFalse(ScreenBrightness.boardRules(flowOf(on)) { true })
        for (allowed in listOf(false, true)) assertTrue("switched off", ScreenBrightness.boardRules(flowOf(on.copy(screenAuto = false))) { allowed })
    }

    @Test fun theBoardsWordBeforeTheSettingsAreReadIsNotLost() = runTest {
        val s = MutableStateFlow(Settings.Values())
        val rules = async { ScreenBrightness.boardRules(s) { true } }
        advanceUntilIdle(); assertFalse("waits", rules.isCompleted)
        s.value = Settings.Values(loaded = true, screenAuto = false)
        assertTrue(rules.await())
    }

    // ---- the numbers --------------------------------------------------------

    @Test fun theSunsHeight() {
        // Warsaw: the noon of the equinox day, 20.3.2026 10:43 UTC, 90 - 52.2; the sunset of 28.12.2026, 15:31 there, about -0.8 with the refraction left out
        assertEquals(37.8, ScreenLevel.sunElevation(1_774_003_380_000L, 52.2, 21.0), 0.3)
        assertEquals(-0.8, ScreenLevel.sunElevation(1_798_468_260_000L, 52.2, 21.0), 0.3)
    }

    @Test fun theDimmersRange() {
        assertEquals(1.0, ScreenLevel.night(0x0D), 0.0)
        assertEquals(64.0, ScreenLevel.night(0xF1), 0.0)
        var was = 0.0
        for (k in 14..240) { val n = ScreenLevel.night(k); assertTrue(n >= was); was = n }
        assertNull(ScreenLevel.level(0.5, null)); assertNotNull(ScreenLevel.level(1.0, null))
        assertTrue(abs(ScreenLevel.level(0.0, 127)!! - 17) <= 1)
        assertFalse(ScreenLevel.daylight(-2.5) !in 0.4..0.6)
    }
}
