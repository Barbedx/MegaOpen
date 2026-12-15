package ua.megaopen.companion.canview

import org.json.JSONArray
import org.json.JSONObject

/**
 * «Моніторинг» (docs/design/can-architecture.md §2.5, step 10a): what the car's CAN is read for,
 * as the board lists it at `GET /api/sources`, and the body of `POST /api/sources` that sets one.
 * Pure: SourcesTest. An unknown id or state is kept raw (a newer board), never dropped.
 */
object Sources {
    const val PATH = "/api/sources"

    /** The ids the app has words for; any other is shown as the board says it. */
    const val BROADCAST = "broadcast"
    const val CLIMATE = "climate"
    /** The other blocks (the board's src/diag/Blocks.h): `blk_<key>`, all off by default. */
    val BLOCKS = listOf("abs", "dae", "cluster", "uch", "roof", "upc", "escl", "airbag", "fpa", "gearbox", "lpg")
    val KNOWN = listOf(BROADCAST, CLIMATE, "indicators", "engine_stop", "engine_watch", "ddt_watch") + BLOCKS.map { "blk_$it" }

    /** The climate's poll interval, seconds, when the board gives no range (the board refuses anything else). */
    const val INTERVAL_MIN = 2
    const val INTERVAL_MAX = 60
    /** The chips, cut to a row's range (`intervalMin`..`intervalMax`). */
    val CHOICES = listOf(1, 2, 5, 10, 20, 30, 60, 120, 300, 600, 1800, 3600)
    val INTERVALS = CHOICES.filter { it in INTERVAL_MIN..INTERVAL_MAX }

    data class Source(
        val id: String,
        /** "744" as the board says it, null for a passive source. */
        val ecu: String?,
        val on: Boolean,
        /** Seconds; null when the row has no interval (the board's `interval`). */
        val intervalS: Int?,
        /** Its range, the board's `intervalMin` / `intervalMax`. */
        val intervalMin: Int? = null,
        val intervalMax: Int? = null,
        /** A warning to show beside the switch, the board's key (`cluster_reboot`); null for none. */
        val warn: String? = null,
        /** The fault codes in the block's last 17 FF 00 (the other blocks), null before one. */
        val dtc: Int? = null,
        val state: String,
        val agoMs: Long?,
        /** Frames a second, the broadcast only. */
        val fps: Int?,
        val signals: List<String>,
        /** The board's refusal code while the app's poller is held on it (`obd_off`), null else. */
        val why: String? = null,
    ) {
        /** A switch: every source but the passive broadcast. */
        val switchable get() = id != BROADCAST
        /** "0x744", or null. */
        val ecuText get() = ecu?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("0x", true)) it else "0x" + it.uppercase() }
    }

    /** How a state looks: its colour class (the words are the page's). */
    enum class Tone { Ok, Busy, Idle, Bad }

    fun tone(state: String): Tone = when (state) {
        "live", "pass", "obd" -> Tone.Ok
        "waiting", "sweep", "idle" -> Tone.Busy
        "off", "quiet" -> Tone.Idle
        "backoff", "stopped", "fault", "refused" -> Tone.Bad
        else -> Tone.Idle
    }

    /** The `/api/sources` answer; a row without an id is skipped, missing optional fields are null. */
    fun parse(j: JSONObject): List<Source> {
        val a = j.optJSONArray("sources") ?: return emptyList()
        val out = ArrayList<Source>(a.length())
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
            out += Source(
                id = id,
                ecu = if (o.isNull("ecu")) null else o.optString("ecu").takeIf { it.isNotBlank() },
                on = o.optBoolean("on", false),
                intervalS = if (o.has("interval") && !o.isNull("interval")) o.optInt("interval") else null,
                intervalMin = if (o.has("intervalMin") && !o.isNull("intervalMin")) o.optInt("intervalMin") else null,
                intervalMax = if (o.has("intervalMax") && !o.isNull("intervalMax")) o.optInt("intervalMax") else null,
                warn = o.optString("warn", "").takeIf { it.isNotBlank() },
                dtc = if (o.has("dtc") && !o.isNull("dtc")) o.optInt("dtc") else null,
                state = o.optString("state", "").ifBlank { "off" },
                agoMs = if (o.has("agoMs") && !o.isNull("agoMs")) o.optLong("agoMs") else null,
                fps = if (o.has("fps") && !o.isNull("fps")) o.optInt("fps") else null,
                signals = strings(o.optJSONArray("signals")),
            )
        }
        return out
    }

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }

    /**
     * The POST body: `{"id","on"}`, and `intervalS` clamped to the row's range when given and the
     * row has one (`min`/`max`; the climate without a range: 2..60). The broadcast has no switch:
     * null (the board would answer 400 anyway).
     */
    fun body(id: String, on: Boolean, intervalS: Int? = null, min: Int? = null, max: Int? = null): JSONObject? {
        if (id == BROADCAST) return null
        val j = JSONObject().put("id", id).put("on", on)
        val lo = min ?: if (id == CLIMATE) INTERVAL_MIN else null
        val hi = max ?: if (id == CLIMATE) INTERVAL_MAX else null
        if (intervalS != null && lo != null && hi != null) j.put("intervalS", intervalS.coerceIn(lo, hi))
        return j
    }

    fun body(s: Source): JSONObject? = body(s.id, s.on, s.intervalS, s.intervalMin, s.intervalMax)

    /** The interval chips: [CHOICES] in the range and the board's own value when it is another one. */
    fun intervals(cur: Int?, min: Int = INTERVAL_MIN, max: Int = INTERVAL_MAX): List<Int> {
        val base = CHOICES.filter { it in min..max }
        return if (cur == null || cur in base || cur !in min..max) base else (base + cur).sorted()
    }
}
