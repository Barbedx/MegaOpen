package ua.megaopen.companion.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.Mo
import ua.megaopen.companion.link.MoUp
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * The board's logs to the app (mo-protocol-2.0.md §3, §8, §9, §17.5): on each session, the
 * run before's last words; the log ring (and the CAN ring when «Хмара» › CAN is on) pulled from
 * where the app stopped to the newest segment, every closed segment kept in the [Outbox] and
 * then acked; the blackbox's dumped slots pulled, checked, kept and acked. Then the newest
 * segments again every [POLL_MS]. The board holds no token: the Outbox takes them to GitHub.
 *
 * Cursors are kept per board (its folder) and ring in [Cloud.note]; the newest, still growing
 * segment is kept in [dir] as it comes and goes to the Outbox at most every [PARTIAL_MS].
 */
class BoardLogs(private val dir: File, private val cloud: Cloud, private val outbox: Outbox,
                private val say: (String) -> Unit, private val can: CanSink? = null,
                /** 0x60D says the key is off (Sig.keyOff): the open CAN segment goes now, the head unit may sleep any moment. */
                private val keyOff: () -> Boolean = { false },
                /** The engine runs (a fresh rpm over idle's floor): its stop is the drive's end, the open CAN segment goes at once. */
                private val engineRuns: () -> Boolean = { false }) {
    /** One request on the session ([ua.megaopen.companion.link.LinkSession.call]). */
    fun interface Call {
        suspend fun call(type: Int, payload: ByteArray, timeoutMs: Long, take: (Frames.Frame) -> Boolean)
    }

    /**
     * Where the CAN ring's segments go besides the cloud: the app's own record
     * ([ua.megaopen.companion.capture.CanCapture]). The ring is pulled when either wants it.
     */
    interface CanSink {
        fun wanted(): Boolean
        /** A closed segment of [h]'s boot, kept before its ack. */
        suspend fun segment(device: String, h: Mo.Hello, seg: Long, bytes: ByteArray)
        /** A hole in what the app took of the ring. */
        suspend fun gap(device: String, h: Mo.Hello, g: RingPlan.Gap)
        /** The segments of [boot] it still keeps, by number: what the cloud gets when its CAN is switched on later. */
        suspend fun kept(device: String, boot: Long): Map<Long, suspend () -> ByteArray?> = emptyMap()
    }

    /** The board said no to a pull or an ack. */
    class Refused(val code: Int) : IOException(Mo.codeName(code))

    fun start(scope: CoroutineScope, sessions: Flow<MoUp?>) {
        scope.launch {
            sessions.distinctUntilChanged { a, b -> a?.session === b?.session }.collectLatest { up ->
                if (up == null) return@collectLatest
                bbSkip.clear()
                // One timeout or refusal on a live session must not stop the catch-up for the rest of
                // the drive (the rings keep overwriting): again after RETRY_MS while the session is up.
                while (true) {
                    try {
                        run({ t, p, ms, take -> up.session.call(t, p, ms, take) }, up.hello, up.lastWords, loop = true)
                        return@collectLatest
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        say("board logs: ${e.message ?: e.javaClass.simpleName}")
                    }
                    if (up.session.closed) return@collectLatest   // the session ended under it
                    delay(RETRY_MS)
                }
            }
        }
    }

    private val partialAt = HashMap<String, Long>()

    /** One session: [loop] false does one pass (the tests), true goes on until cancelled. */
    suspend fun run(port: Call, h: Mo.Hello, lastWords: Deferred<String>, loop: Boolean, now: () -> Long = System::currentTimeMillis) {
        cloud.meet(h.name)
        val device = Cloud.deviceOf(h.name)
        if (device.isEmpty()) return
        lastWords(device, h, lastWords)
        if (h.recovery) return
        val bb = "bb" in h.caps
        if (!bb && "ring" !in h.caps) return
        while (true) {
            // The blackbox each pass, not once a session: an event mid-drive is taken (and its slot
            // freed) while the app is there, or the next events find no empty slot.
            if (bb) blackbox(port, device)
            if ("ring" in h.caps) {
                ring(port, device, h, Mo.RING_LOG, now)
                if (cloudCan()) backfill(device, h)
                if (cloudCan() || can?.wanted() == true) ring(port, device, h, Mo.RING_CAN, now)
            }
            if (!loop) return
            // the next pass in POLL_MS, or at once when the drive ends: the open CAN segment holds the stop
            var waited = 0L
            while (waited < POLL_MS && !driveEnd()) { delay(END_STEP_MS); waited += END_STEP_MS }
        }
    }

    private var ran = false
    private var wasKeyOff = false
    /** A drive's end was seen and the open CAN segment's copy has not gone since. */
    private var endTail = false

    /**
     * The drive ends now: the engine stopped, or the key went off (owner, 2026-12-22: five records of
     * thirteen ended with the engine running, mo-4580 boots 2165 .. 2184). True once for each; the
     * pass that follows sends the open CAN segment whatever the bus does ([endTail]).
     */
    internal fun driveEnd(): Boolean {
        val runs = engineRuns()
        val off = keyOff()
        val end = ran && !runs || off && !wasKeyOff
        ran = runs; wasKeyOff = off
        if (end) endTail = true
        return end
    }

    private suspend fun lastWords(device: String, h: Mo.Hello, lw: Deferred<String>) {
        // Bounded: a lost FIN frame must not hold the session's rings and blackbox.
        val text = try { withTimeoutOrNull(LW_MS) { lw.await() } ?: "" } catch (e: CancellationException) { throw e } catch (e: Exception) { "" }
        val key = "lw:$device"
        if (text.isEmpty() || cloud.note(key) == h.boot.toString()) return
        val head = "board ${h.name} fw ${h.fw} build ${h.build}: boot ${h.boot} started (${h.image}), reset ${h.reset}, " +
            "crashes ${h.crashes}. The run before it ended with:\n"
        outbox.add(Cloud.Cat.Logs, device, "${RingPlan.bootDir(h.boot)}/before.txt", (head + text).toByteArray())
        cloud.setNote(key, h.boot.toString())
        say("board logs: the run before boot ${h.boot} (reset ${h.reset}): ${text.length} B of last words kept")
    }

    // ---- rings --------------------------------------------------------------------------------

    private suspend fun ring(port: Call, device: String, h: Mo.Hello, ring: Int, now: () -> Long) {
        val key = "ring:$device:$ring"
        var info = stat(port, ring)
        val (start, gap) = RingPlan.resume(RingPlan.Cursor.parse(cloud.note(key)), h.boot, info)
        var c = start
        if (gap != null) {
            say("board logs: ${gapNote(device, h, ring, gap).trim()}")
        }
        cloud.setNote(key, c.text())
        var grew = false
        while (true) {
            val (seg, _) = RingPlan.next(c, info) ?: return if (ring == Mo.RING_CAN && (!grew || endTail || keyOffDue(device, now()))) tail(port, device, h, c, now()) else Unit
            grew = true
            val part = File(dir, "$device/${RingPlan.name(ring, h.boot, seg)}")
            // The part file is what the app holds of this segment, so the pull resumes at its length,
            // not at the note's offset: the two are written apart, and a kill between them (or a
            // failed ack after the part went) would otherwise leave a tail-only or doubled copy.
            val off = withContext(Dispatchers.IO) { if (part.exists()) part.length() else 0L }
            val got = ByteArrayOutputStream()
            var closed = false
            var firstClosed: Boolean? = null
            val r = try {
                pull(port, Frames.RING_PULL, Mo.ringPull(ring, seg, off)) { f ->
                    val d = Mo.ringData(f.payload) ?: throw IOException("short RING_DATA")
                    if (d.seg != seg || d.offset != off + got.size()) throw IOException("RING_DATA out of order")
                    got.write(d.bytes)
                    closed = d.closed
                    if (firstClosed == null) firstClosed = d.closed
                }
            } catch (e: Refused) {
                if (e.code != Mo.GONE && e.code != Mo.RANGE) throw e
                info = stat(port, ring)        // overwritten under us, or the ring moved: look again
                val (again, g) = RingPlan.resume(c, h.boot, info)
                if (g != null) gapNote(device, h, ring, g)
                c = if (again == c) RingPlan.Cursor(h.boot, c.seg + 1, 0) else again
                cloud.setNote(key, c.text())
                continue
            }
            withContext(Dispatchers.IO) {
                part.parentFile?.mkdirs()
                if (off == 0L) part.writeBytes(r) else part.appendBytes(r)
            }
            if (closed) {
                // A CAN segment's header (segLen, records) is patched by the board as the segment grows:
                // a copy whose first bytes came while it grew holds a stale one (mo-4580 boot 2151:
                // 69 of 70 pushed segments said 13001 of 65515 bytes). Taken again once it is closed.
                if (ring == Mo.RING_CAN && !(off == 0L && firstClosed == true)) header(port, ring, seg, part)
                val all = withContext(Dispatchers.IO) { part.readBytes() }
                if (ring == Mo.RING_LOG || cloudCan()) {
                    outbox.add(cat(ring), device, RingPlan.name(ring, h.boot, seg), body(ring, all))
                    if (ring == Mo.RING_CAN) cloud.setNote(sentKey(device), "${h.boot}:$seg")
                }
                if (ring == Mo.RING_CAN && can?.wanted() == true) can.segment(device, h, seg, all)
                ack(port, Frames.RING_ACK, Mo.ringAck(ring, seg))
                c = RingPlan.Cursor(h.boot, seg + 1, 0)
                cloud.setNote(key, c.text())
                // Last: until the cursor has moved on, the whole copy is what a retry resumes from.
                withContext(Dispatchers.IO) { part.delete() }
            } else {
                c = RingPlan.Cursor(h.boot, seg, off + r.size)
                // the newest segment, still growing: a copy now and then, so a quiet board's log is seen
                val t = now()
                if (ring == Mo.RING_LOG && t - (partialAt["$key:${h.boot}"] ?: 0L) >= PARTIAL_MS) {
                    partialAt["$key:${h.boot}"] = t
                    val all = withContext(Dispatchers.IO) { part.readBytes() }
                    outbox.add(cat(ring), device, RingPlan.name(ring, h.boot, seg), body(ring, all))
                }
            }
            cloud.setNote(key, c.text())
            if (!closed && r.isEmpty()) return
        }
    }

    /**
     * The newest CAN segment stopped growing for a whole pass: the bus sleeps, and the board may
     * lose its power before the segment is ever closed (a segment closes only when full). A copy
     * goes now, once for each length; the whole one replaces it if the car wakes. Without it the
     * last seconds of a drive, the engine's stop, never came (mo-4580 boots 2171, 2175, 2177; #488).
     */
    /**
     * The key is off and no copy of the open segment went for [KEYOFF_TAIL_MS]: one now, though the
     * bus still talks (21.12: the head unit cut the board's power ~4 min after locking, in the middle
     * of the board's own sleep dump; 20.12 16:35's stop never came).
     */
    private fun keyOffDue(device: String, t: Long) = keyOff() && t - (tailAt[device] ?: Long.MIN_VALUE / 2) >= KEYOFF_TAIL_MS

    private val tailAt = HashMap<String, Long>()

    private suspend fun tail(port: Call, device: String, h: Mo.Hello, c: RingPlan.Cursor, t: Long) {
        if (!cloudCan() || c.off <= RingPlan.CAN_HEADER || tailSent[device] == c) return
        val part = File(dir, "$device/${RingPlan.name(Mo.RING_CAN, h.boot, c.seg)}")
        if (withContext(Dispatchers.IO) { part.length() } != c.off) return
        header(port, Mo.RING_CAN, c.seg, part)
        outbox.add(Cloud.Cat.Can, device, RingPlan.name(Mo.RING_CAN, h.boot, c.seg), withContext(Dispatchers.IO) { part.readBytes() })
        tailSent[device] = c
        tailAt[device] = t
        endTail = false
    }

    /** The open CAN segment's copy already sent ([tail]), by board. */
    private val tailSent = HashMap<String, RingPlan.Cursor>()

    private fun cloudCan() = Cloud.Cat.Can in cloud.config.on

    /** The last CAN segment put in the Outbox, "boot:seg". */
    private fun sentKey(device: String) = "cansent:$device"

    /** The closed segment's header ([RingPlan.CAN_HEADER] bytes) again, over the part file's first bytes. */
    private suspend fun header(port: Call, ring: Int, seg: Long, part: File) {
        val head = try {
            pull(port, Frames.RING_PULL, Mo.ringPull(ring, seg, 0, RingPlan.CAN_HEADER.toLong())) {}
        } catch (e: Refused) {
            say("board logs: CAN segment $seg's header not taken again (${Mo.codeName(e.code)}): kept as it came")
            return
        }
        if (head.size < RingPlan.CAN_HEADER) return
        withContext(Dispatchers.IO) {
            java.io.RandomAccessFile(part, "rw").use { it.seek(0); it.write(head, 0, RingPlan.CAN_HEADER) }
        }
    }

    /**
     * The cloud's CAN switched on after the app took segments for its own record only (mo-4580,
     * boot 2151: 0..156 acked, 157..226 on GitHub): what the record still keeps of this boot and
     * the Outbox never got goes now, so the start of the drive is not lost.
     */
    private suspend fun backfill(device: String, h: Mo.Hello) {
        val sink = can ?: return
        val sent = RingPlan.sentUpTo(cloud.note(sentKey(device)), h.boot)
        val kept = sink.kept(device, h.boot).filterKeys { it > sent }
        if (kept.isEmpty()) return
        for ((seg, read) in kept.toSortedMap()) read()?.let { outbox.add(Cloud.Cat.Can, device, RingPlan.name(Mo.RING_CAN, h.boot, seg), it) }
        cloud.setNote(sentKey(device), "${h.boot}:${kept.keys.max()}")
        say("board logs: ${kept.size} CAN segment(s) of boot ${h.boot} the app kept before the cloud's CAN was on: to GitHub now")
    }

    /** A hole: a note to the cloud (the CAN one when the cloud takes CAN), and to the app's CAN record. */
    private suspend fun gapNote(device: String, h: Mo.Hello, ring: Int, g: RingPlan.Gap): String {
        val (rel, text) = RingPlan.gapNote(ring, g, h.reset, h.boot)
        if (ring == Mo.RING_LOG || cloudCan()) outbox.add(cat(ring), device, rel, text.toByteArray())
        if (ring == Mo.RING_CAN) can?.gap(device, h, g)
        return text
    }

    private fun cat(ring: Int) = if (ring == Mo.RING_LOG) Cloud.Cat.Logs else Cloud.Cat.Can
    private fun body(ring: Int, b: ByteArray) = if (ring == Mo.RING_LOG) RingPlan.logText(b) else b

    private suspend fun stat(port: Call, ring: Int): Mo.RingInfo {
        var info: Mo.RingInfo? = null
        var code = -1
        port.call(Frames.RING_STAT, Mo.ringStat(ring), ASK_MS) { f ->
            when (f.type) {
                Frames.RING_INFO -> info = Mo.ringInfo(f.payload) ?: throw IOException("short RING_INFO")
                Frames.RESULT -> code = Mo.result(f.payload)?.code ?: Mo.BAD
                else -> return@call false
            }
            true
        }
        return info ?: throw Refused(code)
    }

    /** One pull's bytes, every data frame to [each] in order; [Refused] for a RESULT instead. */
    private suspend fun pull(port: Call, type: Int, payload: ByteArray, each: (Frames.Frame) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        var code = Mo.OK
        port.call(type, payload, PULL_MS) { f ->
            when (f.type) {
                Frames.RING_DATA, Frames.BB_DATA -> {
                    each(f)
                    out.write(f.payload, if (f.type == Frames.RING_DATA) 12 else 8, f.payload.size - if (f.type == Frames.RING_DATA) 12 else 8)
                    f.fin
                }
                Frames.RESULT -> { code = Mo.result(f.payload)?.code ?: Mo.BAD; true }
                else -> false
            }
        }
        if (code != Mo.OK) throw Refused(code)
        return out.toByteArray()
    }

    private suspend fun ack(port: Call, type: Int, payload: ByteArray) {
        var code = Mo.BAD
        port.call(type, payload, ASK_MS) { f ->
            if (f.type != Frames.RESULT) return@call false
            code = Mo.result(f.payload)?.code ?: Mo.BAD
            true
        }
        if (code != Mo.OK) throw Refused(code)
    }

    // ---- blackbox -----------------------------------------------------------------------------

    /** Slots this session could not take ("board:seq"): kept on the board, not pulled every pass; asked again next session. */
    private val bbSkip = HashSet<String>()

    private suspend fun blackbox(port: Call, device: String) {
        var slots: List<Mo.BbSlot>? = null
        port.call(Frames.BB_LIST, ByteArray(0), ASK_MS) { f ->
            when (f.type) {
                Frames.BB_INFO -> slots = Mo.bbInfo(f.payload) ?: throw IOException("short BB_INFO")
                Frames.RESULT -> {}
                else -> return@call false
            }
            true
        }
        for (s in slots.orEmpty().filter { it.dumped && "$device:${it.seq}" !in bbSkip }) {
            val file = File(dir, "$device/bb-${s.seq}.part")
            try {
                withContext(Dispatchers.IO) { file.parentFile?.mkdirs(); file.delete() }
                var off = 0L
                while (off < s.pullLen) {
                    val b = pull(port, Frames.BB_PULL, Mo.bbPull(s.slot, s.seq, off, minOf(BB_PIECE, s.pullLen - off))) { f ->
                        val d = Mo.bbData(f.payload) ?: throw IOException("short BB_DATA")
                        if (d.slot != s.slot) throw IOException("BB_DATA of slot ${d.slot}")
                    }
                    if (b.isEmpty()) throw IOException("slot ${s.slot}: nothing at $off")
                    withContext(Dispatchers.IO) { file.appendBytes(b) }
                    off += b.size
                }
                val all = withContext(Dispatchers.IO) { file.readBytes() }
                val bad = RingPlan.bbCheck(s, all)
                if (bad != null) {
                    bbSkip += "$device:${s.seq}"
                    say("board logs: blackbox slot ${s.slot} seq ${s.seq} did not read whole ($bad): kept on the board")
                    continue
                }
                // The CAN segments the cloud already has (Хмара › CAN) are not sent twice (#458).
                val out = if (cloudCan()) RingPlan.bbTrim(all, cloud.note(sentKey(device))) else all
                outbox.add(Cloud.Cat.Blackbox, device, RingPlan.bbName(s), out)
                ack(port, Frames.BB_ACK, Mo.bbAck(s.slot, s.seq))
                say("board logs: blackbox ${s.eventName} seq ${s.seq} (${all.size} B" +
                    (if (out.size != all.size) ", ${out.size} B sent: the rest is on the cloud as segments" else "") + ") kept and acked")
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // This slot only (Refused too): the rings and the other slot go on.
                bbSkip += "$device:${s.seq}"
                say("board logs: blackbox slot ${s.slot} seq ${s.seq}: ${e.message}")
            } finally {
                withContext(Dispatchers.IO) { file.delete() }
            }
        }
    }

    companion object {
        const val ASK_MS = 5_000L
        /** A whole 64 kB segment at the board's 200 kB/s with room to spare. */
        const val PULL_MS = 30_000L
        const val BB_PIECE = 256L * 1024
        const val POLL_MS = 10_000L
        /** How often the wait between passes looks for the drive's end. */
        const val END_STEP_MS = 500L
        /** A pass that failed on a live session is tried again after this. */
        const val RETRY_MS = 5_000L
        /** How long the run before's last words are waited for. */
        const val LW_MS = 5_000L
        /** The board's log segment still growing goes this often (#467: was 5 min). */
        const val PARTIAL_MS = 60_000L
        /** With the key off, a copy of the open CAN segment this often (the head unit sleeps ~4 min after locking). */
        const val KEYOFF_TAIL_MS = 20_000L
    }
}
