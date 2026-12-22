package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq

/**
 * The engine's (S3000, 0x7E0) diagnostic session, shared by the engine watch and the engine's
 * codes. This S3000 answers its reads only in `10 C0`: mo-4580, 2026-12-16 (boot 2155), `7F 17 80`
 * and `7F 21 80` in the default session, every read answered inside RenScan's `10 C0`. The owner's
 * word (form #412, 2026-12-16): the app opens it ALWAYS, driving too; reads only; `3E 01` keeps it.
 *
 * - [need] is the session request a client sends before its read: `10 C0` when not open (or it
 *   lapsed: nothing for [EXPIRE_MS]), `3E 01` when nothing went for [TP_MS].
 * - A refused `10 C0` / `3E 01`, a "not in this session" or a timeout is a failure; only a positive
 *   read clears them (an open session whose reads are refused is no success). [FAILS_MAX] in a row
 *   end a round: a back-off of [BACKOFF_MS] doubled each round; after [ROUNDS_MAX] rounds it is
 *   [stopped]: one probe (`10 C0`, its read) every [PROBE_MS], never more; a positive read ends it.
 * - The start window (`start`, the engine watch's: from the ignition to 60 s after the engine
 *   runs; a Check Injection comes at the start): never a long pause, never a stop: [FAILS_MAX] in a
 *   row wait [START_WAIT_MS], the rounds untouched; a stop or a back-off from before does not hold it.
 * - Starts over ([reset]): a new link session, the client switched on again; and [quiet]: the
 *   board refuses requests for a silent bus (`obd_quiet`) for [QUIET_RESET_MS] without a break
 *   (ignition off, the ECUs asleep), so the ECU wakes with no session. A bus that sleeps and wakes
 *   faster than that resets nothing: the rounds' limit holds.
 * - [readOnly]: what the engine's clients may send at all (no write, clear, routine, reset, IO).
 *
 * Pure: EngineSessionTest.
 */
class EngineSession {
    var open = false
        private set
    private var lastAt = NEVER
    private var fails = 0
    var rounds = 0
        private set
    private var waitUntil = 0L
    private var probeAt = 0L
    private var startWaitUntil = 0L
    // the silent-bus episode: its first and last obd_quiet, and whether it reset already
    private var quietFrom = NEVER
    private var quietLast = NEVER
    private var quietDone = false
    var stopped = false
        private set
    /** The last failure's word, for «Фонове читання» and the log ("" none). */
    var why = ""
        private set

    fun reset() {
        open = false; lastAt = NEVER; fails = 0; rounds = 0; waitUntil = 0; probeAt = 0; startWaitUntil = 0
        stopped = false; why = ""
    }

    /**
     * The board refused a request because the bus is silent (`obd_quiet`) at [now]. One that comes
     * within [QUIET_GAP_MS] of the last goes on the same episode; an episode [QUIET_RESET_MS] long
     * (ignition off, the ECU asleep) starts the engine over, once.
     */
    fun quiet(now: Long): Boolean {
        open = false
        if (now - quietLast > QUIET_GAP_MS) { quietFrom = now; quietDone = false }
        quietLast = now
        if (quietDone || now - quietFrom < QUIET_RESET_MS) return false
        reset(); quietDone = true
        return true   // the ignition went off: what counts a trip ends it
    }

    /** Not to be asked now: stopped and its probe not due, or in a back-off; in the start window only its short wait. */
    fun blocked(now: Long, start: Boolean = false): Boolean = when {
        start -> now < startWaitUntil
        stopped -> now < probeAt
        else -> now < waitUntil
    }

    /** In a back-off (not stopped). */
    fun backingOff(now: Long): Boolean = !stopped && now < waitUntil

    /** The session request to send before a read at [now], or null (open and fresh). */
    fun need(now: Long): DiagReq? {
        if (open && now - lastAt >= EXPIRE_MS) open = false
        return when {
            !open -> OPEN
            now - lastAt >= TP_MS -> TP
            else -> null
        }
    }

