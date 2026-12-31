package ua.megaopen.companion.diag

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import ua.megaopen.companion.board.BoardLog
import ua.megaopen.companion.car.gfx.GfxTest
import java.io.File

/**
 * The head unit's Android settings (System, Secure, Global) into the app's own
 * log, to find what its own modes write (DUDU7's «deep dark», its brightness
 * levels) without adb in the car:
 *  - once a run, at the first connection, what changed since the last snapshot
 *    this app saw (the first time: everything);
 *  - every row on [full] (the «Знімок налаштувань» button), then the app's graphics
 *    (companion-graphics.md §5: the stored `gfx` JSON, the device class, the last graphics test);
 *  - each change while the app runs, as it happens (`set <table> <key>: old -> new`).
 * What Android refuses this app to read is said as a count, never guessed.
 * Lines: `settings ...`, packed to [BoardLog.TEXT_MAX].
 */
class SettingsSnapshot(
    private val ctx: Context,
    private val log: BoardLog,
    private val settings: ua.megaopen.companion.settings.Settings,
) {
    /** The app's own writes (the screen's brightness, several a second on its way): known, not said. */
    var quiet: (key: String, value: String) -> Boolean = { _, _ -> false }

    private class Table(val name: String, val uri: Uri)

    private val tables = listOf(
        Table("system", Settings.System.CONTENT_URI),
        Table("secure", Settings.Secure.CONTENT_URI),
        Table("global", Settings.Global.CONTENT_URI),
    )
    private val file = File(ctx.filesDir, "settings-snapshot.json")
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var known: Map<String, String> = emptyMap()
    private var watching = false

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            val segs = uri?.pathSegments ?: return
            if (segs.size < 2) return
            val table = segs[0]
            val key = segs.last()
            val now = readOne(table, key) ?: return
            val id = "$table/$key"
            val was = known[id]
            if (was == now) return
            known = known + (id to now)
            if (table == "system" && quiet(key, now)) return
            log.say("settings set $table $key: ${cut(was ?: "(none)")} -> ${cut(now)}")
        }
    }

    /** Follow the changes. On the main thread. */
    fun start() {
        if (watching) return
        for (t in tables) {
            try { ctx.contentResolver.registerContentObserver(t.uri, true, observer) } catch (_: Exception) {}
        }
        watching = true
    }

    fun stop() {
        if (!watching) return
        try { ctx.contentResolver.unregisterContentObserver(observer) } catch (_: Exception) {}
        watching = false
    }

    /** The run's first connection: what changed since the last snapshot (all of it the first time). Off the main thread. */
    fun onConnect() {
        val (now, notes) = read()
        // a snapshot stored before the rows were hidden: hidden the same way, so no secret leaves as a "was"
        val before = load()?.mapValues { (k, v) -> hide(k.substringAfter('/'), v) }
        known = now
        save(now)
        if (before == null) {
            say("settings: first snapshot, ${now.size} rows; ${notes.joinToString(", ")}", now)
            return
        }
        val changed = now.filter { (k, v) -> before[k] != v }
        val gone = before.keys - now.keys
        log.say("settings: ${now.size} rows, ${changed.size} changed and ${gone.size} gone since the last snapshot; ${notes.joinToString(", ")}")
        pack(changed.map { (k, v) -> "$k=${cut(v)} (was ${cut(before[k] ?: "none")})" })
        pack(gone.map { "$it gone" })
    }

    /** Every row, now (the button). Off the main thread. */
    fun full() {
        val (now, notes) = read()
        known = now
        save(now)
        say("settings: snapshot by hand, ${now.size} rows; ${notes.joinToString(", ")}", now)
        gfx()
    }

    /**
     * The graphics: `settings gfx {…}` (Settings.gfx as stored), `settings gfx class=…` (the
     * measured class, its GL renderer, whether it was measured on this build) and the last
     * «Тест графіки» report in short ([GfxTest.latest]).
     */
    private fun gfx() {
        val s = settings.values.value
        log.say("settings gfx ${s.gfx.encode()}".take(BoardLog.TEXT_MAX))
        val c = s.gfxClass
        log.say(if (c == null) "settings gfx class=unknown (not measured)"
            else "settings gfx class=${c.cls.id} gl=\"${cut(c.renderer)}\"${if (c.validFor(android.os.Build.FINGERPRINT.orEmpty())) "" else " (another build: measured again)"}")
        log.say("settings gfx auto=${s.gfxAuto?.let { listOf(it.full, it.small).joinToString(" ") { a -> if (a == null) "-" else "${a.level}/${a.of}${if (a.pinned) "(pinned)" else ""}" } } ?: "none"}")
        val f = GfxTest.latest(ctx)
        val r = try { if (f.exists()) JSONObject(f.readText()) else null } catch (_: Exception) { null }
        if (r == null) { log.say("settings gfx test: none"); return }
        val effects = r.optJSONArray("effects")
        val runs = effects ?: r.optJSONArray("runs")
        log.say("settings gfx test ${r.optString("at")} app=${r.optString("app")} class=${r.optString("class")} " +
            "frames=${r.optString("frameSource")} state=${r.optString("state")} ${if (effects == null) "runs" else "effects"}=${runs?.length() ?: 0}")
        if (runs != null) pack((0 until runs.length()).map { i ->
            val o = runs.getJSONObject(i)
            if (effects != null) "${o.optString("effect")} ms ${num(o, "offMsMean")}/${num(o, "onMsMean")} delta=${num(o, "deltaMs")}"
            else "${o.optString("preset")}/${o.optString("scene")} fps ${num(o, "fpsP50")}/${num(o, "fpsP90")} ms ${num(o, "frameMsP50")}/${num(o, "frameMsP90")}"
        })
    }

    private fun num(o: JSONObject, k: String): String =
        if (o.isNull(k)) "-" else String.format(java.util.Locale.US, "%.1f", o.optDouble(k))

    private fun say(head: String, rows: Map<String, String>) {
        log.say(head)
        pack(rows.toSortedMap().map { (k, v) -> "$k=${cut(v)}" })
    }

    // Rows joined with "; " into lines the board keeps whole.
    private fun pack(items: List<String>) {
        val sb = StringBuilder()
        for (row in items) {
            val item = row.take(BoardLog.TEXT_MAX - PREFIX.length)
            if (sb.isNotEmpty() && PREFIX.length + sb.length + 2 + item.length > BoardLog.TEXT_MAX) {
                log.say(PREFIX + sb)
                sb.setLength(0)
            }
            if (sb.isNotEmpty()) sb.append("; ")
            sb.append(item)
        }
        if (sb.isNotEmpty()) log.say(PREFIX + sb)
    }

    // "table/key" -> value, and a note per table: its row count or why none.
    private fun read(): Pair<Map<String, String>, List<String>> {
        val out = HashMap<String, String>()
        val notes = ArrayList<String>()
        for (t in tables) {
            try {
                var n = 0
                ctx.contentResolver.query(t.uri, arrayOf("name", "value"), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val k = c.getString(0) ?: continue
                        out["${t.name}/$k"] = hide(k, c.getString(1) ?: "null")
                        ++n
                    }
                }
                notes.add("${t.name} $n")
            } catch (e: Exception) {
                notes.add("${t.name} refused (${e.javaClass.simpleName}: ${e.message?.take(60)})")
            }
        }
        return out to notes
    }

    private fun readOne(table: String, key: String): String? = try {
        hide(key, when (table) {
            "system" -> Settings.System.getString(ctx.contentResolver, key)
            "secure" -> Settings.Secure.getString(ctx.contentResolver, key)
            "global" -> Settings.Global.getString(ctx.contentResolver, key)
            else -> null
        } ?: "null")
    } catch (e: Exception) {
        "(refused)"
    }

    private fun load(): Map<String, String>? = try {
        if (!file.exists()) null else {
            val j = JSONObject(file.readText())
            j.keys().asSequence().associateWith { j.getString(it) }
        }
    } catch (_: Exception) {
        null
    }

    private fun save(m: Map<String, String>) {
        try { file.writeText(JSONObject(m as Map<*, *>).toString()) } catch (_: Exception) {}
    }

    private fun cut(v: String) = if (v.length > VALUE_MAX) v.take(VALUE_MAX) + "…" else v

    internal companion object {
        const val PREFIX = "settings "
        const val VALUE_MAX = 60
        private const val HIDDEN = "<hidden #"

        /** Keys whose value identifies this device or its owner, or is a key or a certificate (lower case, any part). */
        private val SECRET = listOf("android_id", "certificate", "pubkey", "token", "password", "passwd", "secret",
            "ssid", "mac_address", "bluetooth_address", "bluetooth_name", "account", "email", "serial", "imei", "iccid", "phone_number")

        /**
         * [value] as the log may hold it: a secret key's (see [SECRET]) becomes `<hidden #xxxx>`, 4 hex of
         * its SHA-256, so a change still shows and the value never does ("null" and "" stay). Applied
         * where the rows are read, so neither the log nor the stored snapshot keeps it. Pure.
         */
        fun hide(key: String, value: String): String {
            if (value == "null" || value.isEmpty() || value.startsWith(HIDDEN)) return value
            val k = key.lowercase()
            if (SECRET.none { it in k }) return value
            val h = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            return HIDDEN + h.take(2).joinToString("") { "%02x".format(it) } + ">"
        }
    }
}
