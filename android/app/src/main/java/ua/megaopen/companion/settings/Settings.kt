package ua.megaopen.companion.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import ua.megaopen.companion.itpms.ItpmsConfig

private val Context.store: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Every setting the owner makes in the app, one DataStore, read as a StateFlow. */
class Settings(ctx: Context, scope: CoroutineScope) {
    data class Values(
        val loaded: Boolean = false,
        /** Say the board's alerts. The service runs while this is on. */
        val voiceOn: Boolean = true,
        /** Empty: find the board on WiFi (mDNS, then the hotspot's addresses). */
        val host: String = "",
        /** Which ways to the board the app tries. */
        val connMode: ConnMode = ConnMode.Auto,
        /** The board on Bluetooth, chosen once in the picker: its address, "" for none. */
        val bleAddress: String = "",
        val bleName: String = "",
        val autostart: Boolean = true,
        /** "uk", "en" or "" (the system's). */
        val voiceLang: String = "uk",
        val volume: Int = 100,
        /** Alerts the app has no phrase for: said with the board's text. */
        // Off by default: a rule of the owner's is a popup (a gear on every
        // shift), not something to say. The three warnings are said regardless.
        val others: Boolean = false,
        /** Updates: the rc channel. */
        val pre: Boolean = false,
        /** The release this install came from, "" when put on by hand. */
        val installedTag: String = "",
        val pendingTag: String = "",
        val off: Set<String> = emptySet(),
        val phrases: Map<String, String> = emptyMap(),
        /** Seconds between repeats while an alert's condition lasts; 0 = said once. Unset: the alert's default. */
        val repeat: Map<String, Int> = emptyMap(),
        /** An Android notification with each alert, there while it lasts. */
        val notify: Boolean = true,
        /** Each alert (a rule's popup too) as a window over the other apps for a moment. */
        val window: Boolean = true,
        /** The tyre check's thresholds, learning km, reminder interval and voice (itpms/). */
        val itpms: ItpmsConfig = ItpmsConfig(),
    ) {
        fun repeatOf(sig: String, default: Int) = repeat[sig] ?: default
    }

    private val store = ctx.applicationContext.store

    val values: StateFlow<Values> = store.data.map { read(it) }.stateIn(scope, SharingStarted.Eagerly, Values())

    private fun read(p: Preferences): Values {
        val off = HashSet<String>()
        val say = HashMap<String, String>()
        val rep = HashMap<String, Int>()
        for ((k, v) in p.asMap()) {
            if (k.name.startsWith(REP) && v is Int) rep[k.name.removePrefix(REP)] = v
            if (k.name.startsWith(OFF) && v == true) off += k.name.removePrefix(OFF)
            if (k.name.startsWith(SAY) && v is String && v.isNotBlank()) say[k.name.removePrefix(SAY)] = v
        }
        return Values(
            loaded = true,
            voiceOn = p[VOICE_ON] ?: true,
            host = p[HOST] ?: "",
            connMode = ConnMode.of(p[CONN_MODE]),
            bleAddress = p[BLE_ADDRESS] ?: "",
            bleName = p[BLE_NAME] ?: "",
            autostart = p[AUTOSTART] ?: true,
            voiceLang = p[LANG] ?: "uk",
            volume = p[VOLUME] ?: 100,
            others = p[OTHERS] ?: false,
            pre = p[PRE] ?: false,
            installedTag = p[TAG] ?: "",
            pendingTag = p[PENDING] ?: "",
            off = off,
            phrases = say,
            repeat = rep,
            notify = p[NOTIFY] ?: true,
            window = p[WINDOW] ?: true,
            itpms = ItpmsConfig(
                watchPct = p[ITPMS_WATCH] ?: ItpmsConfig.DEFAULT_WATCH_PCT,
                lowPct = p[ITPMS_LOW] ?: ItpmsConfig.DEFAULT_LOW_PCT,
                learnKm = p[ITPMS_LEARN_KM] ?: ItpmsConfig.DEFAULT_LEARN_KM,
                remindMin = p[ITPMS_REMIND_MIN] ?: ItpmsConfig.DEFAULT_REMIND_MIN,
                voice = p[TYRE_VOICE] ?: true,
            ).sane(),
        )
    }

