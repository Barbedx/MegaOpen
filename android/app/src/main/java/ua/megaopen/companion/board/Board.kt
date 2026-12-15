package ua.megaopen.companion.board

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import ua.megaopen.companion.link.HttpWire
import ua.megaopen.companion.link.Link
import java.io.IOException

/** The board's HTTP API over the USB link (the link's HTTP channels); a fake in the tests. */
interface Board {
    /** "MegaOpen-8428" (its HELLO). */
    val label: String
    /** The board's firmware version, "" until known. */
    val fw: String

    suspend fun request(method: String, path: String, headers: Map<String, String> = emptyMap(),
                        body: ByteArray? = null, timeoutMs: Long = ua.megaopen.companion.link.Frames.Times.REQUEST_MS): HttpWire.Response

    suspend fun json(path: String): JSONObject {
        val r = request("GET", path)
        if (r.code != 200) throw IOException("HTTP ${r.code}")
        return JSONObject(r.text())
    }

    suspend fun postJson(path: String, body: JSONObject): HttpWire.Response =
        request("POST", path, mapOf("Content-Type" to "application/json"), body.toString().toByteArray())

    /** The music's level and bands (level, then 8 bands, a byte each: the board's media/AppBeat.h): the link's BEAT frame. */
    suspend fun beat(p: ByteArray): Boolean = false
}

/** The board over the link: HTTP as frames. */
class LinkBoard(private val link: Link, override val label: String, override val fw: String) : Board {
    override suspend fun request(method: String, path: String, headers: Map<String, String>,
                                 body: ByteArray?, timeoutMs: Long) = link.request(method, path, headers, body, timeoutMs)

    override suspend fun beat(p: ByteArray): Boolean = withContext(Dispatchers.IO) { link.beat(p) }
}
