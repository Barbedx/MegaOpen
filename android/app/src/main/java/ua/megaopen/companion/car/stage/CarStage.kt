package ua.megaopen.companion.car.stage

import android.annotation.SuppressLint
import android.util.Log
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ua.megaopen.carview.CarModel
import ua.megaopen.carview.CarState
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.car.gfx.FrameFeed
import ua.megaopen.companion.car.gfx.GfxController

/**
 * One activity's 3D car (architecture §3.3, §5.1): the [FilamentCarView] and everything that
 * drives it: the model, the look (the settings' `car`, applied part by part through
 * [LookApplier]: colour, lamps, plate and road live, a new body rebuilds the model), its
 * graphics (a [GfxController.View]: the params on every change, the frames back for the
 * governor, the [surface] it is drawn on), the frames (`graph.car.frames`, while the activity
 * is started) and the CC's roof swap behind a veil.
 * MainActivity has one (its shell moves it between the pages, [CarStageView]), CarActivity
 * another (its own task, for PiP).
 *
 * The view is built once the stored look is read ([view] null until then). Each start of its
 * scene (the engine and the model built: on attach, or a rebuild) is logged
 * `stage <name>: startScene #n (…)`, so the log shows that moving between the pages does not
 * rebuild it. [paused] stops its drawing loop while it has no place on the page; off screen
 * (the activity stopped) the view stops by itself.
 */
class CarStage(private val activity: ComponentActivity, private val graph: AppGraph, private val name: String) {
    private val assets = activity.assets
    private val scope = activity.lifecycleScope

    private val _view = MutableStateFlow<FilamentCarView?>(null)
    /** The car view; null until the stored look is read. */
    val view: StateFlow<FilamentCarView?> = _view

    private val _look = MutableStateFlow<CarLook?>(null)
    /** The look on the view now. */
    val look: StateFlow<CarLook?> = _look

    private val _error = MutableStateFlow("")
    /** The scene's error (it could not be built), or "". */
    val error: StateFlow<String> = _error

    private val _fps = MutableStateFlow(0)
    /** Frames drawn in the last second. */
    val fps: StateFlow<Int> = _fps

    private val _veil = MutableStateFlow(0f)
    /** The dip to black over the car while its model is swapped (0 none … 1 black). */
    val veil: StateFlow<Float> = _veil

    private var clearTop = 0f
    private var clearBottom = 0f
    private var clearRight = 0f
    private var tap: (() -> Unit)? = null
    private var starts = 0
    private var paused = false
    /** The CC model on screen: roof up (the sedan) or stowed; a CC view starts stowed. */
    private var roofUpShown = false
    private var roofJob: Job? = null

    /** This view's graphics: the params from GfxController, its frames back to the governor. */
    private val graphics = graph.gfx.view(name, Surface.FULL).apply {
        onParams = { p -> _view.value?.let { LookApplier.gfx(it, p) } }
    }

