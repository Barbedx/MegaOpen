package ua.megaopen.carview.gfx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The governor over recorded frame-time series: each series is frames (ms) at the cap's pace,
 * through [FrameWindow]'s p90, into [Governor.sample] once a frame.
 */
class GovernorTest {
    private val rules = Presets.parse(File("src/main/assets/carview/gfx.json").readText()).governor
    private val budget30 = 1000f / 30

    /** Feeds [seconds] of frames taking [frameMs] each, drawn every [budget] ms; returns the end time. */
    private fun run(g: Governor, w: FrameWindow, from: Long, seconds: Float, frameMs: Float, budget: Float = budget30,
                    thermal: Thermal = Thermal.NONE, levels: MutableList<Int>? = null): Long {
        var t = from
        val pace = maxOf(budget, frameMs)
        val end = from + (seconds * 1000).toLong()
        while (t < end) {
            t += pace.toLong().coerceAtLeast(1)
            w.add(t, frameMs)
            w.p90()?.let { g.sample(t, it, budget, thermal) }
            levels?.add(g.level)
        }
        return t
    }

    @Test fun theRulesComeFromGfxJson() {
        assertEquals(1.25f, rules.downOver, 0f)
        assertEquals(0.7f, rules.upUnder, 0f)
        assertEquals(2f, rules.downHoldS, 0f)
        assertEquals(20f, rules.upHoldS, 0f)
        assertEquals(3, rules.swingsToPin)
    }

    @Test fun p90NeedsFramesAndForgetsOldOnes() {
        val w = FrameWindow(2f)
        assertNull(w.p90())
        for (i in 1..9) w.add(i * 10L, 10f)
        w.add(100L, 50f)
        assertEquals(10f, w.p90()!!, 0f)     // one slow frame of ten is above p90
        for (i in 1..20) w.add(100L + i * 10, 50f)
        assertEquals(50f, w.p90()!!, 0f)
        w.add(5000L, 5f)                       // everything older than 2 s is gone
        assertEquals(1, w.size)
    }

    @Test fun paceForgivesOneLateFrameInTen() {
        val w = PaceWindow(2f)
        assertFalse("nothing told", w.kept)
        for (i in 0..19) w.add(i * 33L, late = i == 5 || i == 6)
        assertTrue(w.kept)
        w.add(700L, late = true)
        assertFalse(w.kept)
        w.add(5000L, late = false)             // everything older than 2 s is gone
        assertTrue(w.kept)
    }

    @Test fun fastFramesStayAtTheTop() {
        val g = Governor(rules, maxLevel = 8)
        run(g, FrameWindow(rules.windowS), 0, 60f, frameMs = 12f)
        assertEquals(0, g.level)
    }

    @Test fun slowFramesStepDownOneNotchPerHold() {
        val g = Governor(rules, maxLevel = 8)
        val levels = ArrayList<Int>()
        run(g, FrameWindow(rules.windowS), 0, 7f, frameMs = 50f, levels = levels)
        // 50 ms > 1.25 x 33.3: the window fills (8 frames, 0.4 s), then a notch every 2 s
        assertTrue("${g.level}", g.level in 2..3)
        // never two notches in a row without a hold between them
        for (i in 1 until levels.size) assertTrue(levels[i] - levels[i - 1] <= 1)
    }

    @Test fun aBorderlineSeriesDoesNotMove() {
        // between 0.7 and 1.25 of the budget: the hysteresis band, no change either way
        val g = Governor(rules, maxLevel = 8)
        run(g, FrameWindow(rules.windowS), 0, 30f, frameMs = 36f)
        assertEquals(0, g.level)
    }

    @Test fun aShortSpikeIsForgiven() {
        val g = Governor(rules, maxLevel = 8)
        val w = FrameWindow(rules.windowS)
        var t = run(g, w, 0, 5f, frameMs = 12f)
        t = run(g, w, t, 0.4f, frameMs = 60f)     // a few slow frames: p90 never holds over the line for 2 s
        run(g, w, t, 10f, frameMs = 12f)
        assertEquals(0, g.level)
    }

