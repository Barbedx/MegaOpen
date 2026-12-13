package ua.megaopen.carview

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Ibl
import ua.megaopen.carview.gfx.Reflect
import ua.megaopen.carview.gfx.Shadows

/** The compare grid's pictures: the read-back's rows, the frames drawn, the cache key (Thumbs.kt). */
class ThumbsTest {
    @Test fun readBackIsMadeOpaqueRowsKept() {
        val src = byteArrayOf(1, 2, 3, 0, 9, 8, 7, 5)
        assertArrayEquals(byteArrayOf(1, 2, 3, -1, 9, 8, 7, -1), Thumbs.opaque(src))
        assertArrayEquals(byteArrayOf(1, 2, 3, 0, 9, 8, 7, 5), src)
    }

    @Test fun picturesUseTheSmallEnvironment() {
        val p = GfxParams(ibl = Ibl.HIGH, scene = "day")
        assertEquals(p.copy(ibl = Ibl.LOW), Thumbs.drawn(p))
    }

    @Test fun historyNeedsMoreFrames() {
        assertEquals(8, Thumbs.frames(GfxParams(aa = Aa.TAA)))
        assertEquals(3, Thumbs.frames(GfxParams(reflect = Reflect.SSR)))
        assertEquals(2, Thumbs.frames(GfxParams()))
    }

    @Test fun keyFollowsWhatThePictureShows() {
        val p = GfxParams(scene = "dusk")
        val k = ThumbCache.key("cc", 0xFF20407A.toInt(), "METALLIC", 0xFFBEC0C4.toInt(), p)
        assertEquals(k, ThumbCache.key("cc", 0xFF20407A.toInt(), "METALLIC", 0xFFBEC0C4.toInt(), p.copy()))
        assertTrue(k, k.matches(Regex("[a-z0-9_]+")))
        assertTrue(k, "_dusk_" in k)
        assertNotEquals(k, ThumbCache.key("cc", 0xFF20407B.toInt(), "METALLIC", 0xFFBEC0C4.toInt(), p))
        assertNotEquals(k, ThumbCache.key("cc", 0xFF20407A.toInt(), "METALLIC", 0xFFBEC0C4.toInt(), p.copy(shadows = Shadows.SOFT)))
        assertNotEquals(k, ThumbCache.key("estate", 0xFF20407A.toInt(), "METALLIC", 0xFFBEC0C4.toInt(), p))
    }
}
