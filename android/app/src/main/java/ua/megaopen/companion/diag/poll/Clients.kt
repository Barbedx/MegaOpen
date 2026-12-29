package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.canview.Sources
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.ddt.WatchRow
import ua.megaopen.companion.diag.CarFile
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq
import ua.megaopen.companion.diag.FaultWords
import ua.megaopen.companion.diag.LockSigns
import java.text.Normalizer

/**
 * One source of the app's poller: a small state machine
 * the [PollScheduler] asks for its next request ([due], which changes nothing) and tells the
 * reply ([done]). Each keeps its own pace, gaps and back-off; the scheduler keeps one request in
 * flight. Pure: PollClientsTest.
 */
abstract class PollClient(val id: String, val ecu: Int?) {
    var on = false
        private set
    var intervalMs = 1000L
        protected set
    /** The state word of «Фонове читання» (canview/Sources: off, idle, waiting, live, backoff, stopped, refused). */
    var state = "off"
        protected set
    /** The last positive reply's time, null before one. */
    var lastOkAt: Long? = null
        protected set
    /** The last refusal or NRC, for the log and the view ("" none). */
    var lastWhy = ""
        protected set
    /** The board signals it writes. */
    abstract val signals: List<String>
    // No client looks at the car's speed (owner, 2026-12-22): every read, the plain `10 C0` session
    // it needs and a freeze frame go on the move as standing. Only what changes something (a clear,
    // a write, a command, the engineering and supplier sessions) waits for a standing car, and that
    // is the board's gate (src/diag/ObdGate: the modify tier), never the poller's: it sends none.
    open val warn: String? get() = null
    /** The different codes in the block's last faults reply, null before one. */
    open val dtc: Int? get() = null
    /** Of [dtc], those whose fault is there now (the rest only stored). */
    open val dtcNow: Int? get() = null
    /** Of [dtcNow], those there now in every read for [BlockClient.LONG_MS] or more. */
    open val dtcNowLong: Int? get() = null
    /** [dtc]'s codes with their names. */
    protected open val faults: List<Sources.Code> get() = emptyList()

    /** The request due at [now], or null. The scheduler sends what it gets (the engine watch counts it out). */
    abstract fun due(now: Long): DiagReq?

    /** The request [due] gave got no reply of its own (the queue was held on a refusal or a lost link): it comes again. */
    open fun notAnswered(now: Long) {}

    /** The reply to the request [due] gave ([req] is that object). */
    abstract fun done(req: DiagReq, r: DiagReply, now: Long, sig: SigSink)

    /** A new link session: the ECU's session is gone, an identification is asked again. */
    abstract fun reset(now: Long)

    /** Switched on or off, its interval (ms; null: it has none). Off clears its signals. */
    fun configure(on: Boolean, intervalMs: Long?, now: Long, sig: SigSink) {
        intervalMs?.let { this.intervalMs = it }
        if (on == this.on) return
        this.on = on
        held = false
        if (on) { state = "idle"; lastWhy = ""; reset(now) }
        else { state = "off"; signals.forEach { sig.put(it, null) } }
    }

    open fun view(now: Long): Sources.Source {
        val p = PollConfig.pace(id)
        return Sources.Source(
            id = id, ecu = ecu?.let { "%03X".format(it) }, on = on,
            intervalMs = if (p != null) intervalMs else null, intervals = p?.offered ?: emptyList(),
            warn = warn, dtc = dtc, dtcNow = dtcNow, dtcNowLong = dtcNowLong, codes = faults, state = state, agoMs = lastOkAt?.let { now - it }, fps = null, signals = signals,
            why = lastWhy.takeIf { state == "refused" && it.isNotBlank() },
            reqPerS = rate(now), replyMs = replyMs,
        )
    }

    /** Requests a second over the last [RATE_WINDOW_MS] (the engine watch shows it), null for the others. */
    protected open fun rate(now: Long): Double? = null
    /** The last reply's time from its request, ms; null when not kept. */
    protected open val replyMs: Long? get() = null

    protected fun ok(now: Long) { lastOkAt = now; state = "live"; lastWhy = "" }

    /** The board refused this client's request and the queue is held ([PollScheduler]): «Фонове читання» says so and why. */
    fun refused(why: String) { if (on) { state = "refused"; lastWhy = why; held = true } }

    /** A reply of the board's reaches this client again: the queue's refusal is over (its own word follows). */
    fun answered() { if (held) { held = false; if (state == "refused") { state = "idle"; lastWhy = "" } } }

    private var held = false

    protected fun why(r: DiagReply): String = whyOf(r)

    /** The engine's session failed or waits: «Фонове читання» says so ([EngineSession]). */
    protected fun sessionState(s: EngineSession, now: Long) {
        lastWhy = s.why
        if (s.stopped) state = "stopped" else if (s.backingOff(now)) state = "backoff"
    }

    companion object {
        const val MISSES_MAX = 3
        const val BACKOFF_MS = 30_000L
        const val RATE_WINDOW_MS = 5_000L

        fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

        fun whyOf(r: DiagReply): String = when (r) {
            is DiagReply.Negative -> "7F %02X".format(r.nrc)
            is DiagReply.Refused -> r.name
            DiagReply.Timeout -> "timeout"
            DiagReply.Bad -> "bad"
            is DiagReply.Lost -> r.why
            is DiagReply.Ok -> ""
        }

        fun replyTo(r: DiagReply, sid: Int, pid: Int = -1): ByteArray? {
            val b = (r as? DiagReply.Ok)?.bytes ?: return null
            if (b.isEmpty() || b[0].toInt() and 0xFF != sid + 0x40) return null
            if (pid >= 0 && (b.size < 2 || b[1].toInt() and 0xFF != pid)) return null
            return b
        }
    }
}

/**
 * The climate ECU (0x744): `21 C1` each interval -> `cabin_temp`, `clim_sun`; with [session]
 * the panel's `21 90` in a `10 C0` session (tester present `3E 01` every 2 s between passes, as
 * the board did) -> `clim_set` and the panel's state. The session is kept open the whole drive,
 * moving too (owner, 2026-12-22: the cabin's temperature must be there all the drive; this ECU
 * answers `21 C1` only inside it: mo-4580, 15-16.12 373 of 373 on the move in the session, 2 of
 * 382 on 21.12 without). A refused `10 C0` is asked again after [SES_WAIT_MS], doubled each time
 * up to [SES_WAIT_MAX_MS]; `7F 21 80` reopens the session at once. Three silent passes in a row:
 * 30 s back-off. `10 81` only when the client or its session is switched off.
 */
