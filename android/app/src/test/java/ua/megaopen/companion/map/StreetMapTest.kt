package ua.megaopen.companion.map

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.gps.GpsTrack
import java.io.File

class StreetMapTest {
    private val dir = File(System.getProperty("mo.packagedAssets")!!, "map")
    private val style = File(dir, "style.json").readText()
    private val palettes = File(dir, "palettes.json").readText()

    private fun fix(spd: Float?, brg: Float?) = GpsTrack.Fix(t = 5, lat = 52.0, lon = 21.0, acc = 4f, spd = spd, brg = brg, alt = null, gpsT = null)

    @Test fun bothPalettesFillEveryNameAndNothingAsksTheNetwork() {
        for (night in listOf(true, false)) {
            val s = MapStyle.fill(style, palettes, night, "/data/x y/map.pmtiles")
            assertFalse(s.contains("\"@"))
            assertFalse(s.contains("http"))
            val o = JSONObject(s)
            assertEquals("pmtiles://file:///data/x y/map.pmtiles", o.getJSONObject("sources").getJSONObject("map").getString("url"))
            val ids = (0 until o.getJSONArray("layers").length()).map { o.getJSONArray("layers").getJSONObject(it).getString("id") }
            assertEquals(ids.size, ids.toSet().size)
        }
    }

    @Test fun everyFontOfTheStyleIsPacked() {
        val fonts = Regex("\"text-font\": \\[\"([^\"]+)\"").findAll(style).map { it.groupValues[1] }.toSet()
        assertTrue(fonts.isNotEmpty())
        // Latin, the Polish letters, the dashes and quotes
        for (f in fonts) for (r in listOf("0-255", "256-511", "8192-8447")) assertTrue("$f $r", File(dir, "glyphs/$f/$r.pbf").exists())
    }

    @Test fun aStandingCarKeepsItsCourse() {
        val a = Here.of(fix(10f, 90f), null)
        assertEquals(90f, a.course)
        val b = Here.of(fix(0.4f, 213f), a)
        assertEquals(90f, b.course)
        assertEquals(0f, b.speedMs)
        assertEquals(b.lat to b.lon, b.ahead(1f))
        assertEquals(213f, Here.of(fix(0.4f, 213f), null).course)
    }

    @Test fun aheadIsOnTheCourse() {
        val (lat, lon) = Here.of(fix(20f, 90f), null).ahead(1f)
        assertEquals(52.0, lat, 1e-7)
        assertEquals(20.0, (lon - 21.0) * 111_320 * Math.cos(Math.toRadians(52.0)), 0.01)
    }

    @Test fun theFasterTheFurther() {
        val z = (0..200 step 5).map { Here.zoom(it / 3.6f, false) }
        assertEquals(z.sortedDescending(), z)
        assertTrue(z.first() - z.last() > 2)
    }

    @Test fun theDemoStaysOnItsStreetAndTurnsBack() {
        val d = DemoDrive()
        val seen = (0 until 400).map { d.step(25f, 1f, it * 1000L) }
        assertTrue(seen.all { it.lat in 52.227..52.255 && it.lon in 20.98..21.003 })
        assertTrue(seen.first().course > 300)
        assertTrue(seen.any { it.course in 120f..180f })
        for ((a, b) in seen.zipWithNext()) assertTrue(Math.abs(a.lat - b.lat) * 111_320 < 26)
    }

    @Test fun onlyAPmtilesArchiveIsAMap() {
        val f = File.createTempFile("map", ".pmtiles")
        try {
            f.writeBytes(ByteArray(10)); assertFalse(MapFile.isMap(f))
            f.writeBytes(ByteArray(500)); assertFalse(MapFile.isMap(f))
            val h = java.nio.ByteBuffer.allocate(500).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            h.put("PMTiles".toByteArray()).put(3)
            h.putLong(56, 127).putLong(64, 373).put(98, 2).put(99, 1)
            f.writeBytes(h.array()); assertTrue(MapFile.isMap(f))
            // cut short on the way from the stick
            f.writeBytes(h.array().copyOf(400)); assertFalse(MapFile.isMap(f))
        } finally { f.delete() }
    }
}
