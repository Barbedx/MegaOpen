package ua.megaopen.companion.latest

import org.json.JSONArray
import org.json.JSONObject

/**
 * What the board knows of the car at one moment, as LATEST.md lists it: every signal of
 * `/api/map?live=1&meta=1` (src/net/WebUiMap.cpp putLive / putMeta, zipped by index) and the
 * engine's codes of `/api/diag`. Pure: parsed in tests from the board's own reply shape.
 */
object Snap {
    /**
     * One signal: [value] null when it has none, [ageMs] null when CAN never set it (or a pin);
     * [src] the board's letter (c CAN, r diagnostic read, f formula, d derived, k constant,
     * p pinned, h the board, a the app, o off); [car] the car's side of «Сигнали»; [origin] where
     * the value came from ("A 0x354", "A diag 0x744", "formula", "" none).
     */
    data class Sig(
        val name: String, val unit: String, val decimals: Int, val bool: Boolean, val group: Int,
        val value: Double?, val ageMs: Long?, val src: Char, val car: Boolean, val origin: String,
    )

    /** [uds]: the status byte is a UDS one (CarReads.dtcPresent). [note]: what the app knows of the code as it stands (FaultWords.note). */
    data class Dtc(val code: String, val name: String, val status: Int, val uds: Boolean = false, val note: String = "")

    /** The engine's codes as the app's poller read them last ([at], wall clock): the current ones. */
    data class Codes(val at: Long, val list: List<Dtc>)

    /**
     * `/api/diag`: the engine's stop-frame codes and its state ("" when the board did not answer);
     * the ECU's MIL ([mil] "off", "on", "blinking", "lamp test", "?"; "" an older board) at its
     * last change, and its blinking this boot as of then.
     */
    data class Diag(val state: String = "", val dtc: List<Dtc> = emptyList(),
                    val mil: String = "", val milBlinks: Int = 0, val milBlinkMs: Long = 0,
                    /** The stop-frames this boot and the last one's start on the board's clock (`upMs`). */
                    val reads: Int = 0, val upMs: Long = 0)

    fun sigs(j: JSONObject): List<Sig> {
        val meta = j.optJSONArray("meta") ?: return emptyList()
        val live = j.optJSONArray("sigs") ?: JSONArray()
        val out = ArrayList<Sig>(meta.length())
        for (i in 0 until meta.length()) {
            val m = meta.optJSONArray(i) ?: continue
            val l = live.optJSONArray(i)
            out += Sig(
                name = m.optString(0), unit = m.optString(1), decimals = m.optInt(2), bool = m.optInt(3) != 0,
                group = m.optInt(4),
                value = l?.let { if (it.isNull(0)) null else it.optDouble(0).takeIf { d -> !d.isNaN() } },
                ageMs = l?.let { if (it.isNull(1)) null else it.optLong(1) },
                src = l?.optString(2)?.firstOrNull() ?: 'o',
                car = (l?.optInt(5) ?: 0) != 0,
                origin = l?.optString(6).orEmpty(),
            )
        }
        return out
    }

    fun diag(j: JSONObject): Diag {
        val a = j.optJSONArray("dtc") ?: JSONArray()
        val dtc = (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { Dtc(it.optString("code"), it.optString("name"), it.optInt("status")) }
        }
        return Diag(j.optString("state"), dtc, j.optString("mil"), j.optInt("milBlinks"), j.optLong("milBlinkMs"),
            j.optInt("reads"), j.optLong("upMs"))
    }
}
