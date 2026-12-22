package ua.megaopen.companion.latest

import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.cloud.HuLog
import ua.megaopen.companion.gps.GpsTrack
import java.util.Date
import java.util.Locale

/**
 * The files of the board's folder in the logs repository (docs/design/latest-page.md), as text.
 * Pure: everything comes in, nothing is read here.
 *
 *  - `LATEST.md`: the last drive (its charts and map), the fault codes, the journal, every value;
 *  - `<trip>/README.md`: the same for one drive, kept as it was when it ended;
 *  - `<trip>/track.geojson`, `<trip>/events.geojson`: the drive on GitHub's map ([Geo]);
 *  - `<trip>/charts.svg`: the drive's values, one chart under another.
 */
class Render(private val t: Texts, private val words: Map<String, String>) {
    /**
     * The page's inputs. [trips]: the earlier drives, newest first. [at]: when the board was read.
     * [codes]: the engine's current codes (the app's poller), null not read yet; [diag]'s codes are
     * the board's last stop-frame, a snapshot from [stopAt] (#467: shown as current, they outlived a
     * clear).
     */
    data class Page(
        val board: String, val at: Long, val sigs: List<Snap.Sig>, val diag: Snap.Diag?,
        val trip: Trip?, val trips: List<Trip.Summary>,
        val codes: Snap.Codes? = null, val stopAt: Long? = null,
        /** What the drive's polling recorded (diag/poll/Coverage), and a source's name for a person. */
        val coverage: ua.megaopen.companion.diag.poll.Coverage.Report? = null, val source: (String) -> String = { it },
        /** The other blocks' codes by their source's id (Poller.otherCodes). */
        val otherCodes: Map<String, Snap.Codes> = emptyMap(),
    )

    fun label(name: String) = words["k.sig.$name"] ?: name

    // ---- LATEST.md and a drive's page ------------------------------------------------------

    private fun codeRows(list: List<Snap.Dtc>) = buildString {
        append("| ${t.code} | ${t.what} | ${t.state} |\n| --- | --- | --- |\n")
        for (x in list) append("| **${x.code}** | ${cell(x.name.ifBlank { t.noName } + if (x.note.isEmpty()) "" else ". " + x.note)} | ${t.codeState(x.status, x.uds)} |\n")
        append("\n")
    }

    /** `LATEST.md` at the board's folder. */
    fun latest(p: Page): String = page(p, here = "", root = "", full = true) + "\n" + state(p.at, p.sigs) + "\n"

    /** A drive's own page, `<trip.dir>/README.md`: its board folder is three up. */
    fun tripPage(p: Page): String = page(p, here = "", root = "../../../", full = false)

