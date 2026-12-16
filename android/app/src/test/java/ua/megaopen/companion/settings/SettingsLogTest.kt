package ua.megaopen.companion.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.board.BoardLog
import ua.megaopen.companion.diag.SettingsSnapshot

/**
 * The settings in the logs (owner, 2026-12-15, after a drive: "what did he change, did it
 * apply" could not be read): one line per changed key with who asked, a wall clock on every
 * `[app]` line, no secret row of the head unit's settings.
 */
class SettingsLogTest {
    @Test fun eachChangedKeyIsOneLineWithWhoAsked() {
        val before = mapOf("voiceLang" to "uk", "volume" to 100, "say_drive_handbrake" to "стоп")
        val after = mapOf("voiceLang" to "en", "volume" to 100, "rep_drive_handbrake" to 15)
        assertEquals(listOf(
            "app setting rep_drive_handbrake: (none) -> 15 (page, stored)",
            "app setting say_drive_handbrake: стоп -> (none) (page, stored)",
            "app setting voiceLang: uk -> en (page, stored)",
        ), Settings.changes(before, after, Settings.PAGE))
    }

    /** «Опитування блоків»: a block's «читати» and its identities switched, each one line, was -> now. */
    @Test fun theBlockSwitchesAreLoggedWasNow() {
        assertEquals(listOf("app setting ids_engine: (none) -> true (page, stored)", "app setting poll_indicators: (none) -> true (page, stored)"),
            Settings.changes(emptyMap(), mapOf("poll_indicators" to true, "ids_engine" to true), Settings.PAGE))
        assertEquals(listOf("app setting poll_engine_watch: true -> false (page, stored)"),
            Settings.changes(mapOf("poll_engine_watch" to true), mapOf("poll_engine_watch" to false), Settings.PAGE))
        assertTrue(Settings.Values().ids.isEmpty() && Settings.Values().pollOn.isEmpty())   // nothing chosen: the defaults
    }

    @Test fun nothingChangedSaysNothing() {
        val m = mapOf("volume" to 80)
        assertEquals(emptyList<String>(), Settings.changes(m, m, Settings.GITHUB))
    }

    @Test fun githubsCopyIsNamedAsTheSource() {
        assertEquals(listOf("app setting pre: false -> true (github, stored)"),
            Settings.changes(mapOf("pre" to false), mapOf("pre" to true), Settings.GITHUB))
    }

    @Test fun pairingAndNetworkValuesAreNeverShown() {
        val l = Settings.changes(mapOf("routeTopic" to "mo-abc123secret"), mapOf("routeTopic" to "mo-zzz999secret", "host" to "192.168.1.20"), Settings.PAGE)
        assertEquals(listOf("app setting host: (none) -> (hidden) (page, stored)",
            "app setting routeTopic: (hidden) -> (hidden) (page, stored)"), l)
        assertFalse(l.joinToString().contains("secret"))
    }

    @Test fun aLongValueIsCut() {
        val l = Settings.changes(emptyMap(), mapOf("gfx" to "x".repeat(200)), Settings.PAGE).single()
        assertTrue(l, l.length < 120)
        assertTrue(l, l.contains("…"))
    }

    @Test fun boardLinesCarryTheWallClockAndFitTheBoard() {
        val l = BoardLog.line("y".repeat(300) + "\nz", 1_765_800_000_000L)
        assertTrue(l, Regex("""^\d{2}-\d{2} \d{2}:\d{2}:\d{2} y""").containsMatchIn(l))
        assertEquals(BoardLog.MAX, l.length)
        assertEquals(BoardLog.STAMP_LEN, l.indexOf('y'))
        assertFalse(BoardLog.line("a\nb", 0).contains('\n'))
    }

    @Test fun secretRowsOfTheHeadUnitAreHiddenButAChangeShows() {
        val id = SettingsSnapshot.hide("android_id", "3e508978d58e1020")
        assertTrue(id, Regex("""^<hidden #[0-9a-f]{4}>$""").matches(id))
        assertEquals(id, SettingsSnapshot.hide("android_id", "3e508978d58e1020"))
        assertTrue(id != SettingsSnapshot.hide("android_id", "0000000000000001"))
        assertEquals(id, SettingsSnapshot.hide("android_id", id))                       // a stored hidden value stays
        assertTrue(SettingsSnapshot.hide("config_update_certificate", "MIID4TCCAsmgAwIBAgIJ").startsWith("<hidden"))
        assertTrue(SettingsSnapshot.hide("pubkey_blacklist", "410f3636").startsWith("<hidden"))
        assertTrue(SettingsSnapshot.hide("wifi_ssid", "HomeNet").startsWith("<hidden"))
        // the rest as it is
        assertEquals("237", SettingsSnapshot.hide("screen_brightness", "237"))
        assertEquals("null", SettingsSnapshot.hide("android_id", "null"))
        assertEquals("", SettingsSnapshot.hide("android_id", ""))
    }
}
