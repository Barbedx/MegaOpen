package ua.megaopen.companion.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaDiagTest {
    @Test fun theAdbLinesGiveTheAccessToOurListener() {
        val s = MediaDiag.adbCommands("ua.megaopen.companion", "ua.megaopen.companion/ua.megaopen.companion.media.MediaListener")
        assertTrue(s.contains("appops set ua.megaopen.companion ACCESS_RESTRICTED_SETTINGS allow"))
        assertTrue(s.contains("cmd notification allow_listener ua.megaopen.companion/ua.megaopen.companion.media.MediaListener"))
        assertTrue(s.contains("enabled_notification_listeners"))
    }

    @Test fun sessionsAndTimes() {
        assertEquals("0", MediaDiag.sessionsText(emptyList()))
        assertEquals("2: com.spotify.music, com.syu.music", MediaDiag.sessionsText(listOf("com.spotify.music", "com.syu.music")))
        assertEquals("1:23 / 3:45", MediaDiag.timeText(83_000, 225_000))
        assertEquals("3:45 / 3:45", MediaDiag.timeText(999_000, 225_000))   // never past the end
        assertEquals("0:07", MediaDiag.timeText(7_500, 0))
        assertEquals("", MediaDiag.timeText(0, 0))
    }
}
