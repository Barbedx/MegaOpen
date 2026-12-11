package ua.megaopen.companion.itpms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The 10 km default, on the car's own captures (sessions 0607-2527, 2026-12-01..09, the
 * seven steady 2 km windows in 34.5 km, from the log review's replay): learning on the
 * first five of them, nothing later is more than 0.06 % from the normal, a sixth of the
 * yellow threshold.
 */
class ItpmsRealWindowsTest {
    private val windows = listOf(
        doubleArrayOf(1.00251, 1.00046, 0.99817, 0.99886), doubleArrayOf(1.00203, 1.00079, 0.99778, 0.99940),
        doubleArrayOf(1.00189, 1.00084, 0.99778, 0.99949), doubleArrayOf(1.00211, 1.00037, 0.99819, 0.99932),
        doubleArrayOf(1.00237, 1.00060, 0.99809, 0.99894), doubleArrayOf(1.00245, 1.00041, 0.99820, 0.99894),
        doubleArrayOf(1.00206, 1.00036, 0.99809, 0.99950),
    )

    private fun drive2km(t: ItpmsAuto, r: DoubleArray) {
        repeat((2000 / (90 / 3.6 * 0.1)).toInt() + 1) {
            t.update(mapOf("speed" to 90.0, "steering" to 0.0, "brake" to 0.0, "throttle" to 25.0,
                "wheel_fl" to 2790.0 * r[0], "wheel_fr" to 2790.0 * r[1], "wheel_rl" to 2790.0 * r[2], "wheel_rr" to 2790.0 * r[3]), 0.1)
        }
    }

    @Test fun fiveWindowsLearnThenTheRealDrivesStayQuiet() {
        val t = ItpmsAuto()
        windows.take(5).forEach { drive2km(t, it) }
        assertEquals(1.0, t.view().learned, 0.0)
        windows.drop(5).forEach { drive2km(t, it); assertTrue(t.view().devPct.all { d -> abs(d!!) < 0.1 }) }
        assertTrue(t.view().state.all { it == ItpmsAuto.State.OK })
    }
}