class ClimateClient(
    /** The climate's DDT reads: what cuts `21 C1` and `21 90` (asked until they are there, then kept). */
    private val reads: () -> List<Ddt.Request>,
) : PollClient(PollConfig.CLIMATE, TX) {
    private var q21C1: Ddt.Request? = null
    private var q2190: Ddt.Request? = null
    var session = true
    /** The climate file's other reads, one a pass after its own ([ReadRotation]); null: none. */
    var rotation: ReadRotation? = null
    var onNote: (String) -> Unit = {}
    private var extra: ua.megaopen.companion.ddt.Ddt.Request? = null
    private var extraOut: DiagReq? = null
    private var step = 0
    private var nextAt = 0L
    private var backoffUntil = 0L
    private var misses = 0
    private var inSes = false
    private var sesWaitUntil = 0L
    private var sesWait = SES_WAIT_MS
    private var tpAt = 0L

    override val signals = listOf("cabin_temp", "clim_sun", "clim_set", "clim_blower", "clim_dist", "clim_recirc", "clim_ac_req", "clim_clear")

    override fun reset(now: Long) {
        step = 0; nextAt = now; backoffUntil = 0; misses = 0; inSes = false; sesWaitUntil = 0; sesWait = SES_WAIT_MS
        extra = null; extraOut = null; rotation?.reset()
    }

    private fun wantSes(now: Long) = session && now >= sesWaitUntil

    override fun due(now: Long): DiagReq? {
        if ((!on || !session) && inSes) return CLOSE   // back to the default session
        if (!on) return null
        if (now < backoffUntil) return null
        // no session wanted now (switched off, or waiting after a refused `10 C0`) and none open: the
        // pass ends, or the step left pending would open what the line above closed
        if (step == 1 && !inSes && !wantSes(now)) endPass(now)
        if (step == 1) return if (inSes) R90 else OPEN
        if (step == 2) return extraOut
        if (now >= nextAt) return C1
        if (inSes && now - tpAt >= TP_MS) return TP
        return null
    }

    override fun done(req: DiagReq, r: DiagReply, now: Long, sig: SigSink) {
        when (req) {
            C1 -> {
                val q = q21C1 ?: CarReads.request(reads(), "21C1").also { q21C1 = it }
                val c = replyTo(r, 0x21, 0xC1)?.let { b -> q?.let { CarReads.clim21C1(b, it) } }
                if (c != null) {
                    ok(now); misses = 0
                    // the ECU's "no value" (0xFF) is no new reading: the last known one stands its time (SigBook.holdOf)
                    c.cabinX10?.let { sig.put("cabin_temp", it) }; sig.put("clim_sun", c.sunWm2)
                } else miss(r)
                if (BlockClient.notInSession(r)) inSes = false             // the session went: opened again in this pass
                if (on && r !is DiagReply.Timeout && (inSes || wantSes(now))) step = 1
                else if (r !is DiagReply.Timeout) extraOrEnd(now) else endPass(now)
            }
            OPEN -> if (replyTo(r, 0x10) != null) { inSes = true; tpAt = now; sesWait = SES_WAIT_MS } else {
                // refused or silent: again after a pause, never a storm, never "not until the next link session"
                sesWaitUntil = now + sesWait; sesWait = minOf(sesWait * 2, SES_WAIT_MAX_MS)
                lastWhy = why(r)
                endPass(now)
            }
            R90 -> {
                val q = q2190 ?: CarReads.request(reads(), "2190").also { q2190 = it }
                val p = replyTo(r, 0x21, 0x90)?.let { b -> q?.let { CarReads.clim2190(b, it) } }
                if (p != null) {
                    sig.put("clim_set", p.setX10); sig.put("clim_blower", p.blower); sig.put("clim_dist", p.dist)
                    sig.put("clim_recirc", p.recirc); sig.put("clim_ac_req", p.ac); sig.put("clim_clear", p.clear)
                    tpAt = now
                } else {
                    if (r is DiagReply.Negative && r.nrc == 0x80) inSes = false
                    lastWhy = why(r)
                }
                extraOrEnd(now)
            }
            TP -> if (replyTo(r, 0x3E) != null) tpAt = now else inSes = false
            CLOSE -> inSes = false
            else -> if (req === extraOut) {
                extra?.let { q -> rotation?.done(q, r, now)?.forEach(onNote) }
                if (r is DiagReply.Negative && (r.nrc == 0x80 || r.nrc == 0x7F)) inSes = false   // the session went
                extra = null; extraOut = null
                endPass(now)
            }
        }
    }

    /** One of the file's other reads after the pass's own, when there is one; else the pass ends. */
    private fun extraOrEnd(now: Long) {
        val q = rotation?.next()
        val b = q?.let { ua.megaopen.companion.diag.ObdReq.hexBytes(it.bytes) }
        if (q == null || b == null) return endPass(now)
        extra = q; extraOut = DiagReq(TX, b); step = 2
    }

    private fun miss(r: DiagReply) {
        lastWhy = why(r)
        if (r is DiagReply.Timeout) misses++ else if (r is DiagReply.Refused) state = "refused"
    }

    private fun endPass(now: Long) {
        step = 0
        nextAt = now + intervalMs
        if (misses >= MISSES_MAX) { misses = 0; backoffUntil = now + BACKOFF_MS; state = "backoff"; inSes = false }
    }

    companion object {
        const val TX = 0x744
        const val TP_MS = 2000L
        /** A refused or silent `10 C0`: the next after this, doubled each time ... */
        const val SES_WAIT_MS = 30_000L
        /** ... up to this. */
        const val SES_WAIT_MAX_MS = 300_000L
        val C1 = DiagReq(TX, bytes(0x21, 0xC1))
        val R90 = DiagReq(TX, bytes(0x21, 0x90))
        val OPEN = DiagReq(TX, bytes(0x10, 0xC0))
        val TP = DiagReq(TX, bytes(0x3E, 0x01))
        val CLOSE = DiagReq(TX, bytes(0x10, 0x81))
    }
}

/**
 * The UCH's indicator faults (0x745, DF012/DF013): each interval, moving or standing (owner,
 * 2026-12-22), `10 C0`, `21 14` -> `ind_fault_l/r`, `21 15` -> `ind_cur_l/r`. No `10 81`: the
 * UCH's session lapses by itself (closing it each pass is not needed, RenScan architect
 * 2026-12-15). A refused `21 14` stops it until switched on again; three silent passes: 30 s
 * back-off.
 */
class IndicatorsClient(
    /** The UCH's DDT reads: what cuts `21 14` and `21 15` (asked until they are there, then kept). */
    private val reads: () -> List<Ddt.Request>,
) : PollClient(PollConfig.INDICATORS, TX) {
    private var q2114: Ddt.Request? = null
    private var q2115: Ddt.Request? = null
    /** The UCH file's other reads, one a pass inside the pass's session ([ReadRotation]); null: none. */
    var rotation: ReadRotation? = null
    var onNote: (String) -> Unit = {}
    private var extra: ua.megaopen.companion.ddt.Ddt.Request? = null
    private var extraOut: DiagReq? = null
    private var step = 0
    private var nextAt = 0L
    private var backoffUntil = 0L
    private var misses = 0
    private var stopped = false

    override val signals = listOf("ind_fault_l", "ind_fault_r", "ind_cur_l", "ind_cur_r")

    override fun reset(now: Long) {
        step = 0; nextAt = now; backoffUntil = 0; misses = 0; stopped = false
        extra = null; extraOut = null; rotation?.reset()
    }

    override fun due(now: Long): DiagReq? {
        if (!on || stopped || now < backoffUntil) return null
        return when (step) {
            0 -> if (now >= nextAt) OPEN else null
            1 -> R14
            2 -> R15
            else -> extraOut
        }
    }

    override fun done(req: DiagReq, r: DiagReply, now: Long, sig: SigSink) {
        when (req) {
            OPEN -> if (replyTo(r, 0x10) != null) step = 1 else {
                lastWhy = why(r)
                if (r is DiagReply.Timeout) misses++
                endPass(now)
            }
            R14 -> {
                val q = q2114 ?: CarReads.request(reads(), "2114").also { q2114 = it }
                val ind = replyTo(r, 0x21, 0x14)?.let { b -> q?.let { CarReads.uch2114(b, it) } }
                if (ind != null) {
                    ok(now); misses = 0
                    sig.put("ind_fault_l", ind.left); sig.put("ind_fault_r", ind.right)
                    step = 2
                } else if (r is DiagReply.Negative || r is DiagReply.Refused) {
                    lastWhy = why(r); stopped = true; state = "stopped"; step = 0
                } else {
                    lastWhy = why(r); if (r is DiagReply.Timeout) misses++
                    endPass(now)
                }
            }
            R15 -> {
                val cur = q2115 ?: CarReads.request(reads(), "2115").also { q2115 = it }
                replyTo(r, 0x21, 0x15)?.let { b -> cur?.let { CarReads.uch2115(b, it) } }?.let { (l, rr) ->
                    sig.put("ind_cur_l", l); sig.put("ind_cur_r", rr)
                }
                // one of the UCH's other reads, in the session the pass opened (no new session),
                // only when 21 15 was answered: a timeout or a negative (7F 80: the session gone) ends the pass
                val q = if (replyTo(r, 0x21, 0x15) == null) null else rotation?.next()
                val b = q?.let { ua.megaopen.companion.diag.ObdReq.hexBytes(it.bytes) }
                if (q != null && b != null) { extra = q; extraOut = DiagReq(TX, b); step = 3 } else endPass(now)
            }
            else -> if (req === extraOut) {
                extra?.let { q -> rotation?.done(q, r, now)?.forEach(onNote) }
                extra = null; extraOut = null
                endPass(now)
            }
        }
    }

    private fun endPass(now: Long) {
        step = 0
        nextAt = now + intervalMs
        if (misses >= MISSES_MAX) { misses = 0; backoffUntil = now + BACKOFF_MS; state = "backoff" }
    }

    companion object {
        const val TX = 0x745
        val OPEN = DiagReq(TX, bytes(0x10, 0xC0))
        val R14 = DiagReq(TX, bytes(0x21, 0x14))
        val R15 = DiagReq(TX, bytes(0x21, 0x15))
    }
}

