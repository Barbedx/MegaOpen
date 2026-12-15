package ua.megaopen.companion.update

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.Link
import ua.megaopen.companion.link.Mo
import ua.megaopen.companion.link.MoUp
import java.io.IOException
import java.security.MessageDigest

/**
 * The board's update over the MO link, protocol 3 (docs/design/mo-protocol-2.0.md §5, §6):
 * the main image never writes flash, so the app sends `REBOOT 1`, waits for the link to come
 * back from the recovery image (HELLO_ACK `image: recovery`), sends the image in OTA_CHUNKs
 * (at most [Mo.OTA_WINDOW] without their RESULT, [OtaWindow]), OTA_END, and waits for the
 * new main's HELLO_ACK, whose `fw` must be the release's version. A board already in
 * recovery (three crashes, or an update cut half way) skips the first step.
 *
 * Everything outside goes through [Port] (the links in the app, [LinkPort]; a made-up board
 * in BoardFlashTest), so the whole sequence runs in the unit tests.
 */
object BoardFlash {
    /** Where a flash is, for the Updates page ([Step]). */
    enum class Phase { Recovery, Write, Reboot, Confirm }

    /** How a flash ended. */
    sealed class Result {
        /** The new main answered with the release's version. */
        data object Ok : Result()
        /** The board came back as main, but on [fw]: not the image sent. */
        data class OtherVersion(val fw: String) : Result()
        /** The board came back in recovery ([why], `main` [mainValid]): the image did not start. */
        data class StayedInRecovery(val why: String, val mainValid: Boolean) : Result()
        /** No HELLO from the new main in [Times.MAIN_MS]. */
        data object Late : Result()
    }

    /** The board said no to [type] with [code] (§15); the message is "<step>: <code name>". */
    class Refused(val type: Int, val code: Int, why: String) : IOException(why)

    /** The link as the flash sees it. */
    interface Port {
        /** The session up now: a token (compared by identity, new for each session) and its HELLO; null when none. */
        fun current(): Pair<Any, Mo.Hello>?
        /** One request and its RESULT ([Mo.TimedOut] when none came; IOException: no link, the session ended). */
        suspend fun result(type: Int, payload: ByteArray, timeoutMs: Long): Mo.Result
        /**
         * One request WRITTEN by the time this returns (so requests posted one after the other
         * reach the board in that order), its RESULT waited for by [Sent.result]. The chunks go
         * this way: concurrent [result]s may reach the board in any order (2026-12-15: the
         * recovery refused them `ota_offset` until the window gave up).
         */
        suspend fun post(type: Int, payload: ByteArray, timeoutMs: Long): Sent
        /**
         * A main image that answered HELLO but speaks another protocol (its session closed at
         * once, [ua.megaopen.companion.link.Link.foreign]): a token and its HELLO; null when none.
         * The new main of a release that bumped the protocol is one: the flash took, the app is next.
         */
        fun foreign(): Pair<Any, Mo.Hello>? = null
    }

    /** A request [Port.post] has written. */
    interface Sent {
        /** Its RESULT ([Mo.TimedOut] when none came in its time, counted from the write). */
        suspend fun result(): Mo.Result
        /** Not waited for any more (the flash failed). */
        fun cancel()
    }

