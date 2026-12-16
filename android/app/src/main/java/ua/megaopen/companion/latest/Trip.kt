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
    data class Event(val t: Long, val kind: Kind, val text: String)

    enum class Kind { Start, End, DtcOn, DtcOff, Warning, WarningOff, Level, Refuel, VoltageDip, Alert }

    val id: String = "trip-" + fmt("yyyyMMdd-HHmmss").format(Date(startMs))
    /** The trip's folder under the board's: `trips/<yyyy-MM>/<id>`. */
    val dir: String = "trips/" + fmt("yyyy-MM").format(Date(startMs)) + "/" + id
    var endMs: Long = 0L
    val samples = ArrayList<Sample>()
    val track = ArrayList<GpsTrack.Fix>()
    val events = ArrayList<Event>()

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
    private var codes: Set<String>? = null
    private var dipMin = Double.NaN
    private var dipAt = 0L
    private val fuel = ArrayDeque<Double>()
    private var fuelLow = Double.NaN

    fun values(at: Long, v: Map<String, Double>): List<Trip.Event> {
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

    fun diag(at: Long, d: Snap.Diag): List<Trip.Event> {
        if (d.state.isEmpty()) return emptyList()
        val now = d.dtc.associateBy { it.code }
        val was = codes
        codes = now.keys
        // the first read: the codes already there are the table's, not news
        if (was == null) return emptyList()
        return (now.keys - was).map { Trip.Event(at, Trip.Kind.DtcOn, t.dtcOn(it, now.getValue(it).name)) } +
            (was - now.keys).map { Trip.Event(at, Trip.Kind.DtcOff, t.dtcOff(it)) }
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