    /**
     * A slow unit's feed: one GPU-timed frame each [everyMs] (FilamentCarView measures one at a
     * time: at 2 fps drawn, about one a second), [frameMs] each, judged by [FrameWindow.judged].
     */
    private fun sparse(g: Governor, w: FrameWindow, from: Long, seconds: Float, frameMs: Float, everyMs: Long = 1000L,
                       levels: MutableList<Int>? = null, spikeAt: Int = -1): Long {
        var t = from
        var n = 0
        val end = from + (seconds * 1000).toLong()
        while (t < end) {
            t += everyMs
            w.add(t, if (n++ == spikeAt) 500f else frameMs)
            w.judged()?.let { g.sample(t, it, budget30) }
            levels?.add(g.level)
        }
        return t
    }

    @Test fun aFewFramesAreJudgedByTheFastest() {
        val w = FrameWindow(2f)
        w.add(1000L, 500f)
        assertNull("one frame alone is never judged", w.judged())
        w.add(2000L, 400f)
        assertNull(w.p90())
        assertEquals(400f, w.judged()!!, 0f)
        w.add(3000L, 20f)
        assertEquals("one quick frame: the window is not over", 20f, w.judged()!!, 0f)
        for (i in 1..10) w.add(3000L + i * 10, 30f)
        assertEquals("eight or more: the p90", w.p90(), w.judged())
    }

    @Test fun twoFpsStepsDownAndKeepsStepping() {
        val g = Governor(rules, maxLevel = 8)
        val w = FrameWindow(rules.windowS)
        val levels = ArrayList<Int>()
        // 2 fps drawn, every other frame measured: one 500 ms frame a second, never 8 in the window
        var t = sparse(g, w, 0, 4f, frameMs = 500f, levels = levels)
        assertNull(w.p90())
        assertEquals("the first notch within 4 s", 1, g.level)
        t = sparse(g, w, t, 6f, frameMs = 500f, levels = levels)
        assertEquals("then one per 2 s hold", 4, g.level)
        sparse(g, w, t, 30f, frameMs = 500f, levels = levels)
        assertEquals("all the way down", 8, g.level)
        for (i in 1 until levels.size) assertTrue(levels[i] - levels[i - 1] <= 1)
    }

    @Test fun aRecoveredFrameRateComesBackByTheUpRule() {
        val g = Governor(rules, maxLevel = 8)
        val w = FrameWindow(rules.windowS)
        var t = sparse(g, w, 0, 6f, frameMs = 500f)
        val low = g.level
        assertTrue("$low", low >= 2)
        // back to 30 fps of 10 ms: the p90 is quick again ~0.7 s in, then 20 s quiet
        t = run(g, w, t, 2f, frameMs = 10f)
        assertEquals(low, g.level)
        t = run(g, w, t, 18f, frameMs = 10f)
        assertEquals("not before 20 s", low, g.level)
        t = run(g, w, t, 3f, frameMs = 10f)
        assertEquals(low - 1, g.level)
        run(g, w, t, 20f, frameMs = 10f)
        assertEquals("one notch per 20 s", low - 2, g.level)
    }

    @Test fun aFewQuickFramesAreNotSlow() {
        // a scene asleep between short wakes: few frames, each quick, is not a slow unit
        val g = Governor(rules, maxLevel = 8)
        sparse(g, FrameWindow(rules.windowS), 0, 30f, frameMs = 12f, everyMs = 700L)
        assertEquals(0, g.level)
    }

    @Test fun aSpikeAmongFewFramesIsForgiven() {
        val g = Governor(rules, maxLevel = 8)
        sparse(g, FrameWindow(rules.windowS), 0, 20f, frameMs = 12f, everyMs = 500L, spikeAt = 5)
        assertEquals(0, g.level)
    }

