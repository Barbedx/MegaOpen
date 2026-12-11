package ua.megaopen.companion.canview

import org.json.JSONObject
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.companion.itpms.ItpmsAuto
import kotlin.math.roundToInt

/** One signal's description, from `/api/map?meta=1`: [name, unit, decimals, boolean, group, min, max, ""]. */
data class SigMeta(val name: String, val unit: String, val decimals: Int, val boolean: Boolean)

/** The board's live row of one signal (`/api/map?live=1`): value null = none, [ageMs] null = CAN never set it, [src] c/k/p/d/f/o/h/r. */
data class SigLive(val value: Double?, val ageMs: Long?, val src: String)

/** Where a signal sits in a CAN frame (`/api/map?sig=` → `can`): "0x354" (8 digits = extended), the bytes it reads. */
data class Binding(val id: String, val key: Long, val byte: Int, val len: Int, val shift: Int, val mask: String)

/** The sniffer's last frame of one id (`/api/can/ids`): [key] has bit 31 set for an extended id. */
data class RawFrame(val key: Long, val count: Long, val len: Int, val data: String)

/** One of the head unit's messages (`/api/messages`): what the emitter would send now. */
data class SentMsg(val name: String, val cmd: Int, val intervalMs: Int, val enabled: Boolean, val ready: Boolean, val bytes: String)

/** One frame on the head-unit UART (`/api/canbox/last`): 'T' ours, 'R' the head unit's reply, 'J' junk. */
data class UartFrame(val dir: Char, val cmd: String, val len: Int, val ageMs: Long, val data: String, val ascii: String)

/** What an icon or element of the app shows for a signal, and whether it agrees with the value behind it. */
data class UiCell(val shown: String, val ok: Boolean)

object CanData {
    fun metas(j: JSONObject): List<SigMeta> {
        val a = j.optJSONArray("meta") ?: return emptyList()
        return List(a.length()) {
            val r = a.optJSONArray(it)
            SigMeta(r?.optString(0).orEmpty(), r?.optString(1).orEmpty(), r?.optInt(2) ?: 0, (r?.optInt(3) ?: 0) != 0)
        }
    }

    /** name → live row, in the meta's order. */
    fun live(names: List<SigMeta>, j: JSONObject): Map<String, SigLive> {
        val a = j.optJSONArray("sigs") ?: return emptyMap()
        val out = LinkedHashMap<String, SigLive>()
        for (i in 0 until minOf(a.length(), names.size)) {
            val r = a.optJSONArray(i) ?: continue
            val v = if (r.isNull(0)) null else r.optDouble(0).takeIf { !it.isNaN() }
            out[names[i].name] = SigLive(v, if (r.isNull(1)) null else r.optLong(1), r.optString(2))
        }
        return out
    }

    /** The CAN binding of `/api/map?sig=<name>`, null when the signal is not read from a frame. */
    fun binding(j: JSONObject): Binding? {
        val c = j.optJSONArray("rows")?.optJSONObject(0)?.optJSONObject("can") ?: return null
        val id = c.optString("id")
        val hex = id.removePrefix("0x").toLongOrNull(16) ?: return null
        val ext = id.removePrefix("0x").length > 3
        return Binding(id, if (ext) hex or EXT else hex, c.optInt("byte"), c.optInt("len", 1), c.optInt("shift"), c.optString("mask"))
    }

    const val EXT = 0x80000000L