    private fun page(p: Page, here: String, root: String, full: Boolean): String = buildString {
        val trip = p.trip
        val tripHere = if (trip == null) "" else if (full) trip.dir + "/" else here
        append("# ").append(if (full) t.title else "${t.trip} ${trip?.let { stamp(it.startMs) } ?: ""}").append(" · ").append(p.board).append("\n\n")
        append("${t.updated}: ").append(stamp(p.at))
        if (trip != null) append(" · ").append(if (trip.ended) t.finished else t.running)
        append("\n\n")

        if (trip == null) append("_${t.noTrip}_\n\n") else {
            append("## ").append(if (full) t.lastTrip else t.trip).append("\n\n")
            append(links(trip, tripHere, root, full)).append("\n\n")
            append(summary(trip)).append("\n")
            append("**${t.misfires}:** ").append(trip.misfires.joinToString("/"))
            append(" · **${t.milBlinked}:** ").append(if (trip.milBlinks < 0) t.notRead else t.blinks(trip.milBlinks, trip.milBlinkMs / 1000))
            append("\n<sub>${t.misfires}: ${t.misfireHint}</sub>\n\n")
            if (charted(trip).isNotEmpty()) append("### ${t.charts}\n\n![${t.charts}](${tripHere}$CHARTS_FILE)\n\n")
        }

        p.coverage?.let { r ->
            val hms = { ms: Long -> ua.megaopen.companion.diag.poll.Coverage.hms(ms) }
            append("## ${t.covTitle}\n\n${t.covDrive(hms(r.fromMs), hms(r.toMs), r.startSeen)}\n\n${t.covHead}\n| --- | --- | --- | --- | --- | --- |\n")
            for (x in r.rows) {
                val name = cell(p.source(x.id))
                when {
                    !x.on && x.asked == 0L -> append("| $name | ${t.covOff} | | | | |\n")
                    x.ok == 0L -> append("| $name | ${t.covNone} / ${x.asked} | | | | ${cell(t.covWhy(x.why))} |\n")
                    else -> append("| $name | ${x.ok} / ${x.asked} | ${num(x.perS, 2)} | ${t.covGap(x.gapMs)} | ${hms(x.gapAt)} | ${cell(t.covWhy(x.gapWhy))} |\n")
                }
            }
            append("\n")
        }

        append("## ${t.codes}\n\n")
        val c = p.codes
        when {
            c == null -> append("_${t.noAppCodes}_\n\n")
            c.list.isEmpty() -> append("${t.noCodesAt(clock(c.at))}\n\n")
            else -> append("${t.codesAt(clock(c.at))}\n\n").append(codeRows(c.list))
        }
        for ((id, o) in p.otherCodes) if (o.list.isNotEmpty()) append("${t.blockCodes(cell(p.source(id)), clock(o.at))}\n\n").append(codeRows(o.list))
        // the board's stop-frame: a snapshot of its moment, never the current codes
        val d = p.diag
        if (d != null && d.dtc.isNotEmpty()) {
            append("### ${t.stopFrame(p.stopAt?.let { stamp(it) })}\n\n")
            append("| ${t.code} | ${t.what} | ${t.status} |\n| --- | --- | --- |\n")
            for (x in d.dtc) append("| **${x.code}** | ${cell(x.name.ifBlank { t.noName })} | 0x%02X |\n".format(x.status))
            append("\n")
        }

        append("## ${t.journal}\n\n")
        if (trip != null) {
            append("### ${t.trip} ${stamp(trip.startMs)}\n\n")
            if (trip.events.isEmpty()) append("_${t.noEvents}_\n")
            // each event: its pin on the events' map and the drive's raw log (the board's boot, its time in the lines)
            for (e in trip.events.reversed()) {
                append("- `").append(clock(e.t)).append("` ").append(if (loud(e)) "**${cell(e.text)}**" else cell(e.text))
                if (trip.fixAt(e.t) != null) append(" · [${t.onMap}](${tripHere}${Geo.EVENTS})")
                if (trip.boot > 0) append(" · [${t.log}](${root}boot-%05d/)".format(trip.boot))
                append("\n")
            }
            append("\n")
        }
        if (full && p.trips.isNotEmpty()) {
            append("### ${t.pastTrips}\n\n")
            for (s in p.trips.take(PAST_MAX)) {
                val mins = (s.endMs - s.startMs) / 60_000
                append("- [${stamp(s.startMs)}](${s.dir}/README.md) · $mins ${t.min} · ${num(s.km, 1)} ${t.km}")
                if (s.events > 0) append(" · ${s.events} ⚑")
                append("\n")
            }
            append("\n")
        }

        val shown = p.sigs.filter { it.car && it.value != null }
        if (shown.isNotEmpty()) {
            append("## ${t.values}\n\n_${t.valuesNote}_\n\n")
            for ((g, rows) in shown.groupBy { Groups.of(it) }.toSortedMap()) {
                append("### ${t.group(g)}\n\n| ${t.sig} | ${t.value} | ${t.whenTaken} | ${t.from} |\n| --- | --- | --- | --- |\n")
                for (s in rows.sortedBy { label(it.name).lowercase() }) {
                    append("| ${cell(label(s.name))} <sub>`${s.name}`</sub> | **${value(s)}** | ${taken(s, p.at)} | ${t.source(s.src, s.origin)} |\n")
                }
                append("\n")
            }
        }
    }

