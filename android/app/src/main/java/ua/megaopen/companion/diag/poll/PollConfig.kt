package ua.megaopen.companion.diag.poll

import org.json.JSONObject

/**
 * What the app's poller reads (docs/design/can-architecture.md §2.5; decision 5
 * of megaopen-2.0.md): each source's switch and pace, and the climate's `10 C0` session. On by
 * default: the climate (5 s, with its session), the engine watch (250 ms a cycle), the engine's
 * codes (5 s), the climate's and the UCH's codes (60 s), and the codes of the other blocks by
 * event (after the ignition, after the stop) but the cluster's and the airbag's; the UCH's
 * indicators and the DDT watch off. Kept in the app's files as JSON. Pure: PollConfigTest.
 *
 * Intervals are milliseconds (the engine watch goes down to 150 ms, owner 2026-12-15). The file
 * keeps them as `intervalMs`; a file of before (`interval`, seconds) is read once as seconds x 1000
 * and the poller writes it back in the new form at once ([oldFormat]).
 */
data class PollConfig(
    val on: Map<String, Boolean> = emptyMap(),
    val intervalMs: Map<String, Long> = emptyMap(),
    val climSession: Boolean = true,
) {
    /** One source's range and default, ms; [choices]: the chips «Фонове читання» offers (in the range). */
    data class Pace(val min: Long, val max: Long, val default: Long, val choices: List<Long> = CHOICES) {
        val offered: List<Long> get() = choices.filter { it in min..max }
    }

    fun isOn(id: String): Boolean = on[id] ?: (id in ON_BY_DEFAULT)

    /** [id]'s interval in ms, its default when not set or out of its range; null: no interval. */
    fun interval(id: String): Long? {
        val p = pace(id) ?: return null
        return intervalMs[id]?.takeIf { it in p.min..p.max } ?: p.default
    }

    /** [id] switched; an id the poller does not know: null. */
    fun withOn(id: String, v: Boolean): PollConfig? = if (id in IDS) copy(on = on + (id to v)) else null

    /** [id]'s interval, ms; null when [id] has no interval or [ms] is out of its range. */
    fun withInterval(id: String, ms: Long): PollConfig? {
        val p = pace(id) ?: return null
        return if (ms in p.min..p.max) copy(intervalMs = intervalMs + (id to ms)) else null
    }

    fun json(): JSONObject = JSONObject()
        .put("on", JSONObject().also { o -> on.forEach { (k, v) -> o.put(k, v) } })
        .put("intervalMs", JSONObject().also { o -> intervalMs.forEach { (k, v) -> o.put(k, v) } })
        .put("climSession", climSession)

    companion object {
        const val CLIMATE = "climate"
        const val INDICATORS = "indicators"
        const val ENGINE_WATCH = "engine_watch"
        const val DDT_WATCH = "ddt_watch"
        fun block(key: String) = "blk_$key"

        val ENGINE_CODES = block(Blocks.ENGINE.key)
        val IDS: List<String> = listOf(CLIMATE, INDICATORS, ENGINE_WATCH, ENGINE_CODES, DDT_WATCH) + Blocks.ALL.map { block(it.key) }
        /**
         * On unless the owner switched it: the climate, the engine, and the codes of the blocks the
         * car can have (owner, 2026-12-22: a drive must show every block's faults). Not the cluster
         * (its polling restarted it: the owner's word) and not the airbag (his word is awaited).
         */
        private val ON_BY_DEFAULT = setOf(CLIMATE, ENGINE_WATCH, ENGINE_CODES) +
            Blocks.ALL.filter { it.key !in setOf("cluster", "airbag") }.map { block(it.key) }

        /** The chips, ms: the engine watch's short ones, then the seconds. */
        val CHOICES: List<Long> = listOf(150L, 250L, 500L) +
            listOf(1, 2, 5, 10, 20, 30, 60, 120, 300, 600, 1800, 3600).map { it * 1000L }

        fun pace(id: String): Pace? = when {
            id == CLIMATE -> Pace(2_000, 60_000, 5_000)
            id == INDICATORS -> Pace(5_000, 600_000, 30_000)
            id == ENGINE_WATCH -> Pace(150, 60_000, 250)   // a cycle of A0/A1/A2: 4 Hz each (owner 2026-12-17)
            id == ENGINE_CODES -> Pace(2_000, 3_600_000, 5_000)   // 5 s: a code's moment (owner, 2026-12-22); one request of ~14 a second
            // a block read by event (Blocks.Def.scheduled false) has no interval
            id.startsWith("blk_") && Blocks.ALL.any { it.scheduled && it.key == id.removePrefix("blk_") } -> Pace(10_000, 3_600_000, 60_000)
            else -> null
        }

        /** A stored config; anything unreadable is the default. Unknown ids are dropped. */
        fun parse(text: String?): PollConfig {
            val j = runCatching { JSONObject(text ?: return PollConfig()) }.getOrNull() ?: return PollConfig()
            val on = HashMap<String, Boolean>()
            j.optJSONObject("on")?.let { o -> o.keys().forEach { k -> if (k in IDS) on[k] = o.optBoolean(k) } }
            val iv = HashMap<String, Long>()
            j.optJSONObject("intervalMs")?.let { o -> o.keys().forEach { k -> if (pace(k) != null) iv[k] = o.optLong(k) } }
            // The file of before 2.0's ms: seconds under `interval`, read once (oldFormat).
            if (!j.has("intervalMs"))
                j.optJSONObject("interval")?.let { o -> o.keys().forEach { k -> if (pace(k) != null) iv[k] = o.optLong(k) * 1000L } }
            return PollConfig(on, iv, j.optBoolean("climSession", true))
        }

        /**
         * The file's own «on» (before the app's settings held the switches, 2026-12-17) moves to the app's settings
         * once: the switches the settings do not have yet ([settingsOn]), and the file without
         * them. Null: nothing to move. Pure: PollBlocksTest.
         */
        fun moveOn(c: PollConfig, settingsOn: Map<String, Boolean>): Pair<Map<String, Boolean>, PollConfig>? {
            if (c.on.isEmpty()) return null
            return c.on.filterKeys { it !in settingsOn } to c.copy(on = emptyMap())
        }

        /** [text] is the file of before (seconds under `interval`): the poller rewrites it now. */
        fun oldFormat(text: String?): Boolean =
            runCatching { JSONObject(text ?: return false) }.getOrNull()?.let { it.has("interval") && !it.has("intervalMs") } ?: false
    }
}

