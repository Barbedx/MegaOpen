package ua.megaopen.carview.gfx

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The floor's one procedural texture (materials/ground.mat), made on the device: no picture in the APK
 * and no seam. RGBA8, [n] px a side, repeating both ways: r the grain (0..1, about 0.5 on average),
 * g and b its slope along x and y (0.5 = flat), a the puddles' height, spread evenly over 0..1 so that a share s of
 * the floor lies above 1 - s. Pure: the same [n] gives the same bytes.
 */
object NoiseTile {
    /** The slope that fills g, b: height units per 1/64 of the tile. */
    private const val SLOPE = 0.35f

    fun make(n: Int): ByteArray {
        val grain = FloatArray(n * n) { i ->
            val x = (i % n).toFloat() / n; val y = (i / n).toFloat() / n
            // stones (cells of 1/64 and 1/32 of the tile) over a soft unevenness
            0.45f * lattice(x, y, 64, 1) + 0.35f * lattice(x, y, 32, 2) + 0.20f * lattice(x, y, 8, 3)
        }
        val broad = FloatArray(n * n) { i ->
            val x = (i % n).toFloat() / n; val y = (i / n).toFloat() / n
            0.60f * lattice(x, y, 5, 4) + 0.28f * lattice(x, y, 11, 5) + 0.12f * lattice(x, y, 23, 6)
        }
        // evenly spread: each height becomes the share of the tile below it (counted in BINS steps)
        val below = IntArray(BINS + 1)
        for (h in broad) below[bin(h) + 1]++
        for (b in 1..BINS) below[b] += below[b - 1]
        val rank = FloatArray(n * n) { below[bin(broad[it])] / (n * n).toFloat() }
        val out = ByteArray(n * n * 4)
        val k = n / 64f / 2f / SLOPE
        for (y in 0 until n) for (x in 0 until n) {
            val i = y * n + x
            val dx = (grain[y * n + (x + 1) % n] - grain[y * n + (x + n - 1) % n]) * k
            val dy = (grain[(y + 1) % n * n + x] - grain[(y + n - 1) % n * n + x]) * k
            out[i * 4] = byte(grain[i])
            out[i * 4 + 1] = byte(dx * 0.5f + 0.5f)
            out[i * 4 + 2] = byte(dy * 0.5f + 0.5f)
            out[i * 4 + 3] = byte(rank[i])
        }
        return out
    }

    private const val BINS = 4096
    private fun bin(h: Float) = (h * BINS).toInt().coerceIn(0, BINS - 1)

    private fun byte(v: Float) = (v.coerceIn(0f, 1f) * 255f).roundToInt().toByte()

    /** Smooth value noise 0..1 on a [cells] x [cells] lattice that wraps; x, y in 0..<1. */
    private fun lattice(x: Float, y: Float, cells: Int, seed: Int): Float {
        val fx = x * cells; val fy = y * cells
        val ix = floor(fx).toInt(); val iy = floor(fy).toInt()
        val u = smooth(fx - ix); val v = smooth(fy - iy)
        fun at(a: Int, b: Int) = hash(a % cells, b % cells, seed)
        val top = at(ix, iy) + (at(ix + 1, iy) - at(ix, iy)) * u
        val low = at(ix, iy + 1) + (at(ix + 1, iy + 1) - at(ix, iy + 1)) * u
        return top + (low - top) * v
    }

    private fun smooth(t: Float) = t * t * (3f - 2f * t)

    private fun hash(x: Int, y: Int, seed: Int): Float {
        var h = x * 374761393 + y * 668265263 + seed * 1274126177
        h = (h xor (h ushr 13)) * 1103515245
        return ((h xor (h ushr 16)) and 0xffff) / 65535f
    }
}
