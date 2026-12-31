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
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.ddt.WatchRow
import ua.megaopen.companion.diag.CarFile
import ua.megaopen.companion.diag.DiagPort
import ua.megaopen.companion.diag.LockSigns
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.Mo
import java.io.File
import java.io.IOException

/**
 * The app's poller (decision 5 of megaopen-2.0.md):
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
    /** The engine's rpm now (fresh from the board), null: not known; the engine watch's start window. */
    private val rpm: () -> Double? = { null },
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
    /** A code (four hex digits) of the block at a request id, named by its DDT file (DdtCodes); null unknown. */
    private val dtcName: (Int, String) -> String? = { _, _ -> null },
    /** 0x60D: acc and ignition off (Sig.keyOff): nothing is sent (the polls would keep the bus awake). */
    private val keyOff: () -> Boolean = { false },
    /** The board's HELLO_ACK of the session that is up (its boot number, its uptime then): the start's marks. */
    private val hello: () -> Mo.Hello? = { null },
    private val wall: () -> Long = System::currentTimeMillis,
    /** A drive's table is ready (the engine stopped): the log goes out now, before the head unit sleeps. */
    private val onReport: () -> Unit = {},
    /** The roof's DDT file ([Roof]), null: not opened; and its words. */
    private val roofFile: () -> Ddt.Ecu? = { null },
    private val roofText: RoofText = RoofText(false),
    /** The coolant, °C, and the cabin heater's commanded power, W (fresh from the board), null: not known ([HeaterOutputsClient]). */
    coolant: () -> Double? = { null },
    heaterW: () -> Double? = { null },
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
    /** The A/C gas pressure now, bar ([EngineWatchClient.acPressure]). Any thread. */
    fun acPressure(): Double? = engine.acPressure(clock())
    /** The climate's sun sensor, W/m², read in the last [SUN_MAX_MS]; else null. Any thread. */
    fun sun(): Double? = book.read("clim_sun", SUN_MAX_MS, clock())?.toDouble()
    val watch = DdtWatchClient(watchRows)
    /** The engine's codes, first in the queue: a 150 ms engine watch never starves them. */
    val engineCodes = block(Blocks.ENGINE)
    /** The UCH's outputs to the heater's relays: for the CAN ring alone, in no list and no table. */
    private val heater = HeaterOutputsClient(rpm, coolant, heaterW) { carBlocks()?.containsKey(HeaterOutputsClient.TX) == true }
    private val events = DriveEvents()
    private val sched = PollScheduler(
        listOf(engineCodes, engine, heater, indicators, climate) + Blocks.ALL.map(::block) + watch,
        // a block read by event only while the engine is known to stand, whatever armed it or is left of its pass
        skip = { skip(it.ecu) || it is BlockClient && it.byEvent && !events.stands },
        // a silent bus 30 s on end (ignition off): the engine starts over and the trip's misfires end
        onQuiet = { quiet(it) },
        only = { engine.takeIf { it.recording } },
        order = { queue },
    )
    private val turnsFile = File(file.parentFile, "turns.txt")
    private val turns = EventTurns(runCatching { turnsFile.readText() }.getOrNull()) { t ->
        runCatching { turnsFile.parentFile?.mkdirs(); turnsFile.writeText(t) }
    }
    /** The clients as they are asked: the blocks whose turn it is ([turns]) before the ones the drive reads anyway. */
    private var queue: List<PollClient> = sched.clients

    private fun requeue() {
        val now = turns.waiting.mapNotNull { id -> sched.clients.firstOrNull { it.id == id } }
        val (head, blocks) = sched.clients.partition { it !is BlockClient || it === engineCodes }
        val rest = blocks.filter { it !in now }
        queue = head.filter { it !== watch } + now + rest + watch
    }

    /** The ignition is off (a silent bus, or 0x60D): the engine starts over and the trip's misfires end, once. */
    private fun quiet(now: Long) { if (engineSession.quiet(now)) misfire.endTrip() }
    private var keyOffAt = 0L
    val book = SigBook(holdOf = { n -> SigBook.HOLD_MS.takeIf { n in climate.signals } })

    /** When each block's codes came and went (CodeTrack), kept beside the poll file. */
    private val codeTrack = CodeTrack(object : CodeTrack.Store {
        private val f = File(file.parentFile, "codes.json")
        override fun load(): String? = runCatching { f.readText() }.getOrNull()
        override fun save(text: String) { runCatching { f.parentFile?.mkdirs(); f.writeText(text) } }
    })
    private val _codeEvents = MutableSharedFlow<CodeTrack.Event>(extraBufferCapacity = 64)
    /** Each code that came, went or changed its state, of every block (the drive's journal). */
    val codeEvents: SharedFlow<CodeTrack.Event> = _codeEvents

    /** What the drive's polling recorded (Coverage) and its last table, kept in a file for «Фонове читання». */
    private val coverage = Coverage()
    private val reportFile = File(file.parentFile, "coverage.json")
    /** The running drive's counts, written every [SAVE_MS] and when the key goes off: a killed app or a sleeping head unit loses no table. */
    private val liveFile = CoverageFile(File(file.parentFile, "coverage-live.json"))
    private var savedAt = 0L
    private var wasKeyOff = false
    private val _report = MutableStateFlow(coverage.parse(runCatching { reportFile.readText() }.getOrNull()))
    /** The last drive's table (this run's, or the file's after a restart); null before one. */
    val report: StateFlow<Coverage.Report?> = _report
    // the drive, by the engine: it ran, it stopped at, its table is out; the board's boot it was on
    private var ran = false
    private var sawStopped = false
    /** The engine was not running when its speed was last known (the bus asleep after it keeps that); false: running, or never known. */
    @Volatile var engineStopped = false
        private set
    private var stoppedAt = 0L
    private var reportDone = true
    private var boot = -1L
    private var linkAt = 0L
    private var marked = false
    init {
        // a drive whose table was never told (the app was killed, the head unit slept): its counts go on if the
        // board's boot is the same, else its table is told at the next link
        liveFile.load()?.let { coverage.restore(it.report); _report.value = it.report; boot = it.boot; reportDone = false; ran = it.ran }
    }

    private fun saveLive(now: Long) {
        savedAt = now
        if (reportDone || !coverage.any) return
        liveFile.save(boot, ran, coverage)
    }

    private fun block(def: Blocks.Def) =
        BlockClient(def, if (def === Blocks.ENGINE) engineSession else null) { carBlocks()?.get(def.tx) }.also { c ->
            c.ddtName = { code -> dtcName(def.tx, code) }
            c.engineStopped = { engineStopped }
            c.uk = roofText.uk
        }

    /** The car is scanned (its file is there): else no block is polled, and Overview says so. */
    val scanned: Boolean get() = carBlocks() != null

    private val _roof = MutableStateFlow<Roof.Read?>(null)
    /** The roof's last read, kept through a new link session (it is read twice a drive); null: none in this run. */
    val roof: StateFlow<Roof.Read?> = _roof

    private fun roofRead(c: BlockClient) {
        val codes = c.codes.indices.groupBy { c.codes[it] }.map { (code, at) ->
            Roof.Code(code, c.name(code).orEmpty(), at.any { CarReads.dtcPresent(c.statuses.getOrElse(it) { 0 }, c.uds) })
        }
        val r = Roof.read(wall(), codes, c.more, c.missed, roofFile()?.reads.orEmpty())
        _roof.value = r.copy(missed = r.missed.toMap())
        say(r.line(roofText))
    }

    private val _misfires = MutableSharedFlow<MisfireWatch.Event>(extraBufferCapacity = 32)
    /** Each misfire detection as it comes (latest/LatestPublisher: the drive's journal and map). */
    val misfires: SharedFlow<MisfireWatch.Event> = _misfires

    init {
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
        for (c in sched.clients) if (c is BlockClient && c.id == ROOF) {
            c.inSession = { q -> CarReads.request(roofFile()?.reads.orEmpty(), q)?.session ?: false }
            c.ddtName = { code -> code.toIntOrNull(16)?.let { DdtDecode.dtcName(roofFile()?.dtcRequest, it) }?.let(roofText::code) }
            c.onMore = { roofRead(c) }
        }
        for (c in sched.clients) if (c is BlockClient) c.onDenied = { q -> say("poll: ${c.id}: \"$q\" of the car file's flags is not a 21 xx read: never asked") }
        for (c in sched.clients) if (c is BlockClient) c.onFreeze = { code, hex -> say("poll: ${c.id} freeze frame of $code: $hex") }
        for (c in sched.clients) if (c is BlockClient && c.def.lock) {
            var last = ""
            c.onLock = { cut, why, there ->
                // with the code or without it: said when either changes
                val t = LockSigns.line(cut, why) + if (there) "; ${LockSigns.CODE} there" else "; no ${LockSigns.CODE}"
                if (t != last) say("poll: ${c.id} $t")
                last = t
            }
        }
    }

    /** The other blocks' codes, each block's last read by its source's id; a block not read since the link's start is not in it. */
    fun otherCodes(): Map<String, ua.megaopen.companion.latest.Snap.Codes> =
        sched.clients.filter { it is BlockClient && it !== engineCodes }.mapNotNull { c -> (c as BlockClient).current()?.let { c.id to it } }.toMap()

    private fun ecuOf(c: PollClient) = c.ecu?.let { "%03X".format(it) } ?: "-"

    /** The drive's table now: to the log, the file and whoever shows it. */
    private fun report() {
        reportDone = true
        liveFile.clear()
        if (!coverage.any) return
        for (c in sched.clients) if (unread(c)) coverage.idle(c.id, ecuOf(c), Coverage.UNREAD)
        val r = coverage.report()
        r.lines().forEach(say)
        _report.value = r
        runCatching { reportFile.parentFile?.mkdirs(); reportFile.writeText(coverage.json(r)) }
        onReport()
    }

    /**
     * The drive by the engine's speed: a start (the table's counts from zero when the one before is
     * out), a stop (the other blocks' codes at once: what the stop stored), and [REPORT_MS] after it
     * the table. Whether the start itself was seen (the engine not running before) goes in the table.
     */
    private fun drive(now: Long) {
        val v = rpm()
        // the engine stands (the ignition is on before the start, or it has stopped): every block's codes once
        // now, the ones read by event too; it turns: those are left alone until the next time
        when (events.step(v, now)) {
            DriveEvents.Do.Arm -> {
                for (c in sched.clients) if (c is BlockClient && c !== engineCodes) c.soon(now)
                turns.arm(sched.clients.filterIsInstance<BlockClient>().filter { it.waits && it.present }
                    .sortedBy { c -> Blocks.TURNS.indexOf(c.def.key).let { if (it < 0) Blocks.TURNS.size else it } }.map { it.id })
                requeue()
            }
            DriveEvents.Do.Rest -> for (c in sched.clients) if (c is BlockClient) c.rest()
            DriveEvents.Do.None -> {}
        }
        val r = v ?: return
        val running = r > EngineWatchClient.RUNNING_RPM
        engineStopped = !running
        if (!running) sawStopped = true
        if (running && !ran) {
            ran = true
            if (reportDone) { coverage.start(wall()); reportDone = false }
            coverage.startSeen = sawStopped
            stoppedAt = 0L
        } else if (!running && ran) {
            ran = false
            stoppedAt = now
        }
        if (!reportDone && !ran && stoppedAt != 0L && now - stoppedAt >= (if (events.stands && turns.waiting.isNotEmpty()) 2 * REPORT_MS else REPORT_MS)) report()
    }

    /** The last event ended before [c]'s turn, or its turn has not come yet. */
    private fun unread(c: PollClient) = c.on && c.id in turns.waiting

    /** Why each source that is on is not asked now, once a second, for the table's gaps. */
    private fun idle(off: Boolean) {
        coverage.sources(sched.clients.filter { it !== heater && (it !is BlockClient || it.present) }.map { Triple(it.id, ecuOf(it), it.on) })
        for (c in sched.clients) {
            if (!c.on || c === heater || c is BlockClient && !c.present) continue
            val why = when {
                unread(c) -> Coverage.UNREAD
                off -> Coverage.KEY_OFF
                skip(c.ecu) -> Coverage.TESTER
                c is BlockClient && c.byEvent -> if (events.stood) Coverage.EVENT else Coverage.RAN
                else -> continue
            }
            coverage.idle(c.id, ecuOf(c), why)
        }
    }

    /**
     * The start's marks, once a link session, at the engine's first answer (owner, 2026-12-22: every
     * record began with the engine running): when the board got its power (now less its uptime),
     * the link, the first answer, and whether the engine ran by then. The first frame of the bus is
     * the CAN ring's first record (the board's uptime in it).
     */
    private fun mark(now: Long) {
        if (marked) return
        marked = true
        val w = wall()
        val h = hello()
        val power = h?.let { w - (now - linkAt) - it.upMs }
        val r = rpm()
        fun t(ms: Long) = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT).format(java.util.Date(ms))
        say("start: board power " + (power?.let { t(it) } ?: "?") + " (boot ${h?.boot ?: "?"}, ${h?.reset ?: "?"}), link " + t(w - (now - linkAt)) +
            (h?.let { " (+%.1f s)".format(java.util.Locale.ROOT, it.upMs / 1000.0) } ?: "") + ", first engine answer " + t(w) +
            (power?.let { " (+%.1f s)".format(java.util.Locale.ROOT, (w - it) / 1000.0) } ?: "") + ", rpm then " + (r?.let { "%.0f".format(it) } ?: "?") +
            when { r == null -> ""; r > EngineWatchClient.RUNNING_RPM -> " (the engine already ran: its start is not recorded)"; else -> " (the engine not running yet)" })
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
        // the heater's outputs are the UCH's: its switch
        for (cl in sched.clients) cl.configure(isOn(if (cl === heater) PollConfig.block("uch") else cl.id, c, on), c.interval(cl.id), now, book)
    }

    private fun publish(now: Long) {
        // A block the car does not have (or has no codes to ask) is not a source.
        _sources.value = sched.clients.filter { it !== heater && (it !is BlockClient || it.present) }.map { c ->
            // what it said before is not what the last event found: no "0" of then
            c.view(now).let { v -> if (unread(c)) v.copy(state = "unread", dtc = v.dtc.takeUnless { it == 0 }) else v }
        }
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
            linkAt = now; marked = false
            // another boot of the board: another drive (the one before lost its link before its stop)
            val b = hello()?.boot ?: -1L
            if (b != boot) {
                if (!reportDone) report()
                boot = b; ran = false; sawStopped = false; engineStopped = false; stoppedAt = 0L
                coverage.start(wall()); reportDone = false
                events.newBoot()
            } else events.newLink()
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
        val readsOf = HashMap<String, Long>()
        while (true) {
            var now = clock()
            apply(now)
            for (r in engine.records) {
                r.tick(now)
                if (r.active && skip(engine.ecu)) r.end(now, "a tester has the engine")
            }
            drive(now)
            val off = keyOff()
            // the key went off: nothing more is asked, so the drive's table is told now (the head unit may sleep any moment)
            if (off && !wasKeyOff && !reportDone) report()
            wasKeyOff = off
            if (now - savedAt >= SAVE_MS) saveLive(now)
            if (off) {
                if (now - shownAt >= 1000) idle(true)
                engine.records.forEach { it.end(now, "obd_key_off") }
                // nothing to the car while it sleeps; told as a silent bus every KEY_OFF_TICK_MS
                if (now - keyOffAt >= KEY_OFF_TICK_MS) { keyOffAt = now; quiet(now) }
                if (now - shownAt >= 1000) { publish(now); shownAt = now }
                delay(KEY_OFF_IDLE_MS)
                continue
            }
            val p = sched.next(now)
            if (p == null) {
                if (now - shownAt >= 1000) { idle(false); publish(now); shownAt = now }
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
            if (c is BlockClient && c.byEvent && !c.waits && c.id in turns.waiting) { turns.had(c.id); requeue() }
            // the reads, not the session's own requests (10 C0, 3E 01, 10 81)
            val sid = p.req.bytes.firstOrNull()?.toInt()?.and(0xFF)
            if (sid != 0x10 && sid != 0x3E) {
                if (c !== heater) coverage.asked(c.id, ecuOf(c), r, wall())
                if (r is ua.megaopen.companion.diag.DiagReply.Ok && p.req.tx == EngineWatchClient.TX) mark(now)
            }
            if (c is BlockClient && c.reads != (readsOf.put(c.id, c.reads) ?: 0L)) {
                val recs = c.codes.distinct().map { code ->
                    val st = c.codes.indices.filter { c.codes[it] == code }.map { c.statuses.getOrElse(it) { 0 } }
                    CodeTrack.Rec(code, c.name(code).orEmpty(), st, st.any { CarReads.dtcPresent(it, c.uds) })
                }
                for (e in codeTrack.read(c.id, wall(), recs)) { say(e.line()); _codeEvents.tryEmit(e) }
            }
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
        /** A sun reading older than this is none ([sun]): two of the climate's usual rounds. */
        const val SUN_MAX_MS = 10_000L
        /** The roof's source ([Blocks]). */
        val ROOF = PollConfig.block("roof")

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
        /** The drive's table comes this long after the engine stopped (the stop's record and the blocks' codes first). */
        const val REPORT_MS = 8_000L
        /** The running drive's counts go to the disk this often. */
        const val SAVE_MS = 30_000L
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
