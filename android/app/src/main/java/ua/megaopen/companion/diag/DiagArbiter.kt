package ua.megaopen.companion.diag

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

/**
 * Who has the car's bus in the app (docs/design/renscan-in-companion.md §4). The board gives
 * the app one request at a time and cannot tell the app's users apart, so the order is made
 * here, in front of the one [DiagPort]:
 *
 *  - one tester at a time: the «Діагностика» tab ([tab]) or an app on the ELM port
 *    ([elmOpen] .. [elmClose]), first come first served;
 *  - the poller ([poller]) goes in the gaps: a tester's request waiting goes first, and a poll
 *    client whose ECU the tester used in the last [HOLD_MS] is not asked at all ([skip]), the
 *    others go on;
 *  - a scan of the whole car ([scan]) stops every poll.
 *
 * Whether a poll may open a session while the car moves is the poller's own rule (its clients'
 * `standing`), not this one's.
 *
 * Reads are the board's to allow or refuse; this only keeps the app's users apart. Pure: DiagArbiterTest.
 */
class DiagArbiter(
    private val port: DiagPort,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /**
     * One request in flight for the tab and the poller together, whatever the port does: each
     * caller gets the reply to its own request (on the move both read the engine, [skip]).
     */
    private val one = kotlinx.coroutines.sync.Mutex()
    private val tabWaiting = AtomicInteger()
    @Volatile private var tabEcu = 0
    @Volatile private var tabAt = NEVER
    @Volatile private var scanning = false
    @Volatile private var elmOn = false
    @Volatile private var elmEcu = OBD_ENGINE
    @Volatile private var elmAt = NEVER

    /** The tab's ECU is held, or it scans: the tab is the tester now. */
    private fun tabActive(now: Long) = scanning || tabWaiting.get() > 0 || now - tabAt < HOLD_MS

    /** Who else holds the bus, for the tab: "elm" or "". */
    val holder: String get() = if (elmOn) "elm" else ""

    /** The tab's request: first in the queue. Refused `held` while an ELM app is the tester. */
    suspend fun tab(r: DiagReq): DiagReply {
        if (elmOn) return DiagReply.Refused(0, HELD)
        tabWaiting.incrementAndGet()
        tabEcu = r.tx
        try {
            return one.withLock { port.request(r) }
        } finally {
            tabAt = clock()
            tabWaiting.decrementAndGet()
        }
    }

    /** The tab asks the whole car (true) / is done (false). */
    fun scan(on: Boolean) {
        scanning = on
        if (!on) tabAt = clock()
    }

    /** The poller's way to the board: it waits while a tab's request does. */
    val poller = DiagPort { r ->
        while (tabWaiting.get() > 0) delay(YIELD_MS)
        one.withLock { port.request(r) }
    }

    /**
     * The poll client of [ecu] (null: one that reads several) is not asked now. [moving]: the car
     * moves, and then the engine's reads go on beside the tab and its scan (owner, 2026-12-22: the
     * tab opened on the move cut 21 s out of the engine's record, mo-4580 21.12 19:37:24): the
     * tab's request still goes first, the poller's reads fill the gaps, both in the same `10 C0`.
     * An ELM app keeps its ECU as before.
     */
    fun skip(ecu: Int?, moving: Boolean = false): Boolean {
        val now = clock()
        val engineOn = moving && ecu == OBD_ENGINE
        if (scanning) return !engineOn
        val tab = tabWaiting.get() > 0 || now - tabAt < HOLD_MS
        val elm = elmOn || now - elmAt < HOLD_MS
        if (ecu == null) return tab || elm
        if (tab && ecu == tabEcu && !engineOn) return true
        return elm && ecu == elmEcu
    }

    /** An ELM app connects: false (it is told `BUS BUSY`) while the tab is the tester. */
    fun elmOpen(): Boolean {
        if (tabActive(clock())) return false
        elmEcu = OBD_ENGINE
        elmOn = true
        return true
    }

    /** The ELM app's header ([ElmHeader]): the ECU it talks to now. */
    fun elmEcu(tx: Int) { elmEcu = if (tx == FUNCTIONAL) OBD_ENGINE else tx }

    fun elmClose() {
        elmOn = false
        elmAt = clock()
    }

    companion object {
        /** A tester's ECU stays its own this long after its last request (the board's APP_HOLD_MS). */
        const val HOLD_MS = 10_000L
        const val YIELD_MS = 20L
        const val HELD = "held"
        const val FUNCTIONAL = 0x7DF
        /** Whom a functional OBD request (and an ELM before any header) talks to: the engine. */
        const val OBD_ENGINE = 0x7E0
        private const val NEVER = Long.MIN_VALUE / 2
    }
}

/**
 * The ECU an ELM client talks to, read from the bytes it sends: its `AT SH xxx` lines (11-bit).
 * `ATZ`, `ATD` and `ATWS` put the header back to the functional one. The pipe still carries
 * every byte untouched; this only listens. Pure: DiagArbiterTest.
 */
class ElmHeader(private val onHeader: (Int) -> Unit) {
    private val line = StringBuilder()

    fun feed(b: ByteArray, off: Int, n: Int) {
        for (i in off until off + n) {
            val c = (b[i].toInt() and 0xFF).toChar()
            if (c == '\r') { take(line.toString()); line.setLength(0) }
            else if (c != '\n' && c != ' ' && line.length < MAX) line.append(c.uppercaseChar())
        }
    }

    private fun take(cmd: String) {
        when {
            cmd == "ATZ" || cmd == "ATD" || cmd == "ATWS" -> onHeader(DiagArbiter.FUNCTIONAL)
            cmd.startsWith("ATSH") && cmd.length == 7 -> cmd.substring(4).toIntOrNull(16)?.let(onHeader)
        }
    }

    companion object {
        private const val MAX = 32
    }
}