    private suspend fun edit(f: (MutablePreferences) -> Unit) { store.edit { f(it) } }

    suspend fun setVoiceOn(v: Boolean) = edit { it[VOICE_ON] = v }
    suspend fun setHost(v: String) = edit { it[HOST] = v.trim() }
    suspend fun setConnMode(v: ConnMode) = edit { it[CONN_MODE] = v.key }
    suspend fun setBleBoard(address: String, name: String) = edit { it[BLE_ADDRESS] = address; it[BLE_NAME] = name }
    suspend fun setAutostart(v: Boolean) = edit { it[AUTOSTART] = v }
    suspend fun setVoiceLang(v: String) = edit { it[LANG] = v }
    suspend fun setVolume(v: Int) = edit { it[VOLUME] = v.coerceIn(0, 100) }
    suspend fun setOthers(v: Boolean) = edit { it[OTHERS] = v }
    suspend fun setPre(v: Boolean) = edit { it[PRE] = v }
    suspend fun setAlertOn(sig: String, on: Boolean) = edit { it[booleanPreferencesKey(OFF + sig)] = !on }
    suspend fun setPhrase(sig: String, v: String) = edit { it[stringPreferencesKey(SAY + sig)] = v.trim() }
    suspend fun setPendingTag(v: String) = edit { it[PENDING] = v }
    suspend fun setRepeat(sig: String, seconds: Int) = edit { it[intPreferencesKey(REP + sig)] = seconds.coerceIn(0, 600) }
    suspend fun setNotify(v: Boolean) = edit { it[NOTIFY] = v }
    suspend fun setWindow(v: Boolean) = edit { it[WINDOW] = v }
    /** The whole tyre config at once (sane values only reach the store). */
    suspend fun setItpms(c: ItpmsConfig) = edit {
        val s = c.sane()
        it[ITPMS_WATCH] = s.watchPct; it[ITPMS_LOW] = s.lowPct
        it[ITPMS_LEARN_KM] = s.learnKm; it[ITPMS_REMIND_MIN] = s.remindMin
        it[TYRE_VOICE] = s.voice
    }

    /** The install went through: the pending tag is this install's now. */
    suspend fun settleTag() = edit {
        val t = it[PENDING] ?: ""
        if (t.isNotEmpty()) {
            it[TAG] = t
            it[PENDING] = ""
        }
    }

    private companion object {
        val VOICE_ON = booleanPreferencesKey("voiceOn")
        val HOST = stringPreferencesKey("host")
        val CONN_MODE = stringPreferencesKey("connMode")
        val BLE_ADDRESS = stringPreferencesKey("bleAddress")
        val BLE_NAME = stringPreferencesKey("bleName")
        val AUTOSTART = booleanPreferencesKey("autostart")
        val LANG = stringPreferencesKey("voiceLang")
        val VOLUME = intPreferencesKey("volume")
        val OTHERS = booleanPreferencesKey("others")
        val PRE = booleanPreferencesKey("pre")
        val TAG = stringPreferencesKey("installedTag")
        val PENDING = stringPreferencesKey("pendingTag")
        val NOTIFY = booleanPreferencesKey("notify")
        val WINDOW = booleanPreferencesKey("window")
        val TYRE_VOICE = booleanPreferencesKey("tyreVoice")
        val ITPMS_WATCH = doublePreferencesKey("itpmsWatchPct")
        val ITPMS_LOW = doublePreferencesKey("itpmsLowPct")
        val ITPMS_LEARN_KM = intPreferencesKey("itpmsLearnKm")
        val ITPMS_REMIND_MIN = intPreferencesKey("itpmsRemindMin")
        const val OFF = "off_"
        const val SAY = "say_"
        const val REP = "rep_"
    }
}

/** The ways to the board the app tries, in this order: USB, Bluetooth, WiFi. */
enum class ConnMode(val key: String, val usb: Boolean, val ble: Boolean, val wifi: Boolean) {
    Auto("auto", true, true, true),
    Usb("usb", true, false, false),
    Ble("ble", false, true, false),
    Wifi("wifi", false, false, true);

    companion object {
        fun of(key: String?): ConnMode = entries.firstOrNull { it.key == key } ?: Auto
    }
}
