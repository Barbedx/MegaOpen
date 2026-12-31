package ua.megaopen.companion.board

import org.json.JSONObject
import ua.megaopen.companion.board.BoardSettingsMeta.Entry
import ua.megaopen.companion.board.BoardSettingsMeta.Type

/**
 * The board's settings as the file kept on GitHub (`<device>/config/settings.json`,
 * cloud/BoardSync), pure: `{ "v": 2, "fw": "2.1.1", "settings": { id: value } }`, the values as
 * `/api/settings` gives them.
 *
 * What goes in is said by the board's own `/api/settings/meta` ([synced]): switches, numbers and
 * lists. Never in the file:
 * - a text, but for the two in [TEXTS]: the radio's code is a secret, `usbPage` is written by the
 *   app itself (latest/UsbPagePublisher), and a text a later board adds stays out until it is
 *   named here. The recovery WiFi's password (`apPass`) is not in `/api/settings` at all;
 * - what the board reads once at its start (`reboot`: the panel's type and role, the head unit's
 *   protocol and speed): how this board is wired, and a wrong one leaves the glass or the head
 *   unit silent. Those stay on the app's page.
 */
object BoardFile {
    const val VERSION = 2

    /** The texts that go in the file. */
    val TEXTS = setOf("logTags", "raise.version")

    fun synced(e: Entry): Boolean = !e.readOnly && !e.reboot && when (e.type) {
        Type.Bool, Type.Int, Type.Enum -> true
        Type.Str -> e.id in TEXTS
        Type.Group, Type.Table -> false
    }

    /** [raw] as a value [e] can hold (Boolean, Long, String), null when it is not one: the wrong type, out of range, not in the list. */
    fun value(e: Entry, raw: Any?): Any? = when (e.type) {
        Type.Bool -> raw as? Boolean
        Type.Int -> (raw as? Number)?.toDouble()?.takeIf { it == Math.floor(it) && it >= e.min && it <= e.max }?.toLong()
        Type.Enum -> (raw as? String)?.takeIf { v -> e.choices.any { it.v == v } }
        Type.Str -> (raw as? String)?.takeIf { it.length <= e.maxLen && it.all { c -> c in ' '..'~' } }
        Type.Group, Type.Table -> null
    }

    /** The synced values of a `GET /api/settings` reply; one the board did not say keeps [last]'s. */
    fun values(entries: List<Entry>, reply: JSONObject, last: Map<String, Any?> = emptyMap()): Map<String, Any> =
        entries.filter(::synced).mapNotNull { e -> value(e, reply.opt(e.id) ?: last[e.id])?.let { e.id to it } }.toMap()

    fun encode(fw: String, values: Map<String, Any>): String =
        JSONObject().put("v", VERSION).put("fw", fw)
            .put("settings", JSONObject().also { o -> values.toSortedMap().forEach { (k, v) -> o.put(k, v) } })
            .toString(2)

    /** A file as it stands, its values unchecked. [old]: a board before 2.0 wrote it (`"v": 1`), never for this board. */
    class Copy(val old: Boolean, val settings: Map<String, Any?>)

    /** Null when the file is broken: not JSON, no `settings`, or a `v` that is neither [VERSION] nor the old 1. */
    fun read(text: String): Copy? = try {
        val o = JSONObject(text)
        val s = o.getJSONObject("settings")
        when (o.opt("v")) {
            VERSION -> false
            1 -> true
            else -> null
        }?.let { old -> Copy(old, s.keys().asSequence().associateWith { s.opt(it) }) }
    } catch (_: Exception) {
        null
    }

    /** What GitHub's edit means: [take] goes to the board, [notes] are the log's lines on what was dropped. */
    data class Edit(val take: Map<String, Any>, val notes: List<String>)

    /**
     * GitHub's copy [theirs] against [base], the values both sides had last. Only a key changed
     * there counts; one changed on the board too ([ours]) keeps the board's value. A value of a
     * key that is not synced is never logged (it may be a secret).
     */
    fun edit(entries: List<Entry>, base: Map<String, Any?>, ours: Map<String, Any>, theirs: Map<String, Any?>): Edit {
        val byId = entries.associateBy { it.id }
        val take = LinkedHashMap<String, Any>()
        val notes = ArrayList<String>()
        for ((k, raw) in theirs.toSortedMap()) {
            val e = byId[k]
            if (e == null || !synced(e)) {
                if (k !in base) notes += if (e == null) "$k: the board has no such setting, dropped" else "$k: not set from GitHub, dropped"
                continue
            }
            val was = value(e, base[k]) ?: ours[k]     // not in the last agreement (a newer board's): the board has not moved
            val v = value(e, raw)
            if (v == null) {
                notes += "$k: \"${raw.toString().take(40)}\" is not a value of it, dropped"
                continue
            }
            if (v == was || v == ours[k]) continue
            if (ours[k] != was) notes += "$k: changed on both sides, the board's ${ours[k]} stays, GitHub's $v dropped"
            else take[k] = v
        }
        return Edit(take, notes)
    }
}
