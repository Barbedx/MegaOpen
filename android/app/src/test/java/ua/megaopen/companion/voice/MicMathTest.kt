package ua.megaopen.companion.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class MicMathTest {
    private fun tone(hz: Double, amp: Double, secs: Double = 1.0, rate: Int = 16000) =
        ShortArray((secs * rate).toInt()) { (amp * sin(2 * PI * hz * it / rate)).toInt().toShort() }

    @Test fun silenceIsSilent() {
        val s = MicMath.analyze(ShortArray(16000), 16000)
        assertEquals(listOf(MicMath.Verdict.Silent), MicMath.verdicts(s))
        assertEquals(1.0, s.zeroShare, 1e-9)
    }

    @Test fun halfScaleSineIsMinus6PeakAndMinus9Rms() {
        val s = MicMath.analyze(tone(1000.0, 16384.0), 16000)
        assertEquals(-6.0, s.peakDb, 0.1)
        assertEquals(-9.0, s.rmsDb, 0.1)
    }

    @Test fun lowToneIsWindAndHighToneIsNot() {
        val low = MicMath.analyze(tone(100.0, 8000.0), 16000)
        assertTrue(low.bands[0] > 0.9)
        assertTrue(MicMath.Verdict.Wind in MicMath.verdicts(low))
        val mid = MicMath.analyze(tone(2000.0, 8000.0), 16000)
        assertTrue(mid.bands[2] > 0.9)
        assertEquals(1.0, mid.bands.sum(), 1e-9)
    }

    @Test fun clippingIsCounted() {
        val pcm = ShortArray(16000) { if (it % 2 == 0) 32767 else -32768 }
        val s = MicMath.analyze(pcm, 16000)
        assertEquals(1.0, s.clippedShare, 1e-9)
        assertTrue(MicMath.Verdict.Clipping in MicMath.verdicts(s))
    }

    @Test fun noiseFloorAndSpreadSeeAWordInQuiet() {
        val quiet = tone(300.0, 100.0, 2.0)
        val word = tone(1500.0, 12000.0, 0.5)
        val pcm = quiet + word + quiet
        val s = MicMath.analyze(pcm, 16000)
        assertTrue("spread ${s.spreadDb}", s.spreadDb > 30)
        assertTrue(s.noiseDb < -45)
    }

    @Test fun steadyHissHasNoSpread() {
        val rnd = java.util.Random(1)
        val pcm = ShortArray(32000) { (rnd.nextGaussian() * 2000).toInt().toShort() }
        val s = MicMath.analyze(pcm, 16000)
        assertTrue(MicMath.Verdict.Noisy in MicMath.verdicts(s))
    }

    @Test fun wavHeaderIsRight() {
        val b = MicMath.wav(ShortArray(100), 16000)
        assertEquals(244, b.size)
        assertEquals("RIFF", String(b, 0, 4))
        assertEquals("data", String(b, 36, 4))
    }

    @Test fun percentileOfNothingIsZero() = assertEquals(0.0, MicMath.percentile(emptyList(), 0.5), 0.0)
}
