package ua.megaopen.companion.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SigTest {
    /** The board's signal names, from its table (src/vehicle/Signals.cpp, rows `{"name", ...}`). */
    private val board: Set<String> by lazy {
        val f = listOf("../../src/vehicle/Signals.cpp", "../src/vehicle/Signals.cpp", "src/vehicle/Signals.cpp")
            .map { java.io.File(it) }.first { it.exists() }
        Regex("""\{"([a-z][a-z0-9_]*)",""").findAll(f.readText()).map { it.groupValues[1] }.toSet()
    }

    @Test fun everyNameTheFeedAsksIsTheBoards() {
        assertTrue(board.size > 100)                     // the table was read
        val missing = (Sig.FEED + Sig.FEED_AC).filter { it !in board && it !in Sig.NOT_BOARD }
        assertEquals("names the board does not have (light_dipped once)", emptyList<String>(), missing)
        for (n in Sig.NOT_BOARD) assertTrue("$n is the board's now: take it out of NOT_BOARD", n !in board)
    }

    @Test fun everyGraphIsFed() {
        for (m in MEASURES)
            assertTrue("${m.sig}: a graph the feed never asks for", m.sig in Sig.FEED || m.sig == Sig.WHEEL_SPREAD)
    }

    @Test fun theKeyIsOffOnlyWhenBothAreKnownAndZero() {
        // 0x60D acc 0 and on 0 after locking; unknown (a silent bus drops them) is not off
        org.junit.Assert.assertTrue(Sig.keyOff(mapOf(Sig.KEY_ON to 0.0, Sig.KEY_ACC to 0.0)))
        org.junit.Assert.assertFalse(Sig.keyOff(mapOf(Sig.KEY_ON to 0.0, Sig.KEY_ACC to 1.0)))
        org.junit.Assert.assertFalse(Sig.keyOff(mapOf(Sig.KEY_ON to 1.0, Sig.KEY_ACC to 0.0)))
        org.junit.Assert.assertFalse(Sig.keyOff(mapOf(Sig.KEY_ACC to 0.0)))
        org.junit.Assert.assertFalse(Sig.keyOff(emptyMap()))
    }

    @Test fun steeringIsTurnedOverOnce() {
        assertEquals(10f, Sig.steeringDeg(-10.0), 0f)    // the board: 10 deg left = -10
        assertEquals(-10f, Sig.steeringDeg(10.0), 0f)
        assertEquals(0f, Sig.steeringDeg(null), 0f)
        assertEquals(10f, CarFrame.state(mapOf(Sig.STEERING to -10.0), false, false).steeringDeg, 0f)
    }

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
