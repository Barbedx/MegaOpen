package ua.megaopen.companion.car.gfx

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.DeviceClass
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Learned
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Presets
import ua.megaopen.carview.gfx.Scenes
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.carview.gfx.Thermal
import ua.megaopen.companion.App
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.car.CarFeed

/**
 * The graphics of every live car view (docs/design/companion-graphics.md §3, §6): the stored
 * config (Settings.gfx), the device class (measured once, Settings.gfxClass), the thermal
 * status, the car's lights (the «Як надворі» scene) and each view's governor ([GfxTuner]) into
 * the params of each view. A view takes them through [View.onParams]; LookApplier puts them on
 * its FilamentCarView (the only place that does).
 *
 * One per process (AppGraph.gfx; [of] for code that has only a Context); everything runs on the main thread (the app's scope, the frame
 * callbacks, the thermal listener). Logs `gfx level= fps= p90= scale= thermal= … backend=` for each live
 * view every [LOG_MS].
 */
class GfxController(private val app: Application, private val graph: AppGraph) {
    val presets: Presets = Presets.load(app.assets)
    val scenes: Scenes = Scenes.load(app.assets)

    private val _thermal = MutableStateFlow(Thermal.NONE)
    /** PowerManager's thermal status (API 29+; [Thermal.NONE] when the unit says nothing). */
    val thermal: StateFlow<Thermal> = _thermal

    private val _deviceClass = MutableStateFlow<DeviceClass.Stored?>(null)
    /** The device's class as stored for this build; null until measured (then Auto stands on «unknown»). */
    val deviceClass: StateFlow<DeviceClass.Stored?> = _deviceClass

    private var config = GfxConfig()
    private val _night = MutableStateFlow(false)
    /** Night for the «Як надворі» scene: the last known lamps ([CarFeed.night]), kept while the board is late or gone. */
    val night: StateFlow<Boolean> = _night
    private val views = ArrayList<View>()
    private var touched: View? = null
    private var probing = false

    /**
     * Debug only (CarActivity's extra `gfxLoad`): ms added to every frame's time, so the
     * governor sees a slow GPU. 0: none.
     */
    var loadMs: Int = 0
        set(v) {
            val n = v.coerceIn(0, 1000)
            if (n == field) return
            Log.i(TAG, "gfx load=$n ms a frame (was $field)")
            field = n
            for (v in views) v.tuner.clearPace()   // frames in time without the load would hide it
        }

    private val fingerprint = Build.FINGERPRINT.orEmpty()

    /** What «Авто» found on this unit (Settings.gfxAuto, of this system build). */
    private var auto = Learned(fingerprint)

    /** The level that held on this kind of surface; null: nothing found yet. */
    fun autoAt(s: Surface): Learned.At? = auto.at(s)

    private val cls: GpuClass get() = _deviceClass.value?.cls ?: GpuClass.UNKNOWN