/**
 * The engine watch (S3000, 0x7E0, in its `10 C0` session: [EngineSession], shared with the
 * engine's codes; `3E 01` between reads): a cycle of `21 A0`, `21 A1`, `21 A2` every interval
 * (owner 2026-12-17: the three at 4 Hz or more; the interval counts from the cycle's
 * start, 250 ms by default), the three one after another, each [GAP_MS] after the reply before
 * it (one request out: never faster than the S3000 answers); then, in the time the cycle has
 * left, `21 A6` when due and the next of the file's other `21 xx` reads (what does not fit goes
 * in the next cycle's spare time). In the start window ([starting]) a [START_MS] cycle and the
 * three alone. Each reply decoded by DDT
 * into [live], the battery -> `eng_batt` (V x100), the boost -> `boost` (bar x100). The frames
 * are in the board's CAN ring and blackbox like every request (the owner reads the start from
 * them). A refused read stays in the rotation (a line in the log); silences and "not in this session" are the
 * session's to count ([EngineSession]: rounds, back-off, the stop and its probe), once each.
 * [reads] the S3000 file's reads (the DDT store, opened on the first pass).
 */
class EngineWatchClient(
    private val ses: EngineSession = EngineSession(),
    /** The misfires by cylinder from `21 A6` ([MisfireWatch]); [onMisfire] hears each detection. */
    val misfire: MisfireWatch = MisfireWatch(),
    private val reads: () -> List<Ddt.Request>,
) : PollClient(PollConfig.ENGINE_WATCH, TX) {
    private var nextAt = 0L
    private var order: List<Ddt.Request>? = null
    private var out: Ddt.Request? = null
    /** A request given and not yet answered (or timed out): nothing more until it is. */
    private var outstanding = false
    private var askedAt = 0L
    private var lastReplyMs: Long? = null
    private val sentAt = ArrayDeque<Long>()

    /** «Фонове читання»: the trip's misfire detections by cylinder beside the watch's state. */
    override fun view(now: Long): Sources.Source = super.view(now).copy(misfires = misfire.counts)

    override val replyMs: Long? get() = lastReplyMs

    override fun rate(now: Long): Double? {
        if (!on) return null
        while (sentAt.isNotEmpty() && now - sentAt.first() > RATE_WINDOW_MS) sentAt.removeFirst()
        return sentAt.size * 1000.0 / RATE_WINDOW_MS
    }

    /** Every read's last decoded values by item name. */
    val live = LinkedHashMap<String, DdtDecode.Value>()

    var onMisfire: (MisfireWatch.Event) -> Unit = {}
    /** «Фонове читання» › the engine's identities (Settings.ids, off by default): off, 2180/2181/2184 are neither read nor written. */
    var readIds: () -> Boolean = { false }
    /** The reads' refusals as lines (the app's own log); the values are in the board's CAN ring. */
    val notes = ReadNotes()
    var onNote: (String) -> Unit = {}

    /** The engine's start and stop read closely ([EngineRecord]): while one runs its reads replace the cycle. */
    val start = EngineRecord(EngineRecord.Kind.START)
    val stop = EngineRecord(EngineRecord.Kind.STOP)
    val records = listOf(stop, start)
    /** A record runs: only its reads go. */
    val recording: Boolean get() = stop.active || start.active

    /** The reads of the cycle under way ([pick]); a cycle: A0, A1, A2, A6 when due, one of the rest. */
    private val cycle = ArrayDeque<Ddt.Request>()
    private var cycles = 0L
    private var restAt = 0
    /** A misfire seen: `21 A6` every cycle until then (else every [MISFIRE_EVERY]th). */
    private var hotUntil = 0L

    /**
     * The engine's speed now (the board's `rpm`, fresh), null: not known (no bus, no feed). The
     * poller sets it. From the ignition (rpm 0) to [START_WINDOW_MS] after the engine runs
     * (rpm > [RUNNING_RPM]) the watch is in its start window: a [START_MS] floor, `21 A0/A1/A2`
     * only, ten silences before a round ends (EngineSession; owner 2026-12-15: every value, as often as it goes,
     * around the start, for the Check Injection that comes at the start).
     */
    var rpm: () -> Double? = { null }
    private var runningSince: Long? = null
    private var rpmKnown = false

    /** In the start window at [now] (and its clock moved on). */
    fun starting(now: Long): Boolean {
        val r = rpm()
        if (r == null) { rpmKnown = false; return false }
        if (!rpmKnown) { rpmKnown = true; runningSince = null }
        if (r <= RUNNING_RPM) runningSince = null else if (runningSince == null) runningSince = now
        val since = runningSince
        return since == null || now - since < START_WINDOW_MS
    }

    /** The cycle's length: from one cycle's start to the next's. */
    private fun pace(now: Long): Long = if (starting(now)) minOf(intervalMs, START_MS) else intervalMs

    override val signals = listOf("eng_batt", "boost")

    /** The last three pressures of `21 A0` with the last one's time, and their median with it. The board has no signal for it: the app's own frame takes it. */
    private val acLast = ArrayDeque<Double>()
    private var acLastAt = 0L
    @Volatile private var ac: Pair<Double, Long>? = null

    /** The A/C gas pressure, bar; null with no read for [AC_HOLD_MS] and until three reads after that. Any thread. */
    fun acPressure(now: Long): Double? = ac?.takeIf { now - it.second <= AC_HOLD_MS }?.first

    /**
     * The median of three: a reply with two answers' frames mixed gives a stray 0 or 45 bar (13 of
     * 113 thousand replies in the car's logs of December 2026), never twice running. With fewer than three (the start, a pause) there is no value yet: one could be the stray.
     */
    private fun acRead(q: Ddt.Request, reply: ByteArray, now: Long) {
        val p = acPressure(q, reply) ?: return
        if (now - acLastAt > AC_HOLD_MS) acLast.clear()
        acLastAt = now
        acLast.addLast(p)
        if (acLast.size > 3) acLast.removeFirst()
        ac = if (acLast.size == 3) acLast.sorted()[1] to now else null
    }

    override fun reset(now: Long) {
        acLast.clear(); ac = null
        nextAt = now; outstanding = false; out = null
        sesOut = null; ses.reset(); records.forEach { it.reset(now) }
        misfire.linkReset(); cycle.clear(); cycles = 0; hotUntil = 0; notes.reset(); misfireDue = false; restDue = false; misfireWait = 0; restWait = 0; cycleAt = 0
    }

    /** The session request given ([EngineSession.OPEN] / [EngineSession.TP]), not yet answered. */
    private var sesOut: DiagReq? = null

    override fun notAnswered(now: Long) { outstanding = false; sesOut = null }

    private fun order(): List<Ddt.Request> = order ?: reads().filter { it.bytes.length == 4 && it.bytes.startsWith("21") }
        .sortedBy { HEAD.indexOf(it.bytes.uppercase()).let { i -> if (i < 0) HEAD.size else i } }.also { order = it }

    /**
     * The current cycle's start; A6 and one of the rest still owed (they wait for spare time) and
     * for how many cycles: past [LATE_CYCLES] one goes after the three, spare time or not, so a
     * slow answer never starves it (and costs the three ~3 %).
     */
    private var cycleAt = 0L
    private var misfireDue = false
    private var restDue = false
    private var misfireWait = 0
    private var restWait = 0

    /** The rest of the file's reads (not [HEAD], not [MISFIRE]), the identities as the switch says. */
    private fun rest(): List<Ddt.Request> = order().filter {
        (readIds() || !ReadNotes.isPrivate(it.bytes)) && it.bytes.uppercase() !in HEAD && !it.bytes.equals(MISFIRE, ignoreCase = true)
    }

    /** A read at [now] fits in this cycle: its reply is expected before the next cycle starts. */
    private fun fits(now: Long): Boolean = now + (lastReplyMs ?: 0L) + GAP_MS < cycleAt + pace(now)
    // the start window: A6 after the three every third cycle (a misfire at the start), spare time or not
    private fun misfireNow(start: Boolean, now: Long) = misfireDue && (start || misfireWait >= LATE_CYCLES || fits(now))
    private fun restNow(start: Boolean, now: Long) = restDue && !start && (restWait >= LATE_CYCLES || fits(now))

    /** An owed A6 or rest read goes now: in spare time, or late. */
    private fun spare(start: Boolean, now: Long): Boolean = cycle.isEmpty() && (misfireNow(start, now) || restNow(start, now))

    /**
     * The request this turn. A cycle: [HEAD] (A0, A1, A2); then, in its spare time ([spare]),
     * [MISFIRE] (A6) every [MISFIRE_EVERY]th cycle (every cycle for [MISFIRE_HOT_MS] after a
     * detection) and one of the rest in turn (not in the start window). An owed read that does
     * not fit waits for a later cycle's spare time: the three keep their rate (MisfireWatchTest,
     * ReadNotesTest).
     */
    private fun pick(start: Boolean, now: Long): Ddt.Request? {
        while (true) {
            val q = cycle.removeFirstOrNull() ?: break
            if (readIds() || !ReadNotes.isPrivate(q.bytes)) return q
        }
        if (spare(start, now)) {
            if (misfireNow(start, now)) {
                misfireDue = false
                order().firstOrNull { it.bytes.equals(MISFIRE, ignoreCase = true) }?.let { return it }
            }
            if (restNow(start, now)) {
                restDue = false
                val rest = rest()
                if (rest.isNotEmpty()) return rest[restAt++ % rest.size]
            }
        }
        if (now < cycleAt + pace(now) && cycles > 0) return null     // the cycle's time is not over
        val all = order().filter { readIds() || !ReadNotes.isPrivate(it.bytes) }
        if (all.isEmpty()) return null
        cycleAt = now
        misfireWait = if (misfireDue) misfireWait + 1 else 0
        restWait = if (restDue) restWait + 1 else 0
        cycle.addAll(all.filter { it.bytes.uppercase() in HEAD })
        val every = if (now < hotUntil) 1 else MISFIRE_EVERY
        if (cycles % every == 0L && all.any { it.bytes.equals(MISFIRE, ignoreCase = true) }) misfireDue = true
        if (!start && rest().isNotEmpty()) restDue = true
        cycles++
        return cycle.removeFirstOrNull() ?: pick(start, now)
    }

    /**
     * The cycle every [intervalMs] from its start, its reads one after another ([GAP_MS] after each
     * reply): a slow ECU stretches the cycle, never a backlog. A request given is out until its
     * reply ([done]).
     */
    override fun due(now: Long): DiagReq? {
        if (!on) records.forEach { it.end(now, "switched off") }
        if (!on || outstanding) return null
        val start = starting(now)
        if (ses.blocked(now, start)) return null
        val waiting = now < nextAt
        // the session first: opened before a read, tester present between reads (whatever the interval)
        ses.need(now)?.let { if (it === EngineSession.TP || !waiting) { sesOut = it; outstanding = true; return it } }
        if (waiting) return null
        // the stop before the start: a stop inside the start's 10 s ends the start (its reply) and records itself
        val rec = stop.due(now) ?: if (stop.active) null else this.start.due(now)
        if (recording) {
            if (rec == null) return null
            outstanding = true
            askedAt = now
            sentAt.addLast(now)
            return rec
        }
        val q = pick(start, now) ?: return null
        val req = DiagReq(TX, ua.megaopen.companion.diag.ObdReq.hexBytes(q.bytes) ?: return null)
        out = q
        outstanding = true
        askedAt = now
        sentAt.addLast(now)
        return req
    }

    override fun done(req: DiagReq, r: DiagReply, now: Long, sig: SigSink) {
        if (req === sesOut) {
            sesOut = null; outstanding = false
            nextAt = maxOf(nextAt, now + GAP_MS)            // a read after the session's reply as after any
            if (!ses.session(req, r, now, starting(now))) sessionState(ses, now)
            return
        }
        if (records.any { it.owns(req) }) {
            outstanding = false
            ses.read(r, now, start = true)                  // its own safeguard ends it: no round of the session's
            nextAt = now + GAP_MS
            val b = (r as? DiagReply.Ok)?.bytes ?: return
            ok(now)
            if (b.size >= 2) order().firstOrNull { it.bytes.equals("21%02X".format(b[1].toInt() and 0xFF), ignoreCase = true) }
                ?.let { q ->
                    for (v in DdtDecode.decode(b, q)) live[v.item.name] = v
                    if (q.bytes.equals("21A0", ignoreCase = true)) acRead(q, b, now)
                }
            return
        }
        val q = out ?: return
        outstanding = false
        ses.read(r, now, starting(now))
        lastReplyMs = now - askedAt
        nextAt = if (cycle.isNotEmpty() || spare(starting(now), now)) now + GAP_MS
                 else maxOf(now + GAP_MS, cycleAt + pace(now))
        val pid = q.bytes.substring(2).toInt(16)
        val b = replyTo(r, 0x21, pid)
        when {
            b != null -> {
                ok(now)
                val values = DdtDecode.decode(b, q)
                for (v in values) live[v.item.name] = v
                notes.answered(q.bytes)
                if (q.bytes.equals(MISFIRE, ignoreCase = true)) {
                    val seen = misfire.take(values, now, MisfireWatch.ctxOf(live))
                    if (seen.isNotEmpty()) hotUntil = now + MISFIRE_HOT_MS
                    seen.forEach(onMisfire)
                }
                if (q.bytes.equals("21A0", ignoreCase = true)) {
                    battery(q, b)?.let { sig.put("eng_batt", it) }
                    boost(q, b)?.let { sig.put("boost", it) }
                    acRead(q, b, now)
                }
            }
            // "not in this session": the session is opened again (EngineSession counts it), the read stays
            BlockClient.notInSession(r) -> sessionState(ses, now)
            // a refusal stays in the rotation (owner: no read leaves by itself), said in the log when
            // new and then at most every 5 min (ReadNotes.note): it comes round every few seconds
            r is DiagReply.Negative || r is DiagReply.Refused -> { lastWhy = why(r); notes.note(q.bytes, "engine ${q.bytes}: refused (${why(r)})", now).forEach(onNote) }
            // a timeout: counted once, by the session (its rounds and back-off), never here too
            else -> { lastWhy = why(r); sessionState(ses, now) }
        }
    }

    companion object {
        const val TX = 0x7E0
        const val BATTERY = "tension batterie mesuree"
        /** The start window's cycle, ms (the three alone, as often as they answer). */
        const val START_MS = 50L
        /** From a reply to the next request of the same cycle, ms: the S3000 answers in ~3 ms. */
        const val GAP_MS = 10L
        /** An owed A6 or rest read waits at most this many cycles for spare time (2 s at 250 ms). */
        const val LATE_CYCLES = 8
        const val START_WINDOW_MS = 60_000L
        const val RUNNING_RPM = 400.0
        /** Read every cycle: the general frame (battery, pressures, boost), the injection, the throttle. */
        val HEAD = listOf("21A0", "21A1", "21A2")
        /** The OBD misfire frame: its flags by cylinder ([misfire]). */
        const val MISFIRE = "21A6"
        /** A6 every this many cycles (A0/A1/A2 lose ~7 %, not a fifth) ... */
        const val MISFIRE_EVERY = 3L
        /** ... and every cycle this long after a detection. */
        const val MISFIRE_HOT_MS = 60_000L
        const val BOOST = "pression de suralimentation"
        const val ALTITUDE = "depression altimetrique"
        const val AC_PRESSURE = "pression climatisation"
        /** How long the last A/C pressure stands with no new read: as the frame's own (CarFeed.HOLD_MS). */
        const val AC_HOLD_MS = 10_000L
        /** The atmosphere at sea level the S3000 counts «Dépression altimétrique» from, mbar (Car Scanner's PR035: 1047 - 3.7 F). */
        const val SEA_MBAR = 1047.0

        /**
         * The boost over the atmosphere of a `61 A0` reply in bar x100 (the board's `boost`), or
         * null: «Pression de suralimentation» (bytes 16-17, mbar absolute) less 1047 - «Dépression
         * altimétrique» (byte 8). Car Scanner's PR041 / PR035, the same fields.
         */
        fun boost(q: Ddt.Request, reply: ByteArray): Int? {
            val p = mbar(q, reply, BOOST) ?: return null
            val d = mbar(q, reply, ALTITUDE) ?: return null
            return Math.round((p - (SEA_MBAR - d)) / 10.0).toInt()
        }

        private fun mbar(q: Ddt.Request, reply: ByteArray, name: String): Double? = number(q, reply, name)

        /** «Pression climatisation» of a `61 A0` reply (DDT S3000_A791_Can_1_X84: byte 21, 0.2 bar), or null. DDT does not say absolute or gauge. */
        fun acPressure(q: Ddt.Request, reply: ByteArray): Double? = number(q, reply, AC_PRESSURE)

        private fun number(q: Ddt.Request, reply: ByteArray, name: String): Double? {
            val item = q.items.firstOrNull { fold(it.name) == name } ?: return null
            val raw = DdtDecode.raw(reply, item) ?: return null
            return DdtDecode.number(raw, item.data)
        }

        /** «Tension batterie mesurée» of a `61 A0` reply in V x100, or null. */
        fun battery(q: Ddt.Request, reply: ByteArray): Int? {
            val item = q.items.firstOrNull { fold(it.name) == BATTERY } ?: return null
            val raw = DdtDecode.raw(reply, item) ?: return null
            return Math.round(DdtDecode.number(raw, item.data) * 100).toInt()
        }

        fun fold(s: String): String =
            Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase().trim()
    }
}

