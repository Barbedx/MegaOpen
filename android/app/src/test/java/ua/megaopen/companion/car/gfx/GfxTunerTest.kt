package ua.megaopen.companion.car.gfx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.gfx.Ao
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Learned
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Presets
import ua.megaopen.carview.gfx.Scenes
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.carview.gfx.Thermal
import java.io.File

/** The per-view governor path the `gfxLoad` extra drives: frames in, level and params out. */
class GfxTunerTest {
    private val assets = File("../carview/src/main/assets/carview")
    private val presets = Presets.parse(File(assets, "gfx.json").readText())
    private val scenes = Scenes.parse(File(assets, "scenes.json").readText())
    private val auto = GfxTuner.Inputs(GfxConfig(), GpuClass.UNKNOWN, Surface.FULL)

    /** [seconds] of frames at the cap's pace, each [ms] plus [load] (as GfxController.View.frame adds it). */
    private fun drive(t: GfxTuner, from: Long, seconds: Int, ms: Float, load: Int, i: GfxTuner.Inputs = auto): Long {
        var now = from
        val end = from + seconds * 1000L
        while (now < end) {
            now += (1000 / t.params.fps).toLong()
            if (t.frame(now, ms + load)) t.update(i)
        }
        return now
    }

    private val mid = GfxTuner(presets, scenes).apply { update(auto) }.level

