package ua.megaopen.companion.board

import org.json.JSONObject

/**
 * The board's `/api/health` (src/net/WebUiStatus.cpp): one chain per part, each with a
 * state (`ok`, `idle`, `off`, `broken`) and a stable code. Pure: BoardHealthTest.
 */
object BoardHealth {
    enum class State { Ok, Idle, Off, Broken }

    data class Chain(val id: String, val state: State, val code: String)

    /** The chains in the board's order; a chain with no id is skipped, an unknown state reads as Broken. */
    fun parse(j: JSONObject): List<Chain> {
        val a = j.optJSONArray("chains") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val st = when (o.optString("state")) {
                "ok" -> State.Ok
                "idle" -> State.Idle
                "off" -> State.Off
                else -> State.Broken
            }
            Chain(id, st, o.optString("code"))
        }
    }
}
