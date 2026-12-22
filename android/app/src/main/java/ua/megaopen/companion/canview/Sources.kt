package ua.megaopen.companion.canview

/**
 * «Фонове читання» (docs/design/can-architecture.md §2.5, step 10a): what the car's CAN is read for,
 * one row per source of the app's poller (diag/poll, since 2.0). Pure: SourcesTest.
 */
object Sources {
    /** The ids the app has words for; any other is shown as the board says it. */
    const val BROADCAST = "broadcast"
    const val CLIMATE = "climate"
    /** The other blocks (the board's src/diag/Blocks.h): `blk_<key>`, all off by default. */
    val BLOCKS = listOf("abs", "dae", "cluster", "climate", "uch", "roof", "upc", "escl", "airbag", "fpa", "gearbox", "lpg")
    val KNOWN = listOf(BROADCAST, CLIMATE, "indicators", "engine_stop", "engine_watch", "blk_engine", "ddt_watch") + BLOCKS.map { "blk_$it" }

    data class Source(
        val id: String,
        /** "744" as the board says it, null for a passive source. */
        val ecu: String?,
        val on: Boolean,
        /** Milliseconds; null when the row has no interval. */
        val intervalMs: Long?,
        /** The chips «Фонове читання» offers, ms (the poller's PollConfig.Pace.offered). */
        val intervals: List<Long> = emptyList(),
        /** A warning to show beside the switch, the board's key (`cluster_reboot`); null for none. */
        val warn: String? = null,
        /** The different fault codes in the block's last 17 FF 00 (the other blocks), null before one. */
        val dtc: Int? = null,
        /** Of [dtc], the codes whose fault is there now; the rest are only stored. */
        val dtcNow: Int? = null,
        /** Of [dtcNow], those there now for two minutes or more, read after read. */
        val dtcNowLong: Int? = null,
        /** The codes of [dtc] themselves, in the block's order. */
        val codes: List<Code> = emptyList(),
        val state: String,
        val agoMs: Long?,
        /** Frames a second, the broadcast only. */
        val fps: Int?,
        val signals: List<String>,
        /** The board's refusal code while the app's poller is held on it (`obd_off`), null else. */
        val why: String? = null,
        /** Requests a second lately and the last reply's time (the engine watch), null else. */
        val reqPerS: Double? = null,
        val replyMs: Long? = null,
        /** The engine watch: the trip's misfire detections by cylinder 1..4 (flags: a lower bound), null for the others. */
        val misfires: List<Int>? = null,
        /** The values read constantly («Читати постійно»), the watch only: each row with what it reads now. */
        val rows: List<Row> = emptyList(),
    ) {
        /** A switch: every source but the passive broadcast. */
        val switchable get() = id != BROADCAST
        /** "0x744", or null. */
        val ecuText get() = ecu?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("0x", true)) it else "0x" + it.uppercase() }
    }

    /**
     * A block's fault code: its number and name ("" when no base has one), its fault there now
     * ([long]: for two minutes or more). [rest]: there now only because the engine does not run
     * (FaultWords.atRest); [noFault]: not a fault at all (FaultWords.noFault).
     */
    data class Code(val code: String, val name: String, val now: Boolean, val long: Boolean = false, val rest: Boolean = false, val noFault: Boolean = false)

    /** One value read constantly: its [name] (the key), [state] ("parked", "live", "idle") and the value as text, null before one. */
    data class Row(val name: String, val state: String, val value: String?)

    /** How a state looks: its colour class (the words are the page's). */
    enum class Tone { Ok, Busy, Idle, Bad }

    fun tone(state: String): Tone = when (state) {
        "live", "pass", "obd" -> Tone.Ok
        "waiting", "sweep", "idle" -> Tone.Busy
        "off", "quiet" -> Tone.Idle
        "backoff", "stopped", "fault", "refused" -> Tone.Bad
        else -> Tone.Idle
    }

    /** The interval chips: [offered], and [cur] beside them when it is another one. */
    fun intervals(cur: Long?, offered: List<Long>): List<Long> =
        if (cur == null || cur in offered || offered.isEmpty()) offered else (offered + cur).sorted()
}
