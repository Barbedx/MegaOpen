package ua.megaopen.companion.diag

import org.json.JSONObject

/**
 * One diagnostic request through the board (docs/design/can-architecture.md §2.4): `POST
 * /api/obd/req {"tx","req"}` as a [Ticket], polled until the board's result. The board checks
 * every request (read tier only here, never armed) and holds the one ISO-TP; this only carries
 * bytes. Pure over [BoardCall]: ObdReqTest.
 */
class ObdReq(private val board: BoardCall, private val giveUpMs: Long = GIVE_UP_MS) {
    sealed interface Result {
        /** A positive reply, [resp] from its SID on. */
        data class Ok(val resp: ByteArray, val rx: String?, val ms: Int) : Result
        /** `7F <sid> <nrc>`. */
        data class Negative(val nrc: Int, val ms: Int) : Result
        /** The ECU did not answer (the board's `timeout`). */
        data object NoAnswer : Result
        /** The board's `bad`: a reply it could not take apart. */
        data object Bad : Result
        /** The board refused the request: `obd_off`, `obd_addr`, `obd_busy`, `obd_gone`, ... */
        data class Refused(val code: String) : Result
        /** No link to the board, or no result within the give-up time. */
        data class Lost(val code: String) : Result
    }

    suspend fun send(tx: String, req: String): Result {
        val body = JSONObject().put("tx", tx.uppercase()).put("req", req.uppercase()).toString()
        return when (val o = Ticket.run(board, PATH, body, giveUpMs)) {
            is Ticket.Outcome.Done -> result(o.r.text())
            is Ticket.Outcome.Refused -> Result.Refused(o.code)
            Ticket.Outcome.BadId -> Result.Refused("bad_id")
            Ticket.Outcome.NoLink -> Result.Lost("no_link")
            Ticket.Outcome.Timeout -> Result.Lost("obd_timeout")
        }
    }

    /**
     * [req], with the diagnostic session first when [session] (the DDT file denies it outside one)
     * or when the ECU answers NRC 0x80 ("not in this session", the climate's `7F 21 80`): `10 C0`,
     * then the request once more. [Read.session]: `10 C0` was sent.
     */
    suspend fun read(tx: String, req: String, session: Boolean): Read {
        if (!session) {
            val r = send(tx, req)
            if (!(r is Result.Negative && r.nrc == NRC_NOT_IN_SESSION)) return Read(r, false)
        }
        val s = send(tx, SESSION)
        if (s !is Result.Ok) return Read(s, true)
        return Read(send(tx, req), true)
    }

    data class Read(val result: Result, val session: Boolean)

    companion object {
        const val PATH = "/api/obd/req"
        const val SESSION = "10C0"
        const val NRC_NOT_IN_SESSION = 0x80
        /** An ECU may answer "response pending" for a while; past this the read is given up. */
        const val GIVE_UP_MS = 8_000L

        /** The board's `200` body. */
        fun result(text: String): Result {
            val j = runCatching { JSONObject(text) }.getOrNull() ?: return Result.Bad
            val ms = j.optInt("ms", 0)
            return when (j.optString("st")) {
                "ok" -> {
                    val resp = j.optString("resp")
                    val b = hexBytes(resp) ?: return Result.Bad
                    Result.Ok(b, j.optString("rx").ifBlank { null }, ms)
                }
                "negative" -> Result.Negative(j.optString("nrc").toIntOrNull(16) ?: 0, ms)
                "timeout" -> Result.NoAnswer
                else -> Result.Bad
            }
        }

        private fun hexBytes(s: String): ByteArray? {
            val t = s.filter { !it.isWhitespace() }
            if (t.isEmpty() || t.length % 2 != 0 || !t.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
            return ByteArray(t.length / 2) { t.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }
}
