package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq

/**
 * The engine's stop, read closely (#488: DF079 / 0638 "spring check" is stored within half a second
 * of the stop, and the ordinary round read the throttle 3 times a second then and `21 A7`, the
 * spring bit, never): from the ignition going off (`21 A1` +APC) or the rpm reaching zero, until
 * [AFTER_STOP_MS] after zero, only [PLAN] is read, everything else waits. Reads only; no session
 * beyond the engine watch's own, nothing to wake or hold an ECU.
 *
 * It slows down by itself (each period doubled, [SLOWEST] times at most) on a failure (a timeout,
 * a refusal, a negative) or [SLOW_IN_ROW] replies in a row over [SLOW_MS], and the next such ends
 * it. A missed slot is dropped, never made up. It ends at once on a restart, the key off (the board
 * refuses then), a lost link or the watch switched off. Each reply goes to [line] as it comes, whole, with its
 * time, so a board that loses its power loses nothing already read.
 *
 * [heard] gets every reply of the engine's, whoever asked; times are the poller's monotonic ms,
 * [wall] the log's. Pure: StopRecordTest.
 */
class StopRecord(private val wall: () -> Long = System::currentTimeMillis) {
    private class Slot(val req: DiagReq, val everyMs: Long) { var at = 0L }

    private val slots = PLAN.map { (b, ms) -> Slot(DiagReq(EngineWatchClient.TX, b, TIMEOUT_MS), ms) }

    /** The start, the end and why (the board's log and the app's); each reply ([line], the app's log). */
    var say: (String) -> Unit = {}
    var line: (String) -> Unit = {}
    /** The car's rpm from the broadcast (null: not known): a crank is seen here while the ECU is silent. */
    var rpm: () -> Double? = { null }

    var active = false
        private set
    /** The engine ran and nothing was recorded since. */
    private var armed = false
    private var startedAt = 0L
    /** When a reply first said rpm 0 (NONE: not yet). */
    private var zeroAt = NONE
    private var apcOff = false
    private var carZero = false
    private var slower = 0
    private var slowRow = 0
    private var replies = 0
    private var failures = 0

    /** [r] is one of this record's own requests (the codes' request is not among the watch's reads). */
    fun owns(r: DiagReq) = slots.any { it.req === r }

    /** The read due at [now], the most overdue first (even: [PLAN]'s order); null: none yet (or not [active]). */
    fun due(now: Long): DiagReq? {
        tick(now)
        if (!active) return null
        return slots.filter { it.at <= now }.minByOrNull { it.at }?.req
    }

    /** The time is up, or the broadcast says the engine turns again. The poller calls it each turn. */
    fun tick(now: Long) {
        if (!active) return
        val r = rpm()
        if (r == 0.0) carZero = true
        when {
            zeroAt != NONE && carZero && r != null && r > 0 -> end(now, "engine turns again")
            zeroAt != NONE && now - zeroAt >= AFTER_STOP_MS -> end(now, "done")
            now - startedAt >= MAX_MS -> end(now, "time limit")
        }
    }

    /** A reply of the engine's to [req], asked at [askedAt]. */
    fun heard(req: DiagReq, r: DiagReply, askedAt: Long, now: Long) {
        val b = (r as? DiagReply.Ok)?.bytes
        if (active) {
            write(req, r, askedAt, now)
            slots.firstOrNull { it.req === req }?.let { s -> do s.at += s.everyMs shl slower while (s.at <= now) }
        }
        val speed = if (b != null && b.size >= 10 && b[0] == A.toByte() && b[1] == 0xA0.toByte()) u(b, 8) shl 8 or u(b, 9) else null
        val apc = if (b != null && b.size >= 3 && b[0] == A.toByte() && b[1] == 0xA1.toByte()) u(b, 2) and 0x80 != 0 else null
        if (!active) {
            if (speed != null && speed > EngineWatchClient.RUNNING_RPM) armed = true
            if (armed && (speed == 0 || apc == false)) start(now, if (speed == 0) "rpm 0" else "ignition off")
            if (active) { if (speed == 0) zeroAt = now; if (apc == false) apcOff = true; write(req, r, askedAt, now) }
            return
        }
        if (speed == 0 && zeroAt == NONE) zeroAt = now
        if (apc == false) apcOff = true
        when {
            speed != null && speed > 0 && zeroAt != NONE -> return end(now, "engine turns again")
            apc == true && apcOff -> return end(now, "ignition on again")
            r is DiagReply.Lost -> return end(now, "link lost (${r.why})")
            r is DiagReply.Refused && (r.name == PollScheduler.KEY_OFF || r.name == PollScheduler.QUIET) -> return end(now, r.name)
        }
        judge(r, now - askedAt, now)
    }

