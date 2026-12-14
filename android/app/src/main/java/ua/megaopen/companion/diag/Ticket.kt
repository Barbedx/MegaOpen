package ua.megaopen.companion.diag

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject
import ua.megaopen.companion.link.HttpWire

/**
 * The board's side of a call, injectable for the tests: one request to [path]; [body] (JSON) for a
 * POST, null for a GET. The app's one (App.kt) adds `X-MegaOpen: 1` and goes over the board link.
 */
fun interface BoardCall {
    suspend fun call(method: String, path: String, body: String?): HttpWire.Response
}

/**
 * The board's non-blocking tickets (docs/design/can-architecture.md §2.4): `POST path` answers
 * `202 {"id"}` at once, then `GET path?id=N` is polled ([pollDelay]) while it answers `202` until
 * its `200`; anything else is the board's refusal. One ticket per [run]; the ELM bridge
 * ([ElmBridge]) and the DDT reads ([ObdReq]) both use it.
 */
object Ticket {
    sealed interface Outcome {
        /** The `200` that ended the ticket. */
        data class Done(val r: HttpWire.Response) : Outcome
        /** The board said no (to the submit or to a poll): its code ([errorCode]) and HTTP status. */
        data class Refused(val code: String, val http: Int) : Outcome
        /** The request did not get through (no link, an exception below). */
        data object NoLink : Outcome
        /** Still waiting after the give-up time. */
        data object Timeout : Outcome
        /** A `202` without an id. */
        data object BadId : Outcome
    }

    suspend fun run(board: BoardCall, path: String, body: String, giveUpMs: Long): Outcome {
        var r = call(board, "POST", path, body) ?: return Outcome.NoLink
        if (r.code != 202) return Outcome.Refused(errorCode(r), r.code)
        val id = runCatching { JSONObject(r.text()).getLong("id") }.getOrNull()
        if (id == null || id <= 0) return Outcome.BadId
        val t0 = System.currentTimeMillis()
        while (true) {
            val waited = System.currentTimeMillis() - t0
            if (waited >= giveUpMs) return Outcome.Timeout
            delay(pollDelay(waited))
            r = call(board, "GET", "$path?id=$id", null) ?: return Outcome.NoLink
            when (r.code) {
                200 -> return Outcome.Done(r)
                202 -> continue
                else -> return Outcome.Refused(errorCode(r), r.code)
            }
        }
    }

    private suspend fun call(board: BoardCall, method: String, path: String, body: String?): HttpWire.Response? =
        try {
            board.call(method, path, body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    /** The wait before the next poll, [waited] ms after the submit: 20 ms, 50 ms for a second, then 200 ms. */
    fun pollDelay(waited: Long): Long = when {
        waited < 20 -> 20
        waited < 1_000 -> 50
        else -> 200
    }

    /**
     * The board's error code from a non-200 reply: a JSON body's `error`/`err`/`code`, or a
     * plain body that is one code word (`obd_busy`); else `http_<status>`.
     */
    fun errorCode(r: HttpWire.Response): String {
        val t = r.text().trim()
        val j = runCatching { JSONObject(t) }.getOrNull()
        if (j != null) for (k in listOf("error", "err", "code")) {
            val v = j.optString(k)
            if (v.isNotEmpty()) return v
        }
        return if (Regex("[a-z][a-z0-9_]{0,40}").matches(t)) t else "http_${r.code}"
    }
}
