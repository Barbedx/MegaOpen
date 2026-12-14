package ua.megaopen.companion.board

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ua.megaopen.companion.alerts.Alert
import ua.megaopen.companion.link.Mo

class RingLookTest {
    private fun a(sig: String) = Alert(1, sig, 0, "")

    @Test fun aFallingTyreBlinksRedOnBothRings() {
        val l = RingLook.of(a("tyre_low"))!!
        assertEquals(Mo.LED_BLINK, l.mode)
        assertEquals(RingLook.RED, l.rgb)
        assertArrayEquals(Mo.leds(3, Mo.LED_BLINK, 10_000, 0xFF0000), l.payload())
    }

    @Test fun reminderAlertsPulseAmberAndFuelIsSolid() {
        assertEquals(Mo.LED_PULSE, RingLook.of(a("drive_handbrake"))!!.mode)
        assertEquals(Mo.LED_SOLID, RingLook.of(a("fuel_low"))!!.mode)
    }

    @Test fun questionsAndNoticesLeaveTheRingsAlone() {
        assertNull(RingLook.of(a("tyre_ask")))
        assertNull(RingLook.of(a("tyre_new")))
    }

    @Test fun anAlertOfTheOwnersRulesGetsADefaultLookWithinTheRange() {
        val l = RingLook.of(a("my_rule"))!!
        assertEquals(Mo.LED_PULSE, l.mode)
        l.payload()
    }
}