    /**
     * One car view's handle: [onParams] gets the params whenever they change (and once at
     * once); the view's drawn frames come in through [frame] and [fps] (FrameFeed). [close]
     * when the view is gone for good.
     */
    inner class View internal constructor(val name: String, surface: Surface) {
        internal val tuner = GfxTuner(presets, scenes) { autoAt(it) }
        internal var fpsNow = 0
        internal var lastLog: Long? = null
        internal var drawnOn = surface
        /** The test page's runs: this config instead of the stored one; null: the stored one. */
        internal var forced: GfxConfig? = null

        /** Where the view is: full screen, beside a settings page, a small window (PiP, slot, door window). */
        var surface: Surface = surface
            set(v) {
                if (v == field) return
                val was = field
                field = v
                // the old surface's status no longer speaks for this view (MainActivity's stage moves between full and side)
                if (views.none { it !== this && it.surface == was }) nowBy.getValue(was).value = null
                refresh(this)
            }

        /** Called with the params on every change; set it and it is called at once. */
        var onParams: ((GfxParams) -> Unit)? = null
            set(f) { field = f; f?.invoke(tuner.params) }

        /** Each drawn frame's time, ms (and the test's listener). */
        internal var onFrame: ((Float) -> Unit)? = null

        val params: GfxParams get() = tuner.params

        /** The view's backend (FrameFeed sets it: FilamentCarView.backend); null without a scene. */
        internal var backendOf: (() -> Backend?)? = null
        val backend: Backend? get() = backendOf?.invoke()

        /** The config drawn: [forced], else the stored one. */
        val config: GfxConfig get() = forced ?: this@GfxController.config

        /** The last measured frame's time, ms (the status line while the window has too few for a p90). */
        internal var lastMs: Float? = null

        fun frame(ms: Float) {
            val t = ms + loadMs
            onFrame?.invoke(t)
            lastMs = t
            val wasLive = tuner.live(now())
            val before = tuner.level
            if (tuner.frame(now(), t)) {
                val p90 = tuner.p90()
                val by = if (p90 != null) "p90 ${fmt(p90)}" else "fastest of few ${fmt(tuner.judged())}"
                val budget = tuner.params.budgetMs
                val late = tuner.late
                refresh(this)
                note("gfx $name: level $before → ${tuner.level}/${tuner.maxLevel} ($by ms, budget ${fmt(budget)} ms, fps $fpsNow, late $late)")
            }
            if (!wasLive) refreshAll()   // another view may now go to the small budget
        }

        /** A drawn frame came in time, or [late]. With the debug load on nothing is told: the frame's time alone is judged. */
        fun pace(late: Boolean) { if (loadMs == 0) tuner.pace(now(), late) }

        /** The frames drawn in the last second (for the log line and the test). */
        fun fps(n: Int) { fpsNow = n; onSecond?.invoke(n) }

        /** Each second's frame count (the test's listener). */
        internal var onSecond: ((Int) -> Unit)? = null

        /** The finger is on this view: it keeps its budget while others are live. */
        fun touch() { if (touched !== this) { touched = this; refreshAll() } }

        /** This config for the graphics test; null: back to the stored one. */
        fun force(c: GfxConfig?) { forced = c; refresh(this) }

        fun close() {
            views.remove(this)
            if (touched === this) touched = null
            onParams = null
            if (views.none { it.surface == surface }) nowBy.getValue(surface).value = null
            refreshAll()
        }
    }

    /** The stored backend (the test keeps it while it forces presets and scenes). */
    fun configBackend() = config.backend

    /** A handle for a new car view named [name] (the log's `view=`) on [surface]. */
    fun view(name: String, surface: Surface): View = View(name, surface).also { views += it; refresh(it) }

    init {
        val s = graph.scope
        s.launch {
            graph.settings.values.filter { it.loaded }.map { Triple(it.gfx, it.gfxClass, it.gfxAuto) }.distinctUntilChanged().collect { (g, c, a) ->
                auto = a?.takeIf { it.fingerprint == fingerprint } ?: Learned(fingerprint)
                config = g
                if (c != null && c.validFor(fingerprint)) _deviceClass.value = c else probe(fingerprint)
                refreshAll()
            }
        }
        s.launch {
            graph.car.frames.mapNotNull(CarFeed::night).distinctUntilChanged().collect {
                _night.value = it
                refreshAll()
            }
        }
        if (Build.VERSION.SDK_INT >= 29) listenThermal()
        s.launch {
            var tick = 0L
            while (true) {
                delay(TICK_MS)
                refreshAll()   // a view that stopped drawing no longer holds others to the small budget
                tick += TICK_MS
                if (tick % LOG_MS == 0L) log()
            }
        }
    }

    /** Measures the class once a build (off the main thread) and stores it. */
    private fun probe(fp: String) {
        if (probing) return
        probing = true
        graph.scope.launch {
            val p = withContext(Dispatchers.Default) { DeviceClass.probe(app) }
            val c = DeviceClass.classify(p, presets.classes)
            val stored = DeviceClass.Stored(c, fp, p.renderer)
            note("gfx class=${c.id} gl=\"${p.renderer}\" ram=${p.ramMb} MB lowRam=${p.lowRam}: Auto starts at ${presets.classes.start(c).id}")
            _deviceClass.value = stored
            graph.settings.values.first { it.loaded }
            graph.settings.setGfxClass(stored)
            probing = false
        }
    }

    @RequiresApi(29)
    private fun listenThermal() {
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        _thermal.value = Thermal.of(pm.currentThermalStatus)
        pm.addThermalStatusListener(app.mainExecutor) { st ->
            val t = Thermal.of(st)
            if (t != _thermal.value) {
                Log.i(TAG, "gfx thermal=${t.id} (was ${_thermal.value.id})")
                _thermal.value = t
                refreshAll()
            }
        }
    }

    private fun refreshAll() { for (v in views.toList()) refresh(v) }

