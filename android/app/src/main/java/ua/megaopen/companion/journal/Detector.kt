package ua.megaopen.companion.journal

import org.json.JSONObject
import ua.megaopen.companion.car.OilLevel
import ua.megaopen.companion.car.Sig

/**
 * Finds refuels, oil top-ups and service resets from the board's signals: the last reading while
 * the engine ran ([before], kept across restarts: the head unit sleeps with the car) against the
 * reading [SETTLE_MS] after the next start. Pure: DetectorTest.
 *
 *  - refuel: `fuel_level` (0x5C5, the cluster's litres) up by [FUEL_MIN_L] or more, each side the
 *    median of the running readings ([FUEL_WINDOW_MS] before the stop, the [SETTLE_MS] after the
 *    start): the raw level swings 46-59 L around 51 while driving (mo-4580 boot 2155), so
 *    one reading each side found refuels nobody made. A rise of [FUEL_EARLY_L] or more is said
 *    [FUEL_EARLY_MS] after the start: the driver looks for it before the minute is over;
 *  - oil: `oil_level` (0x715 b4.2/4, the level the cluster shows, 0-8, [OilLevel]) up by [OIL_MIN_STEPS] or more:
 *    one step is the hot-vs-cold reading (16.12 16:09 1->0 hot, 17.12 0->1 after the night, no
 *    top-up: owner).
 *    Not compared with the cluster yet (docs/BACKLOG.md 2026-11-30): the card asks, never assumes;
 *  - service: `service_km` (0x715 b5, x150 km) up by [SERVICE_MIN_KM] or more: the counter was
 *    reset. Also caught while the engine runs (a reset done with it running).
 *
 * A jump after less than [NOISE_PARK_MS] standing is marked [Found.noise] (the gauge's own swing);
 * the card is shown all the same and the owner decides. Frames without `rpm` (no board, the demo)
 * change nothing.
 */
class Detector(var before: Snap? = null, var armed: Boolean = before != null) {

    /** What the car said at [atMs] (wall clock). */
    data class Snap(
        val atMs: Long, val odoKm: Long?, val fuelL: Double?, val rangeKm: Double?,
        val oil: Double?, val serviceKm: Double?,
    ) {
        fun json(): JSONObject = JSONObject().put("at", atMs).putOpt("odo", odoKm).putOpt("fuel", fuelL)
            .putOpt("range", rangeKm).putOpt("oil", oil).putOpt("svc", serviceKm)

        companion object {
            fun of(o: JSONObject?): Snap? = o?.let {
                Snap(it.optLong("at"), num(it, "odo")?.toLong(), num(it, "fuel"), num(it, "range"), num(it, "oil"), num(it, "svc"))
            }
            private fun num(o: JSONObject, k: String) = if (o.has(k) && !o.isNull(k)) o.optDouble(k).takeIf { !it.isNaN() } else null
        }
    }

    /** A jump: [kind] from [before] to [after], the engine stood [parkedMs] (0 while running). */
    data class Found(val kind: Kind, val before: Snap, val after: Snap, val parkedMs: Long, val noise: Boolean)

    /** When the engine started (wall clock), 0 while it stands or is unknown. */
    private var runSince = 0L

    /** This run's refuel was said before the settle time: not compared again at its end. */
    private var fuelSaid = false

    /** The fuel readings of this run, the last [FUEL_WINDOW_MS]: their median is the level. */
    private val fuels = ArrayDeque<Pair<Long, Double>>()

    /** [s] with its fuel the median of [fuels] (none: the reading's own). */
    private fun level(s: Snap): Snap = if (fuels.isEmpty()) s else s.copy(fuelL = median(fuels.map { it.second }))

    /** One board frame ([v]: the signals by name) at [nowMs]; the jumps found in it. */
    fun step(v: Map<String, Double>, nowMs: Long): List<Found> {
        val rpm = v[Sig.RPM] ?: return emptyList()
        val raw = snap(v, nowMs)
        if (rpm < RUN_RPM) {
            if (runSince != 0L) {
                // The engine just stopped: the reading at the stop is the one to compare with, and
                // it is kept now ([stopped]), not on the next periodic save. A stop inside the
                // settle time (a stall right after a start) keeps the older reading: the
                // comparison for that start has not been made yet.
                if (!armed) before = fill(level(raw), before)
                runSince = 0
                armed = before != null
                stopped = true
            }
            return emptyList()
        }
        if (runSince == 0L) { runSince = nowMs; fuels.clear(); fuelSaid = false }
        raw.fuelL?.let { fuels.addLast(nowMs to it) }
        while (fuels.size > 1 && nowMs - fuels.first().first > FUEL_WINDOW_MS) fuels.removeFirst()
        val now = level(raw)
        val b = before
        if (armed) {
            val parked = (runSince - (b?.atMs ?: runSince)).coerceAtLeast(0)
            val noise = parked < NOISE_PARK_MS
            if (nowMs - runSince < SETTLE_MS) {
                if (b == null || fuelSaid || nowMs - runSince < FUEL_EARLY_MS || fuels.size < FUEL_EARLY_N ||
                    up(b.fuelL, now.fuelL) < FUEL_EARLY_L) return emptyList()
                // the new level is kept for a stop inside the settle time; the oil and the service still wait for its end
                fuelSaid = true
                before = b.copy(fuelL = now.fuelL)
                return listOf(Found(Kind.Refuel, b, now, parked, noise))
            }
            armed = false
            before = now
            if (b == null) return emptyList()
            return buildList {
                if (!fuelSaid && up(b.fuelL, now.fuelL) >= FUEL_MIN_L) add(Found(Kind.Refuel, b, now, parked, noise))
                if (up(b.oil, now.oil) >= OIL_MIN_STEPS) add(Found(Kind.Oil, b, now, parked, noise))
                if (up(b.serviceKm, now.serviceKm) >= SERVICE_MIN_KM) add(Found(Kind.Service, b, now, parked, false))
            }
        }
        before = now
        if (b != null && up(b.serviceKm, now.serviceKm) >= SERVICE_MIN_KM) return listOf(Found(Kind.Service, b, now, 0, false))
        return emptyList()
    }

