package ua.megaopen.companion.diag

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.HttpWire
import ua.megaopen.companion.link.Mo
import ua.megaopen.companion.link.MoUp
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** What [FogTest] needs of the link beside the diagnostic requests. */
interface FogLink {
    /** The board's name (HELLO). */
    val board: String
    /** The board sends the test's frame itself (HELLO's `fog`). */
    val canFrame: Boolean
    /** One FOG_TEST; IOException when the board does not answer. */
    suspend fun fog(op: Int): Mo.FogStat
    /** The car's frames, the board's own among them, from [canOn] to [canOff]. */
    val can: Flow<Mo.CanBatch>
    suspend fun canOn()
    suspend fun canOff()
}

/** [FogLink] on the session [up]. [liveOn]: the CAN page records the stream, so it goes on after the test. */
class MoFogLink(private val up: MoUp, private val liveOn: () -> Boolean) : FogLink {
    override val board get() = up.hello.name
    override val canFrame get() = CAP in up.hello.caps
    override val can get() = up.session.can

    override suspend fun fog(op: Int): Mo.FogStat {
        var s: Mo.FogStat? = null
        up.session.call(Frames.FOG_TEST, byteArrayOf(op.toByte()), ASK_MS) { f -> s = Mo.fogStat(f.payload); true }
        return s ?: throw IOException("fog: no state")
    }

    override suspend fun canOn() = up.session.call(Frames.CAN_START, Mo.canStart(Mo.BUS_CAN_A, Mo.CAN_WITH_TX), ASK_MS) { true }
    override suspend fun canOff() =
        if (liveOn()) up.session.call(Frames.CAN_START, Mo.canStart(Mo.BUS_CAN_A), ASK_MS) { true }
        else up.session.call(Frames.CAN_STOP, ByteArray(0), ASK_MS) { true }

    private companion object {
        const val CAP = "fog"
        const val ASK_MS = 1_000L
    }
}

/**
 * «Тест протитуманок» (the owner, 2026-12-28, forms tg-174 / #688): the front fogs on for 20 s on a
 * standing car, two ways to compare, one at a time.
 *
 *  - [Way.Diag]: the UPC's own test output (0x74D: `10 C0`, `30 83 00 20`, DDT `UPC_84_(v4.1)`
 *    «Output Control», 0x83 «Fog Lamps», the time in 0.64 s: 20.5 s, so the UPC lets go by itself
 *    whatever happens here), the session kept with `3E 01`, then `30 83 11`.
 *  - [Way.Frame]: the board sends the UCH's 0x60D with the fogs asked for (`src/diag/FogTest.h`);
 *    the board has the limits, this asks it four times a second and shows what it says.
 *
 * It runs on the app's scope: leaving the page, a dark screen or an open door do not end it. Both
 * ways the car's 0x60D and 0x625 and the board's own frames go to the app's log ([FogWatch]).
 */
