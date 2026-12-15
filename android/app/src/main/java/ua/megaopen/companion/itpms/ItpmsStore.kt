package ua.megaopen.companion.itpms

import android.content.SharedPreferences

/** The learned data on the device (SharedPreferences "itpms"); the format is [ItpmsAuto.encode]. */
class ItpmsStore(private val prefs: SharedPreferences) {
    fun load(): ItpmsAuto.Saved = ItpmsAuto.decode(prefs.getString(KEY, null))
    fun save(s: ItpmsAuto.Saved) { prefs.edit().putString(KEY, ItpmsAuto.encode(s)).apply() }

    private companion object { const val KEY = "saved" }
}