    /**
     * The reply to [req] ([OPEN] or [TP]): true when the session is open after it. [start]: the
     * engine watch's start window, where a cranking ECU may stay silent a while: short waits, no stop.
     */
    fun session(req: DiagReq, r: DiagReply, now: Long, start: Boolean = false): Boolean {
        val want = if (req === OPEN) 0x50 else 0x7E
        val b = (r as? DiagReply.Ok)?.bytes
        if (b != null && b.isNotEmpty() && b[0].toInt() and 0xFF == want) {
            // not a success of its own: an open session whose reads are refused must still stop
            open = true; lastAt = now
            return true
        }
        open = false
        fail(now, r, start)
        return false
    }

    /** A read's reply inside the session: a positive one keeps it; "not in this session" / a timeout is a failure. */
    fun read(r: DiagReply, now: Long, start: Boolean = false) {
        when {
            r is DiagReply.Ok -> { lastAt = now; fails = 0; rounds = 0; stopped = false; why = "" }
            r is DiagReply.Negative && (r.nrc == 0x80 || r.nrc == 0x7F) -> { open = false; fail(now, r, start) }
            r is DiagReply.Timeout -> { open = false; fail(now, r, start) }
            r is DiagReply.Negative -> lastAt = now   // the ECU answered: the session holds, the read is the client's
            else -> Unit
        }
    }

    private fun fail(now: Long, r: DiagReply, start: Boolean) {
        why = PollClient.whyOf(r)
        if (start) {
            // the start window: short waits, no rounds, no stop (the reviewer, 2026-12-16)
            if (++fails >= FAILS_MAX) { fails = 0; startWaitUntil = now + START_WAIT_MS }
            return
        }
        if (stopped) { probeAt = now + PROBE_MS; return }   // a probe that failed: the next in PROBE_MS
        if (++fails < FAILS_MAX) return
        fails = 0
        if (++rounds >= ROUNDS_MAX) { stopped = true; probeAt = now + PROBE_MS; return }
        waitUntil = now + (BACKOFF_MS shl (rounds - 1))
    }

    companion object {
        const val TX = 0x7E0
        /** Tester present after this long with nothing sent (Renault's S3 is ~5 s). */
        const val TP_MS = 2_000L
        /** Nothing for this long: the session is gone, open it again. */
        const val EXPIRE_MS = 4_500L
        const val FAILS_MAX = 3
        /** The start window's wait after [FAILS_MAX] failures (cranking: the ECU may not answer for a while). */
        const val START_WAIT_MS = 2_000L
        /** A silent bus this long without a break starts the engine over (ignition off). */
        const val QUIET_RESET_MS = 30_000L
        /** obd_quiet refusals further apart than this are two episodes (the poller asks again every 2 s). */
        const val QUIET_GAP_MS = 10_000L
        const val BACKOFF_MS = 30_000L
        const val ROUNDS_MAX = 4
        /** Stopped: one probe this often (the reviewer: rarely, never "never"). */
        const val PROBE_MS = 300_000L
        private const val NEVER = Long.MIN_VALUE / 2

        val OPEN = DiagReq(TX, PollClient.bytes(0x10, 0xC0))
        val TP = DiagReq(TX, PollClient.bytes(0x3E, 0x01))

        /** A request the engine's clients may send: `10 C0`, `3E 01`, `21 xx`, `17 FF 00`, `19 02 xx`. */
        fun readOnly(b: ByteArray): Boolean {
            if (b.isEmpty()) return false
            val u = { i: Int -> if (i < b.size) b[i].toInt() and 0xFF else -1 }
            return when (u(0)) {
                0x10 -> b.size == 2 && u(1) == 0xC0
                0x3E -> b.size == 2 && u(1) == 0x01
                0x21 -> b.size == 2
                0x17 -> b.size == 3
                0x19 -> b.size == 3 && u(1) == 0x02
                else -> false
            }
        }
    }
}