    /** Set when the engine stopped in a [step]; [takeStopped] reads and clears it (the store saves at once then). */
    private var stopped = false

    fun takeStopped(): Boolean = stopped.also { stopped = false }

    /** Kept across restarts (the store writes it now and then and at each stop). */
    fun save(): String = JSONObject().putOpt("before", before?.json()).toString()

    companion object {
        /** The engine runs at or above this (idle is ~750). */
        const val RUN_RPM = 400.0
        /** After a start, this long of readings (their fuel median) before the comparison. */
        const val SETTLE_MS = 60_000L
        /** The fuel's median before a stop is over this last stretch of the run. */
        const val FUEL_WINDOW_MS = 60_000L
        /** A top-up is two steps of the cluster's level or more; one is hot against cold. */
        const val OIL_MIN_STEPS = 2.0
        /** A jump after a shorter stop is the gauge's, most likely (the owner's sample: < 2 min). */
        const val NOISE_PARK_MS = 120_000L
        /** The tank is 60 L; the gauge swings ~2 L in turns. */
        const val FUEL_MIN_L = 4.0
        /**
         * A rise this large needs no [SETTLE_MS]: over 6 h of drives (mo-4580 boots 2151-2206) the
         * median of any 10 s was at most 16 L over a minute's median before it.
         */
        const val FUEL_EARLY_L = 20.0
        const val FUEL_EARLY_MS = 10_000L
        /** Not on fewer readings than this (a gap in the frames right after the start). */
        const val FUEL_EARLY_N = 10
        /** One step of `service_km` is 150 km; a reset adds thousands. */
        const val SERVICE_MIN_KM = 1500.0

        fun load(s: String?): Detector = try {
            Detector(Snap.of(JSONObject(s ?: "{}").optJSONObject("before")))
        } catch (_: Exception) {
            Detector()
        }

        fun snap(v: Map<String, Double>, atMs: Long) = Snap(
            atMs, (v[Sig.ODO_CLUSTER] ?: v[Sig.ODOMETER])?.toLong(), v[Sig.FUEL_LEVEL], v[Sig.RANGE],
            OilLevel.of(v[Sig.OIL_LEVEL])?.toDouble(), v[Sig.SERVICE_KM],
        )

        /** [s] with what it lacks taken from [old] (a stop frame may miss a slow signal). */
        private fun fill(s: Snap, old: Snap?): Snap = if (old == null) s else s.copy(
            odoKm = s.odoKm ?: old.odoKm, fuelL = s.fuelL ?: old.fuelL, rangeKm = s.rangeKm ?: old.rangeKm,
            oil = s.oil ?: old.oil, serviceKm = s.serviceKm ?: old.serviceKm,
        )

        /** The middle reading (the upper one of an even count). */
        fun median(xs: List<Double>): Double = xs.sorted()[xs.size / 2]

        private fun up(a: Double?, b: Double?): Double = if (a == null || b == null) 0.0 else b - a

        /** A [Found] as a pending entry. */
        fun entry(f: Found, tz: java.util.TimeZone = java.util.TimeZone.getDefault()): Entry = Entry(
            id = Journal.id(f.kind, f.after.atMs, tz), kind = f.kind, atMs = f.after.atMs, status = Status.Pending,
            auto = true, odoKm = f.after.odoKm ?: f.before.odoKm, parkedS = f.parkedMs / 1000, noise = f.noise,
            fuel = Span(f.before.fuelL, f.after.fuelL), range = Span(f.before.rangeKm, f.after.rangeKm),
            oil = Span(f.before.oil, f.after.oil), service = Span(f.before.serviceKm, f.after.serviceKm),
            litres = if (f.kind == Kind.Refuel) Span(f.before.fuelL, f.after.fuelL).delta else null,
        )
    }
}
