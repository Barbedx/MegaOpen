package ua.megaopen.companion.ui.gfx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.Ao
import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.Effect
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Presets
import ua.megaopen.carview.gfx.Reflect
import ua.megaopen.carview.gfx.Resolve
import ua.megaopen.carview.gfx.Scenes
import ua.megaopen.carview.gfx.Shadows
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.carview.gfx.Thermal
import ua.megaopen.carview.gfx.Tone
import java.io.ByteArrayInputStream
import java.io.File

/** «Склад пресета» is built from the params a frame draws with (docs/design/companion-graphics.md §5). */
class DescribeTest {
    private val dir = File("../carview/src/main/assets/carview")
    private val presets = Presets.parse(dir.resolve("gfx.json").readText())
    private val scenes = Scenes.parse(dir.resolve("scenes.json").readText())

    private fun params(c: GfxConfig, cls: GpuClass = GpuClass.UNKNOWN, surface: Surface = Surface.FULL, thermal: Thermal = Thermal.NONE) =
        Resolve.resolve(presets, scenes, c, cls, surface, null, false, thermal)

    @Test fun highIsTheReferenceLine() {
        val d = describe(params(GfxConfig(preset = Preset.HIGH)), ModelInfo(148_000))
        assertEquals(listOf(
            Desc.Engine(Backend.GLES),
            Desc.Scale(100, false),
            Desc.Fps(60),
            Desc.Smooth(Aa.ADAPTIVE),
            Desc.Shade(Shadows.SOFT, 2048),
            Desc.Occlusion(Ao.HIGH),
            Desc.Bloom(12),
            Desc.Tonemap(Tone.ACES, 0f),
            Desc.Light("studio", 512),
            Desc.Mirror(Reflect.PLANAR),
            Desc.Extra(Effect.NOISE), Desc.Extra(Effect.NORMAL), Desc.Extra(Effect.ROUGH),
            Desc.Extra(Effect.SSS), Desc.Extra(Effect.CAUSTICS), Desc.Extra(Effect.RIM), Desc.Extra(Effect.LAMPS), Desc.Extra(Effect.WORLD),
            Desc.Triangles(148_000),
            Desc.Sleeps,
        ), d)
    }

    @Test fun lowSaysTheUpscalerAndLeavesOutWhatIsOff() {
        val d = describe(params(GfxConfig(preset = Preset.LOW)), null)
        assertTrue(Desc.Scale(75, true) in d)
        assertTrue(Desc.Fps(30) in d)
        assertTrue(Desc.Smooth(Aa.FXAA) in d)
        assertTrue(Desc.Shade(Shadows.BLOB, null) in d)
        assertTrue(Desc.Light("studio", 256) in d)
        assertFalse(d.any { it is Desc.Occlusion || it is Desc.Bloom || it is Desc.Mirror || it is Desc.Triangles })
        assertEquals(Desc.Sleeps, d.last())
    }

    @Test fun rainNeverSleeps() {
        val p = params(GfxConfig(preset = Preset.MID, scene = "rain"))
        assertFalse(Desc.Sleeps in describe(p, null, rains = scenes["rain"].alive))
    }

    @Test fun ultraHasTaaAndSsr() {
        val d = describe(params(GfxConfig(preset = Preset.ULTRA)), null)
        assertTrue(Desc.Scale(200, false) in d)
        assertTrue(Desc.Smooth(Aa.TAA) in d)
        assertTrue(Desc.Shade(Shadows.SOFT, 4096) in d)
        assertTrue(Desc.Mirror(Reflect.SSR) in d)
    }

    @Test fun autoDescribesThePresetItStandsOn() {
        val auto = describe(params(GfxConfig(preset = Preset.AUTO), GpuClass.B), null)
        val high = describe(params(GfxConfig(preset = Preset.HIGH), GpuClass.B), null)
        assertEquals(high, auto)
        assertEquals(Preset.HIGH, Resolve.preset(presets, scenes, GfxConfig(), GpuClass.B))
    }

    @Test fun pinnedKeysShowInTheLine() {
        val c = GfxConfig(preset = Preset.MID, backend = Backend.VULKAN, over = GfxOver(aa = Aa.TAA, ev = 0.5f, shadows = Shadows.OFF, ao = Ao.OFF))
        val d = describe(params(c), null)
        assertEquals(Desc.Engine(Backend.VULKAN), d.first())
        assertTrue(Desc.Smooth(Aa.TAA) in d)
        assertTrue(Desc.Tonemap(Tone.ACES, 0.5f) in d)
        assertTrue(Desc.Shade(Shadows.OFF, null) in d)
        assertFalse(d.any { it is Desc.Occlusion })
        assertEquals(4, pinnedCount(c.over))
        assertTrue(c.custom)
    }

    @Test fun smallEcoAndHeatChangeTheLine() {
        val small = describe(params(GfxConfig(preset = Preset.HIGH), surface = Surface.SMALL), null)
        assertTrue(Desc.Fps(30) in small)
        assertTrue(Desc.Light("studio", 256) in small)
        assertFalse(small.any { it is Desc.Occlusion })
        val hot = describe(params(GfxConfig(preset = Preset.ULTRA), thermal = Thermal.SEVERE), null)
        assertTrue(Desc.Scale(75, true) in hot)   // Low, even by hand
    }

    @Test fun pinnedCountOfNothingIsZero() = assertEquals(0, pinnedCount(GfxOver()))

    @Test fun signedExposure() {
        assertEquals("0", signed(0f))
        assertEquals("+0.5", signed(0.5f))
        assertEquals("−1", signed(-1f))
        assertEquals("+2", signed(2f))
        assertEquals("+0.3", signed(0.3f))
    }

    @Test fun thousands() {
        assertEquals("148 000", groupThousands(148_000))
        assertEquals("999", groupThousands(999))
        assertEquals("1 234 567", groupThousands(1_234_567))
    }

    @Test fun trianglesOfTheShippedModel() {
        val n = dir.resolve("megane.glb").inputStream().use { GlbTris.count(it) }
        assertNotNull(n)
        assertTrue("megane.glb: $n triangles", n!! in 1_000..5_000_000)
    }

    @Test fun trianglesOfAHandMadeGltf() {
        val g = org.json.JSONObject("""{"accessors":[{"count":30},{"count":12},{"count":9}],
            "meshes":[{"primitives":[{"indices":0,"attributes":{"POSITION":1}},{"mode":1,"indices":0}]},
                      {"primitives":[{"attributes":{"POSITION":2}}]}],
            "nodes":[{"mesh":0},{"mesh":0},{"mesh":1},{}]}""")
        assertEquals(10 + 10 + 3, GlbTris.countJson(g))
    }

    @Test fun notAGlb() {
        assertNull(GlbTris.count(ByteArrayInputStream(ByteArray(40))))
        assertNull(GlbTris.count(ByteArrayInputStream(ByteArray(3))))
    }
}
