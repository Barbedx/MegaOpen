package ua.megaopen.companion.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.car.ItpmsAuto.State.*

class TyreVoiceTest {
    private val min = 60_000L
    private fun ok() = listOf(OK, OK, OK, OK)
    private fun at(i: Int, s: ua.megaopen.companion.car.ItpmsAuto.State) = ok().toMutableList().also { it[i] = s }

    @Test fun silentWhileOkOrLearning() {
        val v = TyreVoice()
        assertTrue(v.update(ok(), 0).isEmpty())
        assertTrue(v.update(listOf(LEARNING, LEARNING, LEARNING, LEARNING), min).isEmpty())
    }

    @Test fun saysOnceOnTheTransitionNotOnEveryFrame() {
        val v = TyreVoice()
        assertEquals(listOf(TyreVoice.Say(3, WATCH)), v.update(at(3, WATCH), 0))
        for (k in 1..50) assertTrue(v.update(at(3, WATCH), k * 200L).isEmpty())
    }

    @Test fun remindsNoSoonerThanTheInterval() {
        val v = TyreVoice(remindMs = 10 * min)
        v.update(at(0, LOW), 0)
        assertTrue(v.update(at(0, LOW), 10 * min - 1).isEmpty())
        assertEquals(listOf(TyreVoice.Say(0, LOW)), v.update(at(0, LOW), 10 * min))
        assertTrue(v.update(at(0, LOW), 19 * min).isEmpty())
        assertEquals(1, v.update(at(0, LOW), 20 * min).size)
    }

    @Test fun yellowToOrangeSaysAgainAtOnce() {
        val v = TyreVoice()
        v.update(at(1, WATCH), 0)
        assertEquals(listOf(TyreVoice.Say(1, LOW)), v.update(at(1, LOW), 5 * min))
    }

    @Test fun orangeBackToYellowIsQuietAndRestartsTheClock() {
        val v = TyreVoice(remindMs = 10 * min)
        v.update(at(2, LOW), 0)
        assertTrue(v.update(at(2, WATCH), 5 * min).isEmpty())
        assertTrue(v.update(at(2, WATCH), 14 * min).isEmpty())
        assertEquals(listOf(TyreVoice.Say(2, WATCH)), v.update(at(2, WATCH), 15 * min))
    }

    @Test fun backToOkThenAgainIsNewNews() {
        val v = TyreVoice()
        v.update(at(0, WATCH), 0)
        assertTrue(v.update(ok(), min).isEmpty())
        assertEquals(listOf(TyreVoice.Say(0, WATCH)), v.update(at(0, WATCH), 2 * min))
    }

    @Test fun relearnClearsTheWheel() {
        val v = TyreVoice()
        v.update(at(0, LOW), 0)
        v.update(listOf(LEARNING, LEARNING, LEARNING, LEARNING), min)
        assertEquals(1, v.update(at(0, LOW), 2 * min).size)
    }

    @Test fun wheelsAreIndependent() {
        val v = TyreVoice()
        assertEquals(listOf(TyreVoice.Say(0, WATCH)), v.update(at(0, WATCH), 0))
        val both = listOf(WATCH, OK, OK, LOW)
        assertEquals(listOf(TyreVoice.Say(3, LOW)), v.update(both, 1000))
    }

    @Test fun wordsNameTheWheelAndTheLevel() {
        val uk = TyreVoice.text(TyreVoice.Say(2, WATCH), "uk")
        assertTrue(uk, "ліве заднє" in uk && "перевірте тиск" in uk)
        val low = TyreVoice.text(TyreVoice.Say(1, LOW), "uk")
        assertTrue(low, "праве переднє" in low && "падає" in low)
        assertEquals("Rear right tyre: check the pressure", TyreVoice.text(TyreVoice.Say(3, WATCH), "en"))
    }
}
