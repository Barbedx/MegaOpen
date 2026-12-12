package ua.megaopen.companion.itpms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItpmsMonitorTest {
    private val learned = ItpmsAuto.Saved(normal = doubleArrayOf(1.0, 1.0, 1.0, 1.0), km = 100.0)

    private fun frame(bias: DoubleArray) = mapOf(
        "speed" to 90.0, "steering" to 0.0, "brake" to 0.0, "throttle" to 25.0,
        "wheel_fl" to 2790.0 * (1 + bias[0]), "wheel_fr" to 2790.0 * (1 + bias[1]),
        "wheel_rl" to 2790.0 * (1 + bias[2]), "wheel_rr" to 2790.0 * (1 + bias[3]),
    )

    private fun bias(wheel: Int, x: Double) = DoubleArray(4).also { it[wheel] = x }

    /** Drives [km] at 90 km/h in 0.1 s frames; every output, in order. */
    private fun drive(m: ItpmsMonitor, km: Double, bias: DoubleArray = DoubleArray(4)): List<ItpmsMonitor.Output> =
        List((km * 1000 / (90 / 3.6 * 0.1)).toInt()) { m.update(frame(bias), 0.1) }

    @Test fun aSoftWheelRaisesYellowOnceThenOrangeOnce() {
        val m = ItpmsMonitor(learned)
        assertEquals(listOf(ItpmsMonitor.Event(3, ItpmsMonitor.Kind.WATCH)), drive(m, 20.0, bias(3, 0.006)).flatMap { it.events })
        assertEquals(listOf(ItpmsMonitor.Event(3, ItpmsMonitor.Kind.LOW)), drive(m, 20.0, bias(3, 0.012)).flatMap { it.events })
    }

    @Test fun aLowWheelStaysLowAcrossARestartAndIsNotAnnouncedAgain() {
        val m = ItpmsMonitor(learned)
        drive(m, 20.0, bias(3, 0.012))
        assertEquals(ItpmsAuto.State.LOW, m.view().state[3])
        // the app restarts: what it saved, through the store's text format
        val back = ItpmsAuto.decode(ItpmsAuto.encode(m.saved))
        assertEquals(listOf(ItpmsAuto.State.OK, ItpmsAuto.State.OK, ItpmsAuto.State.OK, ItpmsAuto.State.LOW), back.levels)
        val again = ItpmsMonitor(back)
        assertEquals(ItpmsAuto.State.LOW, again.view().state[3])     // not OK for three windows
        assertTrue(drive(again, 10.0, bias(3, 0.012)).flatMap { it.events }.isEmpty())
        // pumped up: back to OK, and a later drop is news again
        drive(again, 10.0, bias(3, 0.0))
        assertEquals(ItpmsAuto.State.OK, again.view().state[3])
        assertEquals(listOf(ItpmsMonitor.Event(3, ItpmsMonitor.Kind.LOW)), drive(again, 20.0, bias(3, 0.012)).flatMap { it.events })
    }

    @Test fun anOlderSaveWithoutLevelsStartsOk() {
        val old = ItpmsAuto.decode(ItpmsAuto.encode(learned).substringBeforeLast(';'))   // the five fields of 1.12.17
        assertEquals(null, old.levels)
        assertTrue(ItpmsMonitor(old).view().state.all { it == ItpmsAuto.State.OK })
    }

    @Test fun goingDownALevelIsNoEvent() {
        val m = ItpmsMonitor(learned)
        drive(m, 20.0, bias(1, 0.012))
        assertTrue(drive(m, 20.0, bias(1, 0.0)).flatMap { it.events }.isEmpty())
        assertEquals(ItpmsAuto.State.OK, m.view().state[1])
    }

    @Test fun windowClosedMarksWhenToSave() {
        val m = ItpmsMonitor(learned)
        val outs = drive(m, 5.0)
        assertEquals(2, outs.count { it.windowClosed })         // 2 km windows: two in 5 km
        assertFalse(outs.first().windowClosed)
    }

    @Test fun aFlatTyreStaysOrangeAndIsNeverLearnedAsNormal() {
        for (w in 0 until 4) {
            val m = ItpmsMonitor(learned)
            val outs = drive(m, 40.0, bias(w, 0.06))             // +6 %: the other three sit near -1.5 %
            assertEquals("wheel $w", ItpmsAuto.State.LOW, m.view().state[w])
            for (o in 0 until 4) if (o != w) assertEquals(ItpmsAuto.State.OK, m.view().state[o])
            assertEquals(1.0, m.view().learned, 0.0)
            assertEquals(ItpmsMonitor.Kind.LOW, outs.flatMap { it.events }.last().kind)
            assertTrue(m.saved.normal != null)                   // not reset
        }
    }

    @Test fun bothLeftWheelsFasterIsNotATyre() {
        // a load or a bend: both wheels of a side +1 %; the diagonal stays at 0
        val m = ItpmsMonitor(learned)
        val outs = drive(m, 30.0, doubleArrayOf(0.01, 0.0, 0.01, 0.0))
        assertTrue(outs.flatMap { it.events }.isEmpty())
        assertTrue(m.view().state.all { it == ItpmsAuto.State.OK })
    }

    @Test fun aSwapOfUnequalTyresStillLearnsAgain() {
        val m = ItpmsMonitor(learned)
        drive(m, 4.0, doubleArrayOf(0.02, -0.02, 0.0, 0.0))
        assertEquals(ItpmsAuto.State.LEARNING, m.view().state[0])
        assertTrue(m.saved.normal == null)
    }

    @Test fun learnKmComesFromTheConfig() {
        val m = ItpmsMonitor(config = ItpmsConfig(learnKm = 10))
        drive(m, 11.0)
        assertEquals(ItpmsAuto.State.OK, m.view().state[0])
        assertEquals(1.0, m.view().learned, 0.0)
    }

    @Test fun aHigherThresholdKeepsItQuiet() {
        val m = ItpmsMonitor(learned, ItpmsConfig(watchPct = 1.0, lowPct = 2.0))
        assertTrue(drive(m, 20.0, bias(3, 0.006)).flatMap { it.events }.isEmpty())   // 0.45 % over: under the new yellow
    }
}

