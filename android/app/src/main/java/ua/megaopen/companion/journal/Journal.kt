package ua.megaopen.companion.journal

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The car journal (the owner, 2026-12-14: "when did I top the oil up and refuel"): refuels,
 * oil top-ups and services, each an [Entry]. The app finds them by itself ([Detector]: the
 * tank, the cluster's oil level, the km to the service before the stop and after the start) or
 * the owner adds one by hand; a found one waits as [Status.Pending] until he confirms it.
 * A confirmed entry goes to GitHub through the board ([JournalUpload]) as one new file per
 * revision: an edit is the next revision, nothing is ever rewritten. Pure: JournalTest.
 */
enum class Kind(val id: String) {
    Refuel("refuel"),
    Oil("oil"),
    Service("service");

    companion object {
        fun of(id: String?): Kind? = entries.firstOrNull { it.id == id }
    }
}

enum class Status(val id: String) {
    /** Found by the app, waiting for the owner: shown as a card, never sent. */
    Pending("pending"),
    Confirmed("confirmed"),
    /** Deleted after it was sent: the next revision says so, then it leaves the list. */
    Deleted("deleted");

    companion object {
        fun of(id: String?): Status = entries.firstOrNull { it.id == id } ?: Pending
    }
}

/** A value before the stop and after the start, either may be unknown. */
data class Span(val before: Double?, val after: Double?) {
    val delta: Double? get() = if (before != null && after != null) after - before else null
    fun json(): JSONArray = JSONArray().put(before ?: JSONObject.NULL).put(after ?: JSONObject.NULL)

    companion object {
        val NONE = Span(null, null)
        fun of(a: JSONArray?): Span =
            if (a == null) NONE else Span(a.optNum(0), a.optNum(1))
    }
}

/**
 * One entry. [id]: the local time of the event and the kind (`20261214-204215_refuel`), never
 * changes. [atMs]: when (the start after the stop, or the tap). [odoKm]: the cluster's odometer.
 * [parkedS]: how long the engine stood (found entries). [noise]: the jump came after less than
 * [Detector.NOISE_PARK_MS] standing, so it may be the gauge's own (the card says so).
 * [litres] / [pricePerL]: a refuel; [oilMl]: a top-up; [note]: free text.
 * [rev]: this content's revision (1 at the first confirm, +1 per change), [sentRev]: the last
 * revision the board took (0: none).
 */
data class Entry(
    val id: String,
    val kind: Kind,
    val atMs: Long,
    val status: Status = Status.Pending,
    val auto: Boolean = false,
    val odoKm: Long? = null,
    val parkedS: Long? = null,
    val noise: Boolean = false,
    val fuel: Span = Span.NONE,
    val range: Span = Span.NONE,
    val oil: Span = Span.NONE,
    val service: Span = Span.NONE,
    val litres: Double? = null,
    val pricePerL: Double? = null,
    val oilMl: Int? = null,
    val note: String = "",
    val rev: Int = 0,
    val sentRev: Int = 0,
) {
    /** The refuel's cost, when both are known. */
    val total: Double? get() = if (litres != null && pricePerL != null) litres * pricePerL else null

    /** A revision the board has not taken yet. */
    val unsent: Boolean get() = status != Status.Pending && rev > sentRev
}

object Journal {
    /** The journal's format on GitHub (one JSON object per file) and in the app's file. */
    const val VERSION = 1

    /** `yyyyMMdd-HHmmss_<kind>` in [tz]. */
    fun id(kind: Kind, atMs: Long, tz: TimeZone = TimeZone.getDefault()): String =
        fmt("yyyyMMdd-HHmmss", tz).format(Date(atMs)) + "_" + kind.id

    /**
     * The board's path for [e]'s revision (src/net/Cloud.h `upPathCheck`: journal/<folder>/<name>.json,
     * [A-Za-z0-9_.-]): `journal/2026-12/20261214-204215_refuel_r1.json`. The month is the id's.
     */
    fun path(e: Entry): String = "journal/${e.id.substring(0, 4)}-${e.id.substring(4, 6)}/${e.id}_r${e.rev}.json"

    /** The file GitHub gets for [e]'s current revision: one line of JSON. */
    fun upload(e: Entry, tz: TimeZone = TimeZone.getDefault()): String {
        val o = JSONObject()
            .put("v", VERSION)
            .put("id", e.id)
            .put("kind", e.kind.id)
            .put("rev", e.rev)
            .put("at", fmt("yyyy-MM-dd'T'HH:mm:ssXXX", tz).format(Date(e.atMs)))
            .put("auto", e.auto)
        if (e.status == Status.Deleted) o.put("deleted", true)
        e.odoKm?.let { o.put("odo_km", it) }
        e.parkedS?.let { o.put("parked_s", it) }
        if (e.noise) o.put("noise", true)
        when (e.kind) {
            Kind.Refuel -> {
                o.put("fuel_l", e.fuel.json()).put("range_km", e.range.json())
                e.litres?.let { o.put("litres", round2(it)) }
                e.pricePerL?.let { o.put("price_per_l", round2(it)) }
                e.total?.let { o.put("total", round2(it)) }
            }
            Kind.Oil -> {
                o.put("oil_level", e.oil.json())
                e.oilMl?.let { o.put("oil_ml", it) }
            }
            Kind.Service -> o.put("service_km", e.service.json())
        }
        if (e.note.isNotBlank()) o.put("note", e.note.trim())
        return o.toString()
    }

    /** The app's own file: every entry, all fields. */
    fun encode(list: List<Entry>): String {
        val a = JSONArray()
        for (e in list) a.put(JSONObject()
            .put("id", e.id).put("kind", e.kind.id).put("at", e.atMs).put("status", e.status.id)
            .put("auto", e.auto).putOpt("odo", e.odoKm).putOpt("parked", e.parkedS).put("noise", e.noise)
            .put("fuel", e.fuel.json()).put("range", e.range.json()).put("oil", e.oil.json())
            .put("service", e.service.json())
            .putOpt("litres", e.litres).putOpt("price", e.pricePerL).putOpt("oilMl", e.oilMl)
            .put("note", e.note).put("rev", e.rev).put("sent", e.sentRev))
        return JSONObject().put("v", VERSION).put("entries", a).toString()
    }

    /** [encode]'s inverse; a broken file or row is skipped, never thrown. */
    fun decode(s: String?): List<Entry> {
        if (s.isNullOrBlank()) return emptyList()
        val a = try { JSONObject(s).optJSONArray("entries") } catch (_: Exception) { null } ?: return emptyList()
        val out = ArrayList<Entry>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val kind = Kind.of(o.optString("kind")) ?: continue
            val id = o.optString("id").takeIf { it.length >= 15 } ?: continue
            out += Entry(
                id = id, kind = kind, atMs = o.optLong("at"), status = Status.of(o.optString("status")),
                auto = o.optBoolean("auto"), odoKm = o.optLongOrNull("odo"), parkedS = o.optLongOrNull("parked"),
                noise = o.optBoolean("noise"),
                fuel = Span.of(o.optJSONArray("fuel")), range = Span.of(o.optJSONArray("range")),
                oil = Span.of(o.optJSONArray("oil")), service = Span.of(o.optJSONArray("service")),
                litres = o.optNum("litres"), pricePerL = o.optNum("price"), oilMl = o.optLongOrNull("oilMl")?.toInt(),
                note = o.optString("note"), rev = o.optInt("rev"), sentRev = o.optInt("sent"),
            )
        }
        return out
    }

    /** Newest first. */
    fun sorted(list: List<Entry>): List<Entry> = list.sortedByDescending { it.atMs }

    /** A number the owner typed: "1,5" and "1.5" alike; blank or not a positive number: null. */
    fun number(s: String): Double? = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }

    private fun round2(x: Double) = Math.round(x * 100) / 100.0
    private fun fmt(p: String, tz: TimeZone) = SimpleDateFormat(p, Locale.US).apply { timeZone = tz }
}

private fun JSONArray.optNum(i: Int): Double? = if (isNull(i)) null else optDouble(i).takeIf { !it.isNaN() }
private fun JSONObject.optNum(k: String): Double? = if (!has(k) || isNull(k)) null else optDouble(k).takeIf { !it.isNaN() }
private fun JSONObject.optLongOrNull(k: String): Long? = if (!has(k) || isNull(k)) null else optLong(k)
