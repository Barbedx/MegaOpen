package ua.megaopen.companion.board

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import ua.megaopen.companion.link.HttpWire
import ua.megaopen.companion.link.Link
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/** The board's web API, whichever way in: the rest of the app does not care. */
interface Board {
    enum class Via { Usb, Ble, Wifi }

    val via: Via
    /** "MegaOpen-8428" on USB and Bluetooth (its HELLO), the address on WiFi. */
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

    /**
     * The music's level and bands (level, then 8 bands, a byte each: the board's
     * media/AppBeat.h): a link's BEAT frame, or `POST /api/app/beat` on WiFi.
     */
    suspend fun beat(p: ByteArray): Boolean {
        val bands = org.json.JSONArray()
        for (i in 1 until p.size) bands.put(p[i].toInt() and 0xFF)
        return postJson("/api/app/beat", JSONObject().put("l", p[0].toInt() and 0xFF).put("b", bands)).code == 200
    }
}

/** The board over a link (USB or Bluetooth): HTTP as frames, one [Link] whichever. */
class LinkBoard(private val link: Link, override val via: Board.Via, override val label: String, override val fw: String) : Board {
    override suspend fun request(method: String, path: String, headers: Map<String, String>,
                                 body: ByteArray?, timeoutMs: Long) = link.request(method, path, headers, body, timeoutMs)

    override suspend fun beat(p: ByteArray): Boolean = withContext(Dispatchers.IO) { link.beat(p) }
}

class WifiBoard(val host: String) : Board {
    override val via = Board.Via.Wifi
    override val label = host
    @Volatile override var fw: String = ""
    /** The board's name (its access point's), from [probe]; "" until known. */
    @Volatile var name: String = ""

    override suspend fun request(method: String, path: String, headers: Map<String, String>,
                                 body: ByteArray?, timeoutMs: Long): HttpWire.Response = withContext(Dispatchers.IO) {
        val c = URL("http://$host$path").openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = minOf(timeoutMs, 5_000L).toInt()
            c.readTimeout = timeoutMs.toInt()
            c.useCaches = false
            // Every change on the board needs it (src/net/RequestGate.h); a GET does not mind.
            c.setRequestProperty("X-MegaOpen", "1")
            for ((k, v) in headers) c.setRequestProperty(k, v)
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val h = HashMap<String, String>()
            for ((k, v) in c.headerFields) if (k != null && v.isNotEmpty()) h[k.lowercase()] = v.last()
            var b = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
            // The page is stored gzipped and sent so even unasked.
            if (h["content-encoding"]?.lowercase() == "gzip") {
                b = GZIPInputStream(b.inputStream()).use { it.readBytes() }
                h.remove("content-encoding")
            }
            HttpWire.Response(code, h, b)
        } finally {
            c.disconnect()
        }
    }

    /** The firmware version, or null when `host` is not a MegaOpen board. */
    suspend fun probe(timeoutMs: Long): String? = try {
        val r = request("GET", "/api/status", timeoutMs = timeoutMs)
        val j = JSONObject(r.text())
        if (r.code == 200 && j.has("fw") && j.has("apName")) {
            name = j.optString("apName")
            j.getString("fw")
        } else null
    } catch (e: Exception) {
        null
    }
}