/**
 * One of the other blocks ([Blocks.Def]), or the engine's codes ([Blocks.ENGINE]): `17 FF 00` each
 * interval -> its signal (the code count) and [codes] (decoded by [dtcReq], the ECU file's
 * `17 FF 00`, when there is one); `21 80` once a link session first, with the identities' switch.
 *
 * The engine's, the climate's and the UCH's codes are asked on their interval, moving or standing
 * ([Blocks.Def.scheduled]). Every other block is asked by event only ([soon]: once after the
 * ignition while the engine does not run, once after it stops; [rest] when the engine runs), so
 * the poller's own schedule opens no session in the steering or the ABS on the move. No speed is
 * looked at anywhere: this is a schedule.
 *
 * Reads only, and first with no session at all. A block that answers `7F xx 80` / `7F xx 7F` (not
 * in this session) or nothing ([wantsSession]) and is allowed one ([Blocks.Def.session]: its DDT file
 * names `10 C0` as the plain diagnostic session) is read after a `10 C0` from then on; no `10 81`, the
 * session lapses by itself. One silent to the `10 C0` too ends its pass there: each later pass is that
 * one request until it answers. A new code in a block whose DDT file has a freeze frame
 * ([Blocks.Def.freeze]) is followed by `12 00 04 <code>`, once per code, in the same pass ([onFreeze]; the frames are in the CAN ring).
 *
 * A block pyren reads by flags ([CarFile.Block.flags], the UCH) is asked for them before its codes, in the
 * same pass, and each flag set is a code of the read like any other (a status of 0x60 there now, 0x40
 * stored); a code that repeats a flag is left out ([Flags.repeats]).
 *
 * A block with reads of its own ([Blocks.Def.more], the roof) gets them after its codes, those its DDT
 * file denies outside a session after a `10 C0`; one refused or silent is told ([missed]), not retried.
 *
 * No block leaves by itself (owner, 2026-12-17 and 2026-12-22): a refusal or a silence makes the
 * next ask later, the interval doubled each time up to [SLOW_MAX_MS], and a good read puts it back.
 */
