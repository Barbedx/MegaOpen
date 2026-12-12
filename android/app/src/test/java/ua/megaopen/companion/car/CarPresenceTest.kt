package ua.megaopen.companion.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.car.CarPresence.Host

class CarPresenceTest {
    @Test fun nobodyAtStart() {
        val p = CarPresence()
        assertFalse(p.any)
        assertEquals(emptySet<Host>(), p.shown.value)
    }

    @Test fun eachHostOnItsOwn() {
        val p = CarPresence()
        p.set(Host.Main, true)
        assertTrue(p.any)
        p.set(Host.CarScreen, true)
        assertEquals(setOf(Host.Main, Host.CarScreen), p.shown.value)
        p.set(Host.Main, false)
        assertTrue(p.any)        // PiP still shows it
        assertEquals(setOf(Host.CarScreen), p.shown.value)
        p.set(Host.CarScreen, false)
        assertFalse(p.any)
    }

    @Test fun sayingItTwiceChangesNothing() {
        val p = CarPresence()
        p.set(Host.Main, true); p.set(Host.Main, true)
        p.set(Host.Main, false)
        assertFalse(p.any)
        p.set(Host.CarScreen, false)
        assertFalse(p.any)
    }
}