    @Test fun itStopsAtTheBottom() {
        val g = Governor(rules, maxLevel = 3)
        run(g, FrameWindow(rules.windowS), 0, 30f, frameMs = 80f)
        assertEquals(3, g.level)
    }

    @Test fun upNeeds20QuietSecondsAndOneNotchAt20sIntervals() {
        val g = Governor(rules, maxLevel = 8)
        val w = FrameWindow(rules.windowS)
        var t = run(g, w, 0, 7f, frameMs = 50f)
        // the window still holds slow frames for ~1.7 s after the load ends (one more notch can fall there)
        t = run(g, w, t, 3f, frameMs = 10f)
        val low = g.level
        assertTrue(low >= 2)
        // quiet since ~1.7 s into the fast frames: the first notch up ~20 s after that
        t = run(g, w, t, 14f, frameMs = 10f)
        assertEquals("not before 20 s", low, g.level)
        t = run(g, w, t, 8f, frameMs = 10f)
        assertEquals(low - 1, g.level)
        t = run(g, w, t, 14f, frameMs = 10f)
        assertEquals("the next one 20 s later", low - 1, g.level)
        run(g, w, t, 6f, frameMs = 10f)
        assertEquals(low - 2, g.level)
    }

    @Test fun heatGivesANotchAMinuteAndTheyComeBack() {
        val g = Governor(rules, maxLevel = 8, start = 2)
        val w = FrameWindow(rules.windowS)
        var t = run(g, w, 0, 10f, frameMs = 10f)
        assertEquals(2, g.level)
        t = run(g, w, t, 5f, frameMs = 10f, thermal = Thermal.MODERATE)
        assertEquals("the first at once", 3, g.level)
        t = run(g, w, t, 120f, frameMs = 10f, thermal = Thermal.MODERATE)
        assertEquals("then one a minute", 5, g.level)
        assertEquals(3, g.heat)
        assertEquals("the unit is no slower for it", 2, g.home)
        t = run(g, w, t, 65f, frameMs = 10f)
        assertEquals("cool: one back per 20 s", 0, g.heat)
        assertEquals(2, g.level)
        assertEquals("no swing", 0, g.swings)
    }

    @Test fun heatActsOnAPinnedLevelAndStopsAtTheBottom() {
        val g = Governor(rules, maxLevel = 3, start = 1, triedBefore = true)
        val w = FrameWindow(rules.windowS)
        run(g, w, 0, 400f, frameMs = 10f, thermal = Thermal.MODERATE)
        assertEquals(3, g.level)
        assertEquals(2, g.heat)
    }

    @Test fun itStartsAtHomeAndLooksForBetterOnceAMinute() {
        val g = Governor(rules, maxLevel = 8, start = 5)
        val w = FrameWindow(rules.windowS)
        assertFalse(g.found)
        var t = run(g, w, 0, 50f, frameMs = 10f)
        assertEquals("a level that holds is not left in a hurry", 5, g.level)
        t = run(g, w, t, 15f, frameMs = 10f)
        assertEquals(4, g.level)
        assertTrue(g.found)
        assertEquals("the minute before made 5 home", 5, g.home)
        t = run(g, w, t, 62f, frameMs = 10f)
        assertEquals(3, g.level)
        assertEquals(4, g.home)
        run(g, w, t, 300f, frameMs = 10f)
        assertEquals("all the way to the top", 0, g.level)
        assertEquals(0, g.home)
    }

    @Test fun aLoadedUnitFindsItsHomeBelowTheGuess() {
        val g = Governor(rules, maxLevel = 8, start = 1)
        val w = FrameWindow(rules.windowS)
        var t = run(g, w, 0, 5f, frameMs = 50f)
        val low = g.level
        assertTrue("$low", low > 1)
        t = run(g, w, t, 63f, frameMs = 30f)           // in the band: it holds here
        assertEquals(g.level, g.home)
        assertTrue(g.found)
        assertTrue(g.home >= low)
    }

