package ua.megaopen.companion.voice

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The numbers of a microphone test, from 16-bit PCM: level, noise floor, clipping, a rough
 * spectrum. Pure (MicMathTest); [MicDiag] records, this reads.
 */
object MicMath {
    /** Band edges in Hz: wind and engine below 200, the voice's body, its clarity, hiss above 4 k. */
    val EDGES = intArrayOf(200, 1000, 4000)
    val BAND_NAMES = listOf("<200", "200-1k", "1k-4k", ">4k")

    /** What the numbers say; the page words each. */
    enum class Verdict { Silent, Quiet, Clipping, Wind, Noisy, Ok }

    class Stats(
        val samples: Int,
        val rate: Int,
        val rmsDb: Double,
        val peakDb: Double,
        /** The quiet frames' level (10th percentile of 50 ms frames): the noise floor. */
        val noiseDb: Double,
        /** The loud frames' level (90th percentile): the voice, if there was one. */
        val loudDb: Double,
        /** Samples at the rail, share of all. */
        val clippedShare: Double,
        /** The mean, share of full scale: a DC offset. */
        val dc: Double,
        /** Exact zeros, share of all: a muted or unrouted source reads all zeros. */
        val zeroShare: Double,
        /** Share of the energy per band ([BAND_NAMES]); sums to 1, zeros for a silent clip. */
        val bands: DoubleArray,
    ) {
        val spreadDb: Double get() = loudDb - noiseDb
        val seconds: Double get() = if (rate > 0) samples.toDouble() / rate else 0.0

        /** One line, as the report writes it. */
        fun line(): String = "rms %.1f dBFS, peak %.1f, noise %.1f, loud %.1f (spread %.1f dB), clip %.2f%%, dc %.2f%%, zeros %.0f%%, bands %s".format(
            java.util.Locale.US, rmsDb, peakDb, noiseDb, loudDb, spreadDb, clippedShare * 100, dc * 100, zeroShare * 100,
            BAND_NAMES.indices.joinToString(" ") { BAND_NAMES[it] + "=" + "%.0f%%".format(java.util.Locale.US, bands[it] * 100) })
    }

    /** dBFS of an amplitude in sample units (full scale 32768); -120 for none. */
    fun dbfs(amp: Double): Double = if (amp <= 0.0) -120.0 else maxOf(-120.0, 20 * log10(amp / 32768.0))

    /** The [p]th percentile (0..1) of [v] (nearest rank); 0 for none. */
    fun percentile(v: List<Double>, p: Double): Double {
        if (v.isEmpty()) return 0.0
        val s = v.sorted()
        return s[((s.size - 1) * p).toInt().coerceIn(0, s.size - 1)]
    }

    fun analyze(pcm: ShortArray, rate: Int): Stats {
        val n = pcm.size
        if (n == 0 || rate <= 0) return Stats(0, rate, -120.0, -120.0, -120.0, -120.0, 0.0, 0.0, 1.0, DoubleArray(4))
        var sumSq = 0.0; var sum = 0.0; var peak = 0; var clipped = 0; var zeros = 0
        for (s in pcm) {
            val a = s.toInt()
            sumSq += a.toDouble() * a; sum += a
            val m = if (a < 0) -a else a
            if (m > peak) peak = m
            if (m >= CLIP) clipped++
            if (a == 0) zeros++
        }
        val frame = maxOf(1, rate / 20)       // 50 ms
        val levels = ArrayList<Double>()
        var i = 0
        while (i + frame <= n) {
            var e = 0.0
            for (k in i until i + frame) e += pcm[k].toDouble() * pcm[k]
            levels.add(dbfs(sqrt(e / frame)))
            i += frame
        }
        return Stats(
            samples = n, rate = rate,
            rmsDb = dbfs(sqrt(sumSq / n)), peakDb = dbfs(peak.toDouble()),
            noiseDb = percentile(levels, 0.10), loudDb = percentile(levels, 0.90),
            clippedShare = clipped.toDouble() / n, dc = sum / n / 32768.0, zeroShare = zeros.toDouble() / n,
            bands = bands(pcm, rate),
        )
    }

    /** Hann-windowed 1024-point FFTs over up to 64 evenly spread windows, power summed into [EDGES]' bands. */
    fun bands(pcm: ShortArray, rate: Int): DoubleArray {
        val out = DoubleArray(EDGES.size + 1)
        if (pcm.size < WIN || rate <= 0) return out
        val windows = minOf(64, pcm.size / WIN)
        val step = if (windows > 1) (pcm.size - WIN) / (windows - 1) else 0
        val re = DoubleArray(WIN); val im = DoubleArray(WIN)
        val hann = DoubleArray(WIN) { 0.5 - 0.5 * cos(2 * PI * it / (WIN - 1)) }
        for (w in 0 until windows) {
            val at = w * step
            for (k in 0 until WIN) { re[k] = pcm[at + k] * hann[k]; im[k] = 0.0 }
            fft(re, im)
            for (b in 1 until WIN / 2) {                 // skips the DC bin
                val hz = b.toDouble() * rate / WIN
                var band = EDGES.size
                for (e in EDGES.indices) if (hz < EDGES[e]) { band = e; break }
                out[band] += re[b] * re[b] + im[b] * im[b]
            }
        }
        val total = out.sum()
        if (total > 0) for (k in out.indices) out[k] /= total
        return out
    }

    /** In-place radix-2 FFT; the size is a power of two. */
    internal fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val tr = re[i]; re[i] = re[j]; re[j] = tr; val ti = im[i]; im[i] = im[j]; im[j] = ti }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k; val b = i + k + len / 2
                    val xr = re[b] * cr - im[b] * ci
                    val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** What the numbers say, worst first. */
    fun verdicts(s: Stats): List<Verdict> {
        if (s.samples == 0 || s.zeroShare > 0.99 || s.peakDb < -90) return listOf(Verdict.Silent)
        val v = ArrayList<Verdict>()
        if (s.peakDb < -50) v.add(Verdict.Quiet)
        if (s.clippedShare > 0.001) v.add(Verdict.Clipping)
        if (s.bands[0] > 0.6) v.add(Verdict.Wind)
        if (s.spreadDb < 10 && s.rmsDb > -60) v.add(Verdict.Noisy)
        return if (v.isEmpty()) listOf(Verdict.Ok) else v
    }

    /** A 16-bit mono PCM clip as a WAV file's bytes. */
    fun wav(pcm: ShortArray, rate: Int): ByteArray {
        val data = pcm.size * 2
        val b = java.nio.ByteBuffer.allocate(44 + data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(data)
        for (s in pcm) b.putShort(s)
        return b.array()
    }

    private const val WIN = 1024
    private const val CLIP = 32760
}