    /** One reply as a line: since the start, the wall clock, the request, its round trip, the whole reply or its refusal. */
    private fun write(req: DiagReq, r: DiagReply, askedAt: Long, now: Long) {
        replies++
        val at = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT).format(java.util.Date(wall()))
        line("stop-record %+.3f %s %s rtt %d: ".format(java.util.Locale.ROOT, (now - startedAt) / 1000.0, at, req.hex, now - askedAt) +
            ((r as? DiagReply.Ok)?.bytes?.let(::hex) ?: PollClient.whyOf(r)))
    }

    /** One of the safeguards: the pace halved on trouble, the record over when it is at its slowest. */
    private fun judge(r: DiagReply, tookMs: Long, now: Long) {
        val why = when {
            r !is DiagReply.Ok -> { failures++; PollClient.whyOf(r) }
            tookMs > SLOW_MS -> if (++slowRow >= SLOW_IN_ROW) "slow replies, $tookMs ms" else return
            else -> { slowRow = 0; return }
        }
        slowRow = 0
        if (slower >= SLOWEST) return end(now, "ECU or link in trouble ($why)")
        slower++
        say("stop-record: slower, 1/${1 shl slower} of the pace ($why) at %+.3f s".format(java.util.Locale.ROOT, (now - startedAt) / 1000.0))
    }

    private fun start(now: Long, why: String) {
        active = true; armed = false
        startedAt = now; zeroAt = NONE; apcOff = false; carZero = false
        slower = 0; slowRow = 0; replies = 0; failures = 0
        slots.forEach { it.at = now }
        say("stop-record: start ($why): " + PLAN.joinToString { (b, ms) -> hex(b) + " every $ms ms" } + ", reads only")
    }

    /** Over, whatever it is doing; nothing when it does not run. */
    fun end(now: Long, why: String) {
        if (!active) return
        active = false
        say(("stop-record: end ($why) after %.3f s, $replies replies, $failures failed" + if (zeroAt == NONE) ", rpm 0 not seen" else ", rpm 0 at %+.3f s")
            .format(java.util.Locale.ROOT, (now - startedAt) / 1000.0, (zeroAt - startedAt) / 1000.0))
    }

    /** The link's session is new: what the engine did before is not known. */
    fun reset(now: Long) { end(now, "link lost"); armed = false }

    companion object {
        /** The reads and their periods, most wanted first: throttle 8, ignition/relay/levels 3, spring+learning 2, volts/rpm/pressures 2, codes 1 a second. */
        val PLAN: List<Pair<ByteArray, Long>> = listOf(
            PollClient.bytes(0x21, 0xA2) to 125L,
            PollClient.bytes(0x21, 0xA1) to 333L,
            PollClient.bytes(0x21, 0xA7) to 500L,
            PollClient.bytes(0x21, 0xA0) to 500L,
            PollClient.bytes(0x17, 0xFF, 0x00) to 1000L,
        )
        /** How long after the rpm reached zero. */
        const val AFTER_STOP_MS = 5_000L
        /** The whole record at most (the ignition off and the engine never at zero). */
        const val MAX_MS = 8_000L
        /** The S3000 answers in 1-3 ms (boots 2163-2175); a silence is known this soon. */
        const val TIMEOUT_MS = 300
        /** A round trip over this is slow (the usual is about 10 ms with the link). */
        const val SLOW_MS = 150L
        const val SLOW_IN_ROW = 3
        const val SLOWEST = 2
        private const val A = 0x61
        private const val NONE = Long.MIN_VALUE

        private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
        private fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
    }
}