    private fun refresh(v: View) {
        val now = now()
        val live = views.filter { it.tuner.live(now) }
        val focus = touched?.takeIf { it in live } ?: live.minByOrNull { it.surface.ordinal }
        val on = GfxTuner.surfaceOf(v.surface, live.any { it !== v }, focused = v === focus || v !in live)
        if (on != v.drawnOn) Log.i(TAG, "gfx ${v.name}: surface ${v.drawnOn.id} → ${on.id}")
        v.drawnOn = on
        if (v.tuner.update(GfxTuner.Inputs(v.config, cls, on, _night.value, _thermal.value))) v.onParams?.invoke(v.tuner.params)
        publish(v, live)
        learn(v)
    }

    /** Keeps what the view's governor found, once it differs from what is stored. The test's runs teach nothing. */
    private fun learn(v: View) {
        val at = v.tuner.found ?: return
        val s = v.tuner.surface
        if (v.forced != null || at == auto.at(s)) return
        note("gfx auto ${if (s == Surface.SMALL) "small" else "full"}: holds ${at.level}/${at.of} (${v.tuner.preset.id})${if (at.pinned) ", pinned" else ""}")
        auto = auto.with(s, at)
        val now = auto
        graph.scope.launch { graph.settings.setGfxAuto(now) }
    }

    /**
     * What a view on one surface draws now, for the graphics pages' status line and «зараз:
     * Висока, клас B»: the params, the preset drawn, the class, the
     * governor's level and top, the thermal status, the frame-time p90.
     */
    data class Now(
        val params: GfxParams,
        val preset: Preset,
        val cls: GpuClass,
        val level: Int,
        val maxLevel: Int,
        val thermal: Thermal,
        /** ms; null with too few frames drawn lately. */
        val p90Ms: Float?,
        /** The last measured frame, ms; null before any. */
        val lastMs: Float?,
        /** The view's name (`main`, `car`, `door`, `test`). */
        val view: String,
        /** The backend the view runs on (Vulkan may have fallen back to GLES); null without a scene. */
        val backend: Backend?,
    )

    private val nowBy = Surface.entries.associateWith { MutableStateFlow<Now?>(null) }

    /**
     * The view on [surface] (its own surface, before the small-window demotion): the live one, else
     * the last updated; null while no view has that surface. Updated on every change and each second.
     */
    fun now(surface: Surface): StateFlow<Now?> = nowBy.getValue(surface)

    private fun publish(v: View, live: List<View>) {
        val f = nowBy.getValue(v.surface)
        // another live view already speaks for this surface
        if (v !in live && live.any { it.surface == v.surface }) return
        f.value = Now(v.tuner.params, v.tuner.preset, cls, v.tuner.level,
            v.tuner.maxLevel, _thermal.value, v.tuner.p90(), v.lastMs, v.name, v.backend)
    }

    private fun note(line: String) {
        Log.i(TAG, line)
        graph.boardLog.say(line)
    }

    // PSS belongs to the process. Views that start drawing at different times share the reading.
    private var pssAt: Long? = null
    private var pssMb = 0L

    private suspend fun log() {
        val lines = ArrayList<String>()
        val now = now()
        for (v in views) if (now - v.tuner.lastFrameAt < LOG_MS) {
            val line = GfxTuner.logLine(v.name, v.tuner, v.fpsNow, v.drawnOn, _thermal.value, v.tuner.preset, loadMs, v.backend)
            Log.i(TAG, line)
            if (v.tuner.live(now) && GfxTuner.logDue(now, v.lastLog)) {
                v.lastLog = now
                lines += line
            }
        }
        if (lines.isEmpty()) return
        if (GfxTuner.logDue(now, pssAt)) {
            pssMb = withContext(Dispatchers.IO) { Debug.getPss() / 1024 }
            pssAt = SystemClock.elapsedRealtime()
        }
        for (line in lines) graph.boardLog.say("$line pss=$pssMb")
    }

    private fun now() = SystemClock.elapsedRealtime()

    private fun fmt(v: Float?) = v?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "-"

    companion object {
        private const val TAG = "MegaOpen"
        private const val TICK_MS = 1_000L
        const val LOG_MS = 5_000L

        /** The process's controller, AppGraph.gfx, for code that has a Context and not the graph. */
        fun of(ctx: Context): GfxController = (ctx.applicationContext as App).graph.gfx
    }
}
