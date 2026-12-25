package ua.megaopen.companion.car.gfx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Presets
import ua.megaopen.carview.gfx.Scenes
import ua.megaopen.carview.gfx.Surface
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

    @Test fun loadStepsDownAndBackUp() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        assertEquals(0, t.level)
        var now = drive(t, 0, 10, 20f, 0)
        assertEquals("no load: stays", 0, t.level)
        now = drive(t, now, 5, 20f, 25)
        val down = t.level
        assertTrue("25 ms load steps down (level $down)", down >= 2)
        assertTrue(t.params.scale < 1f || t.params.ao != presets[Preset.MID].ao)
        // load off: the window still holds loaded frames for its 2 s (one more notch may go), then one notch up per 20 s
        now = drive(t, now, 3, 20f, 0)
        val peak = t.level
        assertTrue(peak >= down)
        now = drive(t, now, 20, 20f, 0)
        assertEquals("first notch back within 23 s of the load going (2 s window + 20 s hold)", peak - 1, t.level)
        drive(t, now, 20 * peak, 20f, 0)
        assertEquals("all the way back", 0, t.level)
        assertEquals(presets[Preset.MID].scale, t.params.scale, 0f)
    }

    @Test fun twoFpsStepsDownAndComesBack() {
        val t = GfxTuner(presets, scenes).apply { update(auto) }
        var now = 0L
        // a slow unit: 2 fps drawn, every other frame GPU-timed (one 500 ms frame a second)
        fun slow(seconds: Int) = repeat(seconds) { now += 1000; if (t.frame(now, 500f)) t.update(auto) }
        slow(4)
        assertNull("never a p90 at this rate", t.p90())
        assertEquals("the first notch within 4 s", 1, t.level)
        slow(6)
        val down = t.level
        assertTrue("keeps stepping (level $down)", down >= 3)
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
        assertTrue(t.level > 0)
        t.update(auto.copy(config = GfxConfig(scene = "studio", small = ua.megaopen.carview.gfx.Small.SAME)))
        assertEquals(0, t.level)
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
        assertTrue(l, Regex("^gfx level=0/\\d+ fps=29/30 p90=- scale=1\\.00 thermal=none ").containsMatchIn(l))
        assertTrue(l, l.contains(" backend=gles frameSource=gpu"))
    }

    @Test fun quantiles() {
        assertNull(GfxTest.pct(emptyList(), 0.5f))
        val v = (1..10).map { it.toFloat() }
        assertEquals(5f, GfxTest.pct(v, 0.5f))
        assertEquals(9f, GfxTest.pct(v, 0.9f))
        assertEquals(1f, GfxTest.pct(v, 0.1f))
    }
}
