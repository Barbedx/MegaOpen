package ua.megaopen.companion.car.gfx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.Effect
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Thermal

class EffectRunsTest {
    @Test fun onePairPerEffectFromTheSameBaseInItsScene() {
        val params = GfxParams(fps = 60, scale = 0.75f, ev = -0.5f, backend = Backend.VULKAN, shadowRes = 2048)
        val ids = ua.megaopen.carview.gfx.Scenes.parse(java.io.File("../carview/src/main/assets/carview/scenes.json").readText()).ids
        val pairs = effectRuns(params)
        assertEquals(Effect.entries, pairs.map { it.effect })
        for ((effect, off, on, shot) in pairs) {
            val base = params.copy(fps = 30, scale = 2f, shadowSoft = 1f, scene = shot.scene)
            assertTrue(shot.scene, shot.scene in ids)
            assertFalse(effect.id, off == on)
            for (c in listOf(off, on)) {
                assertEquals(Preset.MID, c.preset)
                assertEquals(shot.scene, c.scene)
                assertEquals(params.backend, c.backend)
                val actual = c.over.on(GfxParams(scene = c.scene, backend = c.backend))
                assertEquals(if (c == off) effect.without(base) else effect.with(base), actual)
            }
        }
    }

    @Test fun countsEachPixelOnceAndOnlyAboveEight() {
        val a = IntArray(7)
        val b = intArrayOf(0, 0x08080808, 9, 9 shl 8, 9 shl 16, 9 shl 24, -1)
        assertEquals(5.0 / 7, changedShare(a, b), 0.0)
        assertEquals(5.0 / 7, changedShare(b, a), 0.0)
        assertEquals(0.0, changedShare(a, a), 0.0)
        assertEquals(0.0, changedShare(intArrayOf(), intArrayOf()), 0.0)
    }

    @Test fun reportUsesOnMinusOffAndTheHotterOfTheTwo() {
        val off = GfxTest.Run(Preset.MID, "night", listOf(30, 29), listOf(22f, 16f, 16f),
            Thermal.NONE, Thermal.MODERATE, "ao_off.png")
        val on = off.copy(fpsSeconds = listOf(25), frameMs = listOf(26f, 20f, 20f),
            thermalMax = Thermal.LIGHT, picture = "ao_on.png")
        val row = effectRow(Effect.AO, off, on, 0.125)
        assertEquals(12, row.length())
        assertEquals("ao", row.getString("effect"))
        assertEquals(18.0, row.getDouble("offMsMean"), 0.0)
        assertEquals(22.0, row.getDouble("onMsMean"), 0.0)
        assertEquals(4.0, row.getDouble("deltaMs"), 0.0)
        assertEquals(16.0, row.getDouble("offMsP50"), 0.0)
        assertEquals(20.0, row.getDouble("onMsP50"), 0.0)
        assertEquals(29.5, row.getDouble("offFps"), 0.0)
        assertEquals(25.0, row.getDouble("onFps"), 0.0)
        assertEquals(0.125, row.getDouble("changedShare"), 0.0)
        assertEquals("ao_off.png", row.getString("offPicture"))
        assertEquals("ao_on.png", row.getString("onPicture"))
        assertEquals("moderate", row.getString("thermalMax"))
    }

    @Test fun missingSamplesAndPicturesStayNull() {
        val run = GfxTest.Run(Preset.MID, "night", emptyList(), emptyList(), Thermal.NONE, Thermal.NONE, null)
        val row = effectRow(Effect.AO, run, run, null)
        assertEquals(12, row.length())
        for (key in listOf("offMsMean", "deltaMs", "onMsP50", "onFps", "changedShare", "offPicture", "onPicture"))
            assertTrue(key, row.isNull(key))
    }

    @Test fun onlyARunTheAppDiedInIsSentAgain() {
        val rows = """"runs":[{"preset":"low","scene":"studio","fpsP50":30}]"""
        val r = GfxTest.killed("""{"at":"s","state":"running",$rows}""")!!
        assertEquals("killed", r.getString("state"))
        assertEquals(1, r.getJSONArray("runs").length())
        // sent once: what recover wrote back is no longer running
        for (t in listOf(r.toString(), """{"state":"done",$rows}""", """{"state":"stopped",$rows}""", "{$rows}", "", "{\"at\":"))
            assertEquals(t, null, GfxTest.killed(t))
    }

    @Test
    fun aFullStorageAtTheStartDoesNotEndTheApp() {
        val f = java.io.File.createTempFile("gfx-report", ".json").apply { writeText("""{"at":"s","state":"running"}""") }
        try {
            val notes = ArrayList<String>(); val sent = ArrayList<Pair<String, String>>()
            GfxTest.recover(f, { throw java.io.IOException("No space left on device") }, { notes += it }) { at, text -> sent += at to text }
            assertEquals("s", sent.single().first)   // sent all the same
            assertEquals("killed", org.json.JSONObject(sent.single().second).getString("state"))
            assertTrue(notes.first(), "No space left" in notes.first())
            // with room again: marked, so the next start sends nothing
            GfxTest.recover(f, f::writeText, {}) { _, _ -> }
            GfxTest.recover(f, f::writeText, {}) { at, _ -> org.junit.Assert.fail("sent $at twice") }
        } finally { f.delete() }
    }
}
