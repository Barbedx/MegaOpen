package ua.megaopen.companion.media

import android.media.audiofx.Visualizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max

/**
 * A test of whether this head unit lets the app hear what it plays (owner,
 * 2026-12-12: the board's picture in time with the music). Android's
 * [Visualizer] on session 0, the output mix: RECORD_AUDIO and
 * MODIFY_AUDIO_SETTINGS. Many builds refuse session 0 or give silence; music
 * that bypasses Android's mixer (the head unit's FM, often Bluetooth) is never
 * there. The check on Home («Музика з планшета» › Visualizer) shows whether the
 * bands move; [BeatSender] runs one for the board's street screen.
 */
class VisualizerProbe {
    data class State(
        val running: Boolean = false,
        /** The refusal's text (the Visualizer's exception); "" when none. */
        val error: String = "",
        /** BANDS levels, 0..1 (dB of the 8-bit FFT magnitude, 0..45 dB). */
        val bands: FloatArray = FloatArray(BANDS),
        /** Peak/RMS of the mix in millibels (-9600 = silence); null when not measured. */
        val rmsMb: Int? = null,
        /** FFT captures received since start, and how many had any energy. */
        val frames: Int = 0,
        val nonSilent: Int = 0,
        /** The capture rate asked for, mHz; the capture size, samples. */
        val rateMhz: Int = 0,
        val size: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var vis: Visualizer? = null

    fun start() {
        if (vis != null) return
        try {
            val v = Visualizer(0)
            val range = Visualizer.getCaptureSizeRange()
            val size = range[1].coerceAtMost(1024)
            v.captureSize = size
            runCatching { v.measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS }
            val rate = Visualizer.getMaxCaptureRate()
            var frames = 0
            var nonSilent = 0
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(vz: Visualizer?, wave: ByteArray?, sr: Int) {}
                override fun onFftDataCapture(vz: Visualizer?, fft: ByteArray?, sr: Int) {
                    if (fft == null) return
                    val b = bands(fft)
                    frames++
                    if (b.any { it > 0f }) nonSilent++
                    val rms = runCatching {
                        val m = Visualizer.MeasurementPeakRms()
                        if (vz?.getMeasurementPeakRms(m) == Visualizer.SUCCESS) m.mRms else null
                    }.getOrNull()
                    _state.value = _state.value.copy(bands = b, rmsMb = rms, frames = frames, nonSilent = nonSilent)
                }
            }, rate, false, true)
            v.enabled = true
            vis = v
            _state.value = State(running = true, rateMhz = rate, size = size)
        } catch (t: Throwable) {
            stop()
            _state.value = State(error = (t.message ?: t.javaClass.simpleName))
        }
    }

    fun stop() {
        vis?.let { runCatching { it.enabled = false }; runCatching { it.release() } }
        vis = null
        _state.value = _state.value.copy(running = false)
    }

    companion object {
        const val BANDS = 8

        /**
         * Visualizer's FFT bytes (n/2+1 complex bins packed: [0] DC, [1] Nyquist,
         * then re/im pairs) into BANDS levels on a log frequency scale, each the
         * band's peak magnitude in dB (8-bit bins: 0..45 dB), 0..1. Pure (VisualizerProbeTest).
         */
        fun bands(fft: ByteArray): FloatArray {
            val out = FloatArray(BANDS)
            val bins = fft.size / 2
            if (bins < 2) return out
            // Bin edges from 1 to bins, doubling: the low bands narrow, as hearing.
            var lo = 1
            for (b in 0 until BANDS) {
                val hi = max(lo + 1, (bins.toDouble().let { Math.pow(it, (b + 1).toDouble() / BANDS) }).toInt())
                    .coerceAtMost(bins)
                var peak = 0.0
                for (k in lo until hi) {
                    val re = fft[2 * k].toInt()
                    val im = fft[2 * k + 1].toInt()
                    peak = max(peak, hypot(re.toDouble(), im.toDouble()))
                }
                // 8-bit magnitudes: 1 .. ~181, i.e. 0 .. 45 dB.
                out[b] = if (peak <= 1.0) 0f else (20 * log10(peak) / 45.0).coerceIn(0.0, 1.0).toFloat()
                lo = hi
            }
            return out
        }
    }
}