    init {
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) { graphics.close() }
        })
        scope.launch {
            graph.settings.values.filter { it.loaded }.map { it.car }.distinctUntilChanged().collect { take(it) }
        }
        scope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.car.frames.filterNotNull().collect { f ->
                    _view.value?.set(f.state)
                    roof(f.state.roofUp)
                }
            }
        }
        scope.launch { activity.repeatOnLifecycle(Lifecycle.State.STARTED) { graph.place.collect { _view.value?.place = it } } }
    }

    /** Back to the default view of the car. */
    fun resetView() { _view.value?.resetView() }

    /**
     * The compact overview's boxes over the scene reach [top] of its height down from the top,
     * [bottom] up from the bottom and [right] of its width in from the right: the car is drawn
     * inside them (FilamentCarView.clearTop), so they never cover it; all 0: none.
     */
    fun clear(top: Float, bottom: Float, right: Float = 0f) {
        if (top == clearTop && bottom == clearBottom && right == clearRight) return
        Log.i(TAG, "stage $name: clear top=%.2f bottom=%.2f right=%.2f".format(top, bottom, right))
        clearTop = top; clearBottom = bottom; clearRight = right
        _view.value?.let { it.clearTop = top; it.clearBottom = bottom; it.clearRight = right }
    }

    /** A single tap on the car calls [f]; null: taps ignored. */
    fun onTap(f: (() -> Unit)?) {
        tap = f
        _view.value?.onTap = f
    }

    /** No place on the page: no frames ([FilamentCarView.paused]); the scene is kept. */
    fun pause(p: Boolean) {
        paused = p
        _view.value?.paused = p
    }

    /**
     * Where the view is drawn: [Surface.FULL] (the overview, «Машинка», CarActivity full
     * screen), [Surface.SIDE] (beside a settings page), [Surface.SMALL] (PiP, the launcher's
     * slot, a split screen). The graphics follow it (§3 «Бюджет малих вікон»).
     */
    fun surface(s: Surface) { graphics.surface = s }

    /** Shows [s] at once (the car by hand; the frames carry it too, via CarFeed.manual). */
    fun show(s: CarState) { _view.value?.set(s) }

    /** The camera ([FilamentCarView.lookFrom]): the debug extra `view`. */
    fun lookFrom(yaw: Float, pitch: Float, distance: Float) { _view.value?.lookFrom(yaw, pitch, distance) }

    private fun take(l: CarLook) {
        val parts = LookApplier.diff(_look.value, l)
        _look.value = l
        val v = _view.value ?: return build(l)
        if (LookApplier.Part.Model in parts) {
            roofJob?.cancel()
            _veil.value = 0f
            roofUpShown = false
            v.model = CarModel.load(assets, l.body)
            rebuild(v, "body ${l.body}")
        }
        LookApplier.apply(v, l, assets, graphics.params, parts)
    }

    @SuppressLint("ClickableViewAccessibility")   // the listener only watches; the view handles the touch
    private fun build(l: CarLook) {
        val v = FilamentCarView(activity).apply {
            model = CarModel.load(assets, l.body)
            FrameFeed.attach(this, graphics) { _fps.value = it }
            // the finger on this view: it keeps its budget while other views are live (FilamentCarView still gets the touch)
            setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) graphics.touch(); false }
            onError = { _error.value = it; Log.w(TAG, "stage $name: 3D error: $it") }
            // into the app's own log too (hu-…/run-…): the DUDU's scene build time on the main thread
            onBuilt = { ms ->
                val line = "stage $name: scene built in $ms ms on the main thread (${backend ?: "?"})"
                Log.i(TAG, line); graph.boardLog.say(line)
            }
            onTap = tap
            clearTop = this@CarStage.clearTop
            clearBottom = this@CarStage.clearBottom
            clearRight = this@CarStage.clearRight
            paused = this@CarStage.paused
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { Log.i(TAG, "stage $name: startScene #${++starts} (attached)") }
                override fun onViewDetachedFromWindow(v: View) { Log.i(TAG, "stage $name: scene stopped (detached)") }
            })
        }
        LookApplier.apply(v, l, assets, graphics.params)
        graph.car.frames.value?.let { v.set(it.state) }
        v.place = graph.place.value
        _view.value = v
    }

    /** The scene built again with the view's model (only a scene that is up: else the next attach builds it). */
    private fun rebuild(v: FilamentCarView, why: String) {
        if (!v.isAttachedToWindow) return
        Log.i(TAG, "stage $name: startScene #${++starts} (rebuild: $why)")
        v.reload()
    }

    /**
     * The CC whose roof does not fold in the view: the model follows the roof (the sedan with its
     * roof up, the CC stowed), behind a dip to black. The bought CC folds its roof itself (its
     * model has roof steps): no swap.
     */
    private fun roof(up: Boolean?) {
        val v = _view.value ?: return
        if (_look.value?.body != "cc" || v.model.roof.isNotEmpty() || up == null || up == roofUpShown) return
        if (roofJob?.isActive == true) return
        roofJob = scope.launch {
            fade(0f, 1f, 220)
            roofUpShown = up
            v.model = CarModel.load(assets, if (up) "sedan" else "cc_open")
            rebuild(v, if (up) "roof up" else "roof down")
            delay(250)
            fade(1f, 0f, 350)
            // the roof moved again meanwhile
            graph.car.frames.value?.state?.roofUp?.let { if (it != roofUpShown) roof(it) }
        }
    }

    private suspend fun fade(from: Float, to: Float, ms: Int) {
        val steps = (ms / FRAME_MS).coerceAtLeast(1)
        for (i in 1..steps) {
            _veil.value = from + (to - from) * i / steps
            delay(FRAME_MS.toLong())
        }
    }

    private companion object {
        const val TAG = "MegaOpen"
        const val FRAME_MS = 16
    }
}

/** MainActivity's stage, for the screens that drive it (the «Машинка» section's reset button). */
val LocalCarStage = staticCompositionLocalOf<CarStage?> { null }
