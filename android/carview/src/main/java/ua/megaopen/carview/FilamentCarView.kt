package ua.megaopen.carview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.util.Log
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import com.google.android.filament.Engine
import com.google.android.filament.Fence
import com.google.android.filament.SwapChain
import com.google.android.filament.android.DisplayHelper
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.Gltfio
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.GfxParams
import kotlin.math.pow

/** Frames drawn after a new surface or size: the first few can land before the TextureView shows them. */
private const val SETTLE_FRAMES = 30

/** Frames drawn after the last motion with TAA, so its history settles (§2.2); 2 otherwise. */
private const val TAA_SETTLE_FRAMES = 8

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
 * Draws at most [GfxParams.fps] frames a second. Once motion and AA settle and
 * pending work finishes, the view stops requesting display callbacks until a change.
 */
class FilamentCarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    /** Only the car, on a transparent background (no road, sky or fog): set before the view is attached. */
    var carOnly: Boolean = false

    /** The car shown ([CarModel.load]); set before the view is attached, or call [reload]. */
    var model: CarModel = CarModel.load(context.assets, "estate")

    /**
     * The graphics of this view ([ua.megaopen.carview.gfx.Resolve]); the default is «Середня» in
     * the studio. Live, no rebuild, except a new [GfxParams.backend] or another mesh
     * ([GfxParams.detail]): that builds the scene again.
     */
    var gfx: GfxParams = GfxParams()
        set(value) {
            val v = debugGfx(value)
            if (v == field) return
            val rebuild = scene != null && (v.backend != field.backend || model.file(v.detail) != model.file(field.detail))
            field = v
            still = Still.NONE
            if (rebuild) reload() else scene?.apply(v)
            wake()
        }

    /**
     * The backend the scene runs on, null without a scene: [GfxParams.backend], or GLES when
     * Vulkan could not be had (no driver, the engine or the scene failed on it).
     */
    var backend: Backend? = null
        private set

    /** Frames drawn in the last second, each second while drawing. */
    var onFps: ((Int) -> Unit)? = null

    /**
     * The cost of each drawn frame, ms (the governor's input, gfx/Governor.FrameWindow): from
     * beginFrame until the GPU has finished it, seen through a fence polled on each display
     * frame, so the value is rounded up to the display's frame (16.7 ms at 60 Hz). Only some
     * frames are measured (one fence in flight at a time); a still scene reports nothing.
     */
    var onFrameMs: ((Float) -> Unit)? = null

    /**
     * Each drawn frame: did it come late, more than 1.25 of the cap's step after the one before
     * it ([isLate])? The first after a sleep is not late. This and not [onFrameMs] says whether the unit keeps up: the
     * latter also holds the wait in the pipeline (three display frames on a Mali-G57 at a steady 30 fps).
     */
    var onPace: ((late: Boolean) -> Unit)? = null

    /** Called with an error message when the scene cannot be built. */
    var onError: ((String) -> Unit)? = null

    /**
     * After a scene is built: how long it took, ms, all on the main thread (the engine, the materials,
     * the models' loading). Above 5 s an activity of the same process that gets a focus event meanwhile
     * is not responding (seen on a cold emulator: 6.5 s).
     */
    var onBuilt: ((Long) -> Unit)? = null

    /** A single tap on the car (not a drag or the double tap that resets the view); null: ignored. */
    var onTap: (() -> Unit)? = null

    /**
     * More views of this car drawn into the same swap chain, by the same engine and model
     * (CompareView's tiles); null: this view alone. Set before the view is attached.
     */
    internal var extra: Extra? = null

    /** What [extra] does at each step of the scene's life and of the loop (all on the main thread). */
    internal interface Extra {
        /** The scene is built (attach, a rebuild). */
        fun attach(sc: CarScene)
        /** Before the scene is destroyed. */
        fun detach(sc: CarScene)
        /** The surface is [w] x [h]: lays out the car's own view and the extra ones (instead of [CarScene.resize]). */
        fun resize(sc: CarScene, w: Int, h: Int)
        /** Each loop step: true while the extra views need frames (a scene swapped in, an off-screen picture pending). */
        fun step(sc: CarScene): Boolean
        /** Work still polled by [step], even when there is nothing to draw. */
        val pending: Boolean
        /** Draws the car's own view and the extra ones (instead of rendering [CarScene.view] alone). */
        fun render(sc: CarScene)
        /** [CarScene.still] for the extra views; true when one of them now draws its still frame. */
        fun still(on: Boolean): Boolean
        /** The extra views' params: the frame cap and TAA's settle frames take the most demanding of all. */
        val params: List<GfxParams>
    }

    /** A frame is needed (the extra views changed). */
    internal fun redraw() = wake()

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
    /** The last frame that was drawn, not skipped; 0: none since the sleep. */
    private var lastDrawnNs = 0L
    private var t = 0.0
    private var wakeFrames = 3
    private var fpsCount = 0
    private var fpsSince = 0L
    private var skipped = 0
    /** [Aa.ADAPTIVE]'s still frame: none, to draw (the SSAA frame is set), drawn (asleep in it). */
    private enum class Still { NONE, PENDING, SHOWN }
    private var still = Still.NONE
    /** Frames drawn since the last motion (the settle log). */
    private var settled = 0
    /** Since when the car stands and no finger was on it, ms (elapsed time); [idleFps]. */
    private var quietSince = android.os.SystemClock.elapsedRealtime()
    private var fence: Fence? = null
    private var fenceFromNs = 0L

    init {
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        ui.renderCallback = object : UiHelper.RendererCallback {
            override fun onNativeWindowChanged(s: Surface) {
                val sc = scene ?: return
                swap?.let { sc.engine.destroySwapChain(it) }
                swap = sc.engine.createSwapChain(s, ui.swapChainFlags)
                surface.display?.let { display.attach(sc.renderer, it) }
                wake(SETTLE_FRAMES)
            }

            override fun onDetachedFromSurface() {
                display.detach()
                val sc = scene ?: return
                swap?.let { sc.engine.destroySwapChain(it); sc.engine.flushAndWait() }
                swap = null
            }

            override fun onResized(w: Int, h: Int) {
                scene?.let { sc -> extra?.resize(sc, w, h) ?: sc.resize(w, h) }
                wake(SETTLE_FRAMES)
            }
        }
    }

    /** The car's news. Cheap: call it as often as the source gives data. */
    /** Where the car is on the offline map ([ua.megaopen.carview.world.Around]); null: not known. The world beside the road follows it. */
    var place: ua.megaopen.carview.world.Place? = null
        set(v) { field = v; scene?.rig?.place(v) }

    /** Drives the view instead of [set] and [place] while it is not null (the race): a frame each display callback. */
    var pilot: Pilot? = null
        set(v) { field = v; scene?.pilot = v; wake() }

    fun set(s: CarState) {
        if (s == state) return
        state = s
        if (s.speedKmh > 1f) quietSince = android.os.SystemClock.elapsedRealtime()
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) wake() else post { wake() }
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

    /** Boxes over the scene reach this far in from its top and bottom (shares of the height): the car is fitted between ([CarScene.clearTop]). */
    var clearTop: Float = 0f
        set(f) { if (f == field) return; field = f; wake() }
    var clearBottom: Float = 0f
        set(f) { if (f == field) return; field = f; wake() }
    var clearRight: Float = 0f
        set(f) { if (f == field) return; field = f; wake() }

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
            val t0 = android.os.SystemClock.elapsedRealtime()
            Gltfio.init()
            debugOver = readDebugGfx()
            gfx = debugGfx(gfx)
            scene = build().also { sc -> extra?.attach(sc) }
            onBuilt?.invoke(android.os.SystemClock.elapsedRealtime() - t0)
            ui.isOpaque = !carOnly
            surface.isOpaque = !carOnly
            applyLook()
            ui.attachTo(surface)
            startLoop()
        } catch (e: Throwable) {
            stopLoop()
            scene = null
            onError?.invoke(e.message ?: e.toString())
        }
    }

    /**
     * The scene on [GfxParams.backend]; Vulkan falls back to GLES when its engine cannot be made
     * or the scene fails on it (remembered for the process: no second try per view). A native
     * abort inside the Vulkan driver cannot be caught here.
     */
    private fun build(): CarScene {
        val def = SceneRig.scenes(context.assets)[gfx.scene]
        if (gfx.backend == Backend.VULKAN && !vulkanFailed) {
            val engine = try { engine(Backend.VULKAN) } catch (e: Throwable) { Log.w(TAG, "vulkan: no engine (${e.message}), gles"); null }
            if (engine != null && engine.backend != Engine.Backend.VULKAN) {
                Log.w(TAG, "vulkan: engine came up on ${engine.backend}, gles"); engine.destroy()
            } else if (engine != null) {
                try {
                    return CarScene(context.assets, model, model.file(gfx.detail), def, engine).also { setUp(it, Backend.VULKAN) }
                } catch (e: Throwable) {
                    Log.w(TAG, "vulkan: scene failed (${e.message}), gles")
                    runCatching { engine.destroy() }
                }
            }
            vulkanFailed = true
        }
        return CarScene(context.assets, model, model.file(gfx.detail), def, engine(Backend.GLES)).also { setUp(it, Backend.GLES) }
    }

    private fun engine(b: Backend): Engine {
        val e = Engine.Builder().backend(if (b == Backend.VULKAN) Engine.Backend.VULKAN else Engine.Backend.OPENGL).build()
        // FEATURE_LEVEL_0 (GLES 2) is "reserved, don't use" in Filament 1.74, and gltfio's
        // ubershaders need level 1: logged so a weak unit's level shows, never asked for.
        Log.i(TAG, "engine ${e.backend}: feature level ${e.supportedFeatureLevel} (active ${e.activeFeatureLevel})")
        return e
    }

    private fun setUp(sc: CarScene, b: Backend) {
        backend = b
        still = Still.NONE
        sc.apply(gfx); sc.carOnly(carOnly); sc.rig.place(place); sc.pilot = pilot
    }

    private fun stopScene() {
        stopLoop()
        ui.detach()
        scene?.let { sc -> fence?.let { sc.engine.destroyFence(it) } }
        fence = null
        scene?.let { sc -> extra?.detach(sc) }
        scene?.destroy()
        scene = null
        swap = null
        backend = null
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

    private fun wake(frames: Int = tail(3)) {
        wakeFrames = maxOf(wakeFrames, frames)
        settled = 0
        if (running || scene == null || paused || !isAttachedToWindow || windowVisibility != VISIBLE) return
        running = true
        lastFrameNs = 0L
        lastDrawnNs = 0L
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /** Frames to draw after the last motion: [TAA_SETTLE_FRAMES] with TAA, else [n]. */
    private fun tail(n: Int) = if (gfx.aa == Aa.TAA || extra?.params?.any { it.aa == Aa.TAA } == true) TAA_SETTLE_FRAMES else n

    /** The frame cap: [GfxParams.fps], the highest of the extra views' too. */
    private fun fpsCap() = idleFps(maxOf(gfx.fps, extra?.params?.maxOfOrNull { it.fps } ?: 0),
        if (state.speedKmh > 1f || pilot != null) 0L else android.os.SystemClock.elapsedRealtime() - quietSince)

    // --- the loop ---
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!running) return
            Choreographer.getInstance().postFrameCallback(this)
            val sc = scene ?: return
            pollFence(sc)
            val stepNs = 1_000_000_000L / fpsCap()
            val minNs = stepNs - 2_000_000L
            if (lastFrameNs != 0L && now - lastFrameNs < minNs) return
            val dt = if (lastFrameNs == 0L) 0f else ((now - lastFrameNs) / 1e9f).coerceAtMost(0.1f)
            lastFrameNs = now
            t += dt
            val moving = sc.step(pilot?.step(dt) ?: state, dt, t) or (extra?.step(sc) == true)
            if (moving) { wakeFrames = maxOf(wakeFrames, tail(2)); settled = 0 }
            if (wakeFrames > 0 && still != Still.NONE) { sc.still(false); extra?.still(false); still = Still.NONE }
            if (wakeFrames <= 0) {
                // asleep, but adaptive AA first draws one SSAA frame of the standing car
                if (still == Still.NONE && (sc.still(true) or (extra?.still(true) == true))) still = Still.PENDING
                if (canSleep(moving, wakeFrames, still == Still.PENDING, fence != null,
                        sc.rig.pending, extra?.pending == true, sc.parking)) stopLoop()
                if (still != Still.PENDING) { lastDrawnNs = 0L; return }
            }
            sc.clearTop = clearTop
            sc.clearBottom = clearBottom
            sc.clearRight = clearRight
            sc.look(orbit.eye(model.center), orbit.offset())
            val s = swap ?: return
            // A frame Filament skips (beginFrame false: the GPU is behind, the
            // surface is new) does not count: the view stays awake until drawn.
                        // 0: no vsync time, so Filament's pacing never skips the frame (it did
            // skip every one on the emulator with the Choreographer's time).
            val beganNs = System.nanoTime()
            val began = ui.isReadyToRender && sc.renderer.beginFrame(s, 0L)
            if (began) {
                val x = extra
                if (x != null) x.render(sc) else { sc.rig.reflect(); sc.renderer.render(sc.view) }
                sc.renderer.endFrame()
                if (onFrameMs != null && fence == null) { fence = sc.engine.createFence(); fenceFromNs = beganNs }
                onPace?.invoke(isLate(lastDrawnNs, now, stepNs))
                lastDrawnNs = now
                fpsCount++
                skipped = 0
                if (!moving) settled++
                if (still == Still.PENDING) {
                    still = Still.SHOWN
                    Log.i(TAG, "adaptive: SSAA still frame drawn, asleep")
                } else if (moving && gfx.aa == Aa.TAA) {
                    // TAA counts its settle frames from the first one after the motion
                } else if (--wakeFrames == 0 && gfx.aa == Aa.TAA) {
                    Log.i(TAG, "taa: $settled frames after the last motion, asleep")
                }
            } else {
                // Skipped (the GPU is behind): push the queued work, else a still
                // scene never gets the fence it waits for and stays unpainted. Seen
                // on the emulator's first start: skips for good unless we wait once.
                if (++skipped >= 10) {
                    skipped = 0
                    val f = sc.engine.createFence()
                    try { f.wait(Fence.Mode.FLUSH, 20_000_000L) } finally { sc.engine.destroyFence(f) }
                } else sc.engine.flush()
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
     * The loop ran there for the whole drive otherwise.
     */
    var paused = false
        set(v) {
            field = v
            if (v) stopLoop() else if (isAttachedToWindow && windowVisibility == VISIBLE) startLoop()
        }

    /** The fence of the measured frame: once the GPU is through it, [onFrameMs] gets the time. */
    private fun pollFence(sc: CarScene) {
        val f = fence ?: return
        val status = try { f.wait(Fence.Mode.DONT_FLUSH, 0L) } catch (e: Throwable) { Fence.FenceStatus.ERROR }
        if (status == Fence.FenceStatus.TIMEOUT_EXPIRED) return
        if (status == Fence.FenceStatus.CONDITION_SATISFIED) onFrameMs?.invoke((System.nanoTime() - fenceFromNs) / 1e6f)
        sc.engine.destroyFence(f)
        fence = null
    }

    private fun startLoop() {
        if (running || scene == null || paused) return
        wake()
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
        quietSince = android.os.SystemClock.elapsedRealtime()
        scale.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = true

    /** Debug builds only: `debug.carview.gfx` read at each scene start ([readDebugGfx]). */
    private var debugOver: ((GfxParams) -> GfxParams)? = null

    private fun debugGfx(p: GfxParams): GfxParams = debugOver?.invoke(p) ?: p

    /**
     * Graphics forced by hand for smoke tests on a debuggable app, read when the scene starts:
     * `adb shell setprop debug.carview.gfx "preset=low,aa=taa,scale=0.75"` (keys of §2.1, plus
     * `preset` = low|mid|high|ultra taken from gfx.json first); empty: the host's params.
     */
    private fun readDebugGfx(): ((GfxParams) -> GfxParams)? {
        if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return null
        val raw = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.carview.gfx") as String
        }.getOrNull()?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val o = org.json.JSONObject()
        var preset: GfxParams? = null
        for (kv in raw.split(',')) {
            val (k, v) = kv.split('=', limit = 2).takeIf { it.size == 2 }?.map { it.trim() } ?: continue
            if (k == "preset") {
                val id = ua.megaopen.carview.gfx.Preset.entries.firstOrNull { it.id == v } ?: continue
                preset = ua.megaopen.carview.gfx.Presets.load(context.assets)[id]
            } else o.put(k, v.toDoubleOrNull() ?: v)
        }
        Log.i(TAG, "debug.carview.gfx: $raw")
        return { p -> GfxParams.fromJson(o, (preset ?: p).copy(scene = p.scene)) }
    }

    private companion object {
        const val TAG = "carview"

        /** Vulkan failed once in this process: every view goes straight to GLES. */
        @Volatile var vulkanFailed = false
    }
}
