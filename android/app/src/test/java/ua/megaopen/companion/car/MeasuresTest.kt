package ua.megaopen.companion.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeasuresTest {
    private fun wheels(a: Double, b: Double, c: Double, d: Double) =
        mapOf("wheel_fl" to a, "wheel_fr" to b, "wheel_rl" to c, "wheel_rr" to d)

    @Test fun spreadIsFastestVsSlowestInPercentOfMean() {
        val v = withDerived(wheels(1000.0, 1000.0, 1000.0, 1040.0))
        assertEquals(40.0 / 1010.0 * 100, v["wheel_spread"]!!, 1e-9)
    }

    @Test fun noSpreadWithoutAllFourOrAtACrawl() {
        assertFalse(withDerived(mapOf("wheel_fl" to 1000.0)).containsKey("wheel_spread"))
        assertFalse(withDerived(wheels(10.0, 12.0, 10.0, 11.0)).containsKey("wheel_spread"))
    }

    @Test fun historyRecordsTheDerivedSpread() {
        val h = CarHistory(4)
        h.add(wheels(1000.0, 1000.0, 1000.0, 1000.0))
        assertTrue(h.series("wheel_spread").last() == 0f)
    }

    @Test fun historyTicksAndKeepsItsLength() {
        val h = CarHistory(3)
        assertEquals(0, h.series("speed").size)
        for (x in 1..5) h.add(mapOf("speed" to x.toDouble()))
        assertEquals(5L, h.version.value)
        assertEquals(listOf(3f, 4f, 5f), h.series("speed").toList())
        assertTrue(h.series("rpm").all { it.isNaN() })
    }

    @Test fun historyGivesTheNewestSamplesOfAWindow() {
        val h = CarHistory(4)
        for (x in 1..6) h.add(mapOf("boost" to x / 10.0))
        assertEquals(listOf(0.3f, 0.4f, 0.5f, 0.6f), h.series("boost").toList())
        assertEquals(listOf(0.5f, 0.6f), h.series("boost", 2).toList())
        assertEquals(4, h.series("boost", 99).size)
    }

    @Test fun theBoostGraphSpans30sAndTheSparks15s() {
        assertEquals(30_000L, CarHistory.SAMPLES * CarHistory.PERIOD_MS)
        assertEquals(15_000L, CarHistory.SPARK * CarHistory.PERIOD_MS)
    }

    @Test fun slipsAgainstTheMean() {
        val s = slips(wheels(1000.0, 1000.0, 1000.0, 1040.0))
        assertEquals(-1.0 / 1.01, s[0]!!, 1e-9)
        assertEquals(listOf(null, null, null, null), slips(mapOf("wheel_fl" to 1000.0)))
    }

    @Test fun everyMeasureIsFound() {
        for (m in MEASURES) assertEquals(m, measure(m.sig))
    }
}
