package ua.megaopen.companion.capture

import org.json.JSONArray
import org.json.JSONObject

/**
 * Where the app's CAN record has holes, and why (megaopen-2.0.md §13, mo-protocol-2.0.md §7-8):
 * the board lost power or restarted (a new boot number: its PSRAM ring went with it), ring
 * segments overwritten before the app took them, GAP records the board wrote into its ring
 * (its queue dropped frames, its RAM ring overwrote whole segments), and the live stream's own
 * losses (the board's `dropped`, batches that never came). Pure: CanGapsTest.
 */
object CanGaps {
    enum class Kind(val id: String) {
        /** A new boot after `poweron` / `brownout`: the board lost power. */
        Power("power"),
        /** A new boot after a crash, a watchdog or a restart. */
        Restart("restart"),
        /** Ring segments overwritten before the app took them. */
        Overwritten("overwritten"),
        /** GAP records in the ring: frames the board itself lost. */
        BoardDropped("dropped"),
        /** The live stream: frames the board did not send (`dropped`) or batches that never came. */
        Live("live");

        companion object {
            fun of(id: String?): Kind? = entries.firstOrNull { it.id == id }
        }
    }

    /**
     * One hole: on board [device] in its boot [boot], from [fromMs] until [untilMs] (wall clock, the
     * same when only the moment is known); [frames] / [segments] / [batches] lost when known (0
     * not), [reset]: the new boot's reset reason (Power, Restart).
     */
    data class Gap(
        val device: String, val kind: Kind, val boot: Long, val fromMs: Long, val untilMs: Long,
        val frames: Long = 0, val segments: Long = 0, val batches: Long = 0, val reset: String = "",
    ) {
        val seconds: Long get() = maxOf(0L, untilMs - fromMs) / 1000

        fun json(): JSONObject = JSONObject().put("dev", device).put("kind", kind.id).put("boot", boot)
            .put("from", fromMs).put("until", untilMs).put("frames", frames).put("segs", segments)
            .put("batches", batches).put("reset", reset)

        companion object {
            fun of(o: JSONObject): Gap? {
                val kind = Kind.of(o.optString("kind")) ?: return null
                return Gap(o.optString("dev"), kind, o.optLong("boot"), o.optLong("from"), o.optLong("until"),
                    o.optLong("frames"), o.optLong("segs"), o.optLong("batches"), o.optString("reset"))
            }
        }
    }

    /** The last CAN data the app holds of a board: its [boot] and the wall clock of its last record. */
    data class Mark(val boot: Long, val wallMs: Long)

    /** Resets that mean the board's power went (the rest: it restarted). */
    val POWER_RESETS = setOf("poweron", "brownout")

    /**
     * A board met in [boot], up [upMs], at [nowMs], whose last data the app holds is [last]: the
     * hole from that data to the new boot's start, or null (the first meeting, the same boot).
     */
    fun onBoot(device: String, last: Mark?, boot: Long, upMs: Long, reset: String, nowMs: Long): Gap? {
        if (last == null || last.boot == boot) return null
        val started = maxOf(last.wallMs, nowMs - upMs)
        return Gap(device, if (reset in POWER_RESETS) Kind.Power else Kind.Restart, last.boot, last.wallMs, started, reset = reset)
    }

    /** The GAP records of one ring segment, each at its own time ([wall]: a record's uptime ms to the wall clock). */
    fun inSegment(device: String, boot: Long, seg: Cap.Segment, wall: (Long) -> Long): List<Gap> =
        seg.recs.filter { it.kind == Cap.GAP && it.count > 0 }.map {
            val at = wall(it.t)
            Gap(device, Kind.BoardDropped, boot, at, at, frames = it.count)
        }

    /** The live stream's loss between two batches: [dropped] grew from [before], or [missed] batches never came. */
    fun live(device: String, boot: Long, before: Long, dropped: Long, missed: Long, atMs: Long): Gap? {
        val d = dropped - before
        if (d <= 0 && missed <= 0) return null
        return Gap(device, Kind.Live, boot, atMs, atMs, frames = maxOf(0, d), batches = maxOf(0, missed))
    }

    /** Batches missed between seq [prev] and [seq] (u16, wrapping): 0 when [seq] follows. */
    fun missed(prev: Int?, seq: Int): Long = if (prev == null) 0 else ((seq - prev - 1) and 0xFFFF).toLong()

    /** Holes closer than this to the one before, of its kind and board, join it (a stream of small losses is one line). */
    const val JOIN_MS = 10_000L
    /** Gaps kept at most, newest last. */
    const val KEEP = 200

    /** [list] with [g] added: joined to the last one of its kind when close, the oldest dropped past [KEEP]. */
    fun add(list: List<Gap>, g: Gap): List<Gap> {
        val i = list.indexOfLast { it.device == g.device && it.kind == g.kind && it.boot == g.boot }
        val last = list.getOrNull(i)
        val joinable = g.kind == Kind.Live || g.kind == Kind.BoardDropped || g.kind == Kind.Overwritten
        val out = if (last != null && joinable && i == list.lastIndex && g.fromMs - last.untilMs <= JOIN_MS)
            list.dropLast(1) + last.copy(untilMs = maxOf(last.untilMs, g.untilMs), frames = last.frames + g.frames,
                segments = last.segments + g.segments, batches = last.batches + g.batches)
        else list + g
        return if (out.size > KEEP) out.takeLast(KEEP) else out
    }

    fun encode(list: List<Gap>): String = JSONArray().apply { list.forEach { put(it.json()) } }.toString()

    fun decode(s: String?): List<Gap> {
        if (s.isNullOrBlank()) return emptyList()
        val a = try { JSONArray(s) } catch (e: Exception) { return emptyList() }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Gap::of) }
    }
}
