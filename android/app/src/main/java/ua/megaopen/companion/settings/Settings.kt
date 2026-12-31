package ua.megaopen.companion.settings

import android.content.Context
import androidx.datastore.core.DataMigration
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
import ua.megaopen.carview.gfx.DeviceClass
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.Learned
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.itpms.ItpmsConfig
import ua.megaopen.companion.route.NavApp
import ua.megaopen.companion.route.Ntfy
import ua.megaopen.companion.ui.overview.BlockSets

private val Context.store: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    produceMigrations = { ctx -> listOf(CarLook.migration(ctx), itpmsMigration, wayMigration) },
)

/**
 * The tyre config's format mark (key `itpmsCfgV`). The store cannot tell a default learnKm from a
 * chosen one (a save writes all three values), so the 2.0 step moves the old default 10 to 5 once
 * and writes the mark; a 10 set by hand after that stays. Absent mark = before 2.0.
 */
internal val itpmsMigration = object : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) = (currentData[Settings.ITPMS_CFG_V] ?: 0) < Settings.ITPMS_CFG_NOW
    override suspend fun migrate(currentData: Preferences): Preferences = currentData.toMutablePreferences().also { Settings.migrateItpms(it) }
    override suspend fun cleanUp() {}
}

/**
 * 2.0: the board is on USB only (docs/design/megaopen-2.0.md §14, decision 3), so the 1.x way-in
 * settings go: `connMode` (USB / Bluetooth / WiFi), `host` (the WiFi address), `bleAddress` and
 * `bleName` (the Bluetooth board). Whatever they held, the app now looks on USB.
 */
internal val wayMigration = object : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) = Settings.WAY_KEYS.any { currentData.contains(it) }
    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData.toMutablePreferences().also { p -> Settings.WAY_KEYS.forEach { p.remove(it) } }
    override suspend fun cleanUp() {}
}

/** Every setting the owner makes in the app, one DataStore, read as a StateFlow. */
class Settings(ctx: Context, scope: CoroutineScope) {
    data class Values(
        val loaded: Boolean = false,
        /** Say the board's alerts. The service runs while this is on. */
        val voiceOn: Boolean = true,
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
        /** «Яскравість екрана» (screen/ScreenBrightness): the head unit's screen by the light outside and the dash dimmer. */
        val screenAuto: Boolean = true,
        /** The car view (car/CarLook.kt). */
        val car: CarLook = CarLook(),
        /** The 3D graphics the user chose (key `gfx`, one JSON line; docs/design/companion-graphics.md §2). Nothing stored: Auto. */
        val gfx: GfxConfig = GfxConfig(),
        /** The device's graphics class as measured (key `gfx_class`); null: not yet, measure it. */
        val gfxClass: DeviceClass.Stored? = null,
        /** The level «Авто» found on this unit (key `gfx_auto`); null: nothing yet, the class's guess. */
        val gfxAuto: Learned? = null,
        /** The tyre check's thresholds and learning km (itpms/). */
        val itpms: ItpmsConfig = ItpmsConfig(),
        /**
         * «Маршрут з телефону» (route/ShareRoute, docs/design/share-route.md): listen to the ntfy
         * topic [routeTopic] and open each shared route in [routeApp] (route/NavApp key). The
         * three are this device's own (SettingsFile.DEVICE_KEYS): the topic pairs the phone with
         * this head unit and never leaves it.
         */
        val routeOn: Boolean = false,
        val routeTopic: String = "",
        val routeApp: String = "auto",
        /** The round street map over the 3D car, and north up instead of the way up (docs/design/street-map.md); this device's own. */
        val mapMini: Boolean = true,
        val mapNorth: Boolean = false,
        /** The overview's deck (ui/overview/BlockSets). */
        val overview: OverviewPrefs = OverviewPrefs(),
        /**
         * «OBD-міст» (diag/ElmPipe): an ELM327 on 127.0.0.1:35000 for the head unit's apps.
         * This device's own (SettingsFile.DEVICE_KEYS).
         */
        val obdOn: Boolean = false,
        /**
         * «Фонове читання» (owner 2026-12-17): the owner's «читати» per poll source
         * (diag/poll/PollConfig.IDS, keys `poll_<id>`); a source not in it has its default
         * (PollConfig: the engine and the climate on, the rest off).
         */
        val pollOn: Map<String, Boolean> = emptyMap(),
        /**
         * The blocks whose identities (`2180` part numbers, `2181` the VIN, `2184` traceability,
         * a block's `21 80`) are read and written (keys `ids_<block>`): none by default.
         */
        val ids: Set<String> = emptySet(),
    ) {
        fun repeatOf(sig: String, default: Int) = repeat[sig] ?: default
    }

