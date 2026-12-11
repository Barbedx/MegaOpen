package ua.megaopen.companion.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.itpms.ItpmsAuto.State
import ua.megaopen.companion.itpms.ItpmsAuto
import ua.megaopen.companion.itpms.ItpmsMonitor
import ua.megaopen.companion.settings.Settings

class TyreAlertsTest {
    private val uk = Settings.Values(voiceLang = "uk")
    private fun view(vararg s: State) = ItpmsAuto.View(s.toList(), List(4) { null }, 1.0, 0.0)

    @Test fun anEventIsAnAlertLikeTheBoardsWithTheWheelInTheValue() {
        val a = TyreAlerts.alert(ItpmsMonitor.Event(2, State.LOW))
        assertEquals(TyreAlerts.LOW, a.sig)
        assertEquals(3L, a.value)
        assertEquals(TyreAlerts.WATCH, TyreAlerts.alert(ItpmsMonitor.Event(0, State.WATCH)).sig)
    }

    @Test fun theSameVoiceSettingsApply() {
        val a = TyreAlerts.alert(ItpmsMonitor.Event(3, State.WATCH))
        val say = Phrases.say(a, uk)!!
        assertTrue(say, "праве заднє" in say && "перевірте тиск" in say)
        assertEquals("Check the pressure, rear right tyre", Phrases.say(a, uk.copy(voiceLang = "en")))
        assertNull(Phrases.say(a, uk.copy(off = setOf(TyreAlerts.WATCH))))                // the per-alert switch
        assertEquals("своє, ліве переднє", Phrases.say(TyreAlerts.alert(ItpmsMonitor.Event(0, State.WATCH)),
            uk.copy(phrases = mapOf(TyreAlerts.WATCH to "своє, {w}"))))                   // the owner's own words
        assertEquals(600, Phrases.kind(TyreAlerts.LOW)!!.repeatS)
        assertTrue(Phrases.kind(TyreAlerts.LOW)!!.perValue)
    }

    @Test fun holdsWhileTheWheelStaysAtThatLevel() {
        val watch = Alert(0, TyreAlerts.WATCH, 2, "")
        assertEquals(true, TyreAlerts.holds(watch, view(State.OK, State.WATCH, State.OK, State.OK)))
        assertEquals(false, TyreAlerts.holds(watch, view(State.OK, State.LOW, State.OK, State.OK)))      // went up: its own alert repeats
        assertEquals(false, TyreAlerts.holds(watch, view(State.OK, State.OK, State.OK, State.OK)))
        assertEquals(false, TyreAlerts.holds(watch, view(State.LEARNING, State.LEARNING, State.LEARNING, State.LEARNING)))
        assertNull(TyreAlerts.holds(Alert(0, "fuel_low", 1, ""), null))                                  // not ours: ask the board
        assertFalse(TyreAlerts.holds(watch, null)!!)
    }
}
