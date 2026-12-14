package ua.megaopen.companion.car.gfx

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.car.gfx.GfxUpload.JpegFit
import ua.megaopen.companion.car.gfx.GfxUpload.Queue

/** «Тест графіки» to the cloud: the picture's sizing and the list's rules (the pure parts of [GfxUpload]). */
class GfxUploadTest {
    // ---- JpegFit -------------------------------------------------------------

    @Test
    fun theBoardsLimitIsItsBodyCapInBase64() {
        // src/net/Cloud.h: UP_FILE_MAX = 64 kB / 4 * 3; its base64 is exactly the server's cap
        assertEquals(49152, JpegFit.MAX_BYTES)
        assertEquals(65536, (JpegFit.MAX_BYTES + 2) / 3 * 4)
    }

    @Test
    fun sizeKeepsTheAspectAndNeverScalesUp() {
        assertEquals(640 to 140, JpegFit.size(1280, 280, 640))
        assertEquals(640 to 360, JpegFit.size(1920, 1080, 640))
        assertEquals(400 to 300, JpegFit.size(400, 300, 640))     // already small
        assertEquals(640 to 1, JpegFit.size(10000, 2, 640))        // never 0 high
        assertEquals(1 to 1, JpegFit.size(0, 100, 640))
    }

    @Test
    fun fitTakesTheFirstStepThatFits() {
        val asked = ArrayList<Triple<Int, Int, Int>>()
        // a fake encoder: bytes ~ pixels × quality
        val got = JpegFit.fit(1920, 1080) { w, h, q ->
            asked += Triple(w, h, q)
            ByteArray((w.toLong() * h * q / 400).toInt())
        }
        // 640×360: q75 = 43200, fits at once
        assertEquals(listOf(Triple(640, 360, 75)), asked)
        assertEquals(43200, got!!.size)
    }

    @Test
    fun fitStepsDownQualityThenWidth() {
        val asked = ArrayList<Triple<Int, Int, Int>>()
        val got = JpegFit.fit(1920, 1080) { w, h, q ->
            asked += Triple(w, h, q)
            ByteArray((w.toLong() * h * q / 200).toInt())   // twice as heavy
        }
        // 640 q75 = 86400, 640 q60 = 69120, 480×270 q60 = 38880: fits
        assertEquals(listOf(Triple(640, 360, 75), Triple(640, 360, 60), Triple(480, 270, 60)), asked)
        assertTrue(got!!.size <= JpegFit.MAX_BYTES)
    }

    @Test
    fun fitGivesUpWhenNothingFitsAndNeverRepeatsAStep() {
        val asked = ArrayList<Triple<Int, Int, Int>>()
        val got = JpegFit.fit(300, 200) { w, h, q -> asked += Triple(w, h, q); ByteArray(JpegFit.MAX_BYTES + 1) }
        assertNull(got)
        // 300 wide is under every step: each quality once
        assertEquals(listOf(Triple(300, 200, 75), Triple(300, 200, 60), Triple(300, 200, 45), Triple(300, 200, 40)), asked)
    }

    @Test
    fun fitTakesExactlyTheLimit() {
        val b = ByteArray(JpegFit.MAX_BYTES)
        assertArrayEquals(b, JpegFit.fit(640, 480) { _, _, _ -> b })
    }

    // ---- Queue ---------------------------------------------------------------

    @Test
    fun pathIsWhatTheBoardTakes() {
        assertEquals("gfx/2026-12-13_101500/gfx-report.json", Queue.path("2026-12-13_101500", "gfx-report.json"))
        assertEquals("gfx/2026-12-13_101500/low_city.jpg", Queue.path("2026-12-13_101500", "low_city.jpg"))
        // anything else becomes '_', and no hidden or empty segment
        assertEquals("gfx/a_b/x_y_.jpg", Queue.path("a/b", "x y?.jpg"))
        assertEquals("gfx/_/jpg", Queue.path("..", "..jpg"))
        assertEquals("2026-12-13_101500", Queue.stampOf("gfx/2026-12-13_101500/low_city.jpg"))
    }
}
