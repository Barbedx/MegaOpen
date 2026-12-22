package ua.megaopen.companion.diag.poll

import org.json.JSONObject

/**
 * When each fault code came and went (owner, 2026-12-22: "why did the fault come at that moment").
 * Every block's faults read goes through [read]; what differs from the read before is an [Event]:
 * a code that is new, one that is gone, one whose fault is there now or only stored again. The
 * codes of each block's last read are kept in [store], so a code that came while the app or the
 * board was away is still news at the next read, with the time of the read before it
 * ([Event.beforeMs]). A block's first read ever only learns. Pure: CodeTrackTest.
 */
class CodeTrack(private val store: Store? = null) {
    interface Store { fun load(): String?; fun save(text: String) }
    enum class Kind(val word: String) { Appeared("appeared"), Gone("gone"), Present("present now"), Stored("stored only") }

    /** One code of a read: its status bytes (one per record) and whether a record says "there now". */
    data class Rec(val code: String, val name: String, val statuses: List<Int>, val present: Boolean)

    /** [beforeMs]: the block's read before this one (wall clock), 0 none: the change came between the two. */
    data class Event(val atMs: Long, val block: String, val rec: Rec, val kind: Kind, val beforeMs: Long) {
        /** The log's line, read by the diagnostic page (web/diag/js/logs.js). */
        fun line(): String = "poll: $block code ${rec.code}" + (if (rec.name.isEmpty()) "" else " ${rec.name}") + " ${kind.word}" +
            (if (rec.statuses.isEmpty()) "" else " (" + rec.statuses.joinToString(" ") { "%02X".format(it) } + ")")
    }

    private class Last(var at: Long, var codes: Map<String, Boolean>)

    private val last = HashMap<String, Last>()
    private var savedAt = 0L

    init {
        runCatching {
            val j = JSONObject(store?.load() ?: "{}")
            for (b in j.keys()) {
                val o = j.getJSONObject(b)
                val c = o.getJSONObject("codes")
                last[b] = Last(o.getLong("at"), c.keys().asSequence().associateWith { c.getBoolean(it) })
            }
        }
    }

    /** [block]'s faults read at [atMs] (wall clock): what changed since its read before. */
    @Synchronized
    fun read(block: String, atMs: Long, codes: List<Rec>): List<Event> {
        val now = codes.associate { it.code to it.present }
        val was = last[block]
        last[block] = Last(atMs, now)
        if (was == null) { save(atMs, true); return emptyList() }
        val out = ArrayList<Event>()
        for (r in codes) {
            val p = was.codes[r.code]
            when {
                p == null -> out += Event(atMs, block, r, Kind.Appeared, was.at)
                p != r.present -> out += Event(atMs, block, r, if (r.present) Kind.Present else Kind.Stored, was.at)
            }
        }
        for (c in was.codes.keys - now.keys) out += Event(atMs, block, Rec(c, "", emptyList(), false), Kind.Gone, was.at)
        save(atMs, out.isNotEmpty())
        return out
    }

    /** Written on a change at once, else once in [SAVE_MS] (the read's time alone moved). */
    private fun save(atMs: Long, changed: Boolean) {
        if (!changed && atMs - savedAt < SAVE_MS) return
        savedAt = atMs
        val j = JSONObject()
        for ((b, l) in last) j.put(b, JSONObject().put("at", l.at).put("codes", JSONObject().also { o -> l.codes.forEach { (c, p) -> o.put(c, p) } }))
        runCatching { store?.save(j.toString()) }
    }

    companion object {
        const val SAVE_MS = 60_000L
    }
}
