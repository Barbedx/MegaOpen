package ua.megaopen.companion.route

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

/** One message from the phone: its [id], when it was sent ([time], Unix seconds) and its [text]. */
data class Incoming(val id: String, val time: Long, val text: String)

/**
 * Where shared routes come from (docs/design/share-route.md §1). One way is built, [NtfyInbox];
 * another (plain HTTP on the phone's hotspot) would be one more of these.
 */
interface RouteInbox {
    /**
     * One connection: returns when it closes, throws when it fails; [opened] once it is
     * listening, [deliver] for each message. Cancelling closes it.
     */
    suspend fun listen(opened: () -> Unit, deliver: suspend (Incoming) -> Unit)
}

/** ntfy's wire, pure (NtfyTest): the stream's lines, the topic, the backoff, what is fresh. */
object Ntfy {
    const val BASE = "https://ntfy.sh"
    /** A message older than this is not opened (a route shared while the head unit was off long ago). */
    const val FRESH_S = 300L
    /** ntfy says `keepalive` every 45 s: a read this long without a line is a dead connection. */
    const val READ_TIMEOUT_MS = 90_000
    const val CONNECT_TIMEOUT_MS = 15_000

    sealed interface Event {
        data object Open : Event
        data object Keepalive : Event
        data class Message(val m: Incoming) : Event
    }

    /** One line of `/<topic>/json`; null for anything else (a blank line, a broken one, another event). */
    fun event(line: String): Event? {
        val o = try { JSONObject(line) } catch (_: Exception) { return null }
        return when (o.optString("event")) {
            "open" -> Event.Open
            "keepalive" -> Event.Keepalive
            "message" -> Event.Message(Incoming(o.optString("id"), o.optLong("time"), o.optString("message")))
            else -> null
        }
    }

    /** The stream's address: the messages from [sinceS] on (Unix seconds), so a route sent during a gap still comes. */
    fun streamUrl(topic: String, sinceS: Long) = "$BASE/$topic/json?since=$sinceS"

    /** What the phone posts to. */
    fun publishUrl(topic: String) = "$BASE/$topic"

    /** A message sent at [timeS] is opened at [nowS] only within [FRESH_S] (a little clock skew allowed). */
    fun fresh(timeS: Long, nowS: Long) = timeS >= nowS - FRESH_S && timeS <= nowS + 60

    /** The wait before connection attempt [fails] + 1: 2, 4, 8 … 60 s. */
    fun backoffMs(fails: Int): Long = if (fails <= 0) 0L else minOf(60_000L, 2_000L shl minOf(fails - 1, 5))

    /** ntfy's topic rule. */
    fun valid(topic: String) = TOPIC.matches(topic)

    /** A new topic: "mo-" and 128 random bits, URL-safe base64 without padding (25 characters). */
    fun newTopic(bytes: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }): String {
        require(bytes.size >= 16)
        return "mo-" + base64url(bytes)
    }

    /** URL-safe base64 without padding (java.util.Base64 needs API 26, the app runs from 24). */
    internal fun base64url(b: ByteArray): String {
        val a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val sb = StringBuilder()
        var i = 0
        while (i < b.size) {
            val n = (b[i].toInt() and 0xff shl 16) or
                ((if (i + 1 < b.size) b[i + 1].toInt() and 0xff else 0) shl 8) or
                (if (i + 2 < b.size) b[i + 2].toInt() and 0xff else 0)
            val chars = when (b.size - i) { 1 -> 2; 2 -> 3; else -> 4 }
            for (k in 0 until chars) sb.append(a[(n shr (18 - 6 * k)) and 63])
            i += 3
        }
        return sb.toString()
    }

    private val TOPIC = Regex("^[-_A-Za-z0-9]{1,64}$")
}

/** ntfy's JSON stream for [topic]: a long-lived GET on HttpURLConnection, a line per event. */
class NtfyInbox(private val topic: String, private val now: () -> Long = { System.currentTimeMillis() / 1000 }) : RouteInbox {
    override suspend fun listen(opened: () -> Unit, deliver: suspend (Incoming) -> Unit) = coroutineScope {
        val conn = withContext(Dispatchers.IO) {
            (URL(Ntfy.streamUrl(topic, now() - Ntfy.FRESH_S)).openConnection() as HttpURLConnection).apply {
                connectTimeout = Ntfy.CONNECT_TIMEOUT_MS
                readTimeout = Ntfy.READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "MegaOpen-Companion")
            }
        }
        // a blocking read does not see the coroutine's cancel: closing the connection ends it
        val closer = launch { try { awaitCancellation() } finally { conn.disconnect() } }
        try {
            withContext(Dispatchers.IO) {
                val code = conn.responseCode
                if (code != 200) throw IOException("HTTP $code")
                conn.inputStream.bufferedReader().use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        when (val e = Ntfy.event(line)) {
                            Ntfy.Event.Open -> opened()
                            is Ntfy.Event.Message -> deliver(e.m)
                            else -> {}
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            closer.cancel()
            conn.disconnect()
        }
    }
}