/**
 * The other blocks of the car: DDT's send/recv
 * ids; asked `17 FF 00` on their interval ([Def.scheduled]) or by event; the code count into `dtc_<key>`.
 *
 * [Def.session] and [Def.freeze] are read from the block's DDT file (ddt-db/ecu.zip), never guessed:
 * `10 C0` is there «Start Diagnostic Session» (the plain after-sales one; `10 86` / `10 FA`, the
 * engineering and supplier sessions, are never sent), `12 00 04 00 00` «ReadFreezeFrame».
 *  - abs: `Esp_X84_Bosch8.0_F05_Vdiag_0A` (the owner's car, ddt/DdtIdent): 10C0, 17FF00, 1200040000
 *  - dae: `DAE_X84_Serie_V1`: 10C0 «SDS - Start Diagnostic Mode $C0», 17FF00, 1200040000
 *  - uch: `UCH_84_J84_05_00`: 10C0, 17FF00 (not denied outside a session)
 *  - upc: `UPC_84_(v4.1)`: 10C0, 17FF00 denied outside a session; its freeze frame is in `USM_X84_C5_45`
 *    only, and which file is this car's is not known: none asked
 *  - airbag: `ACU4_X84_MK2`: 10C0, 17FF00, 1200040000 «Lecture du contexte des défauts»
 *  - climate: `Climatisation_regulee_Redesign_P0_X84_SERIE`: 10C0, 17FF00
 *  - cluster: `Tdb_BCEKL84_serie_4emeRev`: 10C0 «Ouverture de session chaîne et A-V»; off by default
 *  - roof: `UCT_E84_SERIE_3` (its ident 4/330/0005 is this car's, mo-4580 boot 2155: version 0004,
 *    the file knows 0000..0002): 10C0 «assembly, after sales», 17FF00 and 210F outside a session, 2104
 *    denied outside one ([Roof]); its 1200040000 is not asked
 */