class BlockClient(
    val def: Blocks.Def,
    /** The engine's session ([Blocks.ENGINE] only): `10 C0` always, driving too (owner, #412); reads only. */
    private val engine: EngineSession? = null,
    /** This block as the car's scan found it (diag/CarFile); null: the car has none, or is not scanned. */
    private val block: () -> CarFile.Block? = { null },
) : PollClient(PollConfig.block(def.key), def.tx) {
    /** A code's name from the block's DDT file (`17FF00`'s code list), for one the car file leaves unnamed. */
    var ddtName: (String) -> String? = { null }
    /** The engine was last seen not running (Poller): `2502` is then as it should be (FaultWords.atRest). */
    var engineStopped: () -> Boolean = { false }
    private var identDone = false
    /** «Фонове читання» › the block's identities (Settings.ids): off, its `21 80` is not asked. */
    var idsOk: () -> Boolean = { true }
    /** A freeze frame's reply: the code and the whole reply in hex (the app's log; the frames are in the CAN ring). */
    var onFreeze: (String, String) -> Unit = { _, _ -> }
    /** The DDT file denies [Blocks.Def.more]'s request outside a session. */
    var inSession: (String) -> Boolean = { false }
    /** The pass's [Blocks.Def.more] are over: [more] and [missed] are whole. */
    var onMore: () -> Unit = {}
    /** The pass's positive replies to [Blocks.Def.more], and why the others gave none. */
    val more = LinkedHashMap<String, ByteArray>()
    val missed = LinkedHashMap<String, String>()
    /** The steering lock's signs were asked ([Blocks.Def.lock]): the port's cut reply, or null and why; whether the block's list has [LockSigns.CODE]. */
    var onLock: (ByteArray?, String, Boolean) -> Unit = { _, _, _ -> }
    /** They are asked with the next codes whatever those say: the first pass, and the one after the code went. */
    private var lockDue = true
    /** The last list has [LockSigns.CODE]; the signs' reads that failed without it since ([LOCK_TRIES] at most). */
    private var lockThere = false
    private var lockFails = 0
    private val moreWant = ArrayDeque<String>()
    private var moreOut: DiagReq? = null
    /** The read that answered "not in this session": asked once more, in one. */
    private var moreAgain = ""
    private var nextAt = 0L
    /** Failures in a row: the next ask is `intervalMs shl slow` away, at most [SLOW_MAX_MS]. */
    private var slow = 0
    @Volatile private var count: Int? = null
    /** This pass opens the ECU's session first. */
    private var ses = false
    /** The next passes that begin so with no try outside it, and how many the last try that failed gave ([sesOver]). */
    private var sesLeft = 0
    private var sesRun = 0
    /** A flags request of the car file that is not a read ([ua.megaopen.companion.diag.Flags.denied]): told once, never asked. */
    var onDenied: (String) -> Unit = {}
    private val deniedSaid = HashSet<String>()
    /** The pass's `10 C0` was answered. */
    private var opened = false
    /** The pass's flags requests still to ask (null: not begun), the one asked, the positive replies. */
    private var flagWant: ArrayDeque<String>? = null
    private var flagOut: DiagReq? = null
    private val flagGot = HashMap<String, ByteArray>()
    /** The codes whose freeze frame is still to ask this pass, and the one asked. */
    private val freezeWant = ArrayDeque<String>()
    private var freezeOut: DiagReq? = null
    private var freezeCode = ""
    /** The codes a freeze frame was asked for since the reset. */
    private val freezeAsked = HashSet<String>()

    /** The codes of the last faults reply, four hex digits each, one per record (a code may have several). */
    @Volatile var codes: List<String> = emptyList()
        private set
    /** Each record's status byte, as [codes]. */
    @Volatile var statuses: List<Int> = emptyList()
        private set
    /** Of [count]'s codes, those with a record that says the fault is there now ([CarReads.dtcPresent]). */
    @Volatile private var nowCount: Int? = null
    /** Good faults reads since the reset: [Poller] tells each new one to the codes' journal. */
    @Volatile var reads = 0L
        private set

    /** The car has this block and it has a list of codes to ask: only then is it polled. */
    val present: Boolean get() = dtcReq() != null

    /** The faults request in hex: the car file's (17FF00, or 1902AF for a UDS block), else the block's own by DDT ([Blocks.Def.dtc]). */
    private fun dtcReq(): String? = block()?.let { b -> b.dtcReq.ifEmpty { def.dtc.orEmpty() } }?.takeIf { it.isNotEmpty() }

    override val signals = listOf(def.signal)
    override val warn get() = def.warn
    /** A block that does not answer now is not one with no faults: its last 0 is not said again. */
    override val dtc get() = count.takeUnless { it == 0 && (state == "backoff" || state == "refused") }
    override val dtcNow get() = nowCount
    override val dtcNowLong get() = nowLong
    /** Since when each code has been there now in every read (a read without it forgets it). */
    private val presentSince = HashMap<String, Long>()
    @Volatile private var nowLong: Int? = null
    /** The last read's different codes: there now, and for [LONG_MS]. */
    private class Seen(val code: String, val now: Boolean, val long: Boolean)
    @Volatile private var seen: List<Seen> = emptyList()
    override val faults get() = seen.map {
        Sources.Code(it.code, name(it.code).orEmpty(), it.now, it.long, it.now && FaultWords.atRest(def.tx, it.code, engineStopped()), FaultWords.noFault(def.tx, it.code))
    }

    private val ident = DiagReq(def.tx, bytes(0x21, 0x80))
    private var codesReq = DiagReq(def.tx, bytes(0x17, 0xFF, 0x00))
    private val open = DiagReq(def.tx, bytes(0x10, 0xC0))

    override fun reset(now: Long) {
        identDone = !def.ident; nextAt = now; slow = 0; count = null; nowCount = null; nowLong = null; presentSince.clear()
        ses = false; sesLeft = 0; sesRun = 0; opened = false; codes = emptyList(); statuses = emptyList(); seen = emptyList()
        armed = false
        freezeWant.clear(); freezeOut = null; freezeAsked.clear(); reads = 0
        moreWant.clear(); moreOut = null; flagsOver()
        lockDue = true; lockThere = false; lockFails = 0
        engine?.reset()
    }

    /** A block read by event is waiting for one ([soon]); it has had its read ([rest], or the read itself). */
    private var armed = false
    /** ... and was silent or refused since: asked again while the event lasts, but its turn is over. */
    private var tried = false
    /** Its turn of the event is not over ([EventTurns]). */
    val waits: Boolean get() = armed && !tried
    /** Read by event and not asked now: «Фонове читання» and the drive's table say so. */
    val byEvent: Boolean get() = !def.scheduled

    /** Asked at the next turn: the ignition is on with the engine not running, or the engine stopped (the codes it stored at the stop). */
    fun soon(now: Long) {
        if (!on) return
        if (byEvent) { armed = true; tried = false; slow = 0; nextAt = now } else if (slow == 0) nextAt = minOf(nextAt, now)
    }

    /** The engine runs: a block read by event is left alone until the next event. */
    fun rest() {
        if (!byEvent) return
        armed = false; opened = false; freezeOut = null; freezeWant.clear(); flagsOver()
        if (moreWant.isNotEmpty()) { moreWant.forEach { missed[it] = "the engine runs" }; moreWant.clear(); moreOut = null; onMore() }
        if (on && state != "off") state = "idle"
    }

    /** Nothing more to ask in this pass: it ends, the next an interval (or an event) later. */
    private fun passEnd(now: Long) {
        if (freezeWant.isNotEmpty() || moreWant.isNotEmpty()) return
        opened = false; armed = false; nextAt = now + intervalMs
        sesOver()
        if (def.more.isNotEmpty()) onMore()
    }

    /**
     * A pass that read the faults is over. One silence is no proof that the block wants a session: the next
     * pass asks outside it again. Answered there: no session any more. Silent or refused again: 1, 3, 7 .. 15
     * passes go straight to the session before the next try (the UCH wants it always, [wantsSession]).
     */
    private fun sesOver() {
        if (!ses) sesRun = 0
        ses = sesLeft > 0
        if (ses) sesLeft--
    }

    /** The first of [moreWant] is over: its reply, or why there is none. */
    private fun moreDone(r: DiagReply, now: Long) {
        val m = moreWant.removeFirst()
        val b = replyTo(r, m.substring(0, 2).toInt(16), m.substring(2, 4).toInt(16))
        if (m == LockSigns.HEX) {
            // due until read; without the code a block that does not give them is asked in a few passes, not in all
            if (b != null || !lockThere && ++lockFails >= LOCK_TRIES) lockDue = lockThere
            onLock(b, why(r), lockThere)
        } else if (b != null) more[m] = b else missed[m] = why(r)
        moreOut = null
        passEnd(now)
    }

    override fun due(now: Long): DiagReq? {
        if (!on || now < nextAt || byEvent && !armed) return null
        val want = dtcReq()?.let { ua.megaopen.companion.diag.ObdReq.hexBytes(it) } ?: return null
        if (!want.contentEquals(codesReq.bytes)) codesReq = DiagReq(def.tx, want)
        engine?.let { e ->
            if (!EngineSession.readOnly(want) || e.blocked(now)) return null
            e.need(now)?.let { return it }
            return codesReq
        }
        if (ses && !opened) return open
        freezeOut?.let { return it }
        freezeWant.firstOrNull()?.let { c -> return freezeReq(c).also { freezeOut = it; freezeCode = c } }
        moreOut?.let { return it }
        moreWant.firstOrNull()?.let { m ->
            if (!opened && (m == moreAgain || inSession(m))) return open
            val q = if (m == LockSigns.HEX) LockSigns.REQ else DiagReq(def.tx, ua.megaopen.companion.diag.ObdReq.hexBytes(m)!!)
            return q.also { moreOut = it }
        }
        // the identities' switch is read each time: switched on, the 21 80 is asked at the next turn
        return if (identDone || !idsOk()) flagReq() ?: codesReq else ident
    }

    /** The next of the pass's flags requests, null: none left (or the block has none). */
    private fun flagReq(): DiagReq? {
        flagOut?.let { return it }
        val want = flagWant ?: block()?.flags.let { f ->
            f?.denied?.forEach { if (deniedSaid.add(it)) onDenied(it) }
            ArrayDeque(f?.requests(def.tx).orEmpty()).also { flagWant = it }
        }
        return want.firstOrNull()?.let { DiagReq(def.tx, ua.megaopen.companion.diag.ObdReq.hexBytes(it)!!) }?.also { flagOut = it }
    }

    private fun flagsOver() { flagWant = null; flagOut = null; flagGot.clear() }

    /**
     * The faults of a read: the flags set, then the list's codes that repeat none. [whole] false: a flag was not
     * read; it stays as the read before had it, and an empty list is then not "no faults".
     */
    private class Faults(val codes: List<String>, val statuses: List<Int>, val whole: Boolean)

    private fun withFlags(list: List<String>, st: List<Int>): Faults {
        val flags = block()?.flags ?: return Faults(list, st, true)
        val r = flags.read(def.tx, flagGot)
        val was = codes.indices.filter { codes[it] in r.unknown }
        val out = r.hits.map { it.code to if (it.now) 0x60 else 0x40 } + was.map { codes[it] to statuses[it] } +
            list.indices.map { list[it] to st[it] }.filterNot { (c, s) -> flags.repeats(c, CarReads.dtcPresent(s, false), list, r.hits) }
        return Faults(out.map { it.first }, out.map { it.second }, r.unknown.isEmpty())
    }

    /** `12 00 04 <code>`: DDT's ReadFreezeFrame (FFN 0, by the code in bytes 4-5). */
    private fun freezeReq(code: String) = DiagReq(def.tx, bytes(0x12, 0x00, 0x04, code.substring(0, 2).toInt(16), code.substring(2, 4).toInt(16)))

    override fun done(req: DiagReq, r: DiagReply, now: Long, sig: SigSink) {
        val e = engine
        if (e != null) {
            if (req === EngineSession.OPEN || req === EngineSession.TP) {
                if (!e.session(req, r, now)) sessionState(e, now)
                return
            }
            e.read(r, now)
            if (notInSession(r)) { sessionState(e, now); return }   // opened again on the next ask
            // a timeout: counted once, by the session; the codes ask again on their interval
            if (r is DiagReply.Timeout) { sessionState(e, now); nextAt = now + intervalMs; return }
        }
        if (req === moreOut) {
            moreOut = null
            if (wantsSession(r) && moreAgain != moreWant.first()) { moreAgain = moreWant.first(); opened = false } else moreDone(r, now)
            return
        }
        // the codes are read already: a refused session costs the read that wanted it, not the pass
        if (req === open && moreWant.isNotEmpty() && replyTo(r, 0x10) == null) { moreDone(r, now); return }
        // again, after its 10 C0
        if (req !== open && !ses && wantsSession(r)) {
            ses = true; lastWhy = why(r)
            sesRun = minOf(maxOf(1, sesRun * 2), SES_MAX); sesLeft = sesRun - 1
            return
        }
        if (req === flagOut) {
            // a refusal is that flag not read; a silence leaves the rest of them, the codes say if the block is there
            flagOut = null
            val q = flagWant!!.removeFirst()
            replyTo(r, req.bytes[0].toInt() and 0xFF, req.bytes[1].toInt() and 0xFF)?.let { flagGot[q] = it }
            if (r is DiagReply.Timeout) flagWant!!.clear()
            return
        }
        if (r is DiagReply.Timeout) { later(now, r); return }
        if (req === open) {
            if (replyTo(r, 0x10) != null) opened = true else later(now, r)
            return
        }
        if (req === ident) {
            identDone = true
            if (replyTo(r, 0x21, 0x80) != null) ok(now) else lastWhy = why(r)
            return
        }
        if (req === freezeOut) {
            // asked once a code: a refusal is a line, never a retry
            freezeOut = null
            freezeWant.remove(freezeCode)
            val b = replyTo(r, 0x12)
            onFreeze(freezeCode, b?.joinToString("") { "%02X".format(it.toInt() and 0xFF) } ?: why(r))
            passEnd(now)
            return
        }
        val b = replyTo(r, codesReq.bytes[0].toInt() and 0xFF)
        val read = b?.let { CarReads.dtcCodes(it) }
        if (b != null && read != null) {
            // the codes, not the records: S3000's 0638 comes as up to three records, one a status (mo-4580, 2026-12-20)
            val f = withFlags(read, CarReads.dtcStatuses(b) ?: emptyList())
            flagsOver()
            val list = f.codes
            val st = f.statuses
            val uds = (b[0].toInt() and 0xFF) == 0x59
            val n = list.distinct().size
            ok(now); slow = 0; count = n.takeIf { it > 0 || f.whole }; sig.put(def.signal, count)
            val present = list.indices.filter { st.getOrNull(it)?.let { s -> CarReads.dtcPresent(s, uds) } == true }.map { list[it] }.toSet()
            nowCount = present.size
            // the time a code is there because the engine does not run is not counted
            val counted = present.filterTo(HashSet()) { !FaultWords.atRest(def.tx, it, engineStopped()) }
            presentSince.keys.retainAll(counted)
            for (c in counted) presentSince.putIfAbsent(c, now)
            nowLong = presentSince.values.count { now - it >= LONG_MS }
            seen = list.distinct().map { c -> Seen(c, c in present, presentSince[c]?.let { now - it >= LONG_MS } == true) }
            if (def.freeze) for (c in read.distinct()) if (freezeAsked.add(c) && freezeWant.size < FREEZE_MAX) freezeWant.addLast(c)
            codes = list
            statuses = st
            readAt = System.currentTimeMillis()
            reads++
            more.clear(); missed.clear(); moreAgain = ""
            moreWant.clear(); moreWant.addAll(def.more)
            if (def.lock) {
                lockThere = LockSigns.CODE in read
                if (lockThere) { lockDue = true; lockFails = 0 }
                if (lockDue) moreWant.addLast(LockSigns.HEX)
            }
            // the freeze frames and the block's own reads in this pass, the next pass an interval after them
            nextAt = now
            passEnd(now)
        } else later(now, r)
    }

    /**
     * [r] is how a block with a session of its own ([Blocks.Def.session]) refuses a read outside it: by a
     * word, or by silence with no session open. This car's UCH, UPC and steering are silent
     * (mo-4580, 2026-12-22, boots 2188-2194: the UCH to every `17 FF 00` 7 s or more after its last `10 C0`).
     */
    private fun wantsSession(r: DiagReply) = def.session && (notInSession(r) || r is DiagReply.Timeout && !opened)

    /** A refusal or a silence: the pass is over and the next comes later, doubled each time ([SLOW_MAX_MS] at most). */
    private fun later(now: Long, r: DiagReply) {
        lastWhy = why(r); tried = true
        opened = false; freezeOut = null; freezeWant.clear(); flagsOver()
        if (!def.keep && slow < SLOW_STEPS) slow++      // the engine keeps its interval: it is silent while it starts
        nextAt = now + minOf((if (byEvent) EVENT_RETRY_MS else intervalMs) shl slow, maxOf(SLOW_MAX_MS, intervalMs))
        state = if (r is DiagReply.Refused) "refused" else "backoff"
    }

    /** The codes of the last read, named by the car file, and when ([readAt]); null: none read since the reset. */
    fun current(): ua.megaopen.companion.latest.Snap.Codes? {
        if (count == null) return null
        return ua.megaopen.companion.latest.Snap.Codes(readAt, codes.mapIndexed { i, c -> ua.megaopen.companion.latest.Snap.Dtc(c, name(c).orEmpty(), statuses.getOrElse(i) { 0 }, uds, note(c, statuses.getOrElse(i) { 0 })) })
    }

    /** What is known of code [c] as it stands ("the engine is stopped: as it should be"), in LATEST.md's language. */
    var uk = true
    private fun note(c: String, status: Int) = FaultWords.note(def.tx, c, CarReads.dtcPresent(status, uds), engineStopped(), uk)

    /** When [codes] were read (wall clock). */
    @Volatile var readAt = 0L
        private set

    /** The codes as the log says them, named by the car file (else DDT): `0235 DF004 <text>, 2502 Alternateur`; "" none. */
    fun codesText(): String = codes.distinct().joinToString(", ") { c ->
        c + (name(c)?.let { " $it" } ?: "") + " (" + codes.indices.filter { codes[it] == c }.joinToString(" ") { "%02X".format(statuses.getOrElse(it) { 0 }) } + ")"
    }

    /** [c]'s name: the car file's, else the DDT file's (2502: pyren has none, DDT `S3000_A791` FirstDTC «Alternateur»). */
    fun name(c: String): String? {
        block()?.flags?.name(c)?.let { return it }
        val car = block()?.names?.get(c)?.ifBlank { null }
        if (car != null && def.more.isEmpty()) return car
        val ddt = ddtName(c)
        // a block read by its DDT file ([Blocks.Def.more]): that file's name, behind the dealer's number
        if (def.more.isNotEmpty() && ddt != null) return listOfNotNull(car?.substringBefore(' ')?.takeIf { it.startsWith("DF") }, ddt).joinToString(" ")
        return car ?: ddt
    }

    /** The block's faults reply is UDS (`59`): a record's "there now" is bit 0x01, not 0x20. */
    val uds: Boolean get() = (codesReq.bytes[0].toInt() and 0xFF) == 0x19

    companion object {
        /** `7F xx 80` (KWP: not in this session), `7F xx 7F` (UDS). */
        fun notInSession(r: DiagReply) = r is DiagReply.Negative && (r.nrc == 0x80 || r.nrc == 0x7F)

        /**
         * A code there now this long, read after read, is a fault on the overview's line even with no
         * lamp (owner, form #514): `2502` comes and goes by itself.
         */
        const val LONG_MS = 120_000L
        /** After failures the interval is doubled this many times at most ... */
        const val SLOW_STEPS = 4
        /** ... and is never longer than this (or the interval itself, when that is longer). */
        const val SLOW_MAX_MS = 600_000L
        /** A block read by event that refused or was silent: asked again this long after, doubled as the others, while its event lasts. */
        const val EVENT_RETRY_MS = 15_000L
        /** A try outside the session at least once in this many passes ([sesOver]). */
        const val SES_MAX = 16
        /** The lock's signs without [LockSigns.CODE]: passes that ask them at most while they are not given. */
        const val LOCK_TRIES = 3
        /** Freeze frames asked in one pass at most. */
        const val FREEZE_MAX = 3
    }
}

