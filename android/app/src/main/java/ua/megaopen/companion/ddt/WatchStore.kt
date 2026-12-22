package ua.megaopen.companion.ddt

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The values read constantly («Читати постійно»), the app's own (the poller reads them,
 * diag/poll/DdtWatchClient): `{"rows":[...]}` in [file], each row as [WatchRow.Row.json]. Pure
 * over a file: WatchRowTest.
 */
class WatchStore(private val file: File) {
    @Volatile private var cache: List<WatchRow.Row>? = null

    fun rows(): List<WatchRow.Row> = cache ?: load().also { cache = it }

    /** [row] after the others; null: kept, else why not ([WatchRow.Why.Bad]: not written). */
    @Synchronized fun add(row: WatchRow.Row): WatchRow.Why? {
        val (next, no) = WatchRow.append(rows(), row)
        if (next == null) return no
        return if (save(next)) null else WatchRow.Why.Bad
    }

    /** Drop the row named [name]. */
    @Synchronized fun remove(name: String): Boolean = save(rows().filter { it.name != name })

    /** The row named [name] read every [ms]. */
    @Synchronized fun setMs(name: String, ms: Int): Boolean = save(rows().map { if (it.name == name) it.copy(ms = ms) else it })

    private fun save(rows: List<WatchRow.Row>): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(JSONObject().put("rows", JSONArray(rows.map { it.json() })).toString())
        if (!tmp.renameTo(file)) { file.delete(); check(tmp.renameTo(file)) }
        cache = rows
    }.isSuccess

    private fun load(): List<WatchRow.Row> {
        val o = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return emptyList()
        val a = o.optJSONArray("rows") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(WatchRow::row) }
    }
}
