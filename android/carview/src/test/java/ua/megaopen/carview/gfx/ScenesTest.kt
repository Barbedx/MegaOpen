package ua.megaopen.carview.gfx

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.SceneRig
import java.io.File

/** scenes.json (§2.3): the scenes, every file they name, every field in its range. */
class ScenesTest {
    private val assets = File("src/main/assets")
    private val scenes = Scenes.parse(assets.resolve(Scenes.FILE).readText())

    @Test fun theScenesAndAuto() {
        assertEquals(listOf("studio", "day", "dusk", "night", "rain", "quay", "garage", "tunnel", "synth", "winter"), scenes.ids)
        // «Як надворі» picks these two (Resolve.scene)
        val cfg = GfxConfig(scene = GfxConfig.AUTO_SCENE)
        assertEquals("night", Resolve.scene(scenes, cfg, night = true))
        assertEquals("day", Resolve.scene(scenes, cfg, night = false))
    }

    @Test fun moreExposureIsLighter() {
        for (s in scenes.list) {
            val steps = listOf(-2f, -1f, -0.5f, 0f, 0.5f, 1f, 2f).map { brightness(s, it) }
            assertEquals(s.id, steps.sorted(), steps)
            assertEquals(s.id, s.exposure, steps[3], 0f)
            assertEquals(s.id, 2 * s.exposure, steps[5], 1e-5f)
        }
        // a day is the lightest of them
        assertEquals("day", scenes.list.maxByOrNull { it.exposure }!!.id)
    }

    @Test fun theGradientsSecondColour() {
        // studio: dark at the top, the horizon as light as its tall backdrop
        val studio = scenes["studio"].background
        assertEquals("gradient", studio.mode)
        assertTrue(studio.horizon.contentEquals(floatArrayOf(0.05f, 0.052f, 0.056f)))
        assertTrue(studio.color.contentEquals(floatArrayOf(0.006f, 0.0062f, 0.0068f)))
        // optional: without it the horizon is `tall`; given, it stands apart from `tall`
        val doc = JSONObject(assets.resolve(Scenes.FILE).readText())
        val bg = doc.getJSONArray("scenes").getJSONObject(0).getJSONObject("background")
        bg.remove("horizon")
        assertTrue(Scenes.parse(doc.toString()).list[0].background.horizon.contentEquals(floatArrayOf(0.05f, 0.052f, 0.056f)))
        bg.put("horizon", org.json.JSONArray(listOf(0.2, 0.1, 0.0)))
        val b = Scenes.parse(doc.toString()).list[0].background
        assertTrue(b.horizon.contentEquals(floatArrayOf(0.2f, 0.1f, 0f)))
        assertTrue(b.tall.contentEquals(floatArrayOf(0.05f, 0.052f, 0.056f)))
    }

    @Test fun everyEnvironmentIsThereAsA2kPanorama() {
        for (s in scenes.list) {
            val path = s.ibl.hdr ?: s.ibl.ktx
            assertTrue("${s.id}: no environment", path != null)
            val f = assets.resolve(path!!)
            assertTrue("${s.id}: $path missing", f.isFile)
            if (s.ibl.hdr != null) {
                val (w, h) = webpSize(f.readBytes())
                assertEquals("${s.id}: $path width", 2048, w)
                assertEquals("${s.id}: $path height", 1024, h)
            }
        }
    }

    @Test fun noEnvironmentFileUnused() {
        val named = scenes.list.mapNotNull { it.ibl.hdr ?: it.ibl.ktx }.map { it.substringAfterLast('/') }.toSet()
        val files = assets.resolve("carview/ibl").listFiles()!!.map { it.name }.toSet()
        assertEquals(named, files)
        // the APK budget (§7: +12 MB at most)
        val bytes = assets.resolve("carview/ibl").listFiles()!!.sumOf { it.length() }
        assertTrue("environments: $bytes bytes", bytes < 6_000_000)
        assertTrue("studio_ibl.ktx is back", !assets.resolve("carview/studio_ibl.ktx").exists())
    }