    @Test fun aUnitPinnedOnceGetsOneTry() {
        val g = Governor(rules, maxLevel = 8, start = 3, triedBefore = true)
        val w = FrameWindow(rules.windowS)
        var t = run(g, w, 0, 62f, frameMs = 10f)
        assertEquals("the try", 2, g.level)
        t = run(g, w, t, 1f, frameMs = 50f)
        t = run(g, w, t, 3f, frameMs = 10f)
        assertEquals("too much: back", 3, g.level)
        run(g, w, t, 62f, frameMs = 10f)
        assertTrue(g.pinned)
        assertEquals(3, g.level)
    }

    @Test fun theNotchTo60FpsNeedsHalfTheTime() {
        val g = Governor(rules, maxLevel = 8, start = 1)
        var t = 0L
        // 15 ms: quick for 30 fps, too slow for 60
        while (t < 120_000) { t += 33; g.sample(t, 15f, budget30, upBudgetMs = 1000f / 60) }
        assertEquals(1, g.level)
        while (t < 240_000) { t += 33; g.sample(t, 9f, budget30, upBudgetMs = 1000f / 60) }
        assertEquals(0, g.level)
    }

    @Test fun whatWasLearnedIsKept() {
        val l = Learned("fp").with(Surface.SIDE, Learned.At(5, 17, false)).with(Surface.SMALL, Learned.At(1, 9, true))
        assertEquals(l, Learned.decode(l.encode()))
        assertEquals(Learned.At(5, 17, false), l.at(Surface.FULL))
        assertEquals(Learned.At(1, 9, true), l.at(Surface.SMALL))
        assertNull(Learned.decode(null))
        assertNull(Learned.decode("5"))
        assertNull(Learned.decode("""{"fp":"x","full":{"of":3}}"""))
    }

    @Test fun threeSwingsPinTheLevel() {
        val g = Governor(rules, maxLevel = 8)
        val w = FrameWindow(rules.windowS)
        var t = 0L
        // 1 s of slow frames is one notch: the window keeps them over the line ~2.4 s, less than two holds
        repeat(2) {
            t = run(g, w, t, 1f, frameMs = 50f)       // one notch down
            t = run(g, w, t, 25f, frameMs = 10f)      // one notch up: a swing
        }
        assertEquals(2, g.swings)
        assertEquals(0, g.level)
        assertFalse(g.pinned)
        t = run(g, w, t, 1f, frameMs = 50f)
        t = run(g, w, t, 3f, frameMs = 10f)
        assertEquals(1, g.level)
        t = run(g, w, t, 25f, frameMs = 10f)          // the third swing pins instead of going up
        assertTrue(g.pinned)
        assertEquals(1, g.level)
        run(g, w, t, 600f, frameMs = 10f)
        assertEquals("nothing above a pin is tried", 1, g.level)
    }

    /** A governor pinned at 3 of 8, and the time. */
    private fun pinnedAt3(w: FrameWindow): Pair<Governor, Long> {
        val g = Governor(rules, maxLevel = 8, start = 3, triedBefore = true)
        var t = run(g, w, 0, 62f, frameMs = 10f)      // the try
        t = run(g, w, t, 1f, frameMs = 50f)           // too much
        t = run(g, w, t, 65f, frameMs = 10f)
        assertTrue(g.pinned)
        assertEquals(3, g.level)
        return g to t
    }

    @Test fun aPinnedLevelGoesDownUnderALoadAndComesBackToThePin() {
        val w = FrameWindow(rules.windowS)
        val (g, from) = pinnedAt3(w)
        var t = run(g, w, from, 5f, frameMs = 50f)    // navigation beside
        t = run(g, w, t, 3f, frameMs = 30f)           // and it holds there
        val low = g.level
        assertTrue("$low", low in 5..6)
        t = run(g, w, t, 120f, frameMs = 30f)
        assertEquals(low, g.level)
        assertEquals("a drive's load is not what the unit holds", 3, g.home)
        t = run(g, w, t, 50f, frameMs = 10f)
        assertEquals("not in a hurry", low, g.level)
        t = run(g, w, t, 200f, frameMs = 10f)
        assertEquals("the load gone: back", 3, g.level)
        run(g, w, t, 600f, frameMs = 10f)
        assertEquals("and never past the pin", 3, g.level)
    }

