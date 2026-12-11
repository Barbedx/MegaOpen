package ua.megaopen.companion.itpms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItpmsMonitorTest {
    private val learned = ItpmsAuto.Saved(normal = doubleArrayOf(1.0, 1.0, 1.0, 1.0), km = 100.0)

    private fun frame(bias: Double = 0.0) = mapOf(
        "speed" to 90.0, "steering" to 0.0, "brake" to 0.0, "throttle" to 25.0,
        "wheel_fl" to 2790.0, "wheel_fr" to 2790.0, "wheel_rl" to 2790.0, "wheel_rr" to 2790.0 * (1 + bias),
    )

    /** Drives [km] at 90 km/h in 0.1 s frames; every output, in order. */
    private fun drive(m: ItpmsMonitor, km: Double, bias: Double, clock: LongArray): List<ItpmsMonitor.Output> {
        val out = ArrayList<ItpmsMonitor.Output>()
        repeat((km * 1000 / (90 / 3.6 * 0.1)).toInt()) { clock[0] = clock[0] + 100
            out.add(m.update(frame(bias), 0.1, clock[0])) }
        return out
    }

    @Test fun aSoftWheelSaysYellowOnceThenOrangeOnce() {
        val m = ItpmsMonitor(learned, ItpmsConfig(remindMin = 60))
        val clock = longArrayOf(0)
        val said = drive(m, 20.0, 0.006, clock).flatMap { it.say }
        assertEquals(listOf(TyreVoice.Say(3, ItpmsAuto.State.WATCH)), said)
        val more = drive(m, 20.0, 0.012, clock).flatMap { it.say }
        assertEquals(listOf(TyreVoice.Say(3, ItpmsAuto.State.LOW)), more)
    }

    @Test fun windowClosedMarksWhenToSave() {
        val m = ItpmsMonitor(learned)
        val outs = drive(m, 5.0, 0.0, longArrayOf(0))
        assertEquals(2, outs.count { it.windowClosed })         // 2 km windows: two in 5 km
        assertFalse(outs.first().windowClosed)
    }

    @Test fun voiceOffSaysNothingButTheViewStillMoves() {
        val m = ItpmsMonitor(learned, ItpmsConfig(voice = false))
        val outs = drive(m, 20.0, 0.006, longArrayOf(0))
        assertTrue(outs.all { it.say.isEmpty() })
        assertEquals(ItpmsAuto.State.WATCH, m.view().state[3])
    }

    @Test fun switchingTheVoiceOnDoesNotReplayAnOldLevel() {
        val m = ItpmsMonitor(learned, ItpmsConfig(voice = false, remindMin = 60))
        val clock = longArrayOf(0)
        drive(m, 20.0, 0.006, clock)
        m.config = m.config.copy(voice = true)
        assertTrue(drive(m, 2.0, 0.006, clock).all { it.say.isEmpty() })
    }

    @Test fun aHigherThresholdKeepsItQuiet() {
        val m = ItpmsMonitor(learned, ItpmsConfig(watchPct = 1.0, lowPct = 2.0))
        val outs = drive(m, 20.0, 0.006, longArrayOf(0))        // 0.45 % over: under the new yellow
        assertTrue(outs.all { it.say.isEmpty() })
        assertEquals(ItpmsAuto.State.OK, m.view().state[3])
    }

    @Test fun theReminderIntervalComesFromTheConfig() {
        val m = ItpmsMonitor(learned, ItpmsConfig(remindMin = 1))
        val clock = longArrayOf(0)
        drive(m, 20.0, 0.006, clock)
        val later = drive(m, 4.0, 0.006, clock)                  // ~160 s on: past one minute
        assertTrue(later.flatMap { it.say }.isNotEmpty())
    }

    @Test fun learnKmComesFromTheConfig() {
        val m = ItpmsMonitor(config = ItpmsConfig(learnKm = 10))
        drive(m, 11.0, 0.0, longArrayOf(0))
        assertEquals(ItpmsAuto.State.OK, m.view().state[0])
        assertEquals(1.0, m.view().learned, 0.0)
    }
}
