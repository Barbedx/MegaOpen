package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq
import ua.megaopen.companion.link.Mo

/**
 * The app's poller's one queue (decision 9; can-architecture §2.2): [clients]
 * in priority order (engine, UCH, climate, the blocks, the DDT watch),
 * one request in flight, each client at its own pace. [next] gives the request to
 * send now (the highest client with one due) and holds the queue until [done]. A refusal that
 * says "not now" (the board busy, a quiet or faulted bus, the adapter off, the board's other
 * image) or a lost link holds the whole queue for a while; the same request comes again. The
 * client is not handed the reply, but one refused for more than "busy" shows `refused` and the
 * code in «Фонове читання» until it is answered. Any other reply goes to its client. A client [skip]
 * names is passed over, not waited for (its ECU is a tester's now: diag/DiagArbiter). Pure: PollSchedulerTest.
 */
class PollScheduler(
    val clients: List<PollClient>,
    private val skip: (PollClient) -> Boolean = { false },
    /** The board refused a request for a silent bus (`obd_quiet`) at this time: ignition off, the ECUs asleep. */
    private val onQuiet: (Long) -> Unit = {},
    /** The one client asked now, the others waiting (the engine's stop record), null: all in turn. */
    private val only: () -> PollClient? = { null },
    /** [clients] in the order they are asked now, when it is another. */
    private val order: () -> List<PollClient> = { clients },
) {
    class Pick(val client: PollClient, val req: DiagReq)

    private var out: Pick? = null
    private var holdUntil = 0L

    /** Why the queue is held ("" not held): an `obd_*` / `mo_*` name or the link's word. */
    var held = ""
        private set

    val busy: Boolean get() = out != null

    /** The request to send at [now], or null (one in flight, the queue held, nothing due). */
    fun next(now: Long): Pick? {
        if (out != null || now < holdUntil) return null
        held = ""
        val one = only()
        for (c in order()) {
            if (skip(c) || one != null && c !== one) continue
            val r = c.due(now) ?: continue
            return Pick(c, r).also { out = it }
        }
        return null
    }

    /** The reply to the request [next] gave. */
    fun done(r: DiagReply, now: Long, sig: SigSink) {
        val p = out ?: return
        out = null
        val hold = holdFor(r)
        if (hold > 0) {
            holdUntil = now + hold
            held = when (r) { is DiagReply.Refused -> r.name; is DiagReply.Lost -> r.why; else -> "" }
            if (r is DiagReply.Refused && r.code != Mo.OBD_BUSY) p.client.refused(r.name)
            // DIAG_RESP's refusal names the board's obd_* code; a RESULT's (`mo_*`) is another numbering
            if (r is DiagReply.Refused && (r.name == QUIET || r.name == KEY_OFF)) onQuiet(now)
            p.client.notAnswered(now)
            return
        }
        p.client.answered()
        p.client.done(p.req, r, now, sig)
    }

    /** A new link session (or none): nothing in flight, every client starts over. */
    fun reset(now: Long) {
        out = null
        holdUntil = 0
        held = ""
        clients.forEach { it.reset(now) }
    }

    companion object {
        /** The board's refusal for a silent bus, as DiagPort names it (Mo.obdName(Mo.OBD_QUIET)). */
        val QUIET: String = Mo.obdName(Mo.OBD_QUIET)
        /** The board's refusal for the key off (0x60D acc and ignition 0, #469): as a silent bus. */
        val KEY_OFF: String = Mo.obdName(Mo.OBD_KEY_OFF)
        const val HOLD_BUSY_MS = 200L
        const val HOLD_BUS_MS = 2_000L
        const val HOLD_OFF_MS = 10_000L
        const val HOLD_LOST_MS = 1_000L

        /** How long [r] holds the queue; 0: it is the client's to judge. */
        fun holdFor(r: DiagReply): Long = when (r) {
            is DiagReply.Lost -> HOLD_LOST_MS
            is DiagReply.Refused -> if (r.name.startsWith("mo_")) HOLD_OFF_MS else when (r.code) {
                Mo.OBD_BUSY -> HOLD_BUSY_MS
                Mo.OBD_QUIET, Mo.OBD_FAULT, Mo.OBD_TX, Mo.OBD_MEM, Mo.OBD_KEY_OFF -> HOLD_BUS_MS
                Mo.OBD_OFF -> HOLD_OFF_MS
                else -> 0
            }
            else -> 0
        }
    }
}
