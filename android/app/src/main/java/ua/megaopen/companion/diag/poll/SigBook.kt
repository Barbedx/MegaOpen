package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.link.Mo

/** Where a client puts what it read: [value] the signal's scaled integer, null = "--" now. */
fun interface SigSink {
    fun put(name: String, value: Int?)
}

/**
 * The values the app pushes to the board (mo-protocol-2.0.md §13, decisions 5 and 6): what the
 * poller read, as SIG_SET entries. A value goes out when it changes and every [refreshMs] while
 * it stays fresh; one the poller has not put again for [staleMs] is no longer refreshed (the board
 * shows "--" 30 s after its last SIG_SET). A clear goes out once and is forgotten. A name the
 * board refused (`sig_unknown`, `range`) is not sent again until its value changes. Pure and
 * thread-safe: SigBookTest.
 */
class SigBook(private val refreshMs: Long = REFRESH_MS, private val staleMs: Long = STALE_MS) : SigSink {
    private class E(var value: Int?, var putAt: Long) {
        var dirty = true
        var sentAt = Long.MIN_VALUE / 2
        var refused = false
    }

    private val m = LinkedHashMap<String, E>()
    /** The clock for [put]; the poller sets it before each client's [put] (the sink has no time of its own). */
    @Volatile var now: Long = 0

    @Synchronized override fun put(name: String, value: Int?) {
        val e = m[name]
        if (e == null) { m[name] = E(value, now); return }
        if (e.value != value) { e.value = value; e.dirty = true; e.refused = false }
        e.putAt = now
    }

    /** The entries to send at [now], at most [Mo.SIG_MAX], marked sent. */
    @Synchronized fun due(now: Long): List<Mo.Sig> {
        val out = ArrayList<Mo.Sig>()
        val gone = ArrayList<String>()
        for ((name, e) in m) {
            if (out.size >= Mo.SIG_MAX) break
            val v = e.value
            val send = when {
                e.dirty -> !e.refused
                v == null -> false
                else -> !e.refused && now - e.putAt < staleMs && now - e.sentAt >= refreshMs
            }
            if (!send) continue
            out += if (v == null) Mo.Sig(name, clear = true) else Mo.Sig(name, value = v)
            e.dirty = false
            e.sentAt = now
            if (v == null) gone += name
        }
        gone.forEach { m.remove(it) }
        return out
    }

    /** The board's RESULT for [sent]: bit i of [mask] = entry i refused. */
    @Synchronized fun refused(sent: List<Mo.Sig>, mask: Long) {
        sent.forEachIndexed { i, s -> if (mask shr i and 1L != 0L) m[s.name]?.refused = true }
    }

    /** [sent] did not reach the board (no RESULT): out again on the next [due]. */
    @Synchronized fun failed(sent: List<Mo.Sig>) {
        for (s in sent) {
            val e = m[s.name]
            if (e != null) e.dirty = true
            else if (s.clear) m[s.name] = E(null, now)
        }
    }

    /** A new session: every live value goes out again, refusals are asked again. */
    @Synchronized fun resend() {
        for (e in m.values) { e.dirty = true; e.refused = false }
    }

    /** The names the board refused, for the view. */
    @Synchronized fun refusedNames(): List<String> = m.filterValues { it.refused }.keys.toList()

    /** Each name's last value (null: cleared), for the view. */
    @Synchronized fun values(): Map<String, Int?> = m.mapValues { it.value.value }

    companion object {
        const val REFRESH_MS = 10_000L
        const val STALE_MS = 30_000L
    }
}
