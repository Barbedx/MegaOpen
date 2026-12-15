package ua.megaopen.companion.itpms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ItpmsConfigTest {
    @Test fun defaultsAreTheCheckAsShipped() {
        val c = ItpmsConfig()
        assertEquals(0.35, c.watchPct, 0.0)
        assertEquals(0.7, c.lowPct, 0.0)
        assertEquals(5_000.0, c.learnM, 0.0)
        assertEquals(c, c.sane())
    }

    @Test fun saneKeepsOrangeAboveYellowAndInRange() {
        val c = ItpmsConfig(watchPct = 0.9, lowPct = 0.5, learnKm = 1).sane()
        assertTrue(c.lowPct > c.watchPct)
        assertEquals(ItpmsConfig.LEARN_RANGE.first, c.learnKm)
        assertEquals(3.0, ItpmsConfig(watchPct = 99.0).sane().watchPct, 0.0)
    }

    @Test fun fiveKmIsAllowedAndTheOldDefaultIsRecognised() {
        assertEquals(5, ItpmsConfig(learnKm = 5).sane().learnKm)
        assertEquals(5, ItpmsConfig.DEFAULT_LEARN_KM)
        assertEquals(10, ItpmsConfig.OLD_DEFAULT_LEARN_KM)
    }

    @Test fun steppingDoesNotDriftInFloats() {
        var c = ItpmsConfig()
        repeat(7) { c = c.copy(watchPct = c.watchPct + 0.05).sane() }
        assertEquals(0.7, c.watchPct, 0.0)
    }
}
