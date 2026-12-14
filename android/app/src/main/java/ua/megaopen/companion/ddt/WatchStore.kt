package ua.megaopen.companion.ddt

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The DDT watch's rows, the app's own since 2.0 (the poller reads them, diag/poll/DdtWatchClient):
 * `{"rows":[...]}` in [file], each row as [WatchRow.Row.json]. Pure over a file: DdtClientTest.
 */
class WatchStore(private val file: File) {
    @Volatile private var cache: List<WatchRow.Row>? = null

    fun rows(): List<WatchRow.Row> = cache ?: load().also { cache = it }

    /** The rows as JSON objects, for [WatchRow.append]. */
    fun json(): List<JSONObject> = rows().map { it.json() }

    /** Replace the rows with [body]'s (`{"rows":[...]}`); false when it could not be written. */
    @Synchronized fun save(body: JSONObject): Boolean {
        val a = body.optJSONArray("rows") ?: JSONArray()
        val rows = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(WatchRow::row) }
        return runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(JSONObject().put("rows", JSONArray(rows.map { it.json() })).toString())
            if (!tmp.renameTo(file)) { file.delete(); check(tmp.renameTo(file)) }
            cache = rows
        }.isSuccess
    }

    /** Drop the row named [name]. */
    fun remove(name: String): Boolean = save(JSONObject().put("rows", JSONArray(rows().filter { it.name != name }.map { it.json() })))

    private fun load(): List<WatchRow.Row> {
        val o = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return emptyList()
        val a = o.optJSONArray("rows") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(WatchRow::row) }
    }
}
