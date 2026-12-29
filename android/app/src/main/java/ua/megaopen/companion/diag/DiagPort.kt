package ua.megaopen.companion.diag

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.Mo
import java.io.IOException

/** One whole diagnostic request (mo-protocol-2.0.md §10): [bytes] (SID first) to [tx]; the reply id from the board's pair table. */
class DiagReq(val tx: Int, val bytes: ByteArray, val timeoutMs: Int = 0) {
    val hex: String get() = bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
    override fun toString() = "%03X %s".format(tx, hex)
}

/** What came back for a [DiagReq]. */
sealed interface DiagReply {
    /** A positive reply, SID+0x40 first; [respId] the id that answered. */
    class Ok(val bytes: ByteArray, val respId: Long) : DiagReply
    /** `7F sid nrc`. */
    data class Negative(val nrc: Int) : DiagReply
    /** The ECU did not answer in time. */
    data object Timeout : DiagReply
    /** The board's reply made no ISO-TP sense (`bad`). */
    data object Bad : DiagReply
    /** The board refused it: [code] its `obd_*` number (§10), [name] `obd_<name>`, or `mo_<name>` for a RESULT. */
    data class Refused(val code: Int, val name: String) : DiagReply
    /** No session, a failed write, or no answer from the board itself. */
    data class Lost(val why: String) : DiagReply
}

/** Where diagnostic requests go: the board over MO in the app, a fake in the tests. One at a time is the caller's or the port's. */
fun interface DiagPort {
    suspend fun request(r: DiagReq): DiagReply
}

/**
 * The app's one diagnostic port (decision 9): DIAG_REQ on the session that is up, the reply's
 * DIAG_RESP frames put together. Strictly one request in flight (§10: the board refuses a second
 * with `obd_busy`): every caller (the poller, the «Діагностика» page) waits its turn on one lock.
 * The UCH's key secrets ([KeySecrets]) are refused here, for every caller, before the link; of one of
 * them the steering lock's signs are read ([LockSigns.REQ]), cut out here, the rest of the reply wiped.
 * [session] the session that is up now, or null.
 */
class MoDiagPort(private val session: () -> LinkSession?) : DiagPort {
    private val lock = Mutex()

    override suspend fun request(r: DiagReq): DiagReply = lock.withLock {
        val lock = r === LockSigns.REQ
        if (!lock && KeySecrets.read(r.tx, r.bytes)) return@withLock DiagReply.Refused(0, KeySecrets.REFUSED)
        val s = session() ?: return@withLock DiagReply.Lost("no_link")
        if (lock && !LockSigns.boardMasks(s.hello?.optString("fw").orEmpty())) return@withLock DiagReply.Refused(0, LockSigns.OLD_BOARD)
        val asm = Mo.DiagAsm()
        var out: DiagReply = DiagReply.Bad
        try {
            s.call(Frames.DIAG_REQ, Mo.diagReq(r.tx, r.bytes, timeoutMs = r.timeoutMs), answerMs(r.timeoutMs)) { f ->
                when (f.type) {
                    Frames.RESULT -> {
                        val res = Mo.result(f.payload)
                        out = if (res == null) DiagReply.Bad else DiagReply.Refused(res.code, "mo_" + res.name)
                        true
                    }
                    Frames.DIAG_RESP -> {
                        val d = try { asm.take(f.payload, f.fin) } finally { if (lock) f.payload.fill(0) }
                        if (d != null) out = reply(d).let { if (lock && it is DiagReply.Ok) signs(it) else it }
                        d != null
                    }
                    else -> false
                }
            }
            out
        } catch (e: CancellationException) {
            throw e
        } catch (e: Mo.TimedOut) {
            DiagReply.Lost("board_timeout")
        } catch (e: IllegalStateException) {
            DiagReply.Bad
        } catch (e: IOException) {
            DiagReply.Lost(e.message ?: "io")
        } finally {
            if (lock) asm.wipe()
        }
    }

    companion object {
        /**
         * How long the app waits for the board's DIAG_RESP: the ECU's time, the board's wait on
         * "response pending" (5 s after the last `78`), and the link's slack.
         */
        fun answerMs(timeoutMs: Int): Long = (if (timeoutMs == 0) 1000L else timeoutMs.toLong()) + 7_000L

        private fun signs(raw: DiagReply.Ok): DiagReply = LockSigns.cut(raw.bytes)?.let { DiagReply.Ok(it, raw.respId) } ?: DiagReply.Bad

        fun reply(d: Mo.DiagResp): DiagReply = when (d.status) {
            Mo.DIAG_OK -> DiagReply.Ok(d.bytes, d.respId)
            Mo.DIAG_NEGATIVE -> DiagReply.Negative(if (d.bytes.size >= 3) d.bytes[2].toInt() and 0xFF else d.code)
            Mo.DIAG_TIMEOUT -> DiagReply.Timeout
            Mo.DIAG_REFUSED -> DiagReply.Refused(d.code, Mo.obdName(d.code))
            else -> DiagReply.Bad
        }
    }
}