    @Test fun fieldsInRange() {
        for (s in scenes.list) {
            val id = s.id
            assertTrue("$id: ibl intensity", s.ibl.intensity in 0.01f..10f)
            assertTrue("$id: ibl rotation", s.ibl.rotation in -360f..360f)
            for ((name, l) in listOfNotNull("sun" to s.sun, s.fill?.let { "fill" to it })) {
                assertEquals("$id: $name dir", 3, l.dir.size)
                assertTrue("$id: $name dir zero", l.dir.any { it != 0f })
                assertEquals("$id: $name color", 3, l.color.size)
                assertTrue("$id: $name color", l.color.all { it in 0f..1f })
                assertTrue("$id: $name intensity", l.intensity in 0f..10f)
            }
            assertTrue("$id: the fill casts no shadow", s.fill?.shadow != true)
            assertTrue("$id: background mode ${s.background.mode}", s.background.mode in SceneRig.BACKDROPS)
            for (c in listOf(s.background.color, s.background.tall, s.background.horizon)) {
                assertEquals("$id: background colour", 3, c.size)
                assertTrue("$id: background colour", c.all { it in 0f..1f })
            }
            assertTrue("$id: blur", s.background.blur in 0f..1f)
            assertTrue("$id: a sky needs a panorama", s.background.mode != "sky" || s.ibl.hdr != null)
            assertTrue("$id: floor ${s.floor.kind}", s.floor.kind in Floors.KINDS)
            s.floor.roughness?.let { assertTrue("$id: floor roughness", it in 0f..1f) }
            with(s.fog) {
                assertTrue("$id: fog distance", distance in 0f..200f)
                assertTrue("$id: fog density", density in 0f..1f)
                assertTrue("$id: fog falloff", heightFalloff in 0f..10f)
                assertTrue("$id: fog opacity", maxOpacity in 0f..1f)
            }
            for (n in s.neon) {
                assertEquals("$id: neon at", 3, n.at.size)
                assertTrue("$id: neon above the floor", n.at[1] > 0f)
                assertTrue("$id: neon color", n.color.size == 3 && n.color.all { it in 0f..1f })
                assertTrue("$id: neon", n.candela in 0f..200f && n.reach in 1f..60f)
            }
            s.street?.let {
                assertTrue("$id: street", it.spacing in 10f..64f && it.height in 3f..12f && it.side in 3f..15f && it.candela in 0f..200f)
                assertTrue("$id: street color", it.color.size == 3 && it.color.all { c -> c in 0f..1f })
            }
            assertTrue("$id: lampGain", s.lampGain in 0f..1f)
            assertTrue("$id: rim", s.rim.size == 3 && s.rim.all { it in 0f..1f })
            assertTrue("$id: rain", s.rain in 0f..1f)
            assertTrue("$id: snow", s.snow in 0f..1f)
            assertTrue("$id: a world that stands has a biome", s.world?.always != true || s.world?.biome != null)
            assertTrue("$id: exposure", s.exposure in 0.25f..4f)
            assertTrue("$id: bloomBias", s.bloomBias in -0.2f..0.2f)
        }
        // the raw file: no key a typo hid (Scenes.kt takes defaults for missing ones)
        val a = JSONObject(assets.resolve(Scenes.FILE).readText()).getJSONArray("scenes")
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            assertEquals(o.getString("id"), setOf("id", "ibl", "sun", "fill", "background", "floor", "fog", "tone", "exposure", "bloomBias"),
                o.keySet() + "fill" - setOf("neon", "rain", "street", "lampGain", "rim", "caustics", "world", "snow"))
            assertTrue(o.getString("id"), idOf<Tone>(o.getString("tone")) != null)
        }
    }

    /** A WebP's canvas size (VP8X, which the alpha needs). */
    private fun webpSize(b: ByteArray): Pair<Int, Int> {
        assertEquals("RIFF", String(b, 0, 4)); assertEquals("WEBP", String(b, 8, 4)); assertEquals("VP8X", String(b, 12, 4))
        fun u24(at: Int) = (b[at].toInt() and 255) or ((b[at + 1].toInt() and 255) shl 8) or ((b[at + 2].toInt() and 255) shl 16)
        return (u24(24) + 1) to (u24(27) + 1)
    }
}
