package ua.megaopen.companion.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShutTimerTest {
    @Test fun armsOnceWhileTheDoorsStayShut() {
        val t = ShutTimer()
        assertTrue(t.shut())          // open → shut: start the 2 s
        repeat(50) { assertFalse(t.shut()) }   // frames every 100 ms must not push it back
    }

    @Test fun anOpenDoorRearmsForTheNextShut() {
        val t = ShutTimer()
        assertTrue(t.shut())
        t.open()
        assertTrue(t.shut())
    }

    @Test fun afterTheWindowClosedItArmsAgain() {
        val t = ShutTimer()
        assertTrue(t.shut())
        t.reset()
        assertTrue(t.shut())
    }
}

class DoorWindowWantedTest {
    @Test fun notOverOurOwnScreens() {
        assertTrue(DoorWindow.wanted(enabled = true, ownScreenShown = false, speedKmh = 0f))
        assertFalse(DoorWindow.wanted(enabled = true, ownScreenShown = true, speedKmh = 0f))
        assertFalse(DoorWindow.wanted(enabled = false, ownScreenShown = false, speedKmh = 0f))
    }

    @Test fun notWhileMoving() {
        assertTrue(DoorWindow.wanted(enabled = true, ownScreenShown = false, speedKmh = 4.9f))
        assertFalse(DoorWindow.wanted(enabled = true, ownScreenShown = false, speedKmh = 5f))
        assertFalse(DoorWindow.wanted(enabled = true, ownScreenShown = false, speedKmh = 60f))
    }
}