/**
 * The values read constantly («Читати постійно» in the «Діагностика» tab; the DDT watch of
 * can-architecture §2.5): each row of [rows] read at its own
 * pace (>= 500 ms), the value cut out of the reply and set as the
 * row's signal. A refused or 3x unanswered row is parked until the watch is switched on again.
 */
class DdtWatchClient(private val rows: () -> List<WatchRow.Row>) : PollClient(PollConfig.DDT_WATCH, null) {
    private class S(var nextAt: Long = 0, var misses: Int = 0, var parked: Boolean = false, var value: Int? = null)

    private val st = HashMap<String, S>()
    private var out: WatchRow.Row? = null

    override val signals: List<String> get() = rows().map { it.name }

    /** A row's state: "parked", "live" (a value), "idle". */
    fun rowState(name: String): String = st[name]?.let { if (it.parked) "parked" else if (it.value != null) "live" else "idle" } ?: "idle"
    fun rowValue(name: String): Int? = st[name]?.value

    override fun view(now: Long): Sources.Source =
        super.view(now).copy(rows = rows().map { r -> Sources.Row(r.name, rowState(r.name), rowValue(r.name)?.let { WatchRow.text(it, r) }) })

    override fun reset(now: Long) { st.clear() }

    override fun due(now: Long): DiagReq? {
        if (!on) return null
        var best: WatchRow.Row? = null
        var bestAt = Long.MAX_VALUE
        val all = rows()
        // a value taken away («Не читати») leaves nothing behind: taken again, it is read again, not parked
        st.keys.retainAll(all.mapTo(HashSet()) { it.name })
        for (row in all) {
            val s = st.getOrPut(row.name) { S(now) }
            if (!s.parked && s.nextAt <= now && s.nextAt < bestAt) { best = row; bestAt = s.nextAt }
        }
        if (state == "stopped" && all.any { st[it.name]?.parked != true }) { state = "idle"; lastWhy = "" }
        val row = best ?: return null
        val tx = row.tx.toIntOrNull(16) ?: return null
        val b = ua.megaopen.companion.diag.ObdReq.hexBytes(row.req) ?: return null
        out = row
        return DiagReq(tx, b)
    }

    override fun done(req: DiagReq, r: DiagReply, now: Long, sig: SigSink) {
        val row = out ?: return
        val s = st.getOrPut(row.name) { S() }
        s.nextAt = now + maxOf(row.ms.toLong(), MIN_MS)
        val b = (r as? DiagReply.Ok)?.bytes
        val v = b?.let { WatchRow.cut(it, row) }
        when {
            v != null -> { s.misses = 0; s.value = v; ok(now); sig.put(row.name, v) }
            r is DiagReply.Timeout -> { lastWhy = why(r); if (++s.misses >= MISSES_MAX) s.parked = true }
            else -> { lastWhy = why(r); s.parked = true }
        }
        if (rows().isNotEmpty() && rows().all { st[it.name]?.parked == true }) state = "stopped"
    }

    companion object {
        const val MIN_MS = 500L
    }
}