/** What the numbers mean: one wheel x % faster reads x %, so a threshold of 0.35 is 0.35 %. */
class ItpmsExcessTest {
    private val learned = ItpmsAuto.Saved(normal = doubleArrayOf(1.0, 1.0, 1.0, 1.0), km = 100.0)

    private fun frame(wheel: Int, x: Double) = mapOf(
        "speed" to 90.0, "steering" to 0.0, "brake" to 0.0, "throttle" to 25.0,
        "wheel_fl" to 2790.0 * (if (wheel == 0) 1 + x else 1.0), "wheel_fr" to 2790.0 * (if (wheel == 1) 1 + x else 1.0),
        "wheel_rl" to 2790.0 * (if (wheel == 2) 1 + x else 1.0), "wheel_rr" to 2790.0 * (if (wheel == 3) 1 + x else 1.0),
    )

    @Test fun aWheelSixTenthsFasterReadsSixTenths() {
        for (w in 0 until 4) {
            val m = ItpmsMonitor(learned)
            repeat(810) { m.update(frame(w, 0.006), 0.1) }          // 2 km at 90 km/h: one window
            assertEquals("wheel $w", 0.6, m.view().devPct[w]!!, 0.01)
            for (o in 0 until 4) if (o != w) assertTrue(m.view().devPct[o]!! <= 0.0)
        }
    }

    @Test fun theThresholdsAreInThoseUnits() {
        // 0.4 % faster is over the default yellow (0.35) and under orange (0.7); it was 0.3 % on the old scale
        val m = ItpmsMonitor(learned)
        repeat(810 * 4) { m.update(frame(2, 0.004), 0.1) }
        assertEquals(ItpmsAuto.State.WATCH, m.view().state[2])
        val q = ItpmsMonitor(learned)
        repeat(810 * 4) { q.update(frame(2, 0.003), 0.1) }           // 0.3 %: under yellow
        assertEquals(ItpmsAuto.State.OK, q.view().state[2])
    }
}
