package ua.megaopen.companion.settings

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 2.0 step: the 1.x way-in keys (USB / Bluetooth / WiFi, the address, the Bluetooth board) go; the rest stays. */
class WayMigrationTest {
    private fun s(k: String) = stringPreferencesKey(k)

    @Test fun theOldWayKeysGoAndNothingElse() = runBlocking {
        val p = mutablePreferencesOf(s("connMode") to "wifi", s("host") to "192.168.4.1",
            s("bleAddress") to "AA:BB:CC:DD:EE:FF", s("bleName") to "MegaOpen-8428",
            booleanPreferencesKey("autostart") to false, s("voiceLang") to "en")
        assertTrue(wayMigration.shouldMigrate(p))
        val out = wayMigration.migrate(p)
        assertEquals(setOf("autostart", "voiceLang"), out.asMap().keys.map { it.name }.toSet())
        assertFalse(wayMigration.shouldMigrate(out))
    }

    @Test fun aStoreWithoutThemIsLeftAlone() = runBlocking {
        assertFalse(wayMigration.shouldMigrate(mutablePreferencesOf(s("voiceLang") to "uk")))
        assertFalse(wayMigration.shouldMigrate(mutablePreferencesOf()))
    }

    @Test fun aV2FileWithConnModeIsTakenAndTheModeIgnored() {
        val b = Settings.Values(loaded = true)
        val got = SettingsFile.decode("""{"v":2,"connMode":"ble","volume":40}""", b)
        assertEquals(b.copy(volume = 40), got)
        assertFalse(SettingsFile.encode(b).contains("connMode"))
    }
}
