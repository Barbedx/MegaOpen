package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.Texture
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * What the paint reflects: a photographed studio (Poly Haven "Studio Small 08", CC0, see
 * assets/carview/AUTHORS.md), prefiltered offline by Filament's cmgen into a KTX1 cubemap
 * (every roughness a mip level, R11F_G11F_B10F) with the 3-band irradiance SH in its "sh" key:
 *
 *     cmgen -q -x out --format=ktx --size=512 studio_small_08_2k.hdr   # out/out_ibl.ktx
 *
 * The file is stored compressed in the APK and read once.
 */
internal object Env {
    const val FILE = "carview/studio_ibl.ktx"

    /**
     * The studio is lit in photographic units (its irradiance about 0.8); the scene is a night
     * at exposure 1, so the light is scaled down to sit under the key light, not wash the car out.
     */
    const val INTENSITY = 0.25f

    fun build(engine: Engine, assets: AssetManager, path: String = FILE, intensity: Float = INTENSITY): Pair<IndirectLight, Texture> {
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
            // The buffer is direct; Filament reads it after the call returns.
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