    object Times {
        /** A REBOOT's or OTA_BEGIN's RESULT. */
        const val ASK_MS = 5_000L
        /** A chunk's RESULT (the board erases ahead as it writes, never all at once). */
        const val CHUNK_MS = 10_000L
        /** OTA_END: the SHA-256 and the image check over 3 MB. */
        const val END_MS = 30_000L
        /** From REBOOT to the recovery image's HELLO (USB enumerates again). */
        const val RECOVERY_MS = 60_000L
        /** From OTA_END to the new main's HELLO. */
        const val MAIN_MS = 90_000L
        /** How often the port is looked at while waiting for a new session. */
        const val POLL_MS = 200L
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    /**
     * Put [data] (the release's `.bin`, version [version], release [tag]) on the board behind [port].
     * [phase] is told each phase as it starts, [pct] the share written (0..100), [log] each retry
     * (the app's log). Throws [Refused] when the board says no, IOException when the link fails
     * under a step [TRIES] times.
     *
     * A busy host can miss an answer or have the USB link break under the transfer (bench
     * 2026-12-15/16, `tools/usb_link.py ota` on a loaded PC: 7 restarts' answers missed, 2 chunks
     * refused by the link, in 26 rounds). So, as that tool does: a restart whose answer did not
     * come is judged by the session that comes back, and a transfer the link broke starts again
     * from OTA_BEGIN once the recovery answers again (it restarts itself 10-30 s after such a
     * break), [TRIES] times in all.
     */
    suspend fun flash(port: Port, data: ByteArray, version: String, tag: String = "",
                      phase: (Phase) -> Unit = {}, pct: (Int) -> Unit = {}, log: (String) -> Unit = {}): Result {
        if (data.isEmpty()) throw IOException("empty image")
        var (token, hello) = port.current() ?: throw IOException("no link")
        phase(Phase.Recovery)
        if (!hello.recovery) {
            val r = try {
                port.result(Frames.REBOOT, Mo.reboot(Mo.TO_RECOVERY), Times.ASK_MS)
            } catch (e: IOException) {
                log("flash: no answer to the restart into recovery (${e.message}): checking what comes back")
                null
            }
            if (r != null && !r.ok) throw Refused(Frames.REBOOT, r.code, "reboot: ${r.name}")
            val (t, h) = next(port, token, Times.RECOVERY_MS)
                ?: throw IOException("no recovery image in ${Times.RECOVERY_MS / 1000} s")
            if (!h.recovery) throw IOException("the board came back as ${h.image}, not recovery")
            token = t
            hello = h
        }
        if ("ota" !in hello.caps) throw IOException("the recovery image does not serve ota")

        phase(Phase.Write)
        val sha = sha256(data)
        var attempt = 1
        while (true) {
            try {
                write(port, data, sha, pct)
                break
            } catch (e: Refused) {
                throw e
            } catch (e: IOException) {
                if (attempt == TRIES) throw IOException("the transfer broke $attempt times; last: ${e.message}")
                log("flash: RETRY $attempt: the transfer broke (${e.message}); waiting for the recovery image")
                attempt++
                // The same session if it lived, else the next one: in recovery either way.
                val (t, h) = port.current()?.takeIf { it.first === token }
                    ?: next(port, token, Times.RECOVERY_MS)
                    ?: throw IOException("no recovery image in ${Times.RECOVERY_MS / 1000} s after the break")
                if (!h.recovery) throw IOException("the board came back as ${h.image}, not recovery")
                token = t
                pct(0)
            }
        }

        phase(Phase.Reboot)
        val e = port.result(Frames.OTA_END, ByteArray(0), Times.END_MS)
        if (!e.ok) throw Refused(Frames.OTA_END, e.code, "end: ${e.name}")

        phase(Phase.Confirm)
        val (_, m) = next(port, token, Times.MAIN_MS, foreignToo = true) ?: return Result.Late
        if (m.recovery) return Result.StayedInRecovery(m.why, m.mainValid)
        // The tag when the new main has one: an rc's fw is its final's, so fw alone cannot tell rc1
        // (still running: the image did not take) from rc2.
        val same = if (m.tag.isNotEmpty() && tag.isNotEmpty()) m.tag == tag else m.fw == version
        return if (same) Result.Ok else Result.OtherVersion(m.tag.ifEmpty { m.fw })
    }

    /** Tries of the transfer (OTA_BEGIN and the chunks) a broken link gets. */
    const val TRIES = 3

    /** OTA_BEGIN (an earlier transfer still open: aborted first) and the chunks. */
    private suspend fun write(port: Port, data: ByteArray, sha: ByteArray, pct: (Int) -> Unit) {
        var b = port.result(Frames.OTA_BEGIN, Mo.otaBegin(data.size, sha), Times.ASK_MS)
        if (b.code == Mo.BUSY) {
            // A transfer of an earlier try is still open on the board: close it, begin again.
            port.result(Frames.OTA_ABORT, ByteArray(0), Times.ASK_MS)
            b = port.result(Frames.OTA_BEGIN, Mo.otaBegin(data.size, sha), Times.ASK_MS)
        }
        if (!b.ok) throw Refused(Frames.OTA_BEGIN, b.code,
            "begin: ${b.name}" + if (b.code == Mo.OTA_SIZE) " (slot ${b.arg} B)" else "")
        send(port, data, pct)
    }

    /**
     * The chunks, [Mo.OTA_WINDOW] in flight, until the board has all of [data]. One coroutine
     * writes them, in offset order ([Port.post]); only the waits for their RESULTs overlap.
     */
    private suspend fun send(port: Port, data: ByteArray, pct: (Int) -> Unit) {
        val w = OtaWindow(data.size)
        val out = ArrayDeque<Pair<OtaWindow.Piece, Sent>>()
        var shown = -1
        try {
            while (!w.done) {
                while (w.canSend()) {
                    val p = w.take()
                    out.addLast(p to port.post(Frames.OTA_CHUNK, Mo.otaChunk(p.offset, data, p.offset, p.n), Times.CHUNK_MS))
                }
                if (out.isEmpty()) throw IOException("the board wrote ${w.written} of ${data.size} B")
                val (p, sent) = out.removeFirst()
                // no RESULT in time is an answer too (null): the board may have missed the piece
                val r = try { sent.result() } catch (e: Mo.TimedOut) { null }
                when (val v = if (r != null) w.onResult(p, r) else w.onLost(p)) {
                    is OtaWindow.Verdict.Go -> {}
                    is OtaWindow.Verdict.Fail -> throw Refused(Frames.OTA_CHUNK, r?.code ?: -1, v.why)
                }
                val now = (w.written * 100L / data.size).toInt()
                if (now != shown) { shown = now; pct(now) }
            }
        } finally {
            out.forEach { it.second.cancel() }
        }
    }

