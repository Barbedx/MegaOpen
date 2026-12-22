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

    // The log line that says where a cover stopped on the head unit (owner, 2026-12-22).
    @Test fun theTrackLineSaysHowFarTheCoverGot() {
        val np = NowPlaying("Spotify", "com.spotify.music", "Sudno", "Molchat Doma", "Etazhi", true, 0, 0, 1f, 0, null)
        assertEquals("media: Spotify: \"Sudno\" / \"Molchat Doma\" / \"Etazhi\"; picture: none (the session gives no bitmap and no address)",
            MediaDiag.trackLine(np, "", emptyList()))
        assertEquals("media: Spotify: \"Sudno\" / \"Molchat Doma\" / \"Etazhi\"; picture: none (the session gives no bitmap, only ART_URI, ALBUM_ART_URI)",
            MediaDiag.trackLine(np, "", listOf("ART_URI", "ALBUM_ART_URI")))
        assertTrue(MediaDiag.trackLine(np, "ALBUM_ART 640x640", emptyList()).endsWith("picture: ALBUM_ART 640x640, not converted"))
        val cover = Cover(ByteArray(Cover.BYTES))
        assertTrue(MediaDiag.trackLine(np.copy(cover = cover), "ALBUM_ART 640x640", emptyList())
            .endsWith("picture: ALBUM_ART 640x640 -> cover ${cover.hash}"))
    }
}
