package ua.megaopen.carview.gfx

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GfxConfigTest {
    @Test fun theDefaultIsAutoInTheStudio() {
        val c = GfxConfig()
        assertEquals(Preset.AUTO, c.preset)
        assertEquals("studio", c.scene)
        assertEquals(Backend.GLES, c.backend)
        assertEquals(Small.ECO, c.small)
        assertFalse(c.custom)
    }

    @Test fun pickingAPresetDropsThePinnedValues() {
        val c = GfxConfig(Preset.MID, "dusk", Backend.VULKAN, GfxOver(aa = Aa.TAA, ev = 0.3f), Small.SAME)
        assertTrue(c.custom)
        val h = c.withPreset(Preset.HIGH)
        assertEquals(Preset.HIGH, h.preset)
        assertFalse(h.custom)
        // the scene, the engine and the small windows are not the preset's
        assertEquals("dusk", h.scene)
        assertEquals(Backend.VULKAN, h.backend)
        assertEquals(Small.SAME, h.small)
    }

    @Test fun roundTrip() {
        val c = GfxConfig(Preset.HIGH, "night", Backend.VULKAN,
            GfxOver(scale = 1.5f, fps = 60, aa = Aa.TAA, shadows = Shadows.SOFT, shadowRes = 4096, shadowSoft = 0.3f, ao = Ao.HIGH,
                bloom = 0.2f, tone = Tone.AGX, ev = -0.5f, reflect = Reflect.SSR, ibl = Ibl.LOW, noise = Noise.HIGH, normal = Switch.ON,
                rough = Switch.OFF, sss = Switch.ON, caustics = Switch.ON, rim = Switch.OFF, fog = Fog.OFF), Small.SAME)
        assertEquals(c, GfxConfig.decode(c.encode()))
        assertTrue(c.custom)
        val bare = GfxConfig(Preset.LOW)
        assertEquals(bare, GfxConfig.decode(bare.encode()))
    }

    @Test fun theStoredLineIsTheDocsShape() {
        val o = JSONObject(GfxConfig(over = GfxOver(aa = Aa.TAA, ev = 0.3f)).encode())
        assertEquals(2, o.getInt("v"))
        assertEquals("auto", o.getString("preset"))
        assertEquals("studio", o.getString("scene"))
        assertEquals("eco", o.getString("small"))
        assertEquals(setOf("aa", "ev"), o.getJSONObject("over").keySet())
        assertEquals("taa", o.getJSONObject("over").getString("aa"))
    }

    /** v1's exposure went the wrong way: the number is turned, the picture is not. */
    @Test fun anOldExposureKeepsItsPicture() {
        val c = GfxConfig.decode("""{"v":1,"preset":"mid","scene":"day","over":{"aa":"taa","ev":-0.5}}""")
        assertEquals(GfxConfig(Preset.MID, "day", over = GfxOver(aa = Aa.TAA, ev = 0.5f)), c)
        // once only: what is written back is read as it is
        assertEquals(c, GfxConfig.decode(c.encode()))
        assertEquals(GfxOver(ev = 0f), GfxConfig.decode("""{"v":1,"over":{"ev":0}}""").over)
        assertEquals(GfxOver(aa = Aa.TAA), GfxConfig.decode("""{"v":1,"over":{"aa":"taa"}}""").over)
    }

    @Test fun unknownKeysAndValuesAreDropped() {
        val c = GfxConfig.decode("""{"v":9,"preset":"high","future":true,"scene":"dusk","small":"tiny","backend":"metal",
            "over":{"aa":"dlss","ev":0.5,"warp":3,"fps":"sixty","bloom":null,"scale":1.25}}""")
        assertEquals(GfxConfig(Preset.HIGH, "dusk", Backend.GLES, GfxOver(ev = 0.5f, scale = 1.25f), Small.ECO), c)
    }

    @Test fun brokenOrMissingIsTheDefault() {
        assertEquals(GfxConfig(), GfxConfig.decode(null))
        assertEquals(GfxConfig(), GfxConfig.decode(""))
        assertEquals(GfxConfig(), GfxConfig.decode("{not json"))
        assertEquals(GfxConfig(), GfxConfig.decode("[]"))
        // the old setting's value is no config: Auto (car_quality is not migrated)
        assertEquals(GfxConfig(), GfxConfig.decode("MID"))
    }

    @Test fun aSceneIdIsKeptOnlyIfItLooksLikeOne() {
        assertEquals("garage", GfxConfig.decode("""{"scene":"garage"}""").scene)
        assertEquals("auto", GfxConfig.decode("""{"scene":"auto"}""").scene)
        assertEquals("studio", GfxConfig.decode("""{"scene":"../../etc"}""").scene)
        assertEquals("studio", GfxConfig.decode("""{"scene":""}""").scene)
    }

    @Test fun overPutsOnlyItsKeys() {
        val p = GfxParams()
        assertEquals(p, GfxOver().on(p))
        assertEquals(p.copy(ao = Ao.OFF), GfxOver(ao = Ao.OFF).on(p))
        assertTrue(GfxOver().isEmpty())
        assertFalse(GfxOver(ev = 0f).isEmpty())   // pinned at 0 is still pinned
    }

    @Test fun idsAreUniqueAndLowercase() {
        for (ids in listOf(Preset.entries, Aa.entries, Shadows.entries, Ao.entries, Tone.entries, Reflect.entries, Ibl.entries,
            Noise.entries, Switch.entries, Fog.entries, Effect.entries,
            Backend.entries, Surface.entries, Small.entries, Thermal.entries).map { l -> l.map { (it as Id).id } }) {
            assertEquals(ids.size, ids.toSet().size)
            for (id in ids) assertEquals(id.lowercase(), id)
        }
    }

    @Test fun paramsJsonRoundTrip() {
        val p = GfxParams(scale = 0.75f, fps = 60, backend = Backend.VULKAN, aa = Aa.MSAA2, shadows = Shadows.BLOB, shadowRes = 2048,
            shadowSoft = 0.1f, ao = Ao.HIGH, bloom = 0f, tone = Tone.NEUTRAL, ev = 1.5f, reflect = Reflect.OFF, ibl = Ibl.LOW,
            noise = Noise.HIGH, normal = Switch.ON, rough = Switch.ON, sss = Switch.ON, caustics = Switch.ON, rim = Switch.ON, fog = Fog.OFF, scene = "garage")
        assertEquals(p, GfxParams.fromJson(p.toJson()))
    }
}
