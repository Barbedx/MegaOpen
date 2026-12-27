package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.ddt.DdtDecode

/**
 * The engine's misfires by cylinder (owner, 2026-12-16: "how often they come back").
 * The S3000 gives no counter, only flags (DDT S3000_A791 `21 A6` byte 4, «Détection Misfire
 * cylindre 1..4», bit offsets 0..3 from the MSB: cylinder 1 = 0x80; byte 27's «... au GAZ» are
 * the LPG's, not counted); a flag that rises is one detection. Each is kept with the engine's
 * state at that moment (the last `21 A0`: rpm, manifold pressure, coolant) and counted for the
 * trip and the last minute.
 *
 * LIMIT: a flag, not a counter. The S3000 says only that a cylinder misfired (its flag up) when
 * `21 A6` is read (every third cycle, every cycle for a while after a detection): misfires faster
 * than the read count as one, and one that comes and
 * goes between two reads is not seen. The count is "detections", a lower bound ([LIMIT]).
 *
 * The trip is the ignition's, not the link's: a USB reconnect ([linkReset]) keeps the counts, and
 * so does an app restart ([store], read back when its last save is under [TRIP_GAP_MS] old). It
 * ends on [endTrip] (the board's silent bus for 30 s: ignition off). Pure: MisfireWatchTest.
 */
class MisfireWatch(private val store: Store = Store.NONE, private val wall: () -> Long = { System.currentTimeMillis() }) {
    /** Where the trip's counts live between app runs (the app's files; nothing in the tests). */
    interface Store {
        fun load(): String?
        fun save(text: String)
        companion object {
            val NONE = object : Store { override fun load(): String? = null; override fun save(text: String) {} }
        }
    }

    /** The engine at the moment: the last `21 A0`'s values, null when not read yet. */
    data class Ctx(val rpm: Int? = null, val mapMb: Int? = null, val coolantC: Int? = null)

    /**
     * One detection: [cyl] 1..4, the trip's count for it so far, the detections of all cylinders in
     * the last minute; [first] the trip's first detection (its log line says the [LIMIT] once).
     */
    data class Event(val atMs: Long, val cyl: Int, val nTrip: Int, val perMin: Int, val ctx: Ctx, val first: Boolean = false) {
        /** The log's line (and the journal's text). */
        fun text(): String = "misfire: cylinder $cyl ($nTrip this trip, $perMin in the last minute)" +
            (ctx.rpm?.let { " at $it rpm" } ?: "") + (ctx.mapMb?.let { ", MAP $it mb" } ?: "") +
            (ctx.coolantC?.let { ", coolant $it C" } ?: "") + if (first) " [$LIMIT]" else ""
    }

    private val trip = IntArray(4)
    private val was = BooleanArray(4)
    private val recent = ArrayDeque<Long>()

    /** This trip's detections by cylinder, 1..4 at 0..3. */
    val counts: List<Int> get() = trip.toList()

    private var savedAt = 0L
    /**
     * The flags' state is known (a read since the start / the reconnect): until then a flag up in
     * the ECU is one we may have counted before (an app restart, a USB reconnect mid-trip), so the
     * first read only learns the flags. A new trip (endTrip: the ignition went off) starts known.
     */
    private var known = false

    init { restore() }

    /** A new link session: the flags from nothing (a rise is new), the trip's counts kept. */
    fun linkReset() { was.fill(false); recent.clear(); known = false }

    /** The trip ended (ignition off): counts, flags and the minute from nothing, the store too. */
    fun endTrip() { trip.fill(0); linkReset(); known = true; save() }

    private fun save() {
        savedAt = wall()
        store.save(org.json.JSONObject().put("at", savedAt).put("cyl", org.json.JSONArray(trip.toList())).toString())
    }

    private fun restore() {
        val j = runCatching { org.json.JSONObject(store.load() ?: return) }.getOrNull() ?: return
        val at = j.optLong("at", 0)
        val a = j.optJSONArray("cyl") ?: return
        if (wall() - at > TRIP_GAP_MS || a.length() != 4) return          // an old trip: this one starts at 0
        for (i in 0 until 4) trip[i] = a.optInt(i, 0)
        savedAt = at
    }

    /** One `21 A6` reply's values at [now]: the detections it brings (a flag that rose). */
    fun take(values: List<DdtDecode.Value>, now: Long, ctx: Ctx): List<Event> {
        val out = ArrayList<Event>()
        for (v in values) {
            val cyl = cylinderOf(v.item.name) ?: continue
            val on = (v.raw ?: continue) != 0L
            val i = cyl - 1
            if (on && !was[i] && known) {
                val first = trip.all { it == 0 }
                trip[i]++
                recent.addLast(now)
                while (recent.isNotEmpty() && now - recent.first() > MINUTE_MS) recent.removeFirst()
                out += Event(now, cyl, trip[i], recent.size, ctx, first)
            }
            was[i] = on
        }
        known = true
        // the trip goes to the store on a detection, and once a minute while it runs (so a restart
        // mid-trip finds it fresh)
        if (out.isNotEmpty() || wall() - savedAt >= MINUTE_MS) save()
        return out
    }

    /** "1: 3, 2: 0, 3: 0, 4: 0" for the log's trip line. */
    fun summary(): String = trip.withIndex().joinToString(", ") { (i, n) -> "${i + 1}: $n" }

    companion object {
        const val MINUTE_MS = 60_000L
        /**
         * What the count is, for the log and the hint beside the counter (the journal's):
         * the ECU gives a flag, not a count. The times are the engine watch's at its default 250 ms
         * a cycle ([EngineWatchClient.MISFIRE_EVERY]; MisfireWatchTest holds them); a slow reply
         * stretches them.
         */
        const val LIMIT = "detections, not every misfire: the engine gives a flag per cylinder, read every ~0.75 s " +
            "(~0.25 s for a minute after a misfire, ~0.5 s at the start); misfires faster than that count once"
        /** A store older than this at the start is another trip (the key was off meanwhile). */
        const val TRIP_GAP_MS = 10 * 60_000L
        private val FLAG = Regex("detection misfire cylindre ([1-4])")

        /** «Détection Misfire cylindre N» -> N; anything else null. */
        fun cylinderOf(name: String): Int? =
            FLAG.matchEntire(EngineWatchClient.fold(name))?.groupValues?.get(1)?.toInt()

        /** The engine now from a `21 A0`'s decoded values (DDT names). */
        fun ctxOf(live: Map<String, DdtDecode.Value>): Ctx {
            fun num(name: String): Int? = live.entries.firstOrNull { EngineWatchClient.fold(it.key) == name }?.value
                ?.let { v -> v.raw?.let { Math.round(DdtDecode.number(it, v.item.data)).toInt() } }
            return Ctx(num("regime moteur"), num("pression collecteur absolue mesuree"), num("temperature eau mesuree"))
        }
    }
}