    @Test fun loadStepsDownAndBackUp() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        assertEquals(Preset.MID, t.preset)
        var now = drive(t, 0, 10, 26f, 0)
        assertEquals("no load: stays", mid, t.level)
        now = drive(t, now, 5, 26f, 25)
        val down = t.level
        assertTrue("25 ms load steps down (level $down)", down >= mid + 2)
        // load off: the window still holds loaded frames for its 2 s (one more notch may go), then one notch up per 20 s
        now = drive(t, now, 3, 20f, 0)
        val peak = t.level
        assertTrue(peak >= down)
        now = drive(t, now, 20, 20f, 0)
        assertEquals("first notch back within 23 s of the load going (2 s window + 20 s hold)", peak - 1, t.level)
        drive(t, now, 20 * (peak - mid) - 20, 20f, 0)
        assertEquals("all the way back", mid, t.level)
        assertEquals(presets[Preset.MID], t.params)
    }

    /**
     * The owner's head unit (Mali-G57, «Тест графіки» 2026-12-27): a frame is drawn on a display frame, 30 a
     * second at best, and its fence comes one more display frame later at the soonest. [cost]: the GPU's ms at a level.
     */
    private fun headUnit(t: GfxTuner, from: Long, seconds: Int, levels: MutableList<Int> = ArrayList(), cost: (Int) -> Float): Long {
        var now = from
        val end = from + seconds * 1000L
        while (now < end) {
            val gap = maxOf(2, Math.ceil(cost(t.level) / 16.67).toInt()) * 16.67f
            now += gap.toLong()
            t.pace(now, gap > 33.4f * 1.25f)
            if (t.frame(now, gap + 16.67f)) t.update(auto)
            levels += t.level
        }
        return now
    }

    @Test fun aSteady30WithALongPipelineGivesNothingAway() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        headUnit(t, 0, 600) { 25f }              // 50 ms a frame by the fence, 30 fps
        assertEquals(mid, t.level)
        assertEquals(presets[Preset.MID], t.params)
        assertEquals("remembered", mid, t.found!!.level)
    }

    @Test fun aHeavySceneStopsWhereTheFramesComeInTimeAndIsRemembered() {
        var kept: Learned.At? = null
        val t = GfxTuner(presets, scenes) { kept }.apply { update(auto) }
        val fits = mid + 4
        val cost = { level: Int -> if (level >= fits) 32f else 60f }
        var now = headUnit(t, 0, 20, cost = cost)
        assertEquals("not a notch further", fits, t.level)
        val later = ArrayList<Int>()
        now = headUnit(t, now, 600, later, cost)
        assertEquals(fits, t.level)
        assertTrue(t.pinned)
        assertEquals("the tries are one notch", fits - 1, later.min())
        assertTrue("and rare: ${later.count { it < fits } }", later.count { it < fits } < later.size / 50)
        kept = t.found
        assertEquals(fits, kept!!.level)
        val next = GfxTuner(presets, scenes) { kept }.apply { update(auto) }
        assertEquals("at once the next time", fits, next.level)
        // a light scene later: back up, never past «Середня» on the pace alone (soft shadows cost it half its frames)
        val up = ArrayList<Int>()
        headUnit(next, now, 900, up) { 20f }
        assertEquals(mid, next.level)
        assertEquals(mid, up.min())
    }

    @Test fun aPinnedLevelStillGivesWayToANewLoad() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        val fits = mid + 2
        var now = headUnit(t, 0, 300) { if (it >= fits) 32f else 60f }
        assertTrue(t.pinned)
        assertEquals(fits, t.level)
        // navigation beside: three notches more to fit
        val loaded = { level: Int -> if (level >= fits + 3) 32f else 60f }
        now = headUnit(t, now, 15, cost = loaded)
        assertEquals(fits + 3, t.level)
        val held = ArrayList<Int>()
        now = headUnit(t, now, 1800, held, loaded)
        assertTrue("rare tries: ${held.count { it < fits + 3 }}", held.count { it < fits + 3 } < held.size / 50)
        assertEquals("what is remembered is the pin", fits, t.found!!.level)
        val back = ArrayList<Int>()
        headUnit(t, now, 3600, back) { if (it >= fits) 32f else 60f }
        assertEquals("the load gone", fits, t.level)
        assertEquals("never past the pin", fits, back.min())
    }

    /** A still scene woken once a second for three frames: the first is not told, the others come in time. */
    @Test fun aFewFramesNowAndThenMoveNothing() {
        val low = Learned.At(mid + 4, GfxTuner(presets, scenes).apply { update(auto) }.maxLevel, false)
        val t = GfxTuner(presets, scenes) { low }.apply { update(auto) }
        assertEquals(mid + 4, t.level)
        for (s in 1..600) {
            val at = s * 1000L
            for (n in 1..2) t.pace(at + n * 33, false)
            if (t.frame(at + 83, 50f)) t.update(auto)
            assertEquals("after $s s", mid + 4, t.level)
        }
    }

    /** Navigation has the CPU: the frames come late, though the GPU is quick with each. */
    @Test fun lateFramesOfABusyCpuAreNoReasonToTryBetter() {
        for (start in listOf(mid, mid + 4)) {
            val of = GfxTuner(presets, scenes).apply { update(auto) }.maxLevel
            val t = GfxTuner(presets, scenes) { Learned.At(start, of, false) }.apply { update(auto) }
            var now = 0L
            repeat(6000) {                         // ten minutes at 10 fps, 8 ms on the GPU
                now += 100
                t.pace(now, true)
                if (t.frame(now, 8f)) t.update(auto)
                assertEquals("at $now ms", start, t.level)
            }
            // the CPU free again: the way up is open
            repeat(4000) { now += 33; t.pace(now, false); if (t.frame(now, 8f)) t.update(auto) }
            assertTrue("level ${t.level}", t.level < start)
        }
    }

    /** The debug load switched on in a view that kept its pace: no pace is told under it, so the old one must go. */
    @Test fun aLoadPutOnMidwayIsSeen() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        val now = headUnit(t, 0, 10) { 25f }
        assertEquals(mid, t.level)
        t.clearPace()
        drive(t, now, 6, 26f, 25)
        assertTrue("level ${t.level}", t.level > mid)
    }

    /** What the owner asked of Auto: a quick unit gets «Висока» by itself, and has it at once the next time. */
    @Test fun aQuickUnitClimbsAndRemembers() {
        var kept: Learned.At? = null
        val t = GfxTuner(presets, scenes) { kept }.apply { update(auto) }
        drive(t, 0, 60 * (mid + 2), 6f, 0)
        assertEquals(0, t.level)
        assertEquals(Preset.HIGH, t.preset)
        assertEquals(60, t.params.fps)
        kept = t.found
        assertEquals(0, kept!!.level)
        val next = GfxTuner(presets, scenes) { kept }.apply { update(auto) }
        assertEquals(0, next.level)
        assertNull("nothing new found yet", next.found)
        // pinned keys make another way down: the number means nothing there
        val pinned = GfxTuner(presets, scenes) { kept }.apply { update(auto.copy(config = GfxConfig(over = GfxOver(ao = Ao.OFF)))) }
        assertTrue(pinned.level > 0)
    }

    @Test fun severeHeatIsLowAndTheLevelComesBack() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        t.update(auto.copy(thermal = Thermal.SEVERE))
        assertEquals(Preset.LOW, t.preset)
        assertEquals(0, t.maxLevel)
        assertEquals("the mesh stays: no rebuild on a hot unit", presets[Preset.MID].detail, t.params.detail)
        t.update(auto)
        assertEquals(mid, t.level)
    }

    @Test fun theSmallWindowHasItsOwnLevel() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        drive(t, 0, 6, 20f, 30)
        val full = t.level
        assertTrue(full > mid)
        t.update(auto.copy(surface = Surface.SMALL))
        assertEquals(0, t.level)
        t.update(auto)
        assertEquals("the big one kept its own", full, t.level)
    }

    @Test fun twoFpsStepsDownAndComesBack() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        var now = 0L
        // a slow unit: 2 fps drawn, every other frame GPU-timed (one 500 ms frame a second)
        fun slow(seconds: Int) = repeat(seconds) { now += 1000; if (t.frame(now, 500f)) t.update(auto) }
        slow(4)
        assertNull("never a p90 at this rate", t.p90())
        assertEquals("the first notch within 4 s", mid + 1, t.level)
        slow(6)
        val down = t.level
        assertTrue("keeps stepping (level $down)", down >= mid + 3)
        // the frame rate recovers: 20 ms frames at the cap; the p90 is quick ~0.7 s in, one notch back 20 s later
        now = drive(t, now, 19, 20f, 0)
        assertEquals("not before 20 s", down, t.level)
        drive(t, now, 3, 20f, 0)
        assertEquals(down - 1, t.level)
    }

    @Test fun byHandTheGovernorDoesNothing() {
        val hand = auto.copy(config = GfxConfig(preset = Preset.HIGH))
        val t = GfxTuner(presets, scenes).apply { update(hand) }
        drive(t, 0, 10, 8f, 40, hand)
        assertEquals(0, t.level)
        assertEquals(60, t.params.fps)
    }

    @Test fun aNewConfigIsANewSession() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        drive(t, 0, 6, 20f, 30)
        assertTrue(t.level > mid)
        t.update(auto.copy(config = GfxConfig(scene = "studio", small = ua.megaopen.carview.gfx.Small.SAME)))
        assertEquals(mid, t.level)
    }

    @Test fun smallSurfaceTakesTheEcoCaps() {
        val t = GfxTuner(presets, scenes).apply { update(auto.copy(config = GfxConfig(preset = Preset.HIGH), surface = Surface.SMALL)) }
        assertEquals(30, t.params.fps)
        assertEquals(ua.megaopen.carview.gfx.Ibl.LOW, t.params.ibl)
    }

    @Test fun onlyTheFocusedKeepsItsBudget() {
        assertEquals(Surface.FULL, GfxTuner.surfaceOf(Surface.FULL, othersLive = false, focused = false))
        assertEquals(Surface.FULL, GfxTuner.surfaceOf(Surface.FULL, othersLive = true, focused = true))
        assertEquals(Surface.SMALL, GfxTuner.surfaceOf(Surface.FULL, othersLive = true, focused = false))
        assertEquals(Surface.TILE, GfxTuner.surfaceOf(Surface.TILE, othersLive = true, focused = false))
    }

    @Test fun theFirstLiveSampleAndThenOnePerMinutePerView() {
        assertTrue(GfxTuner.logDue(5_000L, null))
        assertTrue(!GfxTuner.logDue(64_999L, 5_000L))
        assertTrue(GfxTuner.logDue(64_999L, null))
        assertTrue(GfxTuner.logDue(65_000L, 5_000L))
    }

    @Test fun theLogLineStartsAsAgreed() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        val l = GfxTuner.logLine("main", t, 29, Surface.FULL, ua.megaopen.carview.gfx.Thermal.NONE, Preset.MID, 0, ua.megaopen.carview.gfx.Backend.GLES)
        assertTrue(l, Regex("^gfx level=5/\\d+ fps=29/30 p90=- scale=1\\.00 thermal=none ").containsMatchIn(l))
        assertTrue(l, l.contains(" backend=gles frameSource=gpu late=0/0"))
    }

    @Test fun quantiles() {
        assertNull(GfxTest.pct(emptyList(), 0.5f))
        val v = (1..10).map { it.toFloat() }
        assertEquals(5f, GfxTest.pct(v, 0.5f))
        assertEquals(9f, GfxTest.pct(v, 0.9f))
        assertEquals(1f, GfxTest.pct(v, 0.1f))
    }
}
