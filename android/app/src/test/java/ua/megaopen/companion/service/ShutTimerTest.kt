package ua.megaopen.companion.service

import org.junit.Assert.assertEquals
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

class DoorWindowSizeTest {
    @Test fun sizeFollowsTheSettingAndStaysOnScreen() {
        // 1920x1080: the base is 1728
        assertEquals(1641, DoorWindow.widthPx(1920, 1080, 100))      // 0.95
        assertEquals(1693, DoorWindow.widthPx(1920, 1080, 120))      // capped at 0.98
        assertEquals(902, DoorWindow.widthPx(1920, 1080, 55))        // about the first version (0.55 of the base)
        assertTrue(DoorWindow.widthPx(1920, 1080, 120) * 10 / 16 < 1080)   // 16:10 still fits the height
        assertEquals(240, DoorWindow.widthPx(300, 200, 40))
    }
}
