package ua.megaopen.companion.board

import org.json.JSONObject

/**
 * How to draw the board's settings: `GET /api/settings/meta` (src/net/Catalog.cpp
 * `writeSettings`, the settings registry in table order, a group before its children). The
 * values are `GET /api/settings`, a change `POST /api/settings {id: value}`. Pure:
 * BoardSettingsMetaTest.
 */
object BoardSettingsMeta {
    enum class Type { Group, Bool, Int, Enum, Str, Table }

    data class Choice(val v: String, val name: String)

    data class Entry(
        val id: String,
        /** The registry's English label (the panel's). */
        val tag: String,
        val type: Type,
        /** Group ids from the top down to this entry's parent. */
        val path: List<String> = emptyList(),
        val reboot: Boolean = false,
        val readOnly: Boolean = false,
        val min: Long = 0,
        val max: Long = 0,
        val unit: String = "",
        val choices: List<Choice> = emptyList(),
        /** Str: the longest text the board takes. */
        val maxLen: Int = 0,
    )

    /** The rows, in the board's order; an entry of a type this app does not know is skipped. */
    fun parse(j: JSONObject): List<Entry> {
        val a = j.optJSONArray("settings") ?: return emptyList()
        val parentOf = HashMap<String, String>()
        val out = ArrayList<Entry>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf { it.isNotEmpty() } ?: continue
            val type = when (o.optString("type")) {
                "group" -> Type.Group
                "bool" -> Type.Bool
                "int" -> Type.Int
                "enum" -> Type.Enum
                "str" -> Type.Str
                "table" -> Type.Table
                else -> continue
            }
            val parent = o.optString("parent")
            if (parent.isNotEmpty()) parentOf[id] = parent
            val path = generateSequence(parentOf[id]) { parentOf[it] }.toList().reversed()
            val en = o.optJSONArray("enum")
            val choices = (0 until (en?.length() ?: 0)).mapNotNull { k ->
                val c = en!!.optJSONObject(k) ?: return@mapNotNull null
                val v = c.optString("v")
                Choice(v, c.optString("name").ifEmpty { v })
            }
            out += Entry(id, o.optString("tag").ifEmpty { id }, type, path,
                reboot = o.optBoolean("reboot"), readOnly = o.optBoolean("ro"),
                min = o.optLong("min"), max = o.optLong("max"), unit = o.optString("unit"),
                choices = choices, maxLen = if (type == Type.Str) o.optInt("max") else 0)
        }
        return out
    }

    /** A setting's value as `/api/settings` gives it, as text for a row ("" when absent). */
    fun text(values: JSONObject, e: Entry): String {
        if (!values.has(e.id) || values.isNull(e.id)) return ""
        return when (e.type) {
            Type.Enum -> values.optString(e.id).let { v -> e.choices.firstOrNull { it.v == v }?.name ?: v }
            else -> values.opt(e.id).toString()
        }
    }

    /** A typed Int, or null when it is not a whole number inside the entry's range. */
    fun intOf(e: Entry, typed: String): Long? = typed.trim().toLongOrNull()?.takeIf { it in e.min..e.max }
}
