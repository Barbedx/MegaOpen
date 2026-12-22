package ua.megaopen.companion.diag.poll

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import ua.megaopen.companion.canview.Sources
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.WatchRow
import ua.megaopen.companion.diag.CarFile
import ua.megaopen.companion.diag.DiagPort
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.Mo
import java.io.File
import java.io.IOException

/**
 * The app's poller (decision 5 of megaopen-2.0.md; what the board's CarDiag polled before 2.0):
 * the clients in a [PollScheduler], one request at a time through the app's [DiagPort], and the
 * values pushed to the board with SIG_SET ([SigBook]: on change and every 10 s, at most 10
 * frames a second). [config] is kept in [file]; «Фонове читання» reads [sources] and calls [set].
 * Runs in CompanionService while a session is up; a new session starts every client over.
 */
class Poller(
    private val port: DiagPort,
    private val file: File,
    engineReads: () -> List<Ddt.Request>,
    watchRows: () -> List<WatchRow.Row>,
    /**
     * The car's blocks by request id as its scan found them (diag/CarFile): which blocks are
     * polled, their faults request and the codes' names. null: the car is not scanned, no block is.
     */
    private val carBlocks: () -> Map<Int, CarFile.Block>? = { null },
    /** The car stands (a fresh speed under 1 km/h): the only time a client opens a session. */
    standing: () -> Boolean = { false },
    /** The engine's rpm now (fresh from the board), null: not known; the engine watch's start window. */
    rpm: () -> Double? = { null },
    private val say: (String) -> Unit = {},
    /** The app's own log alone (HuLog): the reads' refusals and silences (the values are in the board's CAN ring). */
    private val record: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** The ECU (null: a client of several) is a tester's now: its client is passed over (DiagArbiter.skip). */
    private val skip: (Int?) -> Boolean = { false },
    /** The climate's and the UCH's DDT files' reads: what cuts their values, and the rest of them in rotation, to [record]. */
    climateReads: () -> List<Ddt.Request> = { emptyList() },
    uchReads: () -> List<Ddt.Request> = { emptyList() },
    /** «Фонове читання»: the owner's «читати» per source (Settings.pollOn); an id not in it has its default. */
    private val pollOn: () -> Map<String, Boolean> = { emptyMap() },
    /** ... and where a switch goes (Settings.setPollOn), from «Фонове читання» too. */
    private val setPollOn: (String, Boolean) -> Unit = { _, _ -> },
    /** «Фонове читання»: the blocks whose identities are read (Settings.ids), none by default. */
    ids: () -> Set<String> = { emptySet() },
    /** The app's settings are read (Settings.Values.loaded): only then is poll.json's old «on» moved. */
    private val settingsLoaded: () -> Boolean = { true },
    /** The engine's code [Int] named by its DDT file's `17FF00` list; null unknown. */
    private val engineDtcName: (Int) -> String? = { null },
    /** 0x60D: acc and ignition off (Sig.keyOff): nothing is sent (#469: the polls kept the bus awake). */
    private val keyOff: () -> Boolean = { false },
) {
    private val climate = ClimateClient(climateReads).also {
        it.rotation = ReadRotation(climateReads, setOf("21C1", "2190"), "climate") { "climate" in ids() }
        it.onNote = { l -> record(l) }
    }
    private val indicators = IndicatorsClient(uchReads).also {
        it.rotation = ReadRotation(uchReads, setOf("2114", "2115"), "uch") { "uch" in ids() }
        it.onNote = { l -> record(l) }
    }
    /** The engine's `10 C0` session, the watch's and the codes' (owner, #412). */
    val engineSession = EngineSession()
    /** The trip's misfires, kept beside the poll file so a restart mid-trip goes on counting. */
    private val misfire = MisfireWatch(object : MisfireWatch.Store {
        private val f = File(file.parentFile, "misfire.json")
        override fun load(): String? = runCatching { f.readText() }.getOrNull()
        override fun save(text: String) { runCatching { f.parentFile?.mkdirs(); f.writeText(text) } }
    })
    val engine = EngineWatchClient(engineSession, misfire, engineReads)
    val watch = DdtWatchClient(watchRows)
    /** The engine's codes, first in the queue: a 150 ms engine watch never starves them. */
    val engineCodes = block(Blocks.ENGINE)
    private val sched = PollScheduler(
        listOf(engineCodes, engine, indicators, climate) + Blocks.ALL.map(::block) + watch,
        skip = { skip(it.ecu) },
        // a silent bus 30 s on end (ignition off): the engine starts over and the trip's misfires end
        onQuiet = { quiet(it) },
        only = { engine.takeIf { it.recording } },
    )

    /** The ignition is off (a silent bus, or 0x60D): the engine starts over and the trip's misfires end, once. */
    private fun quiet(now: Long) { if (engineSession.quiet(now)) misfire.endTrip() }
    private var keyOffAt = 0L
    val book = SigBook()

    private fun block(def: Blocks.Def) =
        BlockClient(def, if (def === Blocks.ENGINE) engineSession else null) { carBlocks()?.get(def.tx) }.also { c ->
            if (def === Blocks.ENGINE) c.ddtName = { code -> code.toIntOrNull(16)?.let(engineDtcName) }
        }

    /** The car is scanned (its file is there): else no block is polled, and Overview says so. */
    val scanned: Boolean get() = carBlocks() != null

    private val _misfires = MutableSharedFlow<MisfireWatch.Event>(extraBufferCapacity = 32)
    /** Each misfire detection as it comes (latest/LatestPublisher: the drive's journal and map). */
    val misfires: SharedFlow<MisfireWatch.Event> = _misfires

    init {
        sched.clients.forEach { it.standing = standing }
        engine.rpm = rpm
        // each misfire to the log (the board's [app] lines, GitHub): cylinder, counts, the engine then;
        // and to whoever listens (the drive's journal)
        engine.onMisfire = {
            say(it.text() + "; trip by cylinder " + engine.misfire.summary())
            _misfires.tryEmit(it)
        }
        engine.onNote = { record(it) }
        for (r in engine.records) { r.rpm = rpm; r.line = { record(it) }; r.say = { say(it) } }
        engine.readIds = { "engine" in ids() }
        for (c in sched.clients) if (c is BlockClient && c.def.ident) c.idsOk = { c.def.key in ids() }
    }

    private val _config = MutableStateFlow(PollConfig())
    val config: StateFlow<PollConfig> = _config

    init {
        val text = runCatching { file.readText() }.getOrNull()
        _config.value = PollConfig.parse(text)
        // The seconds' file, once: written back in ms (PollConfig.oldFormat).
        if (PollConfig.oldFormat(text)) save(_config.value)
    }

    private val _sources = MutableStateFlow<List<Sources.Source>>(emptyList())
    /** Each source's row for «Фонове читання», refreshed after every request and once a second. */
    val sources: StateFlow<List<Sources.Source>> = _sources

    /** Switch [id] / set its interval; false: the poller has no such id or the interval is out of range. */
    fun set(id: String, on: Boolean?, intervalMs: Long?): Boolean {
        if (id !in PollConfig.IDS) return false
        var c = _config.value
        if (intervalMs != null) c = c.withInterval(id, intervalMs) ?: return false
        // «читати» lives in the app's settings («Фонове читання»: its log, its file), the interval here
        if (on != null) setPollOn(id, on)
        if (intervalMs != null) save(c)
        return true
    }

    fun setClimSession(on: Boolean) = save(_config.value.copy(climSession = on))

    private fun save(c: PollConfig) {
        _config.value = c
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(c.json().toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }.onFailure { say("poll: config not saved: ${it.message}") }
    }

    private var applied: PollConfig? = null

    private var appliedOn: Map<String, Boolean>? = null
    private var moved = false
    /** Switches moved from poll.json, until the settings show them (so no client flips meanwhile). */
    private var movedOn: Map<String, Boolean> = emptyMap()

    /**
     * poll.json's old «on» to the settings, once, when they are read (PollConfig.moveOn). The
     * file keeps its «on» until the settings show every switch moved (stored: [setPollOn] is
     * asynchronous), then loses it ([dropMovedOn]); a stop in between moves them again next time.
     */
    internal fun moveOn() {
        if (moved || !settingsLoaded()) return
        moved = true
        val (toSettings, _) = PollConfig.moveOn(_config.value, pollOn()) ?: return
        movedOn = toSettings
        dropOn = true
        for ((id, v) in toSettings) setPollOn(id, v)
        if (toSettings.isNotEmpty()) say("poll: the blocks' switches moved to the app's settings: " + toSettings.entries.joinToString { "${it.key}=${it.value}" })
        dropMovedOn()
    }

    /** poll.json's old «on» is dropped once the settings hold every switch [moveOn] gave them. */
    private var dropOn = false

    internal fun dropMovedOn() {
        if (!dropOn) return
        val saved = pollOn()
        if (!movedOn.keys.all { it in saved }) return
        dropOn = false
        movedOn = emptyMap()
        save(_config.value.copy(on = emptyMap()))
    }

    private fun apply(now: Long) {
        moveOn()
        dropMovedOn()
        val c = _config.value
        val saved = pollOn()
        val on = movedOn + saved
        if (c === applied && on == appliedOn) return
        applied = c
        appliedOn = on
        book.now = now
        climate.session = c.climSession
        for (cl in sched.clients) cl.configure(isOn(cl.id, c, on), c.interval(cl.id), now, book)
    }

    private fun publish(now: Long) {
        // A block the car does not have (or has no codes to ask) is not a source.
        _sources.value = sched.clients.filter { it !is BlockClient || it.present }.map { it.view(now) }
    }

    /** Poll while [sessions] has one up; cancel to stop. */
    suspend fun run(sessions: Flow<LinkSession?>) {
        sessions.distinctUntilChanged().collectLatest { s ->
            val now = clock()
            sched.reset(now)
            applied = null
            apply(now)
            publish(now)
            if (s == null) return@collectLatest
            if (!scanned) say("poll: the car is not scanned: no block's codes are read (Діагностика, Сканувати авто)")
            book.resend()
            coroutineScope {
                launch { pushLoop(s) }
                pollLoop()
            }
        }
    }

    private suspend fun pollLoop() {
        var shownAt = 0L
        val stateOf = HashMap<String, String>()
        val codesOf = HashMap<String, String>()
        while (true) {
            var now = clock()
            apply(now)
            for (r in engine.records) {
                r.tick(now)
                if (r.active && skip(engine.ecu)) r.end(now, "a tester has the engine")
            }
            if (keyOff()) {
                engine.records.forEach { it.end(now, "obd_key_off") }
                // nothing to the car while it sleeps; told as a silent bus every KEY_OFF_TICK_MS
                if (now - keyOffAt >= KEY_OFF_TICK_MS) { keyOffAt = now; quiet(now) }
                if (now - shownAt >= 1000) { publish(now); shownAt = now }
                delay(KEY_OFF_IDLE_MS)
                continue
            }
            val p = sched.next(now)
            if (p == null) {
                if (now - shownAt >= 1000) { publish(now); shownAt = now }
                delay(if (engine.recording) RECORD_IDLE_MS else IDLE_MS)
                continue
            }
            val askedAt = now
            val r = port.request(p.req)
            now = clock()
            book.now = now
            // the start's first: a stop in its 10 s ends it before the stop's own record begins
            if (p.req.tx == EngineWatchClient.TX) {
                if (!engine.stop.active) engine.start.heard(p.req, r, askedAt, now)
                engine.stop.heard(p.req, r, askedAt, now)
                if (engine.stop.active) engine.start.end(now, "the stop's record")
            }
            sched.done(r, now, book)
            val c = p.client
            if (stateOf.put(c.id, c.state) != c.state && c.state != "live") say("poll: ${c.id} ${c.state} ${c.lastWhy}".trimEnd())
            if (c is BlockClient && c.dtc != null) {
                val t = c.codesText()
                if (codesOf.put(c.id, t) != t) say("poll: ${c.id} codes ${c.dtc}, now ${c.dtcNow}" + if (t.isEmpty()) "" else ": $t")
            }
            publish(now)
            shownAt = now
        }
    }

    private suspend fun pushLoop(s: LinkSession) {
        while (true) {
            delay(PUSH_MS)
            val batch = book.due(clock())
            if (batch.isEmpty()) continue
            try {
                var res: Mo.Result? = null
                s.call(Frames.SIG_SET, Mo.sigSet(batch), SIG_TIMEOUT_MS) { f ->
                    if (f.type == Frames.RESULT) { res = Mo.result(f.payload); true } else false
                }
                val r = res
                if (r != null && !r.ok) {
                    book.refused(batch, r.arg, r.code)
                    say("poll: SIG_SET ${r.name}: " + batch.filterIndexed { i, _ -> r.arg shr i and 1L != 0L }.joinToString { it.name })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                book.failed(batch)
            } catch (e: IllegalArgumentException) {
                say("poll: SIG_SET not built: ${e.message}")
            }
        }
    }

    companion object {
        /** [id] reads: the owner's switch ([on], Settings.pollOn) or the default (PollConfig). */
        fun isOn(id: String, c: PollConfig, on: Map<String, Boolean>): Boolean = on[id] ?: c.isOn(id)

        /** The block a source reads ("engine", "climate", "uch", a [Blocks] key), null: none (the DDT watch). */
        fun blockOf(id: String): String? = when {
            id == PollConfig.ENGINE_WATCH || id == PollConfig.ENGINE_CODES -> "engine"
            id == PollConfig.CLIMATE -> "climate"
            id == PollConfig.INDICATORS -> "uch"
            id.startsWith("blk_") -> id.removePrefix("blk_")
            else -> null
        }

        /** The sources that read identities ([blockOf]'s switch in «Фонове читання»): all but the engine's codes and the DDT watch. */
        fun readsIds(id: String): Boolean = blockOf(id) != null && id != PollConfig.ENGINE_CODES
        const val IDLE_MS = 50L
        /** The loop's pace while the engine's start or stop is recorded (16 requests a second do not fit in [IDLE_MS] steps). */
        const val RECORD_IDLE_MS = 5L
        /** With the key off: the loop's pace, and how often it counts as a silent bus (the board's refusals came every 2 s). */
        const val KEY_OFF_IDLE_MS = 250L
        const val KEY_OFF_TICK_MS = 2_000L
        const val PUSH_MS = 100L
        const val SIG_TIMEOUT_MS = 3_000L
    }
}
