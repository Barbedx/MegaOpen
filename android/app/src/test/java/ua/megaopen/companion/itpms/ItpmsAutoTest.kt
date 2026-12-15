package ua.megaopen.companion.itpms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class ItpmsAutoTest {
    /** Drives [km] steadily at 90 km/h; wheel i turns (1 + bias[i]) faster; a little noise. */
    private fun drive(t: ItpmsAuto, km: Double, bias: DoubleArray = DoubleArray(4), steer: Double = 0.0) {
        val dt = 0.1
        val steps = (km * 1000 / (90 / 3.6 * dt)).toInt()
        for (k in 0 until steps) {
            val n = sin(k * 0.37) * 0.0008   // road noise, all wheels a bit apart
            val v = mapOf(
                "speed" to 90.0, "steering" to steer, "brake" to 0.0, "throttle" to 25.0,
                "wheel_fl" to 2790.0 * (1 + bias[0] + n), "wheel_fr" to 2790.0 * (1 + bias[1] - n),
                "wheel_rl" to 2788.0 * (1 + bias[2] + n / 2), "wheel_rr" to 2792.0 * (1 + bias[3] - n / 2),
            )
            t.update(v, dt)
        }
    }

    @Test fun learnsOnItsOwnThenOk() {
        val t = ItpmsAuto()
        drive(t, 2.0)
        assertEquals(ItpmsAuto.State.LEARNING, t.view().state[0])
        assertTrue(t.view().learned in 0.3..0.5)          // 5 km by default: two of five 1 km windows
        drive(t, 4.0)
        assertTrue(t.view().state.all { it == ItpmsAuto.State.OK })
        assertEquals(1.0, t.view().learned, 0.0)
    }

    @Test fun cornersDoNotCount() {
        val t = ItpmsAuto()
        drive(t, 40.0, steer = 90.0)
        assertEquals(0.0, t.view().learned, 0.0)
    }

    @Test fun aSoftTyreGoesYellowThenOrange() {
        val t = ItpmsAuto()
        drive(t, 32.0)
        drive(t, 8.0, doubleArrayOf(0.0, 0.0, 0.0, 0.005))      // rear right 0.5 % faster: check it
        assertEquals(ItpmsAuto.State.WATCH, t.view().state[3])
        assertEquals(ItpmsAuto.State.OK, t.view().state[0])
        drive(t, 8.0, doubleArrayOf(0.0, 0.0, 0.0, 0.010))      // 1 %: going down
        assertEquals(ItpmsAuto.State.LOW, t.view().state[3])
        drive(t, 8.0)                                            // pumped up again
        assertEquals(ItpmsAuto.State.OK, t.view().state[3])
    }

    @Test fun swappedTyresLearnAgain() {
        val t = ItpmsAuto()
        drive(t, 32.0)
        drive(t, 3.0, doubleArrayOf(0.02, -0.02, 0.0, 0.0))
        assertEquals(ItpmsAuto.State.LEARNING, t.view().state[0])
    }

    @Test fun survivesARestart() {
        val t = ItpmsAuto()
        drive(t, 32.0)
        val back = ItpmsAuto(ItpmsAuto.decode(ItpmsAuto.encode(t.saveState)))
        assertTrue(back.view().state.all { it == ItpmsAuto.State.OK })
        assertNotNull(back.view().devPct[0])      // the last window's deviations are saved too
        drive(back, 8.0, doubleArrayOf(0.006, 0.0, 0.0, 0.0))
        assertEquals(ItpmsAuto.State.WATCH, back.view().state[0])
    }
}
