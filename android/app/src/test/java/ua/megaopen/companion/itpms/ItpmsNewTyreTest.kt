package ua.megaopen.companion.itpms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.itpms.ItpmsMonitor.Kind

/** A changed tyre against a leak: a jump across a stop that then stays, or one that keeps growing. */
class ItpmsNewTyreTest {
    private val learned = ItpmsAuto.Saved(normal = doubleArrayOf(1.0, 1.0, 1.0, 1.0), km = 100.0, lastDev = DoubleArray(4))

    private fun frame(bias: DoubleArray) = mapOf(
        "speed" to 90.0, "steering" to 0.0, "brake" to 0.0, "throttle" to 25.0,
        "wheel_fl" to 2790.0 * (1 + bias[0]), "wheel_fr" to 2790.0 * (1 + bias[1]),
        "wheel_rl" to 2790.0 * (1 + bias[2]), "wheel_rr" to 2790.0 * (1 + bias[3]),
    )

    private fun bias(wheel: Int, x: Double) = DoubleArray(4).also { it[wheel] = x }

    private fun drive(m: ItpmsMonitor, km: Double, bias: DoubleArray = DoubleArray(4)): List<ItpmsMonitor.Event> =
        List((km * 1000 / (90 / 3.6 * 0.1)).toInt()) { m.update(frame(bias), 0.1).events }.flatten()

    /** The car stood [seconds] with no data (ignition off), then data again. */
    private fun park(m: ItpmsMonitor, seconds: Double = 600.0) { m.update(frame(DoubleArray(4)), seconds) }

    /** Grows the wheel's bias from [from] to [to] over [km], a 2 km step at a time. */
    private fun ramp(m: ItpmsMonitor, wheel: Int, km: Int, from: Double, to: Double): List<ItpmsMonitor.Event> =
        (0 until km / 2).flatMap { i -> drive(m, 2.0, bias(wheel, from + (to - from) * i / (km / 2 - 1))) }

    @Test fun aJumpAfterAStopThatStaysIsANewTyreLearnedQuietly() {
        val m = ItpmsMonitor(learned)
        drive(m, 10.0)
        park(m)
        val events = drive(m, 60.0, bias(1, -0.01))             // a new, larger tyre: turns slower, and stays
        assertEquals(listOf(ItpmsMonitor.Event(1, Kind.CHANGED)), events)
        assertTrue(m.view().state.all { it == ItpmsAuto.State.OK })
        assertTrue(m.saved.normal!![1] < 1.0)                    // its own normal now
        assertTrue(drive(m, 10.0, bias(1, -0.01)).isEmpty())     // and nothing more after
        assertEquals(null, m.saved.cand)
    }

    @Test fun aFasterWheelThatStaysIsAskedAboutNeverLearned() {
        // a smaller new tyre, or a low one: the same picture, so nothing is learned on its own
        val m = ItpmsMonitor(learned)
        park(m)
        val events = drive(m, 60.0, bias(2, 0.005))
        assertEquals(1, events.count { it.kind == Kind.ASK })
        assertTrue(events.contains(ItpmsMonitor.Event(2, Kind.ASK)))
        assertTrue(events.none { it.kind == Kind.CHANGED })
        assertEquals(1.0, m.saved.normal!![2], 0.0)               // the normal is untouched
        assertEquals(null, m.saved.cand)
    }

    @Test fun theAnswerYesLearnsItAtOnce() {
        val m = ItpmsMonitor(learned)
        park(m)
        drive(m, 60.0, bias(2, 0.005))
        m.changedTyre()                                            // «Yes» on the question
        assertTrue(drive(m, 10.0, bias(2, 0.005)).isEmpty())
        assertEquals(ItpmsAuto.State.OK, m.view().state[2])
    }

