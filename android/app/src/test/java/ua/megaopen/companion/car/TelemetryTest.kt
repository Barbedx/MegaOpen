package ua.megaopen.companion.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryTest {
    private fun wheels(a: Double, b: Double, c: Double, d: Double) =
        mapOf("wheel_fl" to a, "wheel_fr" to b, "wheel_rl" to c, "wheel_rr" to d)

    @Test fun spreadIsFastestVsSlowestInPercentOfMean() {
        val v = Telemetry.withDerived(wheels(1000.0, 1000.0, 1000.0, 1040.0))
        assertEquals(40.0 / 1010.0 * 100, v["wheel_spread"]!!, 1e-9)
    }

    @Test fun noSpreadWithoutAllFourOrAtACrawl() {
        assertFalse(Telemetry.withDerived(mapOf("wheel_fl" to 1000.0)).containsKey("wheel_spread"))
        assertFalse(Telemetry.withDerived(wheels(10.0, 12.0, 10.0, 11.0)).containsKey("wheel_spread"))
    }

    @Test fun historyRecordsTheDerivedSpread() {
        val h = Telemetry.History(4)
        h.add(wheels(1000.0, 1000.0, 1000.0, 1000.0))
        assertTrue(h.series("wheel_spread").last() == 0f)
    }
}
