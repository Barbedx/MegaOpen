package ua.megaopen.companion.board

import org.json.JSONObject
import java.io.IOException

/**
 * The few board settings the app edits, over the link's HTTP (`GET`/`POST /api/settings`, the
 * registry's own ranges and 400 replies; docs/design/mo-protocol-2.0.md §12: no settings message
 * in protocol 3). Pure but for [Board]: BoardSettingsTest.
 */
class BoardSettings(private val board: Board) {
    /** The values the card shows; null where the board did not say. */
    data class Values(val lightsOn: Boolean?, val brightness: Int?)

    /** A change the board refused: [key] and its reason code (`e.<code>` in the page's words). */
    class Refused(val key: String, val reason: String) : IOException("$key: $reason")

    suspend fun read(): Values = parse(board.json("/api/settings"))

    /** Brightness 0..255 (`ledBrightness`, live). */
    suspend fun setBrightness(v: Int) = set(BRIGHTNESS, v.coerceIn(0, 255))

    suspend fun setLights(on: Boolean) = set(LIGHTS, on)

    private suspend fun set(key: String, v: Any) {
        val r = board.postJson("/api/settings", JSONObject().put(key, v))
        if (r.code != 200) throw Refused(key, refusal(r.code, r.text()))
    }

    companion object {
        const val LIGHTS = "ledEnabled"
        const val BRIGHTNESS = "ledBrightness"

        fun parse(j: JSONObject) = Values(
            lightsOn = if (j.has(LIGHTS)) j.optBoolean(LIGHTS) else null,
            brightness = if (j.has(BRIGHTNESS)) j.optInt(BRIGHTNESS) else null,
        )

        /** The board's 400 body is "<key>: <reason>" or a bare reason word; anything else is "http_<code>". */
        fun refusal(code: Int, body: String): String {
            val why = body.trim().substringAfter(": ")
            return if (code == 400 && why.matches(Regex("[A-Za-z0-9_]{1,40}"))) why else "http_$code"
        }
    }
}