object Blocks {
    /**
     * [sig] the board signal of its code count (`dtc_<key>` when null); [ident] `21 80` first;
     * [keep] never stopped by silence (the engine: it is silent while it starts).
     */
    data class Def(
        val key: String, val tx: Int, val rx: Int, val warn: String? = null,
        val sig: String? = null, val ident: Boolean = true, val keep: Boolean = false,
        /**
         * Its `10 C0` session when it answers "not in this session" or nothing. The engine has its own
         * ([EngineSession]).
         */
        val session: Boolean = false,
        /** Its DDT file has `12 00 04 <code>` (ReadFreezeFrame): asked once for each new code. */
        val freeze: Boolean = false,
        /**
         * Read on its interval, all the drive: the engine, the climate and the UCH (the owner's
         * "the engine, the climate, the UCH": 2026-12-22). Every other block is read by event
         * only: once after the ignition while the engine does not run yet, and once after the
         * engine stops (nobody knows what the steering or the ABS does inside `10 C0` on the
         * move, so the poller's own schedule never opens one there). This is the poller's
         * schedule, not a speed check: «Діагностика» and a scan read any block at any speed.
         */
        val scheduled: Boolean = false,
        /** The faults request by its DDT file when the car's scan names none (the UCH: pyren's FAILFLAG kind). */
        val dtc: String? = null,
        /** Its DDT file's reads asked after the codes, once a pass ([BlockClient.more]); its codes are named by that file. */
        val more: List<String> = emptyList(),
        /**
         * The UCH: the steering lock's signs ([ua.megaopen.companion.diag.LockSigns]) are asked after its codes,
         * once a link session, in each pass with the code they may stand behind, and once when that is gone
         * (a read that fails is asked again in the next passes, [BlockClient.LOCK_TRIES] in all).
         */
        val lock: Boolean = false,
    ) {
        val signal get() = sig ?: "dtc_$key"
    }

    /**
     * The engine's codes (S3000, 0x7E0): `17 FF 00` each interval -> `eng_dtc_n`, on by default
     * (owner, 2026-12-15: a Check Injection must show as the engine's codes). The board's
     * stop-frame reads them once on the fault flags; this reads them whatever the board saw.
     */
    val ENGINE = Def("engine", 0x7E0, 0x7E8, sig = "eng_dtc_n", ident = false, keep = true, scheduled = true)

    /**
     * The turns of the blocks read by event ([EventTurns]): those that answer with the ignition off first
     * (the UPC, the roof, the ABS: mo-4580, 2026-12-22), the steering, silent then (0 of 16), last: it costs
     * two timeouts, and the key went off 1.7-9 s after four stops of seven. Any other comes after them.
     */
    val TURNS = listOf("upc", "roof", "abs", "airbag", "dae")

    val ALL = listOf(
        Def("abs", 0x740, 0x760, session = true, freeze = true),
        Def("dae", 0x742, 0x762, session = true, freeze = true),
        Def("cluster", 0x743, 0x763, "cluster_reboot"),
        Def("climate", 0x744, 0x764, session = true, scheduled = true),
        Def("uch", 0x745, 0x765, session = true, scheduled = true, dtc = "17FF00", lock = true),
        Def("roof", 0x74B, 0x76B, session = true, more = listOf(Roof.CONDITIONS, Roof.GENERAL)),
        Def("upc", 0x74D, 0x76D, session = true),
        Def("escl", 0x751, 0x771),
        Def("airbag", 0x752, 0x772, session = true, freeze = true),
        Def("fpa", 0x755, 0x775),
        Def("gearbox", 0x7E1, 0x7E9),
        Def("lpg", 0x7E2, 0x7EA),
    )
}