    /**
     * The machine's block at the end of LATEST.md (#471, Home Assistant reads it instead of the
     * table): `<!-- mo-state {"t":"2026-12-21T15:12:25+01:00","locked":3,"doors":[0,0,0,0],"boot":0,"key":0,"batt_v":12.5} -->`.
     * [t] when the page was made (local time with its offset); `locked` the board's `locked`
     * (0x60D, 0 open, 3 doors and boot locked; 1/2 in between); `doors` driver's, passenger's,
     * rear left, rear right (1 open); `boot` 1 open; `key` 0 off, 1 accessories, 2 ignition;
     * `batt_v` volts. A value the board does not have is null. One line, always the file's last.
     */
    fun state(at: Long, sigs: List<Snap.Sig>): String {
        val v = sigs.associate { it.name to it.value }
        fun n(x: Double?): String = when {
            x == null || x.isNaN() -> "null"
            x == Math.floor(x) && !x.isInfinite() -> x.toLong().toString()
            else -> x.toString()
        }
        val on = v[Sig.KEY_ON]; val acc = v[Sig.KEY_ACC]
        val key = when { on == 1.0 -> "2"; acc == 1.0 -> "1"; on == 0.0 && acc == 0.0 -> "0"; else -> "null" }
        val t = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT).format(Date(at))
        val doors = listOf(Sig.DOOR_FL, Sig.DOOR_FR, Sig.DOOR_RL, Sig.DOOR_RR).joinToString(",") { n(v[it]) }
        val volts = v[Sig.BATT_V]?.let { Math.round(it * 100) / 100.0 }
        // keys in this order, always (a reader may match the text, not parse it)
        return "<!-- mo-state {\"t\":\"$t\",\"locked\":${n(v[Sig.LOCKED])},\"doors\":[$doors],\"boot\":${n(v[Sig.BOOT])}," +
            "\"key\":$key,\"batt_v\":${n(volts)}} -->"
    }

    private fun links(trip: Trip, here: String, root: String, full: Boolean): String {
        val l = ArrayList<String>()
        if (trip.track.isNotEmpty()) l += "[${t.map}](${here}${Geo.TRACK}) ([${t.eventsMap}](${here}${Geo.EVENTS}))"
        if (full) l += "[${t.tripPage}](${here}README.md)"
        if (trip.boot > 0) l += "[${t.boardLog}](${root}boot-%05d/)".format(trip.boot)
        if (trip.huRun.isNotEmpty() && trip.huDevice.isNotEmpty())
            l += "[${t.appLog}](${root}../${trip.huDevice}/${appLogDir(trip.huRun)}/)"
        return l.joinToString(" · ")
    }

    private fun summary(trip: Trip): String = buildString {
        val mins = (trip.lastMs() - trip.startMs) / 60_000
        append("| ${t.start} | ${t.end} | ${t.duration} | ${t.distance} | ${t.maxSpeed} | ${t.maxRpm} |\n")
        append("| --- | --- | --- | --- | --- | --- |\n")
        append("| ${stamp(trip.startMs)} | ${if (trip.ended) clock(trip.endMs) else "…"} | $mins ${t.min} | ")
        append(if (trip.track.isEmpty()) "—" else "${num(trip.km(), 1)} ${t.km}").append(" | ")
        append(trip.max("speed")?.let { "${num(it, 0)} km/h" } ?: "—").append(" | ")
        append(trip.max("rpm")?.let { num(it, 0) } ?: "—").append(" |\n")
    }

    fun value(s: Snap.Sig): String {
        val v = s.value ?: return "—"
        if (s.name == Sig.OIL_LEVEL && ua.megaopen.companion.car.OilLevel.of(v) == null) return "—"   // 15: not available
        if (s.bool) return if (v != 0.0) "✔" else "✘"
        val u = unit(s.unit)
        return num(v, s.decimals) + if (u.isEmpty()) "" else " $u"
    }

    private fun taken(s: Snap.Sig, at: Long): String {
        val age = s.ageMs ?: return "—"
        val ms = at - age
        return "${clock(ms)} (${ago(age)})"
    }

    private fun ago(ms: Long): String = when {
        ms < 60_000 -> "${ms / 1000} ${t.sec} ${t.ago}"
        else -> "${ms / 60_000} ${t.min} ${t.ago}"
    }

    // ---- the charts ---------------------------------------------------------------------

    data class Chart(val name: String, val unit: String)

    /** The charts this drive has data for (two samples at least). */
    fun charted(trip: Trip): List<Chart> = CHARTS.filter { c -> trip.samples.count { c.name in it.v } >= 2 }

    /**
     * The drive's values one under another in one SVG (one file, one commit): each a polyline over
     * the drive's clock with its range, a red dashed line at each loud event. Null: nothing to draw.
     */
    fun svg(trip: Trip): String? {
        val charts = charted(trip)
        if (charts.isEmpty()) return null
        val w = 640.0; val ph = 120.0
        val l = 52.0; val r = 8.0; val top = 20.0; val bot = 16.0
        val t0 = trip.startMs.toDouble(); val t1 = maxOf(trip.lastMs().toDouble(), t0 + 1)
        fun x(tm: Long) = l + (tm - t0) / (t1 - t0) * (w - l - r)
        val total = ph * charts.size + 18
        return buildString {
            append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"640\" height=\"${total.toInt()}\" viewBox=\"0 0 640 ${total.toInt()}\" font-family=\"sans-serif\" font-size=\"11\">\n")
            append("<rect width=\"640\" height=\"${total.toInt()}\" fill=\"#ffffff\"/>\n")
            for ((i, c) in charts.withIndex()) {
                val oy = i * ph
                val pts = trip.samples.mapNotNull { s -> s.v[c.name]?.let { s.t to it } }
                val lo0 = pts.minOf { it.second }; val hi0 = pts.maxOf { it.second }
                val lo = if (hi0 - lo0 < 1e-9) lo0 - 1 else lo0
                val hi = if (hi0 - lo0 < 1e-9) hi0 + 1 else hi0
                fun y(v: Double) = oy + top + (hi - v) / (hi - lo) * (ph - top - bot)
                val name = esc(label(c.name)) + if (c.unit.isEmpty()) "" else ", ${esc(c.unit)}"
                append("<text x=\"$l\" y=\"${n1(oy + 14)}\" font-size=\"12\" font-weight=\"bold\" fill=\"#24292f\">$name</text>\n")
                append("<line x1=\"$l\" y1=\"${n1(y(hi))}\" x2=\"${w - r}\" y2=\"${n1(y(hi))}\" stroke=\"#d0d7de\"/>\n")
                append("<line x1=\"$l\" y1=\"${n1(y(lo))}\" x2=\"${w - r}\" y2=\"${n1(y(lo))}\" stroke=\"#d0d7de\"/>\n")
                append("<text x=\"${l - 4}\" y=\"${n1(y(hi) + 4)}\" text-anchor=\"end\" fill=\"#57606a\">${num(hi0, 1)}</text>\n")
                append("<text x=\"${l - 4}\" y=\"${n1(y(lo) + 4)}\" text-anchor=\"end\" fill=\"#57606a\">${num(lo0, 1)}</text>\n")
                for (e in trip.events) if (loud(e))
                    append("<line x1=\"${n1(x(e.t))}\" y1=\"${n1(oy + top)}\" x2=\"${n1(x(e.t))}\" y2=\"${n1(oy + ph - bot)}\" stroke=\"#cf222e\" stroke-dasharray=\"3,3\"/>\n")
                append("<polyline fill=\"none\" stroke=\"#0969da\" stroke-width=\"1.5\" points=\"")
                append(pts.joinToString(" ") { (tm, v) -> "${n1(x(tm))},${n1(y(v))}" })
                append("\"/>\n")
            }
            append("<text x=\"$l\" y=\"${n1(total - 4)}\" fill=\"#57606a\">${clock(trip.startMs)}</text>\n")
            append("<text x=\"${w - r}\" y=\"${n1(total - 4)}\" text-anchor=\"end\" fill=\"#57606a\">${clock(trip.lastMs())}</text>\n")
            append("</svg>\n")
        }
    }

    // ---- the map ------------------------------------------------------------------------

    /** The drive as GeoJSON for GitHub's map. */
    fun geojson(trip: Trip, values: Boolean = true): String = Geo.render(trip, values)

    companion object {
        const val CHARTS_FILE = "charts.svg"
        /** The charts, in the page's order; boost in bar as the board gives it. */
        val CHARTS = listOf(
            Chart("speed", "km/h"), Chart("rpm", "rpm"), Chart("throttle", "%"), Chart("boost", "bar"),
            Chart("batt_v", "V"), Chart("eng_temp", "°C"),
        )
        /** Events worth bold, a red mark on the charts and a red pin on the map. */
        val LOUD = setOf(Trip.Kind.DtcOn, Trip.Kind.Warning, Trip.Kind.VoltageDip, Trip.Kind.Alert, Trip.Kind.Misfire)
        fun loud(e: Trip.Event) = e.kind in LOUD || EngineJournal.loud(e)
        const val PAST_MAX = 20

        fun stamp(ms: Long): String = Trip.fmt("yyyy-MM-dd HH:mm").format(Date(ms))
        fun clock(ms: Long): String = Trip.fmt("HH:mm:ss").format(Date(ms))
        fun num(v: Double, d: Int): String = String.format(Locale.ROOT, "%.${d}f", v)
        private fun n1(v: Double) = String.format(Locale.ROOT, "%.1f", v)

        /** The board's units as a reader writes them; a range ("0-15") or "raw" says nothing: none. */
        fun unit(u: String): String = when {
            u == "C" -> "°C"
            u == "raw" || u.matches(Regex("""-?\d+(-|\.\.)\d+""")) -> ""
            else -> u
        }

        /** Text safe in a table cell. */
        fun cell(s: String) = s.replace("|", "\\|").replace("\n", " ")
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        /** The app's log of a run under its head unit's folder: `<day>/<run>`. */
        fun appLogDir(run: String) = HuLog.remote(run, HuLog.runTime(run), 0).substringBeforeLast('/')
    }
}

