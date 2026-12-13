package ua.megaopen.carview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import com.google.android.filament.SwapChain
import com.google.android.filament.android.DisplayHelper
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.Gltfio
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Scenes
import kotlin.math.pow

/**
 * The 3D car, on Filament. No data source of its own: the host calls [set] with a
 * [CarState] whenever it has news, from any source. Overlays (icons, figures)
 * are the host's views on top of this one.
 *
 *     val car = FilamentCarView(context)
 *     car.set(CarState(speedKmh = 50f, doors = setOf(Door.FL)))
 *     car.paint(Color.rgb(32, 64, 122), Finish.METALLIC)
 *     car.gfx = Resolve.resolve(presets, scenes, config, cls, Surface.FULL)   // graphics (carview/gfx)
 *
 * Renders only while something moves (speed, a door, a blink, a finger), at
 * most [GfxParams.fps] frames a second; still frames cost nothing.
 */
/** Frames drawn after a new surface or size: the first few can land before the TextureView shows them. */
private const val SETTLE_FRAMES = 30

class FilamentCarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    /** Only the car, on a transparent background (no road, sky or fog): set before the view is attached. */
    var carOnly: Boolean = false

    /** The car shown ([CarModel.load]); set before the view is attached, or call [reload]. */
    var model: CarModel = CarModel.load(context.assets, "estate")

    /**
     * The graphics of this view ([ua.megaopen.carview.gfx.Resolve]); the default is «Середня» in
     * the studio. Live, no rebuild (G1 keeps every key so but the backend).
     */
    var gfx: GfxParams = GfxParams()
        set(v) { if (v == field) return; field = v; scene?.apply(v); wake() }

    /** Frames drawn in the last second, each second while drawing. */
    var onFps: ((Int) -> Unit)? = null

    /** Called with an error message when the scene cannot be built. */
    var onError: ((String) -> Unit)? = null

    /** A single tap on the car (not a drag or the double tap that resets the view); null: ignored. */
    var onTap: (() -> Unit)? = null

    // A TextureView, not a SurfaceView: it draws inside the window, so the host's
    // views on top (Compose included) and PiP need nothing special.
    private var surface = TextureView(context)
    private val ui = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
    private val display = DisplayHelper(context)
    private var scene: CarScene? = null
    private var swap: SwapChain? = null
    private val orbit = Orbit()

    @Volatile private var state = CarState()
    private var paint: Triple<Int, Finish, Int>? = Triple(Color.rgb(235, 236, 238), Finish.METALLIC, Color.rgb(190, 192, 196))
    private var tints = LampTint.WARM to LampTint.WARM

    private var running = false
    private var lastFrameNs = 0L
    private var t = 0.0
    private var wakeFrames = 3
    private var fpsCount = 0
    private var fpsSince = 0L
    private var skipped = 0

    init {
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        ui.renderCallback = object : UiHelper.RendererCallback {
            override fun onNativeWindowChanged(s: Surface) {
                val sc = scene ?: return
                swap?.let { sc.engine.destroySwapChain(it) }
                swap = sc.engine.createSwapChain(s, ui.swapChainFlags)
                surface.display?.let { display.attach(sc.renderer, it) }
                wakeFrames = SETTLE_FRAMES
            }

            override fun onDetachedFromSurface() {
                display.detach()
                val sc = scene ?: return
                swap?.let { sc.engine.destroySwapChain(it); sc.engine.flushAndWait() }
                swap = null
            }

            override fun onResized(w: Int, h: Int) {
                scene?.resize(w, h)
                wakeFrames = SETTLE_FRAMES
            }
        }
    }

    /** The car's news. Cheap: call it as often as the source gives data. */
    fun set(s: CarState) {
        if (s == state) return
        state = s
        wake()
    }

    fun paint(color: Int, finish: Finish = Finish.METALLIC, rims: Int = android.graphics.Color.rgb(190, 192, 196)) {
        paint = Triple(color, finish, rims)
        applyLook()
    }

    fun lampTint(head: LampTint, position: LampTint = head) {
        tints = head to position
        applyLook()
    }

    private var plate: Plate? = null
    private var roadId: String? = null

    /** The road's look while driving: a style id of models.json "scene.roadStyles" ("A".."D"; null: the default). */
    fun road(style: String?) {
        roadId = style
        applyLook()
    }

    /** The number plates' text (the bodies with plates: the CC). */
    fun plate(p: Plate) {
        if (p == plate) return
        plate = p
        applyLook()
    }

    fun resetView() { orbit.reset(); wake() }

    /** The camera around the car: [yawDeg] 0 = from the front, 180 = from behind, 270 = from the left. */
    fun lookFrom(yawDeg: Float, pitchDeg: Float, distance: Float) { orbit.set(yawDeg, pitchDeg, distance); wake() }

    /** Builds the scene again (after [model] changed). */
    fun reload() {
        if (scene == null) return
        stopScene()
        // a new TextureView: the old one's surface stays tied to the destroyed engine and stays black
        removeView(surface)
        surface = TextureView(context)
        addView(surface, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        startScene()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startScene()
    }

    override fun onDetachedFromWindow() {
        stopScene()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startLoop() else stopLoop()
    }

    private fun startScene() {
        if (scene != null) return
        try {
            Gltfio.init()
            scene = CarScene(context.assets, model, scenes(context.assets)[gfx.scene]).also { it.apply(gfx); it.carOnly(carOnly) }
            ui.isOpaque = !carOnly
            surface.isOpaque = !carOnly
            applyLook()
            ui.attachTo(surface)
            startLoop()
        } catch (e: Throwable) {
            scene = null
            onError?.invoke(e.message ?: e.toString())
        }
    }

    private fun stopScene() {
        stopLoop()
        ui.detach()
        scene?.destroy()
        scene = null
        swap = null
    }

    private fun applyLook() {
        val sc = scene ?: return
        paint?.let { (c, f, r) ->
            sc.paint(lin(Color.red(c)), lin(Color.green(c)), lin(Color.blue(c)), f)
            sc.rims(lin(Color.red(r)), lin(Color.green(r)), lin(Color.blue(r)))
        }
        sc.lampTint(tints.first, tints.second)
        plate?.let { sc.plate(Plate.render(it)) }
        sc.road(CarModel.roadStyle(roadId))
        wake()
    }

    private fun lin(c: Int): Float = (c / 255f).pow(2.2f)

    private fun wake() { wakeFrames = 3 }

    // --- the loop ---
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!running) return
            Choreographer.getInstance().postFrameCallback(this)
            val sc = scene ?: return
            val minNs = 1_000_000_000L / gfx.fps - 2_000_000L
            if (lastFrameNs != 0L && now - lastFrameNs < minNs) return
            val dt = if (lastFrameNs == 0L) 0f else ((now - lastFrameNs) / 1e9f).coerceAtMost(0.1f)
            lastFrameNs = now
            t += dt
            val moving = sc.step(state, dt, t)
            if (moving) wakeFrames = 2
            if (wakeFrames <= 0) return
            sc.look(orbit.eye(model.center), orbit.offset())
            val s = swap ?: return
            // A frame Filament skips (beginFrame false: the GPU is behind, the
            // surface is new) does not count: the view stays awake until drawn.
                        // 0: no vsync time, so Filament's pacing never skips the frame (it did
            // skip every one on the emulator with the Choreographer's time).
            val began = ui.isReadyToRender && sc.renderer.beginFrame(s, 0L)
            if (began) {
                sc.renderer.render(sc.view)
                sc.renderer.endFrame()
                fpsCount++
                wakeFrames--
                skipped = 0
            } else {
                // Skipped (the GPU is behind): push the queued work, else a still
                // scene never gets the fence it waits for and stays unpainted. Seen
                // on the emulator's first start: skips for good unless we wait once.
                if (++skipped >= 10) { sc.engine.flushAndWait(); skipped = 0 } else sc.engine.flush()
            }
            if (now - fpsSince >= 1_000_000_000L) {
                onFps?.invoke(fpsCount)
                fpsCount = 0; fpsSince = now
            }
        }
    }

    /**
     * Out of sight on purpose (the door window parked at 1 x 1 px, alpha 0): no
     * frames at all, though the window system still calls the view visible.
     * The loop ran there for the whole drive otherwise (audit 2026-12-12).
     */
    var paused = false
        set(v) {
            field = v
            if (v) stopLoop() else if (isAttachedToWindow && windowVisibility == VISIBLE) startLoop()
        }

    private fun startLoop() {
        if (running || scene == null || paused) return
        running = true; lastFrameNs = 0L; wake()
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun stopLoop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(frame)
    }

    // --- touch: drag turns, pinch zooms, double tap resets ---
    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { orbit.zoom(d.scaleFactor); wake(); return true }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e2.pointerCount > 1) return false
            orbit.drag(-dx, dy, width); wake(); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean { resetView(); return true }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap?.invoke(); return onTap != null }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scale.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = true

    private companion object {
        /** scenes.json, read once a process. */
        @Volatile var sceneTable: Scenes? = null
        fun scenes(a: android.content.res.AssetManager): Scenes = sceneTable ?: Scenes.load(a).also { sceneTable = it }
    }
}
