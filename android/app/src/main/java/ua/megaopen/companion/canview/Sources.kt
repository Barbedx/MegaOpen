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
    val KNOWN = listOf(BROADCAST, CLIMATE, "indicators", "engine_stop", "engine_watch", "ddt_watch")

    /** The climate's poll interval, seconds (the board refuses anything else). */
    const val INTERVAL_MIN = 2
    const val INTERVAL_MAX = 60
    val INTERVALS = listOf(2, 5, 10, 20, 30, 60)

    data class Source(
        val id: String,
        /** "744" as the board says it, null for a passive source. */
        val ecu: String?,
        val on: Boolean,
        /** Seconds, the climate only. */
        val intervalS: Int?,
        val state: String,
        val agoMs: Long?,
        /** Frames a second, the broadcast only. */
        val fps: Int?,
        val signals: List<String>,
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
     * The POST body: `{"id","on"}`, and `intervalS` (clamped to 2..60) for the climate only, when
     * given. The broadcast has no switch: null (the board would answer 400 anyway).
     */
    fun body(id: String, on: Boolean, intervalS: Int? = null): JSONObject? {
        if (id == BROADCAST) return null
        val j = JSONObject().put("id", id).put("on", on)
        if (id == CLIMATE && intervalS != null) j.put("intervalS", intervalS.coerceIn(INTERVAL_MIN, INTERVAL_MAX))
        return j
    }

    /** The interval chips: [INTERVALS] and the board's own value when it is another one. */
    fun intervals(cur: Int?): List<Int> =
        if (cur == null || cur in INTERVALS || cur !in INTERVAL_MIN..INTERVAL_MAX) INTERVALS else (INTERVALS + cur).sorted()
}