    /** A session other than [after] whose HELLO has come, within [timeoutMs]; with [foreignToo], a refused one too. */
    private suspend fun next(port: Port, after: Any, timeoutMs: Long, foreignToo: Boolean = false): Pair<Any, Mo.Hello>? =
        withTimeoutOrNull(timeoutMs) {
            while (true) {
                val c = port.current() ?: if (foreignToo) port.foreign() else null
                if (c != null && c.first !== after) return@withTimeoutOrNull c
                delay(Times.POLL_MS)
            }
            @Suppress("UNREACHABLE_CODE") null
        }

    /** The port over the USB link: its session as the token. */
    class LinkPort(private val link: Link) : Port {
        private fun up(): Pair<Link, MoUp>? = link.mo.value?.let { link to it }

        override fun current(): Pair<Any, Mo.Hello>? = up()?.let { it.second.session to it.second.hello }

        override fun foreign(): Pair<Any, Mo.Hello>? = link.foreign.value

        override suspend fun result(type: Int, payload: ByteArray, timeoutMs: Long): Mo.Result {
            val (link, _) = up() ?: throw IOException("no link")
            var got: Mo.Result? = null
            link.call(type, payload, timeoutMs) { f ->
                if (f.type != Frames.RESULT) return@call false
                got = Mo.result(f.payload) ?: throw IOException("short RESULT")
                true
            }
            return got ?: throw IOException("no RESULT")
        }

        override suspend fun post(type: Int, payload: ByteArray, timeoutMs: Long): Sent {
            val (link, _) = up() ?: throw IOException("no link")
            var got: Mo.Result? = null
            val w = link.begin(type, payload, timeoutMs) { f ->
                if (f.type != Frames.RESULT) return@begin false
                got = Mo.result(f.payload) ?: throw IOException("short RESULT")
                true
            }
            return object : Sent {
                override suspend fun result(): Mo.Result {
                    w.await()
                    return got ?: throw IOException("no RESULT")
                }
                override fun cancel() = w.cancel()
            }
        }
    }
}

/**
 * Which OTA_CHUNK goes next (§6): pieces of [chunk] bytes, at most [window] without their
 * RESULT. `ota_offset` (the board missed a piece, or has more than we thought) starts again
 * at the board's offset; a piece with no RESULT at all ([onLost]) starts again at what the
 * board last said it had written. The refusals of pieces sent before a restart are stale and
 * only counted out; their oks still count. Pure (OtaWindowTest).
 */
class OtaWindow(val size: Int, val chunk: Int = Mo.OTA_CHUNK_MAX, val window: Int = Mo.OTA_WINDOW,
                private val maxResends: Int = 32) {
    class Piece(val offset: Int, val n: Int, val gen: Int)

    sealed interface Verdict {
        data object Go : Verdict
        data class Fail(val why: String) : Verdict
    }

    /** The next offset to send. */
    var next = 0
        private set
    /** Bytes the board says it has written. */
    var written = 0
        private set
    var resends = 0
        private set
    private var gen = 0
    private var inFlight = 0

    val done: Boolean get() = written >= size && inFlight == 0

    fun canSend(): Boolean = next < size && inFlight < window

    fun take(): Piece {
        check(canSend())
        val p = Piece(next, minOf(chunk, size - next), gen)
        next += p.n
        inFlight++
        return p
    }

    fun onResult(p: Piece, r: Mo.Result): Verdict {
        inFlight--
        if (r.code == Mo.OK) {
            if (r.arg > size) return Verdict.Fail("chunk: written ${r.arg} > $size")
            written = maxOf(written, r.arg.toInt())
            return Verdict.Go
        }
        if (p.gen != gen) return Verdict.Go          // sent before the restart: its refusal says nothing new
        if (r.code != Mo.OTA_OFFSET) return Verdict.Fail("chunk: ${r.name}")
        val at = r.arg
        if (at == p.offset.toLong() || at > size) return Verdict.Fail("chunk: the board wants offset $at for ${p.offset}")
        return restart(at.toInt())
    }

    /** [p] got no RESULT in its time: again from what the board last confirmed. */
    fun onLost(p: Piece): Verdict {
        inFlight--
        if (p.gen != gen) return Verdict.Go
        return restart(written)
    }

    private fun restart(at: Int): Verdict {
        if (++resends > maxResends) return Verdict.Fail("chunk: $resends resends")
        gen++
        next = at
        written = at
        return Verdict.Go
    }
}
