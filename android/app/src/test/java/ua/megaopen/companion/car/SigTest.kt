package ua.megaopen.companion.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SigTest {
    @Test fun roof() {
        assertEquals(true, Sig.roofUp(0.0))
        assertEquals(false, Sig.roofUp(1.0))
        assertEquals(true, Sig.roofUp(2.0))     // closing: the view raises it at once
        assertEquals(false, Sig.roofUp(3.0))    // opening: the view folds it at once
        assertNull(Sig.roofUp(7.0))
        assertNull(Sig.roofUp(null))
        assertEquals(false, CarFrame.roofUp(mapOf(Sig.ROOF_POS to 1.0)))
    }

    @Test fun heaterKeepsTheChipRange() {
        assertEquals(0, Sig.heaterW(0.0))
        assertEquals(600, Sig.heaterW(600.0))
        assertEquals(3000, Sig.heaterW(3000.0))
        assertNull(Sig.heaterW(3100.0))   // the UCH's "invalid"
        assertNull(Sig.heaterW(-1.0))
        assertNull(Sig.heaterW(null))
    }

    @Test fun wheelsInTheTyreCheckOrder() {
        assertEquals(listOf("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr"), Sig.WHEELS)
    }
}