/**
 * The drive as GeoJSON for GitHub's map, one feature a line. `track.geojson`: the route, a point
 * every [POINT_MS] with the key values, and the events; `events.geojson`: the route and the
 * events alone (GitHub's map has no link to one point, and clusters a busy one: this map shows
 * each event as its own pin, its time and text in the pin's popup). Pure.
 */
object Geo {
    const val POINT_MS = 10_000L
    const val TRACK = "track.geojson"
    const val EVENTS = "events.geojson"
    private val KEYS = listOf("speed", "rpm", "throttle", "boost", "batt_v", "eng_temp")

    private fun points(trip: Trip): List<Pair<Trip.Sample, GpsTrack.Fix>> {
        val out = ArrayList<Pair<Trip.Sample, GpsTrack.Fix>>()
        var last = Long.MIN_VALUE / 2
        for (s in trip.samples) {
            if (s.t - last < POINT_MS) continue
            val f = trip.fixAt(s.t) ?: continue
            out += s to f
            last = s.t
        }
        return out
    }

    /** [values]: the points with the key values too ([TRACK]); without, [EVENTS]. */
    fun render(trip: Trip, values: Boolean): String = buildString {
        append("{\"type\":\"FeatureCollection\",\"features\":[\n")
        val feats = ArrayList<String>()
        if (trip.track.isNotEmpty()) {
            val route = trip.track.joinToString(",") { "[${c(it.lon)},${c(it.lat)}]" }
            feats += "{\"type\":\"Feature\",\"properties\":{\"name\":\"${q(trip.id)}\",\"stroke\":\"#0969da\",\"stroke-width\":4}," +
                "\"geometry\":{\"type\":\"LineString\",\"coordinates\":[$route]}}"
            if (values) for ((s, f) in points(trip)) {
                val props = StringBuilder("\"time\":\"${Render.clock(s.t)}\",\"marker-size\":\"small\",\"marker-color\":\"#8c959f\"")
                f.spd?.let { props.append(",\"gps_kmh\":${Render.num(it * 3.6, 0)}") }
                for (k in KEYS) s.v[k]?.let { props.append(",\"${q(k)}\":${Render.num(it, 2)}") }
                feats += "{\"type\":\"Feature\",\"properties\":{$props},\"geometry\":{\"type\":\"Point\",\"coordinates\":[${c(f.lon)},${c(f.lat)}]}}"
            }
            for (e in trip.events) {
                val f = trip.fixAt(e.t) ?: continue
                val color = if (Render.loud(e)) "#cf222e" else "#1a7f37"
                val data = e.props.entries.joinToString("") { (k, v) -> ",\"${q(k)}\":${json(v)}" }
                feats += "{\"type\":\"Feature\",\"properties\":{\"time\":\"${Render.clock(e.t)}\",\"event\":\"${q(e.text)}\"," +
                    "\"marker-color\":\"$color\",\"marker-size\":\"medium\"$data},\"geometry\":{\"type\":\"Point\",\"coordinates\":[${c(f.lon)},${c(f.lat)}]}}"
            }
        }
        append(feats.joinToString(",\n"))
        append("\n]}\n")
    }

    private fun c(d: Double) = String.format(Locale.ROOT, "%.6f", d)
    /** A property's value as JSON: a number as it is, text quoted, nothing null. */
    private fun json(v: Any?): String = when (v) {
        null -> "null"
        is Number, is Boolean -> v.toString()
        else -> "\"" + q(v.toString()) + "\""
    }
    private fun q(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")
}
