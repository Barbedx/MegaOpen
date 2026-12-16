package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.ddt.DdtDecode

/**
 * The engine's misfires by cylinder (task #452, owner 2026-12-16: "how often they come back").
 * The S3000 gives no counter, only flags (DDT S3000_A791 `21 A6` byte 4, «Détection Misfire
 * cylindre 1..4»); a flag that rises is one detection. Each is kept with the engine's state at
 * that moment (the last `21 A0`: rpm, manifold pressure, coolant) and counted for the trip and
 * the last minute. Pure: MisfireWatchTest.
 */
class MisfireWatch {
    /** The engine at the moment: the last `21 A0`'s values, null when not read yet. */
    data class Ctx(val rpm: Int? = null, val mapMb: Int? = null, val coolantC: Int? = null)

    /** One detection: [cyl] 1..4, the trip's count for it so far, the detections of all cylinders in the last minute. */
    data class Event(val atMs: Long, val cyl: Int, val nTrip: Int, val perMin: Int, val ctx: Ctx) {
        /** The log's line (and the journal's text). */
        fun text(): String = "misfire: cylinder $cyl ($nTrip this trip, $perMin in the last minute)" +
            (ctx.rpm?.let { " at $it rpm" } ?: "") + (ctx.mapMb?.let { ", MAP $it mb" } ?: "") +
            (ctx.coolantC?.let { ", coolant $it C" } ?: "")
    }

    private val trip = IntArray(4)
    private val was = BooleanArray(4)
    private val recent = ArrayDeque<Long>()

    /** This trip's detections by cylinder, 1..4 at 0..3. */
    val counts: List<Int> get() = trip.toList()

    /** A new link session / trip: counts and flags from nothing. */
    fun reset() { trip.fill(0); was.fill(false); recent.clear() }

    /** One `21 A6` reply's values at [now]: the detections it brings (a flag that rose). */
    fun take(values: List<DdtDecode.Value>, now: Long, ctx: Ctx): List<Event> {
        val out = ArrayList<Event>()
        for (v in values) {
            val cyl = cylinderOf(v.item.name) ?: continue
            val on = (v.raw ?: continue) != 0L
            val i = cyl - 1
            if (on && !was[i]) {
                trip[i]++
                recent.addLast(now)
                while (recent.isNotEmpty() && now - recent.first() > MINUTE_MS) recent.removeFirst()
                out += Event(now, cyl, trip[i], recent.size, ctx)
            }
            was[i] = on
        }
        return out
    }

    /** "1: 3, 2: 0, 3: 0, 4: 0" for the log's trip line. */
    fun summary(): String = trip.withIndex().joinToString(", ") { (i, n) -> "${i + 1}: $n" }

    companion object {
        const val MINUTE_MS = 60_000L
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
