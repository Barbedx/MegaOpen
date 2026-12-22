package ua.megaopen.companion.latest

import ua.megaopen.companion.gps.GpsTrack
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One drive, as LATEST.md and its page tell it: the key values every [SAMPLE_MS] ([samples],
 * for the charts and the map's points), the GPS rows ([track]) and what happened ([events]).
 * [boot]: the board's boot it ran on (its raw log, `boot-NNNNN/`); [huRun]: the app's own log
 * of the run (`../hu-XXXXXX/<day>/<run>/`). Kept in memory only: a killed app loses the drive
 * after the last page it sent.
 */
class Trip(val startMs: Long, val boot: Long, val huDevice: String, val huRun: String) {
    data class Sample(val t: Long, val v: Map<String, Double>)
    /** One journal line; [props]: its fields as data (the map's pin, `{"type":"misfire",...}`), none for most. */
    data class Event(val t: Long, val kind: Kind, val text: String, val props: Map<String, Any?> = emptyMap())

    enum class Kind { Start, End, DtcOn, DtcOff, Warning, WarningOff, Level, Refuel, VoltageDip, Alert, Misfire, Mil }

    val id: String = "trip-" + fmt("yyyyMMdd-HHmmss").format(Date(startMs))
    /** The trip's folder under the board's: `trips/<yyyy-MM>/<id>`. */
    val dir: String = "trips/" + fmt("yyyy-MM").format(Date(startMs)) + "/" + id
    var endMs: Long = 0L
    val samples = ArrayList<Sample>()
    val track = ArrayList<GpsTrack.Fix>()
    val events = ArrayList<Event>()
    /** This drive's misfire detections by cylinder (1..4 at 0..3, the app's `21 A6`, task #452). */
    val misfires = IntArray(4)
    /** The ECU's MIL blinking this drive (the board's 0x551 count): how many times, for how long; -1: never read. */
    var milBlinks = -1
    var milBlinkMs = 0L

    val ended get() = endMs != 0L
    fun lastMs() = if (ended) endMs else maxOf(samples.lastOrNull()?.t ?: startMs, track.lastOrNull()?.t ?: startMs)

    /** Kilometres by the GPS rows (accuracy worse than 50 m left out). */
    fun km(): Double {
        var d = 0.0
        var p: GpsTrack.Fix? = null
        for (f in track) {
            if ((f.acc ?: 0f) > 50f) continue
            p?.let { d += GpsTrack.Pace.metres(it.lat, it.lon, f.lat, f.lon) }
            p = f
        }
        return d / 1000
    }

    fun max(name: String): Double? = samples.mapNotNull { it.v[name] }.maxOrNull()

    /** The GPS row nearest to [t] (within 30 s), for an event's place. */
    fun fixAt(t: Long): GpsTrack.Fix? = track.minByOrNull { kotlin.math.abs(it.t - t) }?.takeIf { kotlin.math.abs(it.t - t) <= 30_000 }

    /** A short line for the list of past drives. */
    data class Summary(val id: String, val dir: String, val startMs: Long, val endMs: Long, val km: Double, val events: Int)

    fun summary() = Summary(id, dir, startMs, lastMs(), km(), events.count { it.kind != Kind.Start && it.kind != Kind.End })

    companion object {
        const val SAMPLE_MS = 2_000L
        /** At most this many samples (8 h at [SAMPLE_MS]); older ones are thinned by half. */
        const val SAMPLES_MAX = 14_400
        fun fmt(p: String) = SimpleDateFormat(p, Locale.ROOT).apply { timeZone = TimeZone.getDefault() }
    }
}

/**
 * When a drive starts and ends. Pure. Starts when the board is there and the engine turns or the
 * car moves; ends when the board has been gone for [GONE_MS] or the car stood with the engine off
 * for [STILL_MS].
 */
class TripWatch {
    enum class Step { None, Start, End }

    private var on = false
    private var quietSince = 0L
    private var goneSince = 0L
    val running get() = on

    fun step(t: Long, v: Map<String, Double>?): Step {
        if (v == null) {
            if (!on) return Step.None
            if (goneSince == 0L) goneSince = t
            return if (t - goneSince >= GONE_MS) end() else Step.None
        }
        goneSince = 0L
        val busy = (v["rpm"] ?: 0.0) >= RPM_ON || (v["speed"] ?: 0.0) >= SPEED_ON
        if (!on) {
            if (!busy) return Step.None
            on = true
            quietSince = 0L
            return Step.Start
        }
        if (busy) { quietSince = 0L; return Step.None }
        if (quietSince == 0L) quietSince = t
        return if (t - quietSince >= STILL_MS) end() else Step.None
    }

    private fun end(): Step { on = false; quietSince = 0L; goneSince = 0L; return Step.End }

    companion object {
        const val RPM_ON = 400.0
        const val SPEED_ON = 3.0
        const val STILL_MS = 5 * 60_000L
        const val GONE_MS = 2 * 60_000L
    }
}

/**
 * What in the values is worth a line in the journal. Pure: given each sample (and each diag
 * read), says what changed since the one before. [label] gives a signal's words.
 */
class EventWatch(private val label: (String) -> String, private val t: Texts) {
    private var prev: Map<String, Double> = emptyMap()
    private var dipMin = Double.NaN
    private var dipAt = 0L
    private val fuel = ArrayDeque<Double>()
    private var fuelLow = Double.NaN

    fun values(at: Long, sample: Map<String, Double>): List<Trip.Event> {
        // an oil level the cluster does not give (15) is a missing reading, not a level
        val v = if (ua.megaopen.companion.car.OilLevel.of(sample[OIL]) == null) sample - OIL else sample
        val out = ArrayList<Trip.Event>()
        for (w in WARN) {
            val now = (v[w] ?: continue) != 0.0
            val was = (prev[w] ?: 0.0) != 0.0
            if (now && !was) out += Trip.Event(at, Trip.Kind.Warning, label(w))
            if (!now && was && w in prev) out += Trip.Event(at, Trip.Kind.WarningOff, t.gone(label(w)))
        }
        v[OIL]?.let { o -> prev[OIL]?.let { p -> if (o != p) out += Trip.Event(at, Trip.Kind.Level, t.level(label(OIL), p, o)) } }
        // the tank sloshes +-5 L in the car's frames (mo-4580, 2026-12-15/16): its minute's median, standing
        v[FUEL]?.let { f ->
            fuel.addLast(f)
            if (fuel.size > FUEL_WINDOW) fuel.removeFirst()
            if (fuel.size == FUEL_WINDOW) {
                val med = fuel.sorted()[FUEL_WINDOW / 2]
                if (fuelLow.isNaN() || med < fuelLow) fuelLow = med
                else if (med - fuelLow >= REFUEL && (v["speed"] ?: 0.0) < TripWatch.SPEED_ON) {
                    out += Trip.Event(at, Trip.Kind.Refuel, t.refuel(label(FUEL), fuelLow, med))
                    fuelLow = med
                }
            }
        }
        v[VOLT]?.let { u ->
            if (u < DIP_V) {
                if (dipMin.isNaN()) dipAt = at
                if (dipMin.isNaN() || u < dipMin) dipMin = u
            } else if (!dipMin.isNaN() && u >= DIP_END_V) {
                out += Trip.Event(dipAt, Trip.Kind.VoltageDip, t.dip(dipMin, (at - dipAt) / 1000))
                dipMin = Double.NaN
            }
        }
        // a value the board stopped giving keeps its last state: no "gone" on a missing reading
        prev = prev + v
        return out
    }

    /**
     * A code of any block that came, went or changed its state (the poller's CodeTrack): the
     * journal's line, with the block ([block]: its name for a person) and the read before it.
     */
    fun code(e: ua.megaopen.companion.diag.poll.CodeTrack.Event, block: String): Trip.Event {
        val r = e.rec
        val (kind, text) = when (e.kind) {
            ua.megaopen.companion.diag.poll.CodeTrack.Kind.Appeared -> Trip.Kind.DtcOn to t.dtcOn(r.code, r.name)
            ua.megaopen.companion.diag.poll.CodeTrack.Kind.Present -> Trip.Kind.DtcOn to t.dtcPresent(r.code, r.name)
            ua.megaopen.companion.diag.poll.CodeTrack.Kind.Stored -> Trip.Kind.DtcOff to t.dtcStored(r.code, r.name)
            ua.megaopen.companion.diag.poll.CodeTrack.Kind.Gone -> Trip.Kind.DtcOff to t.dtcOff(r.code)
        }
        val before = if (e.beforeMs > 0) Trip.fmt("HH:mm:ss").format(java.util.Date(e.beforeMs)) else ""
        return Trip.Event(e.atMs, kind, t.ofBlock(block, text, r.statuses.joinToString(" ") { "%02X".format(it) }, before),
            linkedMapOf("type" to "dtc", "block" to e.block, "code" to r.code, "kind" to e.kind.word))
    }

    companion object {
        /** Lamps and faults: a line when one lights up and when it goes out. */
        val WARN = listOf("mil", "drive_handbrake", "drive_no_lights", "fuel_low", "ind_fault_l", "ind_fault_r", "roof_fault")
        const val OIL = "oil_level"
        const val FUEL = "fuel_level"
        const val VOLT = "batt_v"
        /** A dip: under this... */
        const val DIP_V = 11.5
        /** ...until back at this. */
        const val DIP_END_V = 12.0
        /** A refuel: the level's median up by this much (litres) from its lowest, the car standing. */
        const val REFUEL = 8.0
        /** Samples the tank's level is taken over (a minute at Trip.SAMPLE_MS). */
        const val FUEL_WINDOW = 30
        /** What the drive's journal and the charts need besides the feed's own. */
        val NAMES = WARN + listOf(OIL, FUEL, VOLT)
    }
}

/**
 * The engine's misfires and its MIL in the drive (task #452). Pure. [misfire]: one detection
 * of the app's `21 A6` watch (MisfireWatch); [diag]: one `/api/diag` read, whose `mil`,
 * `milBlinks`, `milBlinkMs` are the board's state of the ECU's lamp (0x551) at its last change
 * and its blinking this boot: a change of the lamp is a journal line, the drive's count is the
 * board's less what it had when the drive began (from 0 again after a board restart).
 */
class EngineJournal(private val t: Texts) {
    private var last: String? = null
    private var baseBlinks = -1
    private var baseMs = 0L
    private var seenBlinks = 0
    private var blinkSince = 0L

    /** A new drive: its counts start from the board's next read. */
    fun start() { baseBlinks = -1; last = null; blinkSince = 0L }

    fun misfire(trip: Trip, e: ua.megaopen.companion.diag.poll.MisfireWatch.Event, boot: Long): Trip.Event {
        val i = (e.cyl - 1).coerceIn(0, 3)
        trip.misfires[i]++
        val props = linkedMapOf<String, Any?>(
            "type" to "misfire", "at" to e.atMs, "cyl" to e.cyl, "n_trip" to trip.misfires[i], "per_min" to e.perMin,
            "rpm" to e.ctx.rpm, "map_mb" to e.ctx.mapMb, "coolant_c" to e.ctx.coolantC, "boot" to boot,
        )
        return Trip.Event(e.atMs, Trip.Kind.Misfire, t.misfire(e.cyl, trip.misfires[i], e.perMin, e.ctx.rpm, e.ctx.coolantC), props)
    }

    fun diag(trip: Trip, at: Long, d: Snap.Diag, boot: Long): List<Trip.Event> {
        val mil = d.mil
        if (mil.isEmpty() || mil == "?") return emptyList()
        if (baseBlinks < 0 || d.milBlinks < seenBlinks) {
            // the drive's first read, or the board restarted (its counts from 0): one blinking now counts
            baseBlinks = d.milBlinks - if (mil == BLINKING) 1 else 0
            baseMs = if (d.milBlinks < seenBlinks) 0L else d.milBlinkMs
        }
        seenBlinks = d.milBlinks
        if (mil == BLINKING && blinkSince == 0L) blinkSince = at
        val going = if (mil == BLINKING && last == BLINKING) at - blinkSince else 0L
        trip.milBlinks = (d.milBlinks - baseBlinks).coerceAtLeast(0)
        trip.milBlinkMs = (d.milBlinkMs - baseMs).coerceAtLeast(0) + going
        val was = last
        last = mil
        if (mil != BLINKING) blinkSince = 0L
        // every start's 2 s lamp test is not news
        if (was == null || was == mil || was == LAMP_TEST || mil == LAMP_TEST) return emptyList()
        val props = linkedMapOf<String, Any?>("type" to "mil", "from" to was, "to" to mil, "blinks" to trip.milBlinks,
            "blink_s" to trip.milBlinkMs / 1000, "boot" to boot)
        val kind = Trip.Kind.Mil
        return listOf(Trip.Event(at, kind, t.mil(was, mil, trip.milBlinks, trip.milBlinkMs / 1000), props))
    }

    companion object {
        const val BLINKING = "blinking"
        const val LAMP_TEST = "lamp test"
        /** A MIL line worth bold and a red pin: the lamp lit or blinking. */
        fun loud(e: Trip.Event) = e.kind == Trip.Kind.Mil && e.props["to"] in setOf("blinking", "on")
    }
}