    private val store = ctx.applicationContext.store

    val values: StateFlow<Values> = store.data.map { read(it) }.stateIn(scope, SharingStarted.Eagerly, Values())

    private fun read(p: Preferences): Values {
        val off = HashSet<String>()
        val say = HashMap<String, String>()
        val rep = HashMap<String, Int>()
        val poll = HashMap<String, Boolean>()
        val ids = HashSet<String>()
        for ((k, v) in p.asMap()) {
            if (k.name.startsWith(POLL) && v is Boolean) poll[k.name.removePrefix(POLL)] = v
            if (k.name.startsWith(IDS) && v == true) ids += k.name.removePrefix(IDS)
            if (k.name.startsWith(REP) && v is Int) rep[k.name.removePrefix(REP)] = v
            if (k.name.startsWith(OFF) && v == true) off += k.name.removePrefix(OFF)
            if (k.name.startsWith(SAY) && v is String && v.isNotBlank()) say[k.name.removePrefix(SAY)] = v
        }
        return Values(
            loaded = true,
            voiceOn = p[VOICE_ON] ?: true,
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
            screenAuto = p[SCREEN_AUTO] ?: true,
            pollOn = poll,
            ids = ids,
            car = CarLook.read(p),
            gfx = GfxConfig.decode(p[GFX]),
            gfxClass = DeviceClass.Stored.decode(p[GFX_CLASS]),
            gfxAuto = Learned.decode(p[GFX_AUTO]),
            itpms = ItpmsConfig(
                watchPct = p[ITPMS_WATCH] ?: ItpmsConfig.DEFAULT_WATCH_PCT,
                lowPct = p[ITPMS_LOW] ?: ItpmsConfig.DEFAULT_LOW_PCT,
                learnKm = p[ITPMS_LEARN_KM] ?: ItpmsConfig.DEFAULT_LEARN_KM,
            ).sane(),
            routeOn = p[ROUTE_ON] ?: false,
            routeTopic = p[ROUTE_TOPIC] ?: "",
            routeApp = p[ROUTE_APP] ?: "auto",
            overview = OverviewPrefs(BlockSets.parse(p[OVERVIEW_SETS])),
            obdOn = p[OBD_ON] ?: false,
            mapMini = p[MAP_MINI] ?: true,
            mapNorth = p[MAP_NORTH] ?: false,
        )
    }

    /**
     * Where each change is told (AppGraph: the board's log and the app's own, so the logs show
     * what was changed and whether it applied): one line per key,
     * `app setting <key>: <was> -> <now> (<from>, stored)`, or `NOT stored` with the error.
     */
    @Volatile var log: (String) -> Unit = {}