    fun frames(j: JSONObject): Map<Long, RawFrame> {
        val a = j.optJSONArray("ids") ?: return emptyMap()
        val out = HashMap<Long, RawFrame>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val k = o.optLong("id")
            out[k] = RawFrame(k, o.optLong("count"), o.optInt("len"), o.optString("data"))
        }
        return out
    }

    fun sent(j: JSONObject): List<SentMsg> {
        val a = j.optJSONArray("messages") ?: return emptyList()
        return List(a.length()) {
            val o = a.getJSONObject(it)
            SentMsg(o.optString("name"), o.optInt("cmd"), o.optInt("interval"), o.optBoolean("enabled"), o.optBoolean("ready"), o.optString("bytes"))
        }
    }

    fun uart(j: JSONObject): List<UartFrame> {
        val a = j.optJSONArray("frames") ?: return emptyList()
        return List(a.length()) {
            val o = a.getJSONObject(it)
            UartFrame(o.optString("dir").firstOrNull() ?: '?', o.optString("cmd"), o.optInt("len"), o.optLong("ageMs"), o.optString("data"), o.optString("ascii"))
        }
    }

    /** "0A FF 03" from "0AFF03". */
    fun spaced(hex: String) = hex.chunked(2).joinToString(" ")

    /** The sniffer table, ageing a frame by the poll that saw its count change (the board sends no time per id). */
    class AgeTracker {
        private val seen = HashMap<Long, Pair<Long, Long>>()   // key → (count, observed at)
        fun update(f: Map<Long, RawFrame>, nowMs: Long) {
            for ((k, r) in f) {
                val p = seen[k]
                if (p == null || p.first != r.count) seen[k] = r.count to nowMs
            }
        }
        /** Ms since the last poll that saw this id move; null = never seen. */
        fun ageMs(key: Long, nowMs: Long): Long? = seen[key]?.let { nowMs - it.second }
    }

    /**
     * What the app's own UI shows for [name], from what the app uses ([values], the merged feed) and
     * the car view's [state] it made: null when no element of the app shows this signal.
     */
    fun ui(name: String, values: Map<String, Double>, state: CarState, tyres: ItpmsAuto.View?): UiCell? {
        val v = values[name]
        fun on() = (v ?: 0.0) != 0.0
        fun door(d: Door) = UiCell(if (d in state.doors) "open" else "shut", (d in state.doors) == on())
        return when (name) {
            "door_fl" -> door(Door.FL); "door_fr" -> door(Door.FR)
            "door_rl" -> door(Door.RL); "door_rr" -> door(Door.RR)
            "boot" -> door(Door.BOOT)
            "light_pos" -> flag(state.lamps.position, on())
            "light_dipped" -> flag(state.lamps.dipped, on())
            "light_main" -> flag(state.lamps.main, on())
            "fog_front" -> flag(state.lamps.fogFront, on())
            "fog_rear" -> flag(state.lamps.fogRear, on())
            "brake" -> flag(state.lamps.brake, on())
            "reverse" -> flag(state.lamps.reverse, on())
            // a blink pulse is latched into a steady state: only the steady one is compared
            "ind_left" -> UiCell(if (state.indicatorLeft || state.hazard) "on" else "off", true)
            "ind_right" -> UiCell(if (state.indicatorRight || state.hazard) "on" else "off", true)
            "speed" -> UiCell("${state.speedKmh.roundToInt()} km/h", v == null || state.speedKmh.roundToInt() == v.roundToInt())
            "heater_w" -> {   // CarChips: 0..3000 W; 3100 is the UCH's "invalid" (31 x 100) and has no chip
                // CarChips: the heater chip shows 0..3000 W only
                val w = v?.roundToInt()?.takeIf { it in 0..3000 }
                UiCell(w?.let { "PTC $it W" } ?: "no chip", w != null || v == null || v > 3000)
            }
            "roof_pos" -> {
                val up = state.roofUp
                val want = CanRoof.of(v)
                UiCell(when (up) { true -> "roof up"; false -> "roof stowed"; null -> "unknown" }, want == up || want == null)
            }
            "wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr" -> {
                val i = listOf("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr").indexOf(name)
                val s = tyres?.state?.getOrNull(i)
                UiCell(s?.name?.lowercase() ?: "no tyre data", true)
            }
            else -> null
        }
    }

    private fun flag(shown: Boolean, wanted: Boolean) = UiCell(if (shown) "on" else "off", shown == wanted)

    /** The roof's state the way the car view reads `roof_pos` (CarFrame.roofUp). */
    object CanRoof { fun of(v: Double?): Boolean? = when (v?.toInt()) { 0 -> true; 1 -> false; else -> null } }

    /** A row of the signals table. */
    data class Row(
        val name: String, val unit: String, val src: String,
        val board: Double?, val app: Double?, val ageMs: Long?,
        val binding: Binding?, val raw: RawFrame?, val frameAgeMs: Long?,
        val ui: UiCell?,
    ) {
        /** The board's value and the app's differ, or the icon does not match its value. */
        val mismatch: Boolean get() = (board != null && app != null && Math.abs(board - app) > 1e-6) ||
            (ui != null && !ui.ok)
        val idText: String get() = binding?.id.orEmpty()
    }

    /** Filter: [q] is a part of the name or of the frame id ("354", "0x35"), any case; empty = all. */
    fun matches(r: Row, q: String): Boolean {
        val t = q.trim().lowercase().removePrefix("0x")
        if (t.isEmpty()) return true
        return r.name.lowercase().contains(t) || r.idText.lowercase().removePrefix("0x").contains(t)
    }
}