    @Test fun aReturnThatHeldIsNoFailure() {
        val w = FrameWindow(rules.windowS)
        val (g, from) = pinnedAt3(w)
        var t = from
        // eight loads in a drive, ten minutes apart: each time back at a notch a minute, as after the first
        repeat(8) { n ->
            t = run(g, w, t, 3f, frameMs = 50f)
            t = run(g, w, t, 3f, frameMs = 10f)       // the window still holds slow frames
            val low = g.level
            assertTrue("load $n: $low", low in 4..5)
            t = run(g, w, t, 70f * (low - 3), frameMs = 10f)
            assertEquals("back after load $n", 3, g.level)
            t = run(g, w, t, 600f, frameMs = 10f)
        }
    }

    @Test fun aLoadThatStaysDoesNotSwingAPinnedLevel() {
        val w = FrameWindow(rules.windowS)
        val (g, from) = pinnedAt3(w)
        val levels = ArrayList<Int>()
        var t = from
        // two hours: 4 is quick enough to try 3, and 3 is too slow each time
        while (t < from + 7_200_000L) t = run(g, w, t, 0.2f, frameMs = if (g.level > 3) 10f else 50f, levels = levels)
        val tries = levels.zipWithNext().count { (a, b) -> b < a }
        assertTrue("$tries tries", tries in 5..12)
        assertTrue("one or two notches", levels.max() <= 5)
    }

    @Test fun aSmallerLadderCapsTheLevel() {
        val g = Governor(rules, maxLevel = 8)
        run(g, FrameWindow(rules.windowS), 0, 30f, frameMs = 80f)
        g.maxLevel = 2
        assertEquals(2, g.level)
    }

    @Test fun theLadderOrder() {
        val presets = Presets.parse(File("src/main/assets/carview/gfx.json").readText())
        val high = presets[Preset.HIGH]
        val w = Ladder.of(high, rules, Surface.FULL)
        assertEquals(listOf(Ladder.Notch.FPS30, Ladder.Notch.PLANAR_OFF, Ladder.Notch.AO_DOWN, Ladder.Notch.SHADOWS_DOWN, Ladder.Notch.FINE_DOWN),
            w.notches.take(w.mid))
        assertEquals(Ladder.Notch.SHADOWS_BLOB, w.notches.last())
        assertTrue(w.notches.indexOf(Ladder.Notch.LIGHTS_DOWN) > w.notches.indexOf(Ladder.Notch.SURFACE_DOWN))
        assertEquals(5, w.notches.count { it == Ladder.Notch.SCALE_DOWN })
        assertEquals(5, Ladder.of(high, rules, Surface.SMALL).notches.count { it == Ladder.Notch.SCALE_DOWN })
        // «Середня» is a rung of the way from «Висока», to the last key (the mesh is not the governor's)
        assertEquals(presets[Preset.MID].copy(detail = high.detail), Ladder.apply(high, w.mid, rules, Surface.FULL))
        assertEquals(listOf(Preset.HIGH, Preset.HIGH, Preset.MID, Preset.MID, Preset.LOW),
            listOf(0, w.mid - 1, w.mid, w.size - 1, w.size).map(w::presetAt))
    }

    @Test fun thermalStatusFromPowerManager() {
        assertEquals(Thermal.NONE, Thermal.of(0))
        assertEquals(Thermal.MODERATE, Thermal.of(2))
        assertEquals(Thermal.SHUTDOWN, Thermal.of(6))
        assertEquals(Thermal.SHUTDOWN, Thermal.of(42))
        assertEquals(Thermal.NONE, Thermal.of(-1))
    }
}
