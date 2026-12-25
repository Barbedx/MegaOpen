package ua.megaopen.carview.world

import kotlin.math.sqrt

/** The striped sun on the horizon of the synthwave road: yellow above, pink below, cut by wider and wider gaps. */
object SynthSun {
    /** Where it stands ahead, m: just inside the camera's far plane. */
    const val FAR = 180f
    private const val R = 21f
    private const val Y = 9f
    private const val BANDS = 46

    fun mesh(): MeshOut {
        val out = MeshOut()
        val n = Point(-1f, 0f, 0f)
        for (b in 0 until BANDS) {
            val low = -1f + 2f * b / BANDS; val high = -1f + 2f * (b + 1) / BANDS
            // below the middle more and more of it is open sky
            val gap = if (low > 0.15f) 0f else (0.15f - low) * 0.75f
            if (((low + 1f) * 5f) % 1f < gap || Y + low * R < 0f) continue
            fun half(y: Float) = sqrt((1f - y * y).coerceAtLeast(0f)) * R
            val k = (low + 1f) / 2f
            fun mix(a: Int, c: Int) = (a + (c - a) * k).toInt()
            val colour = (0xff shl 16) or (mix(0x08, 0xa0) shl 8) or mix(0x70, 0x08)
            val i = out.vertexCount
            for (p in listOf(Point(0f, Y + low * R, half(low)), Point(0f, Y + low * R, -half(low)),
                Point(0f, Y + high * R, -half(high)), Point(0f, Y + high * R, half(high)))) out.vertex(p, n, colour, 1f)
            // its face to the car
            out.triangle(i, i + 2, i + 1); out.triangle(i, i + 3, i + 2)
        }
        return out
    }
}