class FogTest(
    private val scope: CoroutineScope,
    private val arbiter: DiagArbiter,
    private val board: BoardCall,
    private val link: () -> FogLink?,
    /** The board's signals by name, empty without them. */
    private val car: () -> Map<String, Double>,
    /** The processor kept awake while it runs. */
    private val awake: (Boolean) -> Unit = {},
    private val say: (String) -> Unit,
    /** The boards whose adapter's switch this put on and has not put back ([putBack]), a name a line. */
    private val switched: File,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    enum class Way { Diag, Frame }
    enum class End { Time, Stopped, Link, Moving, Asleep, CanError, Busy, AlreadyOn, KeyOff, Refused, Silent, Board }

    /** [lit]: the UPC's 0x625 had the front fogs on (null: no 0x625 seen); [changes] of that bit in the test. */
    data class Result(val way: Way, val end: End, val lit: Boolean?, val changes: Int)
    data class State(val running: Way? = null, val leftS: Int = 0, val result: Result? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    @Volatile private var stopAsked = false

    /** The button: starts [way], or ends the test that runs. */
    fun press(way: Way) {
        synchronized(this) {
            if (_state.value.running != null) { stopAsked = true; return }
            stopAsked = false
            _state.value = State(way, SECONDS)
        }
        scope.launch {
            val watch = FogWatch(say)
            var end = End.Link
            awake(true)
            try {
                end = run(way, watch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("fog: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                awake(false)
                say("fog: ${way.name} over: $end; ${watch.summary()}")
                _state.value = State(result = Result(way, end, watch.lit, watch.changes))
            }
        }
    }

    private suspend fun run(way: Way, watch: FogWatch): End {
        val l = link() ?: return End.Link
        if (way == Way.Frame && !l.canFrame) return End.Board
        cannot()?.let { return it }
        say("fog: ${way.name} starts")
        val rx = scope.launch(start = CoroutineStart.UNDISPATCHED) { l.can.collect(watch::take) }
        try {
            l.canOn()
            delay(BEFORE_MS)                 // the lamps as they were
            if (stopAsked) return End.Stopped
            return if (way == Way.Diag) byDiag(l, watch) else byFrame(l, watch)
        } finally {
            withContext(NonCancellable) {
                delay(AFTER_MS)              // ... and as they are after
                withTimeoutOrNull(OFF_MS) { try { l.canOff() } catch (e: IOException) {} }
                rx.cancel()
                watch.flush()
            }
        }
    }

    /** What the car says against it now, null nothing. A speed not known is the board's to judge (the arm, its own test). */
    private fun cannot(): End? {
        val v = car()
        return when {
            (v[Sig.SPEED] ?: 0.0) > 0.0 -> End.Moving
            v[Sig.FOG_FRONT] == 1.0 -> End.AlreadyOn
            else -> null
        }
    }

    // ---- the UPC's test output -------------------------------------------------------------

    private suspend fun byDiag(l: FogLink, watch: FogWatch): End {
        val mine: Boolean                    // the switch was off, or on by a test that could not put it back
        val arm: HttpWire.Response
        adapter.withLock {
            val was = JSONObject(board.call("GET", RenScanHost.OBD, null).text()).optBoolean("on")
            mine = !was || l.board in switched()
            if (mine) keepSwitched(switched() + l.board)     // on the disk before the board is asked: it keeps the switch over its restarts
            arm = try {
                board.call("POST", RenScanHost.OBD, JSONObject().put("on", true).put("arm", true).toString())
            } catch (e: IOException) {
                HttpWire.Response(0, emptyMap(), ByteArray(0))
            }
        }
        var end: End? = null
        var asked = false                    // the lamps may be on: they are let go whatever comes next
        try {
            if (arm.code == 0) return End.Link
            if (arm.code != 200) return if (arm.text().trim() == "obd_moving") End.Moving else End.Board
            bad(ask(SESSION))?.let { return it }
            asked = true
            bad(ask(ON))?.let { return it }
            watch.on(true)
            val t0 = now()
            var kept = t0
            while (end == null) {
                val ran = now() - t0
                left(RUN_MS - ran)
                end = when {
                    stopAsked -> End.Stopped
                    ran >= RUN_MS -> End.Time
                    link() == null -> End.Link
                    (car()[Sig.SPEED] ?: 0.0) > 0.0 -> End.Moving
                    Sig.keyOff(car()) -> End.KeyOff
                    else -> null
                }
                if (end == null && now() - kept >= KEEP_MS) {
                    kept = now()
                    if (ask(KEEP) is DiagReply.Lost) end = End.Link
                }
                if (end == null) delay(STEP_MS)
            }
            return end
        } finally {
            withContext(NonCancellable) {
                watch.on(false)
                if (asked) letGo()
                val tec = try { if (l.canFrame) l.fog(Mo.FOG_KEEP).tecNow else null } catch (e: IOException) { null }
                say("fog: CAN transmit errors now: ${tec ?: "not known"}")
                // the adapter's switch as it was; the arm goes with it
                if (mine) adapter.withLock { switchOff(l.board) }
                else try {
                    board.call("POST", RenScanHost.OBD, JSONObject().put("arm", false).toString())
                } catch (e: IOException) {
                    say("fog: not disarmed: ${e.message}")
                }
            }
        }
    }

    // ---- the adapter's switch put back -------------------------------------------------------

    private val adapter = Mutex()

    /**
     * For the app's life: a test that lost the link, or the app with it, left the adapter's switch on
     * (the board stores it). It goes off once that board is up again ([boards]: its name at each
     * session, null none) and no test runs.
     */
    suspend fun putBack(boards: Flow<String?>) =
        combine(boards, _state.map { it.running == null }.distinctUntilChanged()) { b, idle -> b.takeIf { idle } }.collectLatest { b ->
            var wait = BACK_MS
            while (b != null && b in switched()) {
                // whole once begun: a test pressed meanwhile waits for its answer
                val done = withContext(NonCancellable) {
                    adapter.withLock { _state.value.running != null || switchOff(b) }
                }
                if (done) return@collectLatest
                delay(wait)
                wait = minOf(wait * 2, BACK_MAX_MS)
            }
        }

    private suspend fun switchOff(name: String): Boolean {
        val why = try {
            val r = board.call("POST", RenScanHost.OBD, JSONObject().put("on", false).toString())
            if (r.code == 200) null else "${r.code} ${r.text().trim().take(40)}"
        } catch (e: IOException) {
            e.message ?: e.javaClass.simpleName
        }
        if (why == null) keepSwitched(switched() - name)
        say("fog: the adapter's switch on $name " + if (why == null) "is off again, as before the test" else "not put back yet: $why")
        return why == null
    }

    private fun switched(): Set<String> = try {
        switched.readLines().filterTo(HashSet()) { it.isNotEmpty() }
    } catch (e: IOException) {
        emptySet()
    }

    private fun keepSwitched(names: Set<String>) {
        try {
            if (names.isEmpty()) switched.delete()
            else FileOutputStream(switched).use { it.write(names.joinToString("\n").toByteArray()); it.fd.sync() }
        } catch (e: IOException) {
            say("fog: ${switched.name} not saved: ${e.message}")
        }
    }

    /**
     * `30 83 11` until the UPC answers it. A board older than the test's firmware refuses it on the
     * move (`obd_moving`): then nothing keeps the session any more, and the UPC's own time runs out.
     */
    private suspend fun letGo() {
        repeat(STOP_TRIES) {
            when (ask(OFF)) {
                is DiagReply.Ok, is DiagReply.Negative -> return
                else -> delay(STOP_GAP_MS)
            }
        }
        say("fog: the stop was not answered: the UPC ends by itself, ${ON_S} s after the start at most")
    }

    private suspend fun ask(hex: String): DiagReply {
        val r = arbiter.tab(DiagReq(UPC, ObdReq.hexBytes(hex)!!, ANSWER_MS))
        say("fog: 74D $hex -> " + when (r) {
            is DiagReply.Ok -> r.bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
            is DiagReply.Negative -> "7F %02X".format(r.nrc)
            is DiagReply.Refused -> r.name
            is DiagReply.Lost -> r.why
            else -> r.toString()
        })
        return r
    }

    private fun bad(r: DiagReply): End? = when (r) {
        is DiagReply.Ok -> null
        is DiagReply.Negative -> End.Refused
        is DiagReply.Refused -> when (r.name) {
            "obd_moving" -> End.Moving
            "obd_key_off" -> End.KeyOff
            "obd_quiet" -> End.Asleep
            "obd_fault", "obd_tx" -> End.CanError
            "obd_busy", DiagArbiter.HELD -> End.Busy
            else -> End.Board
        }
        is DiagReply.Lost -> End.Link
        else -> End.Silent
    }

    // ---- the board's 0x60D -----------------------------------------------------------------

    private suspend fun byFrame(l: FogLink, watch: FogWatch): End {
        if (arbiter.holder.isNotEmpty()) return End.Busy
        arbiter.scan(true)                   // no poll meanwhile: the board refuses them, and the bus is the test's
        var over = false
        try {
            var s = start(l)
            var last = 0
            while (true) {
                if (s.state == Mo.FOG_RUNNING) { watch.on(true); left(s.leftMs.toLong()) }
                if (s.periodMs != last && s.state == Mo.FOG_RUNNING) { last = s.periodMs; say("fog: the board's frames every $last ms") }
                if (s.state == Mo.FOG_IDLE) {
                    over = true
                    say("fog: the board: why ${s.why}, ours ${s.sent}, UCH ${s.uch}, UPC ${s.upc}, on ${s.upcOn}, changes ${s.changes}, " +
                        "CAN errors tx ${s.tec} rx ${s.rec}")
                    return whyOf(s.why)
                }
                if (!stopAsked) delay(ASK_MS)
                s = l.fog(if (stopAsked) Mo.FOG_STOP else Mo.FOG_KEEP)
                if (stopAsked) delay(STEP_MS)
            }
        } finally {
            withContext(NonCancellable) {
                watch.on(false)
                // no answer: the board ends it by itself 3 s after the last word
                if (!over) try { l.fog(Mo.FOG_STOP) } catch (e: IOException) {}
                arbiter.scan(false)
            }
        }
    }

    /** Started, or why not; a poll still on the bus is waited out. */
    private suspend fun start(l: FogLink): Mo.FogStat {
        repeat(START_TRIES) { i ->
            var s = l.fog(Mo.FOG_START)
            while (s.state == STARTING) { delay(STEP_MS); s = l.fog(Mo.FOG_KEEP) }
            if (s.state == Mo.FOG_RUNNING || whyOf(s.why) != End.Busy || stopAsked || i == START_TRIES - 1) return s
            delay(START_GAP_MS)
        }
        error("unreachable")
    }

    private fun left(ms: Long) {
        val s = ((ms + 999) / 1000).toInt().coerceIn(0, SECONDS)
        val v = _state.value
        if (v.leftS != s) _state.value = v.copy(leftS = s)
    }

    companion object {
        const val SECONDS = 20
        /** The board's release that has [Way.Frame]. */
        const val FRAME_FW = "2.1.1"
        const val AWAKE_MS = 40_000L
        const val UPC = 0x74D
        const val SESSION = "10C0"
        const val ON = "30830020"
        const val OFF = "308311"
        const val KEEP = "3E01"
        /** 0x20 x 0.64 s. */
        const val ON_S = 20.5
        const val RUN_MS = SECONDS * 1000L
        private const val KEEP_MS = 1_000L
        private const val STEP_MS = 100L
        private const val ASK_MS = 250L
        private const val ANSWER_MS = 500
        private const val BEFORE_MS = 500L
        private const val AFTER_MS = 700L
        private const val OFF_MS = 1_500L
        private const val STOP_TRIES = 5
        private const val STOP_GAP_MS = 200L
        private const val START_TRIES = 15
        private const val START_GAP_MS = 200L
        private const val STARTING = 2
        private const val BACK_MS = 2_000L
        private const val BACK_MAX_MS = 60_000L

        /** `Diag::FogTest::Why` (src/diag/FogTest.h), by number. */
        fun whyOf(why: Int): End = when (why) {
            1 -> End.Time
            2 -> End.Stopped
            3 -> End.Link
            4 -> End.Moving
            5 -> End.Asleep
            6, 7 -> End.CanError
            8 -> End.Busy
            9 -> End.AlreadyOn
            10 -> End.KeyOff
            else -> End.Board
        }
    }
}

/**
 * The CAN stream of a [FogTest]: the UCH's 0x60D, the UPC's 0x625 (what the lamps really do) and the
 * board's own 0x60D, each with its time, into the log; the UPC's fog bit counted while the test is
 * [on]. The UPC says it ten times a second: a blink shorter than 100 ms may not be seen here.
 */
class FogWatch(private val say: (String) -> Unit) {
    private var t0 = -1L
    private var on = false
    private var last: Boolean? = null
    private var seen = 0
    private var onSeen = 0
    private var uch = 0
    private var ours = 0
    private var dropped = 0L
    private var oursAt = -1L
    private var gapMax = 0L
    private var oursData = ""
    private val line = StringBuilder()
    @Volatile var changes = 0
        private set
    val lit: Boolean? get() = synchronized(this) { if (seen == 0) null else onSeen > 0 }

    fun on(v: Boolean) = synchronized(this) { on = v }

    fun take(b: Mo.CanBatch) = synchronized(this) {
        dropped = maxOf(dropped, b.dropped)
        for (r in b.recs) if (r.bus == 0 && !r.ext && (r.id == UCH_ID || r.id == UPC_ID)) one(r)
    }

    private fun one(r: Mo.CanRec) {
        if (t0 < 0) t0 = r.tUs
        val hex = r.data.take(r.len).joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        val at = (r.tUs - t0) / 1000
        when {
            r.id == UPC_ID -> {
                val fog = r.len >= 2 && r.data[1].toInt() and UPC_FOG != 0
                if (on) {
                    seen++
                    if (fog) onSeen++
                    if (last != null && last != fog) changes++
                }
                last = fog
                put("$at UPC $hex")
            }
            r.tx -> {
                ours++
                if (oursAt >= 0) gapMax = maxOf(gapMax, at - oursAt)
                oursAt = at
                put(if (hex == oursData) "$at our" else "$at our $hex")
                oursData = hex
            }
            else -> { uch++; put("$at UCH $hex") }
        }
    }

    private fun put(s: String) {
        if (line.isNotEmpty()) line.append("; ")
        line.append(s)
        if (line.length >= LINE_FULL) flush()
    }

    fun flush() = synchronized(this) {
        if (line.isNotEmpty()) say("fog can, ms: $line")
        line.setLength(0)
    }

    fun summary(): String = synchronized(this) {
        "0x625 $seen with fogs $onSeen changes $changes; 0x60D of the UCH $uch, ours $ours (longest gap $gapMax ms); frames not streamed $dropped"
    }

    private companion object {
        const val UCH_ID = 0x60DL
        const val UPC_ID = 0x625L
        const val UPC_FOG = 0x08
        /** The app's log cuts a line at 400 (cloud/HuLog). */
        const val LINE_FULL = 330
    }
}
