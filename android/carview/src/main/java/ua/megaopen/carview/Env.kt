package ua.megaopen.carview

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.Texture
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * What the paint reflects (docs/design/companion-graphics.md §2.3, variant 1): a scene's 2k
 * panorama (Poly Haven, CC0, see assets/carview/AUTHORS.md), stored as an RGBM WebP by
 * tools/ccview/make_env.py and filtered on the device into a 512 or 256 px reflection cube and the
 * 3-band irradiance SH, the way cmgen did it offline for the old studio_ibl.ktx.
 *
 * Two halves, so a scene change never stalls a frame for the decode: [prepare] (any thread, CPU
 * only: WebP → cube faces, SH, the sky cube) and [upload] (Filament's thread: the GGX prefilter of
 * every mip by Filament's own Texture.generatePrefilterMipmap, and the IndirectLight).
 *
 * filament-utils' IBLPrefilterContext (the GPU filter the design named) is not used: its Java API
 * makes 256 px cubes only (IBLPrefilterContext.cpp: width(256)), and the owner's decision is 512.
 */
internal object Env {
    /** A KTX1 cube from cmgen (the format before G2); scenes.json may still name one in "ktx". */
    fun isKtx(path: String) = path.endsWith(".ktx")

    /** A scene's light, decoded off the render thread. [faces]: +X −X +Y −Y +Z −Z, RGB float, [size]² each, mirrored as Filament wants. */
    class Data(val size: Int, val faces: ByteBuffer, val sh: FloatArray, val sky: ByteBuffer?, val skySize: Int,
               val decodeMs: Long, val cubeMs: Long)

    /**
     * The panorama [path] as cube faces of [size] px, its SH, and a blurred sky cube when [skyBlur]
     * is not null (0 sharp … 1 very soft). [rotation] turns the world about Y, degrees.
     */
    fun prepare(assets: AssetManager, path: String, size: Int, rotation: Float, skyBlur: Float?): Data {
        val t0 = System.nanoTime()
        val opts = BitmapFactory.Options().apply {
            inPremultiplied = false                       // the alpha is RGBM's scale, not coverage
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            // a 256 cube needs no 2k source: half the decode, a quarter of the memory
            inSampleSize = if (size <= 256) 2 else 1
        }
        val bmp = assets.open(path).use { BitmapFactory.decodeStream(it, null, opts) } ?: error("$path: not an image")
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val pano = Panorama(bmp.width, bmp.height, px, rotation)
        bmp.recycle()
        val t1 = System.nanoTime()
        val faces = pano.cubeFaces(size, mirror = true, threads = WORKERS)
        val sh = pano.sh()
        val skySize = skyBlur?.let { (size shr Math.round(it.coerceIn(0f, 1f) * 4)).coerceAtLeast(16) } ?: 0
        val sky = if (skyBlur != null) Panorama.shrinkFaces(faces, size, skySize) else null
        val t2 = System.nanoTime()
        return Data(size, buffer(faces), sh, sky?.let { buffer(it) }, skySize, (t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000)
    }

    /** The reflection cube (every mip GGX-filtered by Filament's own code, on its job threads) and the light. */
    fun upload(engine: Engine, d: Data, intensity: Float): Pair<IndirectLight, Texture> {
        val levels = Integer.numberOfTrailingZeros(d.size) + 1
        val tex = Texture.Builder().width(d.size).height(d.size).levels(levels)
            .sampler(Texture.Sampler.SAMPLER_CUBEMAP).format(Texture.InternalFormat.R11F_G11F_B10F).build(engine)
        val face = d.size * d.size * 12
        // mirror false: the faces are mirrored already (Panorama.cubeFaces), as cmgen's were
        tex.generatePrefilterMipmap(engine, Texture.PixelBufferDescriptor(d.faces, Texture.Format.RGB, Texture.Type.FLOAT),
            IntArray(6) { it * face }, Texture.PrefilterOptions().apply { mirror = false; sampleCount = 8 })
        val ibl = IndirectLight.Builder().reflections(tex).irradiance(3, d.sh).intensity(intensity).build(engine)
        return ibl to tex
    }

    /** A plain cube of [size] px from packed RGB float faces (the sky, the gradient backdrop). */
    fun cube(engine: Engine, faces: ByteBuffer, size: Int): Texture {
        val tex = Texture.Builder().width(size).height(size).levels(1)
            .sampler(Texture.Sampler.SAMPLER_CUBEMAP).format(Texture.InternalFormat.R11F_G11F_B10F).build(engine)
        // level 0 only: Filament 1.74's JNI sizes deeper levels of a 3D upload wrong (see buildKtx)
        tex.setImage(engine, 0, 0, 0, 0, size, size, 6, Texture.PixelBufferDescriptor(faces, Texture.Format.RGB, Texture.Type.FLOAT))
        return tex
    }

    fun buffer(f: FloatArray): ByteBuffer =
        ByteBuffer.allocateDirect(f.size * 4).order(ByteOrder.nativeOrder()).also { it.asFloatBuffer().put(f) }

    private val WORKERS = Runtime.getRuntime().availableProcessors().coerceIn(1, 6)

    /**
     * A cmgen KTX1 cube (R11F_G11F_B10F, every roughness a mip, the SH in its "sh" key):
     *
     *     cmgen -q -x out --format=ktx --size=512 studio_small_08_2k.hdr
     */
    fun buildKtx(engine: Engine, assets: AssetManager, path: String, intensity: Float): Pair<IndirectLight, Texture> {
        val b = ByteBuffer.wrap(assets.open(path).use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
        // KTX1 header: 12 bytes of id, then 13 uint32 (endianness, glType .. bytesOfKeyValueData)
        val size = b.getInt(36)
        val faces = b.getInt(52)
        val levels = b.getInt(56)
        val kvBytes = b.getInt(60)
        require(faces == 6 && b.getInt(28) == 0x8C3A) { "$path: not an R11F_G11F_B10F cubemap" }
        val sh = sh(b, 64, kvBytes) ?: error("$path: no sh key")

        val tex = Texture.Builder().width(size).height(size).levels(levels)
            .sampler(Texture.Sampler.SAMPLER_CUBEMAP).format(Texture.InternalFormat.R11F_G11F_B10F).build(engine)
        var at = 64 + kvBytes
        for (level in 0 until levels) {
            val face = b.getInt(at); at += 4
            val s = maxOf(1, size shr level)
            val row = s * 4
            // Filament 1.74's JNI sizes a 3D upload's buffer with the region's height shifted by
            // the level again (getTextureDataSize: height >> level), so a whole mip of a cubemap
            // is refused past level 0. One row at a time is sized right (1 >> level is kept at 1):
            // each call takes row y of the six faces (+X -X +Y -Y +Z -Z) as the six layers.
            val px = ByteBuffer.allocateDirect(face * 6).order(ByteOrder.nativeOrder())
            for (y in 0 until s) for (f in 0 until 6)
                px.put(b.duplicate().apply { position(at + f * face + y * row); limit(position() + row) })
            px.flip()
            for (y in 0 until s) {
                val slice = px.duplicate().apply { position(y * row * 6); limit(position() + row * 6) }.slice()
                tex.setImage(engine, level, 0, y, 0, s, 1, 6,
                    Texture.PixelBufferDescriptor(slice, Texture.Format.RGB, Texture.Type.UINT_10F_11F_11F_REV))
            }
            at += face * 6
        }
        val ibl = IndirectLight.Builder().reflections(tex).irradiance(3, sh).intensity(intensity).build(engine)
        return ibl to tex
    }

    /** The "sh" key/value pair: 27 numbers as text (9 bands' RGB, pre-scaled for Filament). */
    private fun sh(b: ByteBuffer, from: Int, length: Int): FloatArray? {
        var at = from
        while (at + 4 <= from + length) {
            val n = b.getInt(at)
            val bytes = ByteArray(n).also { b.duplicate().apply { position(at + 4) }.get(it) }
            val zero = bytes.indexOf(0)
            if (zero > 0 && String(bytes, 0, zero) == "sh") {
                val v = String(bytes, zero + 1, n - zero - 1).trim('\u0000').trim().split(Regex("\\s+")).map { it.toFloat() }
                if (v.size >= 27) return v.take(27).toFloatArray()
            }
            at += 4 + ((n + 3) and 3.inv())
        }
        return null
    }
}

/**
 * An RGBM panorama (make_env.py's format) in memory: [px] ARGB as Bitmap.getPixels gives it,
 * linear = (c/255)^2.2 · (a/255)^2.2 · [RANGE]. Pure (no Android), so the math is unit-tested.
 *
 * Directions as cmgen's: u from atan2(x, z), v from asin(y), +Y up; [rotationDeg] turns the world
 * about Y. "Mirrored" is cmgen's default flip (x → −x) that Filament's cubes carry.
 */
internal class Panorama(val w: Int, val h: Int, private val px: IntArray, rotationDeg: Float = 0f) {
    private val uShift = rotationDeg / 360f

    /** The linear RGB at pixel (x, y) (x wraps, y clamps), times [k], added into [out] at [o]. */
    private fun add(x: Int, y: Int, k: Float, out: FloatArray, o: Int) {
        val xx = ((x % w) + w) % w
        val yy = y.coerceIn(0, h - 1)
        val p = px[yy * w + xx]
        val a = (p ushr 24) shl 8
        out[o] += LUT[a or ((p shr 16) and 255)] * k
        out[o + 1] += LUT[a or ((p shr 8) and 255)] * k
        out[o + 2] += LUT[a or (p and 255)] * k
    }

    /** Bilinear radiance towards the unit direction (x, y, z), into [out] at [o]. */
    fun sample(x: Float, y: Float, z: Float, out: FloatArray, o: Int) {
        var u = (atan(x, z) / PI + 1f) * 0.5f - uShift
        u -= kotlin.math.floor(u)
        val v = (1f - atan(y, sqrt(x * x + z * z)) * (2f / PI)) * 0.5f
        val fx = u * w - 0.5f
        val fy = v * h - 0.5f
        val x0 = kotlin.math.floor(fx).toInt()
        val y0 = kotlin.math.floor(fy).toInt()
        val tx = fx - x0
        val ty = fy - y0
        out[o] = 0f; out[o + 1] = 0f; out[o + 2] = 0f
        add(x0, y0, (1 - tx) * (1 - ty), out, o)
        add(x0 + 1, y0, tx * (1 - ty), out, o)
        add(x0, y0 + 1, (1 - tx) * ty, out, o)
        add(x0 + 1, y0 + 1, tx * ty, out, o)
    }

    /** Six faces of [size]² RGB floats, +X −X +Y −Y +Z −Z, rows top down (cmgen's layout); faces on up to [threads] threads. */
    fun cubeFaces(size: Int, mirror: Boolean, threads: Int = 1): FloatArray {
        val out = FloatArray(6 * size * size * 3)
        if (threads <= 1) for (f in 0 until 6) face(f, size, mirror, out)
        else {
            val pool = Executors.newFixedThreadPool(threads) { r -> Thread(r, "carview-env").apply { isDaemon = true } }
            try {
                (0 until 6).map { f -> pool.submit { face(f, size, mirror, out) } }.forEach { it.get() }
            } finally { pool.shutdown(); pool.awaitTermination(1, TimeUnit.SECONDS) }
        }
        return out
    }

    private fun face(f: Int, size: Int, mirror: Boolean, out: FloatArray) {
        val d = FloatArray(3)
        var o = f * size * size * 3
        for (j in 0 until size) for (i in 0 until size) {
            dir(f, i, j, size, d)
            val n = 1f / sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
            sample(if (mirror) -d[0] * n else d[0] * n, d[1] * n, d[2] * n, out, o)
            o += 3
        }
    }

    /**
     * The 9 irradiance SH, RGB (27 floats), as Filament's shader takes them: cmgen's "sh" (Lambert
     * and the basis folded in, its sinc window), of the mirrored panorama. Every pixel counts
     * (averaged into cells), so a small bright lamp is neither lost nor a spike.
     */
    fun sh(): FloatArray {
        val cw = maxOf(1, w / 256)
        val ch = maxOf(1, h / 128)
        val gw = w / cw
        val gh = h / ch
        val acc = DoubleArray(27)
        val c = FloatArray(3)
        val k = 1f / (cw * ch)
        val basis = DoubleArray(9)
        for (gy in 0 until gh) {
            val lat = (1.0 - (gy + 0.5) * 2.0 / gh) * (Math.PI / 2)
            val cl = kotlin.math.cos(lat)
            val dw = cl * (2 * Math.PI / gw) * (Math.PI / gh)
            for (gx in 0 until gw) {
                c[0] = 0f; c[1] = 0f; c[2] = 0f
                for (yy in 0 until ch) for (xx in 0 until cw) add(gx * cw + xx, gy * ch + yy, k, c, 0)
                // the pixel's world direction: the panorama turned by the rotation, then mirrored
                val phi = ((gx + 0.5) / gw * 2 - 1) * Math.PI + uShift * 2 * Math.PI
                val x = -cl * kotlin.math.sin(phi)
                val y = kotlin.math.sin(lat)
                val z = cl * kotlin.math.cos(phi)
                basis[0] = 1.0; basis[1] = y; basis[2] = z; basis[3] = x; basis[4] = y * x
                basis[5] = y * z; basis[6] = 3 * z * z - 1; basis[7] = z * x; basis[8] = x * x - y * y
                for (i in 0 until 9) {
                    val b = basis[i] * dw
                    acc[i * 3] += c[0] * b; acc[i * 3 + 1] += c[1] * b; acc[i * 3 + 2] += c[2] * b
                }
            }
        }
        return FloatArray(27) { (acc[it] * SH_SCALE[it / 3]).toFloat() }
    }

    companion object {
        const val RANGE = 64.0
        const val GAMMA = 2.2

        private const val PI = Math.PI.toFloat()

        /**
         * atan2 to 2e-4 rad (a 2k panorama's pixel is 3e-3): the library's atan2 and asin were
         * the most of a 512 cube's 250-350 ms on the emulator (two per texel).
         */
        fun atan(y: Float, x: Float): Float {
            val ax = kotlin.math.abs(x)
            val ay = kotlin.math.abs(y)
            val hi = maxOf(ax, ay)
            if (hi == 0f) return 0f
            val a = minOf(ax, ay) / hi
            val s = a * a
            var r = ((-0.0464964749f * s + 0.15931422f) * s - 0.327622764f) * s * a + a
            if (ay > ax) r = PI / 2 - r
            if (x < 0) r = PI - r
            return if (y < 0) -r else r
        }

        /** (alpha << 8 | channel) → linear: one lookup per channel. */
        val LUT = FloatArray(65536) { i ->
            ((i and 255) / 255.0).pow(GAMMA).times(((i ushr 8) / 255.0).pow(GAMMA)).times(RANGE).toFloat()
        }

        /** K_i² · (Lambert A_l / π) · cmgen's sinc window, per SH band (make_env.py sh9). */
        private val SH_SCALE: DoubleArray = run {
            val k = doubleArrayOf(0.282095, 0.488603, 0.488603, 0.488603, 1.092548, 1.092548, 0.315392, 1.092548, 0.546274)
            DoubleArray(9) { k[it] * k[it] * if (it == 0) 1.0 else if (it < 4) 2.0 / 3 * 0.963 else 0.25 * 0.857 }
        }

        /** Face [f]'s direction at texel (i, j) of [size] (cmgen's Cubemap::getDirectionFor, centres), unnormalised. */
        fun dir(f: Int, i: Int, j: Int, size: Int, d: FloatArray) {
            val cx = (i + 0.5f) * 2f / size - 1f
            val cy = 1f - (j + 0.5f) * 2f / size
            when (f) {
                0 -> { d[0] = 1f; d[1] = cy; d[2] = -cx }
                1 -> { d[0] = -1f; d[1] = cy; d[2] = cx }
                2 -> { d[0] = cx; d[1] = 1f; d[2] = -cy }
                3 -> { d[0] = cx; d[1] = -1f; d[2] = cy }
                4 -> { d[0] = cx; d[1] = cy; d[2] = 1f }
                else -> { d[0] = -cx; d[1] = cy; d[2] = -1f }
            }
        }

        /** [faces] of [size] box-averaged down to [to] px (a power-of-two share): the blurred sky. */
        fun shrinkFaces(faces: FloatArray, size: Int, to: Int): FloatArray {
            if (to >= size) return faces.copyOf()
            val r = size / to
            val out = FloatArray(6 * to * to * 3)
            val k = 1f / (r * r)
            for (f in 0 until 6) for (j in 0 until to) for (i in 0 until to) {
                val o = ((f * to + j) * to + i) * 3
                for (y in 0 until r) for (x in 0 until r) {
                    val s = ((f * size + j * r + y) * size + i * r + x) * 3
                    out[o] += faces[s] * k; out[o + 1] += faces[s + 1] * k; out[o + 2] += faces[s + 2] * k
                }
            }
            return out
        }

        /**
         * A vertical gradient cube of [size] px: [horizon] at and below the horizon, [top] straight
         * up, eased (sqrt) so the sky darkens soon above the horizon. Colours linear RGB.
         */
        fun gradientFaces(size: Int, top: FloatArray, horizon: FloatArray): FloatArray {
            val out = FloatArray(6 * size * size * 3)
            val d = FloatArray(3)
            for (f in 0 until 6) for (j in 0 until size) for (i in 0 until size) {
                dir(f, i, j, size, d)
                val y = d[1] / sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
                val t = sqrt(y.coerceIn(0f, 1f))
                val o = ((f * size + j) * size + i) * 3
                for (c in 0..2) out[o + c] = horizon[c] + (top[c] - horizon[c]) * t
            }
            return out
        }
    }
}
