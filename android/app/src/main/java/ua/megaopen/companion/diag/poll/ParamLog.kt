package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.ddt.DdtDecode

/**
 * Every engine parameter the engine watch reads, to the app's own log (owner 2026-12-16: "write
 * all of it, the misfires are one of them"): each `21 xx` of the engine's DDT file comes round
 * in the watch's rotation (A0, A1, A2 every cycle, A6 every third, one of the rest each cycle);
 * its decoded values go to the log as one line per request, at most every [EVERY_MS], with only
 * the values that changed since that request's last line, and all of them every [FULL_MS]. The
 * raw replies are in the board's CAN ring as well. Pure: ParamLogTest.
 */
class ParamLog(private val everyMs: Long = EVERY_MS, private val fullMs: Long = FULL_MS) {
    private class Last(var at: Long, var fullAt: Long, val values: HashMap<String, String>)

    private val last = HashMap<String, Last>()

    /** A new link session: the next line of each request is a full one. */
    fun reset() = last.clear()

    /** The line for request [req]'s [values] at [now], or null (too soon, or nothing changed). */
    fun line(req: String, values: List<DdtDecode.Value>, now: Long): String? {
        val l = last[req]
        if (l != null && now - l.at < everyMs) return null
        val full = l == null || now - l.fullAt >= fullMs
        val shown = values.filter { !it.missing }.map { it.item.name to (it.text + if (it.unit.isNotEmpty()) " " + it.unit else "") }
        val changed = if (full) shown else shown.filter { (k, v) -> l!!.values[k] != v }
        if (changed.isEmpty()) { l?.at = now; return null }
        val cur = l ?: Last(now, now, HashMap()).also { last[req] = it }
        cur.at = now
        if (full) cur.fullAt = now
        for ((k, v) in shown) cur.values[k] = v
        return "engine $req${if (full) " (all)" else ""}: " + changed.joinToString("; ") { (k, v) -> "$k=$v" }
    }

    companion object {
        const val EVERY_MS = 10_000L
        const val FULL_MS = 5 * 60_000L
    }
}
