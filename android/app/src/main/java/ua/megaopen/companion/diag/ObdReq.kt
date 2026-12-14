package ua.megaopen.companion.diag

/**
 * One diagnostic request of the «Діагностика» page through the board (mo-protocol-2.0.md §10):
 * a [DiagReq] on the app's one [DiagPort] (the poller waits while it runs). The board checks every
 * request (its firewall: the pair table, the tiers) and owns the ISO-TP; this only carries bytes.
 * Pure over [DiagPort]: DdtClientTest.
 */
class ObdReq(private val port: DiagPort) {
    sealed interface Result {
        /** A positive reply, [resp] from its SID on; [rx] the id that answered. */
        data class Ok(val resp: ByteArray, val rx: String?) : Result
        /** `7F <sid> <nrc>`. */
        data class Negative(val nrc: Int) : Result
        /** The ECU did not answer (the board's `timeout`). */
        data object NoAnswer : Result
        /** The board's `bad`: a reply it could not take apart. */
        data object Bad : Result
        /** The board refused the request: `obd_off`, `obd_addr`, `obd_busy`, ... (`e.<code>`). */
        data class Refused(val code: String) : Result
        /** No link to the board, or no answer from the board itself. */
        data class Lost(val code: String) : Result
    }

    /** [req] (hex) to [tx] (hex). A text that is not hex: [Result.Bad] without sending. */
    suspend fun send(tx: String, req: String): Result {
        val id = tx.toIntOrNull(16) ?: return Result.Bad
        val b = hexBytes(req) ?: return Result.Bad
        return result(port.request(DiagReq(id, b)))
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
        const val SESSION = "10C0"
        const val NRC_NOT_IN_SESSION = 0x80

        fun result(r: DiagReply): Result = when (r) {
            is DiagReply.Ok -> Result.Ok(r.bytes, if (r.respId != 0L) "%03X".format(r.respId) else null)
            is DiagReply.Negative -> Result.Negative(r.nrc)
            DiagReply.Timeout -> Result.NoAnswer
            DiagReply.Bad -> Result.Bad
            is DiagReply.Refused -> Result.Refused(r.name)
            is DiagReply.Lost -> Result.Lost(r.why)
        }

        fun hexBytes(s: String): ByteArray? {
            val t = s.filter { !it.isWhitespace() }
            if (t.isEmpty() || t.length % 2 != 0 || !t.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
            return ByteArray(t.length / 2) { t.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
    }
}
