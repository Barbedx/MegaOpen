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
    private fun near(a: Int, b: Int) = assertTrue("$a vs $b", Math.abs(a - b) <= 1)

    @Test fun theHeightIsAShareOfTheScreensAndTheStepsAreVisible() {
        // 1920x1080: 70 % of the height 756 px -> 1210 wide, 85 % -> 1469, 100 % (96 % of the height) -> 1659
        near(1210, DoorWindow.widthPx(1920, 1080, 70))
        near(1469, DoorWindow.widthPx(1920, 1080, 85))
        near(1659, DoorWindow.widthPx(1920, 1080, 100))
        // every step at least 15 % wider than the one before
        assertTrue(DoorWindow.widthPx(1920, 1080, 85) > DoorWindow.widthPx(1920, 1080, 70) * 1.15)
        assertTrue(DoorWindow.widthPx(1920, 1080, 100) > DoorWindow.widthPx(1920, 1080, 85) * 1.1)
    }

    @Test fun neverPastTheScreen() {
        assertTrue(DoorWindow.widthPx(1920, 1080, 100) * 10 / 16 <= 1080 * 0.96f + 1)   // 16:10 inside the height
        assertTrue(DoorWindow.widthPx(600, 1024, 100) <= 600 * 0.98f)                   // a tall screen: capped by the width
        assertEquals(240, DoorWindow.widthPx(300, 200, 40))
    }
}
