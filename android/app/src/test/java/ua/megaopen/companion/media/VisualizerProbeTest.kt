package ua.megaopen.companion.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualizerProbeTest {
    @Test fun silenceIsZeroEverywhere() {
        val b = VisualizerProbe.bands(ByteArray(1024))
        assertEquals(VisualizerProbe.BANDS, b.size)
        assertTrue(b.all { it == 0f })
    }

    @Test fun aLowToneLightsALowBandOnly() {
        val fft = ByteArray(1024)
        fft[2 * 3] = 100          // bin 3, a low frequency
        val b = VisualizerProbe.bands(fft)
        val lit = b.indexOfFirst { it > 0f }
        assertTrue(lit in 0..2)
        assertTrue(b.withIndex().all { (i, v) -> i == lit || v == 0f })
        assertTrue(b[lit] in 0f..1f)
    }

    @Test fun aHighToneLightsTheTopBand() {
        val fft = ByteArray(1024)
        fft[2 * 500] = -120
        val b = VisualizerProbe.bands(fft)
        assertTrue(b[VisualizerProbe.BANDS - 1] > 0f)
    }

    @Test fun tooShortIsSafe() {
        assertTrue(VisualizerProbe.bands(ByteArray(2)).all { it == 0f })
    }
}
