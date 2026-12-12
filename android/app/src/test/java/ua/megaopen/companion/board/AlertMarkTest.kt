package ua.megaopen.companion.board

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertMarkTest {
    @Test fun aReplayAfterAReconnectSaysOnlyWhatWasMissed() {
        val m = AlertMark(30_000)
        assertTrue(m.take(1, 0, 10_000))
        // the link drops; alert 2 rises; on HELLO the board sends 1 and 2 again
        assertFalse(m.take(1, 9_000, 19_000))
        assertTrue(m.take(2, 3_000, 19_000))
        assertFalse(m.take(2, 4_000, 20_000))          // the same alert by WiFi too
    }

    @Test fun anOldAlertIsNotSaidButMarked() {
        val m = AlertMark(30_000)
        assertFalse(m.take(5, 31_000, 100_000))
        assertFalse(m.take(5, 0, 100_000))
        assertTrue(m.take(6, 0, 100_000))
    }

    @Test fun aRebootStartsTheNumbersAgain() {
        val m = AlertMark(30_000)
        assertTrue(m.take(7, 0, 500_000))
        assertTrue(m.take(1, 0, 4_000))                // upMs went down: a new boot
        m.forget()
        assertTrue(m.take(1, 0, 9_000_000))            // another board
    }
}