    @Test fun aLeakThatKeepsGrowingStaysAnAlarmAndIsNeverLearned() {
        val m = ItpmsMonitor(learned)
        park(m)
        val events = ramp(m, 3, 60, 0.0045, 0.02)
        assertTrue(events.any { it.kind == Kind.WATCH })
        assertTrue(events.contains(ItpmsMonitor.Event(3, Kind.LOW)))
        assertTrue(events.none { it.kind == Kind.CHANGED })
        assertEquals(ItpmsAuto.State.LOW, m.view().state[3])
    }

    @Test fun aSlowGrowthUnderOrangeIsNotAChangeEither() {
        val m = ItpmsMonitor(learned)
        park(m)
        val events = ramp(m, 0, 60, 0.0045, 0.0069)              // 0.45 % to 0.69 % over the others: yellow, still rising
        assertTrue(events.none { it.kind == Kind.CHANGED })
        assertEquals(ItpmsAuto.State.WATCH, m.view().state[0])
    }

    @Test fun aPunctureWhileDrivingIsTheAlarm() {
        val m = ItpmsMonitor(learned)
        drive(m, 10.0)
        val events = drive(m, 60.0, bias(2, 0.06))
        assertEquals(listOf(ItpmsMonitor.Event(2, Kind.WATCH), ItpmsMonitor.Event(2, Kind.LOW)).last(), events.last())
        assertTrue(events.none { it.kind == Kind.CHANGED })
        assertEquals(ItpmsAuto.State.LOW, m.view().state[2])
    }

    @Test fun aFlatFoundAfterAStopIsTheAlarmToo() {
        val m = ItpmsMonitor(learned)
        drive(m, 10.0)
        park(m)
        val events = drive(m, 60.0, bias(0, 0.06))
        assertTrue(events.contains(ItpmsMonitor.Event(0, Kind.LOW)))
        assertTrue(events.none { it.kind == Kind.CHANGED })
    }

    @Test fun aLowTyreThatStoppedDroppingIsStillLowNotANewTyre() {
        val m = ItpmsMonitor(learned)
        park(m)
        val events = drive(m, 70.0, bias(1, 0.015))              // 1.1 % over, steady: orange, not "changed"
        assertTrue(events.none { it.kind == Kind.CHANGED })
        assertEquals(ItpmsAuto.State.LOW, m.view().state[1])
    }

    @Test fun aJumpWithoutAStopIsNotAChange() {
        val m = ItpmsMonitor(learned)
        drive(m, 10.0)
        val events = drive(m, 60.0, bias(1, -0.01))              // a slower wheel mid-drive: no stop, no verdict
        assertTrue(events.none { it.kind == Kind.CHANGED })
    }

    @Test fun theActionOnTheAlertLearnsAtOnce() {
        val m = ItpmsMonitor(learned)
        drive(m, 10.0)
        assertTrue(drive(m, 10.0, bias(3, 0.006)).any { it.kind == Kind.WATCH })
        assertEquals(ItpmsAuto.State.WATCH, m.view().state[3])
        assertEquals(ItpmsAuto.State.OK, m.changedTyre().state[3])
        assertTrue(drive(m, 10.0, bias(3, 0.006)).isEmpty())     // that is the normal now
        assertNotNull(m.saved.normal)
    }

    @Test fun theActionBeforeAnyWindowLearnsFromScratch() {
        val m = ItpmsMonitor(learned)
        assertEquals(ItpmsAuto.State.LEARNING, m.changedTyre().state[0])
    }

    @Test fun theWatchSurvivesARestart() {
        val m = ItpmsMonitor(learned)
        park(m)
        drive(m, 20.0, bias(1, -0.01))
        val saved = m.saved
        assertNotNull(saved.cand)
        val back = ItpmsAuto.decode(ItpmsAuto.encode(saved))
        assertEquals(saved.cand!!.wheel, back.cand!!.wheel)
        assertEquals(saved.cand!!.ratios.size, back.cand!!.ratios.size)
        assertTrue(saved.lastDev!!.contentEquals(back.lastDev!!))
        val m2 = ItpmsMonitor(back)
        assertEquals(listOf(ItpmsMonitor.Event(1, Kind.CHANGED)), drive(m2, 32.0, bias(1, -0.01)))
    }
}
