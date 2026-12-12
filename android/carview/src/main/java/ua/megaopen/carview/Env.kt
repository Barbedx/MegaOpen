package ua.megaopen.carview

import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.Texture
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * What the paint reflects: BoardLauncher's studio room (car.js Wb(), turned into
 * a cubemap there by three.js' PMREM), rebuilt by ray casting from the centre:
 * a 30 x 14 x 30 room (walls #2C3036), a floor (#3B3E44) at y -0.4 and six
 * glowing panels that draw the long highlights on the body. Values are linear,
 * as three.js keeps them (the panels' colours are plain numbers above 1).
 * Filament prefilters the cubemap for every roughness; the diffuse light is its
 * 3-band spherical harmonics.
 */
internal object Env {
    private class Panel(val axis: Int, val at: Float, val c0: Float, val h0: Float, val c1: Float, val h1: Float,
                        val u: Int, val v: Int, val rgb: FloatArray)

    private fun srgb(hex: Int) = FloatArray(3) { i ->
        val c = ((hex shr (16 - 8 * i)) and 255) / 255f
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    private val WALL = srgb(0x2C3036)
    private val FLOOR = srgb(0x3B3E44)

    // car.js: n(w, h, position, rotation, intensity, tint); axis 0 = x, 1 = y, 2 = z: the plane's normal axis.
    private val PANELS = listOf(
        // 12 x 4.2 on the ceiling at y 13.3: x ±6, z ±2.1
        Panel(1, 13.3f, 0.5f, 6f, 0f, 2.1f, 0, 2, floatArrayOf(3.4f, 3.4f, 3.4f)),
        // 18 x 1.1 on the back wall z -14.8: x ±9, y 4.2 ±0.55
        Panel(2, -14.8f, 0f, 9f, 4.2f, 0.55f, 0, 1, floatArrayOf(3.2f, 3.2f, 3.2f)),
        // 18 x 0.8 on the front wall z 14.8: x ±9, y 7.5 ±0.4, cool
        Panel(2, 14.8f, 0f, 9f, 7.5f, 0.4f, 0, 1, floatArrayOf(1.6f * 0.85f, 1.6f * 0.92f, 1.6f * 1.1f)),
        // 1 x 7 on the wall x 14.8: z -3 ±0.5, y 5 ±3.5
        Panel(0, 14.8f, -3f, 0.5f, 5f, 3.5f, 2, 1, floatArrayOf(2.6f, 2.6f, 2.6f)),
        // 1 x 7 on the wall x -14.8: z 2 ±0.5, y 5 ±3.5, cool
        Panel(0, -14.8f, 2f, 0.5f, 5f, 3.5f, 2, 1, floatArrayOf(1.4f * 0.8f, 1.4f * 0.9f, 1.4f * 1.15f)),
        // 10 x 0.5 on the back wall: x -3 ±5, y 2 ±0.25
        Panel(2, -14.8f, -3f, 5f, 2f, 0.25f, 0, 1, floatArrayOf(1.2f, 1.2f, 1.2f)),
    )

    /** The panels' brightness: the raw car.js numbers clip the paint's highlights to white. */
    private const val DIM = 0.6f
    /** Each panel fades out over this much (metres) past its edge, so the highlights have soft rims. */
    private const val EDGE = 0.35f

    /** 1 inside half-size [h], 0 past h + EDGE, smooth between. */
    private fun soft(dist: Float, h: Float): Float {
        val x = ((h + EDGE - dist) / EDGE).coerceIn(0f, 1f)
        return x * x * (3 - 2 * x)
    }

    /** The radiance seen from the room's centre along (x, y, z), normalised. */
    fun radiance(d: FloatArray): FloatArray {
        var best = Float.MAX_VALUE
        var colour = WALL
        for (p in PANELS) {
            val dn = d[p.axis]
            if (abs(dn) < 1e-6f) continue
            val t = p.at / dn
            if (t <= 0f || t >= best) continue
            val w = soft(abs(d[p.u] * t - p.c0), p.h0) * soft(abs(d[p.v] * t - p.c1), p.h1)
            if (w > 0f) { best = t; colour = FloatArray(3) { WALL[it] + (p.rgb[it] * DIM - WALL[it]) * w } }
        }
        // the floor (y -0.4, 30 x 30) before the walls
        if (d[1] < 0f) {
            val t = -0.4f / d[1]
            if (t < best && abs(d[0] * t) <= 15f && abs(d[2] * t) <= 15f) { best = t; colour = FLOOR }
        }
        return colour
    }

    /** The direction of texel (u, v) in [-1, 1] on a cubemap face (+X, -X, +Y, -Y, +Z, -Z). */
    private fun dir(face: Int, u: Float, v: Float): FloatArray {
        val d = when (face) {
            0 -> floatArrayOf(1f, -v, -u)
            1 -> floatArrayOf(-1f, -v, u)
            2 -> floatArrayOf(u, 1f, v)
            3 -> floatArrayOf(u, -1f, -v)
            4 -> floatArrayOf(u, -v, 1f)
            else -> floatArrayOf(-u, -v, -1f)
        }
        val n = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        return floatArrayOf(d[0] / n, d[1] / n, d[2] / n)
    }

    /**
     * Filament's irradiance SH (IndirectLight.Builder.irradiance(3, ...)): the
     * radiance projected on the 9 real SH, convolved with the cosine lobe
     * (A0 = π, A1 = 2π/3, A2 = π/4), divided by π and pre-scaled by each basis'
     * constant, so the shader evaluates bare polynomials.
     */
    fun sh(samples: List<Pair<FloatArray, FloatArray>>, weights: FloatArray): FloatArray {
        val k = floatArrayOf(0.282095f, 0.488603f, 0.488603f, 0.488603f, 1.092548f, 1.092548f, 0.315392f, 1.092548f, 0.546274f)
        val a = floatArrayOf(1f, 2f / 3f, 2f / 3f, 2f / 3f, 0.25f, 0.25f, 0.25f, 0.25f, 0.25f)
        val out = FloatArray(27)
        samples.forEachIndexed { i, (d, c) ->
            val x = d[0]; val y = d[1]; val z = d[2]
            val basis = floatArrayOf(1f, y, z, x, x * y, y * z, 3 * z * z - 1, x * z, x * x - y * y)
            for (b in 0 until 9) {
                val yb = k[b] * basis[b] * weights[i]
                for (ch in 0 until 3) out[b * 3 + ch] += c[ch] * yb
            }
        }
        for (b in 0 until 9) for (ch in 0 until 3) out[b * 3 + ch] *= a[b] * k[b]
        return out
    }

    fun build(engine: Engine, size: Int = 256): Pair<IndirectLight, Texture> {
        var levels = 1
        while ((size shr levels) > 0) levels++
        val tex = Texture.Builder().width(size).height(size).levels(levels)
            .sampler(Texture.Sampler.SAMPLER_CUBEMAP).format(Texture.InternalFormat.R11F_G11F_B10F).build(engine)
        val face = size * size * 3 * 4
        val buf = ByteBuffer.allocateDirect(face * 6).order(ByteOrder.nativeOrder())
        val samples = ArrayList<Pair<FloatArray, FloatArray>>(size * size * 6)
        val weights = FloatArray(size * size * 6)
        var n = 0
        for (f in 0 until 6) for (y in 0 until size) for (x in 0 until size) {
            val u = (x + 0.5f) / size * 2 - 1; val v = (y + 0.5f) / size * 2 - 1
            val d = dir(f, u, v)
            val c = radiance(d)
            buf.putFloat(c[0]); buf.putFloat(c[1]); buf.putFloat(c[2])
            samples += d to c
            weights[n++] = (4f / (size * size)) / (1f + u * u + v * v).pow(1.5f)   // the texel's solid angle
        }
        buf.flip()
        tex.generatePrefilterMipmap(engine, Texture.PixelBufferDescriptor(buf, Texture.Format.RGB, Texture.Type.FLOAT),
            IntArray(6) { it * face }, Texture.PrefilterOptions())
        val ibl = IndirectLight.Builder().reflections(tex).irradiance(3, sh(samples, weights)).intensity(1f).build(engine)
        return ibl to tex
    }
}
