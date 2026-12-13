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

    @Test fun heatBlocksTheWayUp() {
        val g = Governor(rules, maxLevel = 8)
        val w = FrameWindow(rules.windowS)
        var t = run(g, w, 0, 7f, frameMs = 50f)
        t = run(g, w, t, 3f, frameMs = 10f)
        val low = g.level
        run(g, w, t, 60f, frameMs = 10f, thermal = Thermal.MODERATE)
        assertEquals(low, g.level)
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
        run(g, w, t, 30f, frameMs = 80f)              // pinned: slow frames change nothing either
        assertEquals(1, g.level)
        g.reset()
        assertEquals(0, g.level)
        assertFalse(g.pinned)
    }

    @Test fun aSmallerLadderCapsTheLevel() {
        val g = Governor(rules, maxLevel = 8)
        run(g, FrameWindow(rules.windowS), 0, 30f, frameMs = 80f)
        g.maxLevel = 2
        assertEquals(2, g.level)
    }

    @Test fun theLadderOrder() {
        val high = Presets.parse(File("src/main/assets/carview/gfx.json").readText())[Preset.HIGH]
        val n = Ladder.of(high, rules, Surface.FULL)
        assertEquals(Ladder.Notch.FPS30, n.first())
        assertEquals(Ladder.Notch.SHADOWS_BLOB, n.last())
        assertEquals(listOf(Ladder.Notch.FPS30, Ladder.Notch.AO_DOWN, Ladder.Notch.AO_DOWN, Ladder.Notch.SHADOWS_DOWN), n.take(4))
        assertEquals(4, n.count { it == Ladder.Notch.SCALE_DOWN })
        assertEquals(5, Ladder.of(high, rules, Surface.SMALL).count { it == Ladder.Notch.SCALE_DOWN })
        assertEquals(listOf(Ladder.Notch.SSR_OFF), Ladder.of(GfxParams(reflect = Reflect.SSR), rules, Surface.FULL).take(1))
    }

    @Test fun thermalStatusFromPowerManager() {
        assertEquals(Thermal.NONE, Thermal.of(0))
        assertEquals(Thermal.MODERATE, Thermal.of(2))
        assertEquals(Thermal.SHUTDOWN, Thermal.of(6))
        assertEquals(Thermal.SHUTDOWN, Thermal.of(42))
        assertEquals(Thermal.NONE, Thermal.of(-1))
    }
}
