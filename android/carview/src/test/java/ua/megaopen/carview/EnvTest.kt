package ua.megaopen.carview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panorama math of [Env] ([Panorama]): RGBM decode, cube directions, mirror, rotation, SH. */
class EnvTest {
    private val w = 64
    private val h = 32

    /** An RGBM pixel: [c] for R, G, B, [a] the scale. */
    private fun argb(a: Int, c: Int) = (a shl 24) or (c shl 16) or (c shl 8) or c

    private fun pano(rotation: Float = 0f, f: (u: Float, v: Float) -> Int) =
        Panorama(w, h, IntArray(w * h) { f((it % w + 0.5f) / w, (it / w + 0.5f) / h) }, rotation)

    /** Face [f]'s centre texel, red channel. */
    private fun centre(faces: FloatArray, size: Int, f: Int) = faces[((f * size + size / 2) * size + size / 2) * 3]

    @Test fun rgbmDecode() {
        assertEquals(64f, Panorama.LUT[255 shl 8 or 255], 1e-4f)
        assertEquals(0f, Panorama.LUT[255 shl 8], 0f)
        assertEquals(0f, Panorama.LUT[200], 0f)
        // (128/255)^2.2 · (255/255)^2.2 · 64
        assertEquals(Math.pow(128 / 255.0, 2.2).toFloat() * 64f, Panorama.LUT[255 shl 8 or 128], 1e-4f)
    }

    @Test fun fastAtan() {
        for (i in 0 until 2000) {
            val a = i * 0.0031416f
            val y = kotlin.math.sin(a) * 3f; val x = kotlin.math.cos(a) * 3f
            assertEquals(kotlin.math.atan2(y, x), Panorama.atan(y, x), 3e-4f)
        }
        assertEquals(0f, Panorama.atan(0f, 0f), 0f)
    }

    @Test fun aConstantWorld() {
        val p = pano { _, _ -> argb(160, 200) }
        val l = Panorama.LUT[160 shl 8 or 200]
        val faces = p.cubeFaces(16, mirror = true)
        assertTrue(faces.all { kotlin.math.abs(it - l) < l * 1e-3f })
        val sh = p.sh()
        // a constant radiance L irradiates L (Filament's SH carry the 1/π) and nothing directional
        for (c in 0..2) assertEquals(l, sh[c], l * 0.01f)
        for (i in 3 until 27) assertEquals("sh[$i]", 0f, sh[i], l * 0.01f)
    }

    @Test fun directionsMirrorAndRotation() {
        // bright around u = 0.75: atan2(x, z) = +90°, the +X direction
        val east = pano { u, v -> if (kotlin.math.abs(u - 0.75f) < 0.1f && kotlin.math.abs(v - 0.5f) < 0.2f) argb(255, 255) else argb(255, 0) }
        val plain = east.cubeFaces(8, mirror = false)
        assertTrue(centre(plain, 8, 0) > 1f); assertEquals(0f, centre(plain, 8, 1), 0f)
        val mirrored = east.cubeFaces(8, mirror = true)
        assertTrue(centre(mirrored, 8, 1) > 1f); assertEquals(0f, centre(mirrored, 8, 0), 0f)
        // bright around u = 0.5 (+Z), turned 90° about Y: lands on +X
        val north = pano(rotation = 90f) { u, v -> if (kotlin.math.abs(u - 0.5f) < 0.1f && kotlin.math.abs(v - 0.5f) < 0.2f) argb(255, 255) else argb(255, 0) }
        val turned = north.cubeFaces(8, mirror = false)
        assertTrue(centre(turned, 8, 0) > 1f); assertEquals(0f, centre(turned, 8, 4), 0f)
        // the top rows are +Y
        val up = pano { _, v -> if (v < 0.2f) argb(255, 255) else argb(255, 0) }.cubeFaces(8, mirror = true)
        assertTrue(centre(up, 8, 2) > 1f); assertEquals(0f, centre(up, 8, 3), 0f)
    }

    @Test fun shPointsAtTheLight() {
        val sky = pano { _, v -> if (v < 0.5f) argb(255, 255) else argb(255, 0) }.sh()
        assertTrue("band y", sky[3] > 0f)                    // index 1: n.y
        assertEquals("band z", 0f, sky[6], 0.05f)
        assertEquals("band x", 0f, sky[9], 0.05f)
        // a light at +X (u = 0.75); the SH are of the mirrored world, so it shows at -x
        val east = pano { u, _ -> if (kotlin.math.abs(u - 0.75f) < 0.1f) argb(255, 255) else argb(255, 0) }.sh()
        assertTrue("band x mirrored", east[9] < 0f)
    }

    @Test fun skyAndGradient() {
        val faces = FloatArray(6 * 4 * 4 * 3) { if ((it / 3) % 2 == 0) 2f else 0f }
        val small = Panorama.shrinkFaces(faces, 4, 2)
        assertEquals(6 * 2 * 2 * 3, small.size)
        assertTrue(small.all { kotlin.math.abs(it - 1f) < 1e-6f })
        val g = Panorama.gradientFaces(8, floatArrayOf(0f, 0f, 1f), floatArrayOf(1f, 0f, 0f))
        assertEquals(0f, centre(g, 8, 2), 0.05f)              // straight up: the top (red 0)
        assertEquals(1f, centre(g, 8, 3), 0f)                 // straight down: the horizon
        assertEquals(1f, centre(g, 8, 4), 0.01f)              // level: the horizon
    }
}
