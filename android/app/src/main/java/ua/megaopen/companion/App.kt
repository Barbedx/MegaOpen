package ua.megaopen.companion

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.board.BoardLog
import ua.megaopen.companion.car.CarFeed
import ua.megaopen.companion.car.CarHistory
import ua.megaopen.companion.car.CarPresence
import ua.megaopen.companion.car.SyuCanbus
import ua.megaopen.companion.car.gfx.GfxController
import ua.megaopen.companion.diag.SettingsSnapshot
import ua.megaopen.companion.link.UsbLink
import ua.megaopen.companion.link.UsbSeen
import ua.megaopen.companion.media.BeatSender
import ua.megaopen.companion.media.MediaSender
import ua.megaopen.companion.media.MediaWatch
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.screen.MsBrightness
import ua.megaopen.companion.settings.Settings
import ua.megaopen.companion.ui.overview.Attention
import ua.megaopen.companion.ui.overview.BOARD_GRACE_MS
import ua.megaopen.companion.ui.overview.attention
import ua.megaopen.companion.update.UpdateRunner
import ua.megaopen.companion.update.Updater
import ua.megaopen.companion.voice.Speaker

class App : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}

/**
 * The app's singletons, built once (docs/design/companion-app.md); nothing else creates them.
 * Screens read the flows here and call `settings.set…`; they keep no copies
 * (docs/design/companion-architecture.md §4.1).
 */
