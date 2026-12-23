package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq

/**
 * The UCH's outputs to the cabin heater's relays (owner, 2026-12-23), read while the heater can work:
 * `21 12` «Trame 12 : Etats des sorties» (`UCH_84_J84_05_00`, denied outside a session), byte 6 bits
 * 5, 6, 7 = CTP 1, 2, 3. Nothing is shown or sent to the board: the replies are in the CAN ring, where
 * tools/drive_chart.py reads them. A read only; the outputs are the UCH's, not the relays' contacts.
 *
 * When ([wanted]), by the 20 drives with the heater on in mo-4580's records of 23.11-22.12.2026: from the engine's
 * start (the heater came on 2-241 s after it, at 23-61 °C) for [COLD_MS] while the coolant is under
 * [COLD_C]; as long as the UCH commands any power (0x35D), whatever the coolant (it went off at
 * 33-76 °C); and [TAIL_MS] after it is off (it came on again after 19 s at most). Then nothing until
 * power is commanded again or the engine is started anew.
 *
 * One request each [EVERY_MS], its `10 C0` renewed each [SES_MS] before the UCH drops it (it is silent
 * outside one, and a silence would hold the engine's reads). Three failures in a row: 30 s of quiet.
 * Pure: HeaterOutputsTest.
 */
class HeaterOutputsClient(
    /** The engine's speed, the coolant (°C) and the commanded power (W) now, null: not known. */
    private val rpm: () -> Double?,
    private val coolant: () -> Double?,
    private val watts: () -> Double?,
    /** The car has the UCH. */
    private val present: () -> Boolean = { true },
) : PollClient(ID, TX) {
    private var nextAt = 0L
    private var sesAt: Long? = null
    private var misses = 0
    private var runningSince: Long? = null
    /** The speed is that of a stopped engine since; one that dips and comes back has not stopped ([STOP_MS]). */
    private var lowSince: Long? = null
    /** The power was last commanded at; null: not since the engine's start. */
    private var heatedAt: Long? = null

    override val signals = emptyList<String>()

    override fun reset(now: Long) {
        nextAt = now; sesAt = null; misses = 0; runningSince = null; lowSince = null; heatedAt = null
    }

    private fun wanted(now: Long): Boolean {
        val r = rpm() ?: return false
        if (r > EngineWatchClient.RUNNING_RPM) lowSince = null
        else {
            if (runningSince == null) return false
            val low = lowSince ?: now.also { lowSince = it }
            if (now - low >= STOP_MS) { runningSince = null; heatedAt = null; lowSince = null; return false }
        }
        val since = runningSince ?: now.also { runningSince = it }
        if ((watts() ?: 0.0) > 0) { heatedAt = now; return true }
        heatedAt?.let { return now - it < TAIL_MS }
        return now - since < COLD_MS && (coolant() ?: return false) < COLD_C
    }

    override fun due(now: Long): DiagReq? {
        if (!on || !present() || !wanted(now) || now < nextAt) return null
        return if (sesAt?.let { now - it < SES_MS } == true) READ else OPEN
    }

    override fun done(req: DiagReq, r: DiagReply, now: Long, sig: SigSink) {
        val good = if (req === OPEN) replyTo(r, 0x10) != null else replyTo(r, 0x21, 0x12) != null
        if (good) {
            if (req === OPEN) sesAt = now else { misses = 0; ok(now); nextAt = now + EVERY_MS }
            return
        }
        lastWhy = why(r); sesAt = null
        nextAt = now + EVERY_MS
        if (++misses >= MISSES_MAX) { misses = 0; nextAt = now + BACKOFF_MS; state = "backoff" }
    }

    companion object {
        /** Not one of [PollConfig.IDS]: it has no switch of its own (the UCH's) and no row. */
        const val ID = "heater_outputs"
        const val TX = 0x745
        const val EVERY_MS = 1_000L
        const val SES_MS = 4_000L
        const val COLD_C = 65.0
        const val COLD_MS = 300_000L
        const val TAIL_MS = 30_000L
        /** Under [EngineWatchClient.RUNNING_RPM] this long is a stop; an idle dipped to 342 for 0.4 s (boot 2190). */
        const val STOP_MS = 2_000L
        /** The UCH answered in 14-22 ms in every record: a silence holds the queue this long, not a second. */
        const val TIMEOUT_MS = 300
        val OPEN = DiagReq(TX, bytes(0x10, 0xC0), TIMEOUT_MS)
        val READ = DiagReq(TX, bytes(0x21, 0x12), TIMEOUT_MS)
    }
}