    /** One write; [from] says who asked ([PAGE], [GITHUB], [UPDATE], [MEASURED]). */
    private suspend fun edit(from: String = PAGE, f: (MutablePreferences) -> Unit) {
        var before: Map<String, Any?> = emptyMap()
        var after: Map<String, Any?> = emptyMap()
        try {
            store.edit { before = names(it); f(it); after = names(it) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("app setting NOT stored ($from): ${e.javaClass.simpleName} ${e.message ?: ""}".trim())
            throw e
        }
        changes(before, after, from).forEach { log(it) }
    }

    suspend fun setVoiceOn(v: Boolean) = edit { it[VOICE_ON] = v }
    suspend fun setAutostart(v: Boolean) = edit { it[AUTOSTART] = v }
    suspend fun setVoiceLang(v: String) = edit { it[LANG] = v }
    suspend fun setVolume(v: Int) = edit { it[VOLUME] = v.coerceIn(0, 100) }
    suspend fun setOthers(v: Boolean) = edit { it[OTHERS] = v }
    suspend fun setPre(v: Boolean) = edit { it[PRE] = v }
    suspend fun setAlertOn(sig: String, on: Boolean) = edit { it[booleanPreferencesKey(OFF + sig)] = !on }
    suspend fun setPhrase(sig: String, v: String) = edit { it[stringPreferencesKey(SAY + sig)] = v.trim() }
    suspend fun setPendingTag(v: String) = edit(UPDATE) { it[PENDING] = v }
    suspend fun setRepeat(sig: String, seconds: Int) = edit { it[intPreferencesKey(REP + sig)] = seconds.coerceIn(0, 600) }
    suspend fun setNotify(v: Boolean) = edit { it[NOTIFY] = v }
    suspend fun setWindow(v: Boolean) = edit { it[WINDOW] = v }
    suspend fun setScreenAuto(v: Boolean) = edit { it[SCREEN_AUTO] = v }
    /** «Фонове читання»: [id]'s «читати» (a PollConfig id). */
    suspend fun setPollOn(id: String, v: Boolean) = edit { it[booleanPreferencesKey(POLL + id)] = v }
    /** «Фонове читання»: [block]'s identities read and written, or not. */
    suspend fun setIds(block: String, v: Boolean) = edit { it[booleanPreferencesKey(IDS + block)] = v }
    suspend fun setCar(v: CarLook) = edit { CarLook.write(v, it) }
    suspend fun setGfx(v: GfxConfig) = edit { it[GFX] = v.encode() }
    suspend fun setGfxClass(v: DeviceClass.Stored) = edit(MEASURED) { it[GFX_CLASS] = v.encode() }
    suspend fun setGfxAuto(v: Learned) = edit(MEASURED) { it[GFX_AUTO] = v.encode() }
    /** The whole tyre config at once (sane values only reach the store). */
    suspend fun setItpms(c: ItpmsConfig) = edit {
        val s = c.sane()
        it[ITPMS_WATCH] = s.watchPct; it[ITPMS_LOW] = s.lowPct
        it[ITPMS_LEARN_KM] = s.learnKm
    }

    /** «Маршрут з телефону» on or off; on for the first time also makes the topic ([newRouteTopic]). */
    suspend fun setRouteOn(v: Boolean) = edit {
        it[ROUTE_ON] = v
        if (v && !Ntfy.valid(it[ROUTE_TOPIC] ?: "")) it[ROUTE_TOPIC] = Ntfy.newTopic()
    }
    /** A new random topic (128 bits): the phone's Shortcut must take the new one. */
    suspend fun newRouteTopic() = edit { it[ROUTE_TOPIC] = Ntfy.newTopic() }
    suspend fun setRouteApp(v: NavApp) = edit { it[ROUTE_APP] = v.key }
    suspend fun setObdOn(v: Boolean) = edit { it[OBD_ON] = v }
    suspend fun setMapMini(v: Boolean) = edit { it[MAP_MINI] = v }
    suspend fun setMapNorth(v: Boolean) = edit { it[MAP_NORTH] = v }

    /**
     * The overview's block sets that show, in this order (ids of BlockSets.ALL). Unknown ids
     * and repeats are dropped; an empty list reads back as BlockSets.DEFAULT.
     */
    suspend fun setOverviewSets(ids: List<String>) = edit { it[OVERVIEW_SETS] = BlockSets.encode(ids) }

    /**
     * Every setting the app file carries (settings/SettingsFile.kt) from [v], in one edit: the
     * alerts' off/phrase/repeat keys and the car look's are cleared and written again, so what
     * [v] leaves out is gone. The device's own keys (tags, gfx_class, the shared route's) and
     * [Values.loaded] are not touched. Used by cloud/AppSync when it takes the board's copy.
     */
    suspend fun replace(v: Values) = edit(GITHUB) { p ->
        p.asMap().keys.filter { k -> listOf(OFF, SAY, REP, POLL, IDS, "car_").any { k.name.startsWith(it) } }.forEach { p.remove(it) }
        p[VOICE_ON] = v.voiceOn; p[AUTOSTART] = v.autostart
        p[LANG] = v.voiceLang; p[VOLUME] = v.volume.coerceIn(0, 100); p[OTHERS] = v.others; p[PRE] = v.pre
        p[NOTIFY] = v.notify; p[WINDOW] = v.window; p[SCREEN_AUTO] = v.screenAuto
        for ((id, on) in v.pollOn) p[booleanPreferencesKey(POLL + id)] = on
        for (b in v.ids) p[booleanPreferencesKey(IDS + b)] = true
        for (sig in v.off) p[booleanPreferencesKey(OFF + sig)] = true
        for ((sig, s) in v.phrases) if (s.isNotBlank()) p[stringPreferencesKey(SAY + sig)] = s.trim()
        for ((sig, s) in v.repeat) p[intPreferencesKey(REP + sig)] = s.coerceIn(0, 600)
        CarLook.write(v.car, p)
        p[GFX] = v.gfx.encode()
        val t = v.itpms.sane()
        p[ITPMS_WATCH] = t.watchPct; p[ITPMS_LOW] = t.lowPct; p[ITPMS_LEARN_KM] = t.learnKm
        p[OVERVIEW_SETS] = BlockSets.encode(v.overview.sets)
    }

    /** The install went through: the pending tag is this install's now. */
    suspend fun settleTag() = edit(UPDATE) {
        val t = it[PENDING] ?: ""
        if (t.isNotEmpty()) {
            it[TAG] = t
            it[PENDING] = ""
        }
    }

    internal companion object {
        /** Who asked for a write ([log]): the app's pages, GitHub's copy (AppSync), an update's tags, a measurement. */
        const val PAGE = "page"
        const val GITHUB = "github"
        const val UPDATE = "update"
        const val MEASURED = "measured"

        /** Values that pair this device with something or point at the owner's network: said as changed, never shown. */
        private val HIDDEN_KEYS = setOf("routeTopic", "host", "bleAddress")
        private const val VALUE_MAX = 60

        private fun names(p: Preferences): Map<String, Any?> = p.asMap().mapKeys { it.key.name }

        /** One line per key that [after] holds differently from [before] (added, changed, removed), by key. Pure. */
        fun changes(before: Map<String, Any?>, after: Map<String, Any?>, from: String): List<String> =
            (before.keys + after.keys).sorted().mapNotNull { k ->
                val a = before[k]
                val b = after[k]
                if (a == b) null else "app setting $k: ${show(k, a)} -> ${show(k, b)} ($from, stored)"
            }

        private fun show(k: String, v: Any?): String = when {
            v == null -> "(none)"
            k in HIDDEN_KEYS -> "(hidden)"
            else -> v.toString().replace('\n', ' ').let { if (it.length > VALUE_MAX) it.take(VALUE_MAX) + "…" else it }
        }

        /** The mark the tyre config is at: 2 = learnKm default 5 (was 10). */
        const val ITPMS_CFG_NOW = 2
        val ITPMS_CFG_V = intPreferencesKey("itpmsCfgV")

        /** The one step to [ITPMS_CFG_NOW]: a stored learnKm of 10 (the old default) becomes 5; any other value stays. */
        fun migrateItpms(p: MutablePreferences) {
            if (p[ITPMS_LEARN_KM] == ItpmsConfig.OLD_DEFAULT_LEARN_KM) p[ITPMS_LEARN_KM] = ItpmsConfig.DEFAULT_LEARN_KM
            p[ITPMS_CFG_V] = ITPMS_CFG_NOW
        }

        val VOICE_ON = booleanPreferencesKey("voiceOn")
        /** The 1.x way-in keys, dropped by [wayMigration]; never read or written. */
        val WAY_KEYS = listOf("host", "connMode", "bleAddress", "bleName").map { stringPreferencesKey(it) }
        val AUTOSTART = booleanPreferencesKey("autostart")
        val LANG = stringPreferencesKey("voiceLang")
        val VOLUME = intPreferencesKey("volume")
        val OTHERS = booleanPreferencesKey("others")
        val PRE = booleanPreferencesKey("pre")
        val TAG = stringPreferencesKey("installedTag")
        val PENDING = stringPreferencesKey("pendingTag")
        val NOTIFY = booleanPreferencesKey("notify")
        val WINDOW = booleanPreferencesKey("window")
        val SCREEN_AUTO = booleanPreferencesKey("screenAuto")
        val ITPMS_WATCH = doublePreferencesKey("itpmsWatchPct")
        val ITPMS_LOW = doublePreferencesKey("itpmsLowPct")
        val ITPMS_LEARN_KM = intPreferencesKey("itpmsLearnKm")
        val OVERVIEW_SETS = stringPreferencesKey("overview_sets")
        val GFX = stringPreferencesKey("gfx")
        val GFX_CLASS = stringPreferencesKey("gfx_class")
        val GFX_AUTO = stringPreferencesKey("gfx_auto")
        val ROUTE_ON = booleanPreferencesKey("routeOn")
        val ROUTE_TOPIC = stringPreferencesKey("routeTopic")
        val ROUTE_APP = stringPreferencesKey("routeApp")
        val OBD_ON = booleanPreferencesKey("obdBridge")
        val MAP_MINI = booleanPreferencesKey("map_mini")
        val MAP_NORTH = booleanPreferencesKey("map_north")
        const val OFF = "off_"
        const val SAY = "say_"
        const val REP = "rep_"
        const val POLL = "poll_"
        const val IDS = "ids_"
    }
}

/**
 * The overview's settings. [sets]: the block sets shown, in order, never empty (BlockSets.parse
 * gives BlockSets.DEFAULT for nothing stored or nothing known). Key `overview_sets`, a comma
 * list ("trip,tyres,engine,climate").
 */
data class OverviewPrefs(val sets: List<String> = BlockSets.DEFAULT)
