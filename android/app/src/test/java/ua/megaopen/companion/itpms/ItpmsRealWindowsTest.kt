package ua.megaopen.companion.itpms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The 5 km default and 1 km windows (30-140 km/h, steering under 25 deg), on the car's own
 * captures (megaopen-logs mo-4580/cap, sessions 0607-2527, 2026-11/12, replayed offline at
 * 10 Hz with the last value held): 18 steady 1 km windows (the old rule, 40-130 km/h and
 * 15 deg in 2 km windows, found 5 to 7 in the same capture). Learning on the first five,
 * nothing later reads more than 0.15 % (the wheel against the other three, from a 0.108 % deviation), under half the yellow threshold.
 */
class ItpmsRealWindowsTest {
    private val windows = listOf(
        doubleArrayOf(1.00315, 1.00016, 0.99844, 0.99825), doubleArrayOf(1.00252, 1.00040, 0.99817, 0.99891),
        doubleArrayOf(1.00229, 1.00093, 0.99768, 0.99910), doubleArrayOf(1.00250, 1.00041, 0.99809, 0.99901),
        doubleArrayOf(1.00178, 1.00056, 0.99803, 0.99963), doubleArrayOf(1.00199, 1.00097, 0.99760, 0.99945),
        doubleArrayOf(1.00201, 1.00071, 0.99792, 0.99936), doubleArrayOf(1.00207, 1.00052, 0.99809, 0.99933),
        doubleArrayOf(1.00153, 1.00092, 0.99753, 1.00001), doubleArrayOf(1.00302, 1.00078, 0.99793, 0.99827),
        doubleArrayOf(1.00210, 1.00059, 0.99818, 0.99913), doubleArrayOf(1.00272, 1.00038, 0.99832, 0.99858),
        doubleArrayOf(1.00349, 1.00053, 0.99805, 0.99793), doubleArrayOf(1.00227, 1.00087, 0.99773, 0.99913),
        doubleArrayOf(1.00221, 1.00069, 0.99782, 0.99928), doubleArrayOf(1.00273, 1.00040, 0.99813, 0.99874),
        doubleArrayOf(1.00230, 1.00112, 0.99746, 0.99911), doubleArrayOf(1.00188, 1.00031, 0.99811, 0.99969),
    )

    private fun drive1km(t: ItpmsAuto, r: DoubleArray) {
        repeat((1000 / (90 / 3.6 * 0.1)).toInt() + 1) {
            t.update(mapOf("speed" to 90.0, "steering" to 0.0, "brake" to 0.0, "throttle" to 25.0,
                "wheel_fl" to 2790.0 * r[0], "wheel_fr" to 2790.0 * r[1], "wheel_rl" to 2790.0 * r[2], "wheel_rr" to 2790.0 * r[3]), 0.1)
        }
    }

    @Test fun fiveKmLearnThenTheRealDrivesStayQuiet() {
        val t = ItpmsAuto()
        windows.take(5).forEach { drive1km(t, it) }
        assertEquals(1.0, t.view().learned, 0.0)
        windows.drop(5).forEach { drive1km(t, it); assertTrue(t.view().devPct.all { d -> abs(d!!) < 0.16 }) }
        assertTrue(t.view().state.all { it == ItpmsAuto.State.OK })
    }
}
