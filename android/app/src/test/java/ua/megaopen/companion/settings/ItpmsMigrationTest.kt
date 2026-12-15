package ua.megaopen.companion.settings

import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.itpms.ItpmsConfig

/** The 2.0 step: the old default learnKm 10 becomes 5 once; a chosen value stays; the mark stops a second move. */
class ItpmsMigrationTest {
    private val key = Settings.ITPMS_LEARN_KM

    @Test fun anOldDefaultTenMovesToFiveOnce() {
        val p = mutablePreferencesOf(key to 10)
        assertTrue(runBlocking { itpmsMigration.shouldMigrate(p) })
        Settings.migrateItpms(p)
        assertEquals(5, p[key])
        assertEquals(Settings.ITPMS_CFG_NOW, p[Settings.ITPMS_CFG_V])
        assertFalse(runBlocking { itpmsMigration.shouldMigrate(p) })
    }

    @Test fun aValueTheOwnerChoseStays() {
        for (km in listOf(20, 30, 7)) {
            val p = mutablePreferencesOf(key to km)
            Settings.migrateItpms(p)
            assertEquals(km, p[key])
        }
    }

    @Test fun aTenSetAfterTheStepIsKept() {
        val p = mutablePreferencesOf(key to 10)
        Settings.migrateItpms(p)
        p[key] = 10                                   // the owner picks 10 by hand later
        assertFalse(runBlocking { itpmsMigration.shouldMigrate(p) })
        assertEquals(10, p[key])
    }

    @Test fun nothingStoredStaysAbsentAndReadsTheNewDefault() {
        val p = mutablePreferencesOf()
        Settings.migrateItpms(p)
        assertEquals(null, p[key])
        assertEquals(5, ItpmsConfig.DEFAULT_LEARN_KM)
    }

    @Test fun anOldFileWithTenMovesButANewOneKeepsIt() {
        val b = Settings.Values(loaded = true)
        assertEquals(5, SettingsFile.decode("""{"v":1,"itpms":{"learnKm":10}}""", b)!!.itpms.learnKm)
        assertEquals(20, SettingsFile.decode("""{"v":1,"itpms":{"learnKm":20}}""", b)!!.itpms.learnKm)
        assertEquals(10, SettingsFile.decode("""{"v":2,"itpms":{"learnKm":10}}""", b)!!.itpms.learnKm)
    }
}