class AppGraph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = Settings(app, scope)
    /** The board on USB; in a debug build also the bench's TCP bridge (link/Bench, docs/design/bench-avd.md). */
    val usb = UsbLink(app, scope).also { it.bench = ua.megaopen.companion.link.Bench.load(app) }
    val usbSeen = UsbSeen(app, scope)
    val connection = BoardConnection(scope, usb)
    val media = MediaWatch(app, scope)
    val mediaSender = MediaSender(scope, media, connection)
    val boardLog = BoardLog(scope, connection).also { settings.log = it::say; media.log = it::say; mediaSender.log = it::say }
    /** The music's beat to the board's street screen (Visualizer), run by the service. */
    val beatSender = BeatSender(app, scope, media, connection) { boardLog.say(it) }
    val snapshot = SettingsSnapshot(app, boardLog, settings)
    /** Service › «Мікрофон і голос»: the microphone tests and the voice-assistant snapshot. */
    val voiceDiag = ua.megaopen.companion.voice.VoiceDiag(app, boardLog, scope)
    val brightness = MsBrightness(app, boardLog)
    /** The head unit's own canbus service (com.syu.ms): the CAN view shows what it parsed beside what the board sent. */
    val syu = SyuCanbus(app)

    /**
     * Made-up driving for this process only, whatever the setting says: MainActivity's debug
     * extra `demo` (debug builds only), so the blocks and the car move without a board.
     */
    val demo = MutableStateFlow(false)
    /** The car, one stream for the app: run by the service, read by the scenes, the blocks and the door window. */
    val car = CarFeed(connection.board, { settings.values.value.car.demo || demo.value }, boardLog::say,
        own = { (poller.acPressure()?.let { mapOf(ua.megaopen.companion.car.Sig.AC_PRESS to it) } ?: emptyMap()) + tilt.values() })
    /** The car's tilt by this head unit's accelerometer, run by the service (car/TiltSensor). */
    val tilt: ua.megaopen.companion.car.TiltSensor by lazy { ua.megaopen.companion.car.TiltSensor(app, car, boardLog::say) }
    /** «Яскравість екрана»: the head unit's screen by the light outside and the dash dimmer, run by the service. */
    val screen by lazy {
        ua.megaopen.companion.screen.ScreenBrightness(app, car.frames, here, { settings.values.value.let { it.loaded && it.screenAuto } }, { poller.sun() }, boardLog::say)
            .also { s -> snapshot.quiet = { k, v -> k == android.provider.Settings.System.SCREEN_BRIGHTNESS && v.toIntOrNull()?.let(s::ours) == true } }
    }
    /** The last 15 s of every measure (car/Measures), for the graphs: the service adds a sample every 100 ms. */
    val history = CarHistory()
    /** The app's own tyre check (itpms/), run by the service, shown by the tyres block. */
    val tyres = MutableStateFlow<ua.megaopen.companion.itpms.ItpmsAuto.View?>(null)
    /** Who shows the car now (MainActivity's scene, CarActivity): the door window's «Auto» stays away while any does. */
    val presence = CarPresence()
    /**
     * The graphics of every live car view (config, device class, governors, thermal) and what each
     * surface draws now ([GfxController.now]); built on first use (the first car view or graphics page).
     */
    val gfx: GfxController by lazy { GfxController(app, this) }
    /** Every permission's state and how to ask for it; MainActivity refreshes it in onResume. */
    val permissions = Permissions(app)
    val updater = Updater(app)
    /** The update off the screen: survives leaving the Updates page. */
    val update = UpdateRunner(app, scope, settings, connection, updater, permissions).also { it.startAuto(boardLog::say) }
    /** «Хмара»: the GitHub token, the repository, the switches; every file to GitHub goes through it (cloud/Cloud). */
    val cloud = ua.megaopen.companion.cloud.Cloud(app)
    /** Files on their way to GitHub, kept in the app first (cloud/Outbox). */
    val outbox = ua.megaopen.companion.cloud.Outbox(java.io.File(app.filesDir, "cloud-out"), scope, cloud, boardLog::say)
        .also { it.start() }
    /**
     * The app's own log to GitHub (cloud/HuLog), under this head unit's folder, board or none:
     * every line [boardLog] is given, plus the USB, link, network and cloud events (HuEvents).
     */
    val huLog = ua.megaopen.companion.cloud.HuLog(java.io.File(app.filesDir, "hu-log"), outbox,
        ua.megaopen.companion.cloud.HuEvents.device(app, cloud))
        .also { l ->
            boardLog.tee = l::line
            boardLog.hello = { "companion ${BuildConfig.VERSION_NAME}; its log: ${l.device}/" + ua.megaopen.companion.cloud.HuLog.remote(l.run, ua.megaopen.companion.cloud.HuLog.runTime(l.run), 0).substringBeforeLast('/') }
            l.start(scope)
        }
    private val _here = MutableStateFlow<ua.megaopen.companion.map.Here?>(null)
    /** Where the car is, for the street map: every fix of the track's receiver, in memory only. */
    val here: StateFlow<ua.megaopen.companion.map.Here?> = _here
    private fun demoOn() = settings.values.value.car.demo || demo.value
    init {
        // the demo drives on the map too
        scope.launch {
            combine(settings.values, demo) { s, d -> s.car.demo || d }.distinctUntilChanged().collectLatest { on ->
                if (!on) return@collectLatest
                ua.megaopen.companion.map.DemoDrive().run(_here) { (car.frames.value?.state?.speedKmh ?: 0f) / 3.6f }
            }
        }
    }
    /** The street map's file on this head unit (map/MapFile). */
    val mapFile = ua.megaopen.companion.map.MapFile(app, scope, boardLog::say)

    /** The road under the car and the houses round it, for the 3D world. */
    val place by lazy { ua.megaopen.companion.map.places(here, mapFile.state, scope, boardLog::say) }
    /** The GPS track next to [huLog]'s run (gps/GpsTrack), while the location permission is granted. */
    val gpsTrack = ua.megaopen.companion.gps.GpsTrack(java.io.File(app.filesDir, "hu-gps"), outbox, huLog.device, huLog.run)
        .also { t ->
            t.start(scope)
            ua.megaopen.companion.gps.GpsRecorder(app, t, boardLog::say) { f -> if (!demoOn()) _here.value = ua.megaopen.companion.map.Here.of(f, _here.value) }
                .start(scope, permissions.status.map { it.has(Permissions.Kind.Location) })
        }
    /** The board's page in the logs repository: LATEST.md, the drive's map, charts and journal (latest/LatestPublisher). */
    val latest = run {
        val words = try {
            app.resources.openRawResource(ua.megaopen.companion.R.raw.board_words).bufferedReader().use { it.readText() }
                .let { org.json.JSONObject(it) }.let { o -> o.keys().asSequence().associateWith { o.optString(it) } }
        } catch (_: Exception) { emptyMap() }
        val texts = ua.megaopen.companion.latest.Texts(app.resources.configuration.locales[0].language in setOf("uk", "ru"))
        ua.megaopen.companion.latest.LatestPublisher(java.io.File(app.filesDir, "latest"), connection.board, usb.mo, connection.alerts, { poller.misfires },
            { poller.engineCodes.current() }, { poller.otherCodes() },
            outbox, huLog.device, huLog.run, ua.megaopen.companion.latest.Render(texts, words), texts, boardLog::say,
            driveEnded = { huLog.flushSoon(0); scope.launch { gpsTrack.flush() } },
            codeEvents = { poller.codeEvents },
            source = { id -> texts.source(id, carBlocks.get()?.entries?.firstOrNull { (tx, _) ->
                ua.megaopen.companion.diag.poll.Blocks.ALL.any { it.tx == tx && ua.megaopen.companion.diag.poll.PollConfig.block(it.key) == id } }?.value?.title) },
            coverage = { poller.report.value })
            .also { p -> gpsTrack.onKept = p::fix }
    }
    /** The board's USB landing page: that LATEST.md while this app has a token for a private repository (latest/UsbPagePublisher). */
    val usbPage = ua.megaopen.companion.latest.UsbPagePublisher(usb.mo, connection.board, cloud, boardLog::say).also { it.start(scope) }
    /** The app's CAN record (capture/CanCapture): the board's CAN ring, the live stream, the holes. */
    val capture = ua.megaopen.companion.capture.CanCapture(java.io.File(app.filesDir, "captures"), boardLog::say)
    /** The board's last words, log and CAN rings and blackbox, pulled on each session (cloud/BoardLogs). */
    val boardLogs = ua.megaopen.companion.cloud.BoardLogs(java.io.File(app.filesDir, "rings"), cloud, outbox, boardLog::say, capture,
        keyOff = { car.frames.value?.takeIf { it.source == "board" }?.let { ua.megaopen.companion.car.Sig.keyOff(it.values) } ?: false },
        engineRuns = { (car.frames.value?.takeIf { it.source == "board" }?.values?.get(ua.megaopen.companion.car.Sig.RPM) ?: 0.0) > ua.megaopen.companion.diag.poll.EngineWatchClient.RUNNING_RPM })
        .also { it.start(scope, usb.mo); capture.start(scope, usb.mo) }
    /** The app file to GitHub and back (cloud/AppSync). */
    val appSync = ua.megaopen.companion.cloud.AppSync(app, scope, settings, cloud, boardLog::say).also { it.start() }
    /** The board's settings to GitHub and back (cloud/BoardSync). */
    val boardSync = ua.megaopen.companion.cloud.BoardSync(connection.board, cloud, boardLog::say).also { it.start(scope) }
    /** «Тест графіки» to the cloud (car/gfx/GfxUpload, through the Outbox). */
    val gfxUpload = ua.megaopen.companion.car.gfx.GfxUpload(scope, outbox, cloud, boardLog::say)
        .also { u -> scope.launch(kotlinx.coroutines.Dispatchers.IO) { ua.megaopen.companion.car.gfx.GfxTest.recover(app, u) } }
    /** The car journal (journal/CarJournal): refuels, oil, services; found by the service's frames, sent through the Outbox. */
    val journal = ua.megaopen.companion.journal.CarJournal(app, scope, outbox, cloud, boardLog::say).also { it.start() }
    /** «Маршрут з телефону» (route/ShareRoute): run by the service, shown by its Settings page. */
    val route = ua.megaopen.companion.route.ShareRoute(app, settings, boardLog::say)
    /** The board's API for the diagnostic clients: `X-MegaOpen: 1` on every call, over the USB link. */
    val boardCall = ua.megaopen.companion.diag.BoardCall { method, path, body ->
        val b = connection.board.value ?: throw java.io.IOException("no link")
        b.request(method, path,
            if (body != null) mapOf("X-MegaOpen" to "1", "Content-Type" to "application/json") else mapOf("X-MegaOpen" to "1"),
            body?.toByteArray(), 5_000L)
    }
    /** The USB session that is up, protocol 3: the diagnostic port, the ELM pipe and the poller ride it. */
    val moUp: StateFlow<ua.megaopen.companion.link.MoUp?> = usb.mo
    /** The knobs and rings over the MO link (board/KnobLink): the app's own knob actions, the rings for alerts. */
    val knobs = ua.megaopen.companion.board.KnobLink(moUp.map { it?.session }, boardLog::say)
    /** The app's one diagnostic port (DIAG_REQ, one request in flight): the poller and «Діагностика». */
    val diagPort = ua.megaopen.companion.diag.MoDiagPort { moUp.value?.session }
    /** Who has the bus in the app (diag/DiagArbiter): the «Діагностика» tab or an ELM app as the tester, the poller in the gaps. */
    val arbiter = ua.megaopen.companion.diag.DiagArbiter(diagPort)
    /** «OBD-міст» (diag/ElmPipe): the head unit's ELM apps to the board's ELM channel, run by the service. */
    val obd = ua.megaopen.companion.diag.ElmPipe({
        moUp.value?.session?.let { s -> ua.megaopen.companion.diag.MoElmChannel(s, moUp.map { it?.session }) }
    }, boardLog::say, arbiter)
    /** The values read constantly («Читати постійно» in «Діагностика»), the app's own (ddt/WatchStore). */
    val watchStore = ua.megaopen.companion.ddt.WatchStore(java.io.File(app.filesDir, "ddt-watch.json"))
    /** «Діагностика» (diag/RenScanHost): what RenScan's page gets from the app; the car it scanned in car.json. */
    val renscan = ua.megaopen.companion.diag.RenScanHost(arbiter, boardCall, { moUp.value != null },
        java.io.File(app.filesDir, ua.megaopen.companion.diag.CarFile.NAME), obd::kick, watchStore,
        watchOn = { scope.launch { settings.setPollOn(ua.megaopen.companion.diag.poll.PollConfig.DDT_WATCH, true) } }, say = boardLog::say,
        // the page's own words are Ukrainian, whatever the app's language
        describe = { tx, b -> ua.megaopen.companion.diag.FaultWords.describe(tx, b, { ddtCodes.name(tx, it) }, ddtCodes.request(tx), poller.engineStopped, uk = true) },
        syncDir = { dir ->
            runCatching {
                val fd = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
                try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
            }.onFailure { boardLog.say("renscan: the folder is not synced: ${it.message}") }
        })
    /** «Тест протитуманок» (diag/FogTest): on the app's scope, so leaving the page or a dark screen does not end it. */
    val fogTest = ua.megaopen.companion.diag.FogTest(scope, arbiter, boardCall,
        link = { moUp.value?.let { ua.megaopen.companion.diag.MoFogLink(it, liveOn = { capture.view.value.switches.live }) } },
        car = { car.frames.value?.takeIf { it.source == "board" }?.values ?: emptyMap() },
        awake = { on ->
            if (on) wake.acquire(ua.megaopen.companion.diag.FogTest.AWAKE_MS) else if (wake.isHeld) wake.release()
        }, say = boardLog::say, switched = java.io.File(app.filesDir, "fog-adapter"))
        .also { f -> scope.launch { f.putBack(moUp.map { it?.hello?.takeIf { h -> !h.recovery }?.name }) } }
    private val wake by lazy {
        (app.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "MegaOpen:fog").apply { setReferenceCounted(false) }
    }
    /** The car as RenScan scanned it (diag/CarFile): the poller's blocks, their faults requests, the codes' names. */
    val carBlocks = ua.megaopen.companion.diag.CarBlocks(java.io.File(app.filesDir, ua.megaopen.companion.diag.CarFile.NAME))
    /** The DDT database's X84 subset (assets/ddt): the poller's reads and the engine's code names, opened on the first use. */
    val ddt by lazy { ua.megaopen.companion.ddt.DdtStore { app.assets.open(ua.megaopen.companion.ddt.Ddt.ASSET) } }
    /** The codes' names by the blocks' DDT files (diag/DdtCodes): those pyren's base has not. */
    private val ddtCodes = ua.megaopen.companion.diag.DdtCodes { ddt.ecu(it) }
    /** The climate's and the UCH's of them (ddt/DdtReads): kept once read, asked again after a failure. */
    private val ddtReads = ua.megaopen.companion.ddt.DdtReads(boardLog::say) { ddt.ecu(it) }
    /** The roof's codes, modes and conditions in the app's language (diag/poll/Roof). */
    val roofText = ua.megaopen.companion.diag.poll.RoofText(app.resources.configuration.locales[0].language in setOf("uk", "ru"))
    /** The poller (diag/poll/Poller): the ECU reads, run by the service. */
    val poller: ua.megaopen.companion.diag.poll.Poller by lazy {
        ua.megaopen.companion.diag.poll.Poller(arbiter.poller, java.io.File(app.filesDir, "poll.json"),
            engineReads = { ddt.ecu(ua.megaopen.companion.ddt.DdtIdent.CAR.first { it.id == "engine" }.file)?.reads ?: emptyList() },
            keyOff = { car.frames.value?.takeIf { it.source == "board" }?.let { ua.megaopen.companion.car.Sig.keyOff(it.values) } ?: false },
            dtcName = ddtCodes::name, watchRows = watchStore::rows, say = boardLog::say, record = { huLog.line(it) },
            climateReads = ddtReads::climate,
            uchReads = ddtReads::uch,
            pollOn = { settings.values.value.pollOn },
            setPollOn = { id, on -> scope.launch { settings.setPollOn(id, on) } },
            ids = { settings.values.value.ids },
            settingsLoaded = { settings.values.value.loaded },
            carBlocks = carBlocks::get,
            rpm = { car.frames.value?.takeIf { it.source == "board" }?.values?.get(ua.megaopen.companion.car.Sig.RPM) },
            // on the move the engine's record goes on beside «Діагностика» (DiagArbiter.skip)
            skip = { ecu -> arbiter.skip(ecu, moving = car.frames.value?.let { f -> f.source == "board" && (f.values[ua.megaopen.companion.car.Sig.SPEED] ?: 0.0) >= 1.0 } ?: false) },
            hello = { moUp.value?.hello },
            onReport = { huLog.flushSoon(0) },
            roofFile = ddtReads::roof, roofText = roofText,
            coolant = { car.frames.value?.takeIf { it.source == "board" }?.values?.get(ua.megaopen.companion.car.Sig.ENG_TEMP) },
            heaterW = { car.frames.value?.takeIf { it.source == "board" }?.values?.get(ua.megaopen.companion.car.Sig.HEATER_W) })
    }
    val speaker by lazy { Speaker(app) }

    /**
     * The overview's action line: the most important problem, or null ([attention]). A board
     * problem shows only once it has lasted [BOARD_GRACE_MS] (connecting is not a problem).
     */
    @OptIn(FlowPreview::class)
    val attention: StateFlow<Attention?> =
        combine(connection.state, permissions.status, settings.values, update.state,
            combine(media.now.map { it?.playing == true }, journal.entries.map { l -> l.any { it.status == ua.megaopen.companion.journal.Status.Pending } },
                cloud.state.map { it.config.hasToken }) { a, b, t -> Triple(a, b, t) },
            renscan.scanned,
            poller.sources.map { l ->
                ua.megaopen.companion.ui.overview.blockFaults(l,
                    // the engine's lamp (0x551: 1 on, 2 blinking; 3 the start's lamp test)
                    lamp = car.frames.value?.takeIf { it.source == "board" }?.values?.get("mil").let { it == 1.0 || it == 2.0 },
                    uk = roofText.uk)
            }.distinctUntilChanged(),
        ) { v ->
            @Suppress("UNCHECKED_CAST") val t = v[4] as Triple<Boolean, Boolean, Boolean>
            attention(v[0] as ua.megaopen.companion.board.BoardConnection.State, v[1] as ua.megaopen.companion.perm.Permissions.Status,
                v[2] as ua.megaopen.companion.settings.Settings.Values, v[3] as ua.megaopen.companion.update.UpdateState,
                t.first, t.second, t.third, v[5] as Boolean, v[6] as ua.megaopen.companion.ui.overview.BlockFaults?)
        }
            .distinctUntilChanged()
            .debounce { a -> if (a?.kind == Attention.Kind.NoBoard) BOARD_GRACE_MS else 0L }
            .stateIn(scope, SharingStarted.Eagerly, null)

    private val _lastSaid = MutableStateFlow("")
    /** What the voice said last, for the home screen. */
    val lastSaid: StateFlow<String> = _lastSaid
    fun said(text: String) { _lastSaid.value = text }

    /** How the menu was last opened (MainActivity: slot or full screen, the window's figures), said to each board. */
    @Volatile var slotLine: String = ""

    init {
        // Started here, not where it is built: its misfires read [poller], declared after it
        // (started in its initialiser it throws an NPE on the lazy's null delegate).
        latest.start(scope)
        // The app's own log from the start, with or without the service: USB comings and goings too.
        ua.megaopen.companion.cloud.HuEvents.start(app, scope, huLog, cloud, outbox, usbSeen, usb, connection, moUp)
        usbSeen.start()
        // the own update check's offer as a notification too: seen over the car screen and other apps
        ua.megaopen.companion.update.UpdateNotice.start(app, scope, update.offer)
        // The first way in to the board of this run: what changed in the head unit's settings
        // since the last run (its changes while the app runs are said as they come, and what the
        // head unit is, once a run, by HuEvents); the window's slot at each connection.
        scope.launch {
            var first = true
            connection.board.filterNotNull().collect {
                slotLine.takeIf { it.isNotEmpty() }?.let(boardLog::say)
                if (first) { first = false; withContext(Dispatchers.IO) { snapshot.onConnect() } }
            }
        }
    }
}
