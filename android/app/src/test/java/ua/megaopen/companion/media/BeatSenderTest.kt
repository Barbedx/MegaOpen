package ua.megaopen.companion.media

import org.junit.Assert.assertEquals
import org.junit.Test

class BeatSenderTest {
    @Test fun payloadIsLevelThenEightBands() {
        val bands = FloatArray(VisualizerProbe.BANDS) { it / 7f }
        val p = BeatSender.payload(VisualizerProbe.State(running = true, bands = bands, rmsMb = -2500))
        assertEquals(1 + VisualizerProbe.BANDS, p.size)
        assertEquals(127, p[0].toInt() and 0xFF)          // -25 dB of -50..0
        assertEquals(0, p[1].toInt() and 0xFF)
        assertEquals(255, p[8].toInt() and 0xFF)
    }

    @Test fun noRmsTakesTheLoudestBand() {
        val bands = FloatArray(VisualizerProbe.BANDS).also { it[3] = 0.5f }
        val p = BeatSender.payload(VisualizerProbe.State(running = true, bands = bands))
        assertEquals(127, p[0].toInt() and 0xFF)
        assertEquals(127, p[4].toInt() and 0xFF)
    }
}
