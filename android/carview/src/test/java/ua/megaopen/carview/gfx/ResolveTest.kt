package ua.megaopen.carview.gfx

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** gfx-vectors.json through [Resolve] over the real gfx.json and scenes.json (the PC viewer runs the same file). */
class ResolveTest {
    private val dir = File("src/main/assets/carview")
    private val presets = Presets.parse(dir.resolve("gfx.json").readText())
    private val scenes = Scenes.parse(dir.resolve("scenes.json").readText())
    private val cases = JSONObject(dir.resolve("gfx-vectors.json").readText()).getJSONArray("cases")

    @Test fun everyVector() {
        assertTrue(cases.length() >= 20)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val config = GfxConfig.fromJson(c.getJSONObject("config"))
            val cls = idOf<GpuClass>(c.optString("cls", "unknown")) ?: error("$name: cls")
            val surface = idOf<Surface>(c.optString("surface", "full")) ?: error("$name: surface")
            val thermal = idOf<Thermal>(c.optString("thermal", "none")) ?: error("$name: thermal")
            val level = c.optInt("level", 0)
            val night = c.optBoolean("night", false)
            val got = Resolve.resolve(presets, scenes, config, cls, surface, level, night, thermal)
            val want = c.getJSONObject("expect")
            val g = got.toJson()
            for (k in want.keys()) {
                val w = want.get(k)
                if (w is Number) assertEquals("$name: $k", w.toDouble(), g.getDouble(k), 1e-4)
                else assertEquals("$name: $k", w, g.get(k))
            }
            // the vector names every key: nothing of GfxParams goes unchecked
            assertEquals("$name: keys", g.keySet(), want.keySet())
            if (c.has("maxLevel"))
                assertEquals("$name: maxLevel", c.getInt("maxLevel"), Resolve.maxLevel(presets, scenes, config, cls, surface, night, thermal))
        }
    }

    @Test fun midIsTheDefaultParams() {
        // the view's default (FilamentCarView.gfx) is what Auto gives on an unknown GPU: today's MID
        assertEquals(GfxParams(), Resolve.resolve(presets, scenes, GfxConfig(), GpuClass.UNKNOWN))
        assertEquals(GfxParams(), presets[Preset.MID].copy(tone = Tone.ACES, scene = "studio"))
    }

    @Test fun autoNeverReachesUltra() {
        for (cls in GpuClass.entries) for (t in Thermal.entries)
            assertTrue(Resolve.preset(presets, GfxConfig(), cls, t) != Preset.ULTRA)
    }

    @Test fun everyLevelIsInRangeAndOnlyLowers() {
        for (cls in GpuClass.entries) for (s in Surface.entries) {
            val max = Resolve.maxLevel(presets, scenes, GfxConfig(), cls, s)
            var prev = Resolve.resolve(presets, scenes, GfxConfig(), cls, s, 0)
            for (l in 1..max + 2) {
                val p = Resolve.resolve(presets, scenes, GfxConfig(), cls, s, l)
                assertEquals(p, p.clamped())
                assertTrue("$cls $s $l", p.fps <= prev.fps && p.scale <= prev.scale && p.ao <= prev.ao && p.shadows <= prev.shadows &&
                    p.reflect <= prev.reflect && p.bloom <= prev.bloom)
                if (l > max) assertEquals("$cls $s past the bottom", prev, p)
                prev = p
            }
        }
    }

    @Test fun theSceneTableIsComplete() {
        // G0 ships the studio; every scene names a cube that exists
        assertTrue(scenes.has("studio"))
        for (s in scenes.list) s.ibl.ktx?.let { assertTrue(it, File("src/main/assets/$it").isFile) }
        assertEquals(Tone.ACES, scenes["studio"].tone)
        assertEquals(1.25f, scenes["studio"].exposure, 0f)
        assertEquals("studio", scenes["nope"].id)
    }
}
