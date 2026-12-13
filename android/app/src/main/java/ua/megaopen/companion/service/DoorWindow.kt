package ua.megaopen.companion.service

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import ua.megaopen.carview.CarModel
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.car.gfx.FrameFeed
import ua.megaopen.companion.car.gfx.GfxController
import ua.megaopen.companion.car.stage.LookApplier

/**
 * "All doors shut" starts the close timer once, not on every frame: [shut]
 * says true only on the change from open (or from nothing) to shut.
 */
class ShutTimer {
    private var armed = false
    fun shut(): Boolean { if (armed) return false; armed = true; return true }
    fun open() { armed = false }
    fun reset() { armed = false }
}

/**
 * The 3D car in the middle of the screen, over whatever is on it, while a door
 * or the boot is open (the factory head unit does the same, plainly): the window
 * fades and grows in, the car shows shut first and the door opens on it;
 * turned to the open side (left, right, or from behind for the boot), gone
 * [CLOSE_MS] after the last one shuts. Takes no touches and no focus, like
 * [AlertWindow], and needs the same "display over other apps". Main thread only.
 *
 * The window is built ONCE and kept ([prewarm], a few seconds after the service
 * starts, or on the first door if that came first): a Filament engine and the car's
 * model take seconds on a slow head unit and, built while a door opened, froze the
 * main thread long enough to ANR the foreground app (emulator, 2026-12-11). Between
 * doors it is a 1 x 1 px window at alpha 0 (a still scene draws nothing); showing it
 * is a resize and a fade, no building. [dismiss] puts it back, [remove] destroys it.
 */
class DoorWindow(private val ctx: Context, private val look: () -> CarLook) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var frame: FrameLayout? = null
    private var car: FilamentCarView? = null
    /** The car view's graphics (a small window: [Surface.SMALL]); made with the view, closed with it. */
    private var graphics: GfxController.View? = null
    private var builtFor = ""          // the look the car was built with (model and car-only need a rebuild)
    private var shown = false          // the popup is up (or fading out)
    private var warming = false
    private var side = ""
    private var latest = CarState()
    private val hide = Runnable { fadeOut() }
    private val warm = Runnable {
        warming = false
        if (AlertWindow.allowed(ctx) && frame == null) make()
        // its first frames (the GPU's own warm-up) drawn, it stops until a door opens
        main.postDelayed({ if (!shown) car?.paused = true }, PARK_AFTER_MS)
    }
    private val shutTimer = ShutTimer()

    /** Builds the window ahead of the first door, [afterMs] from now, once. */
    fun prewarm(afterMs: Long = WARM_DELAY_MS) {
        // another model or look of the window: build again, now, while no popup is up and a few seconds on
        if (frame != null && !shown && builtFor != buildKey(look())) remove()
        if (frame != null || warming) return
        warming = true
        main.postDelayed(warm, afterMs)
    }

    private fun fadeOut() {
        val f = frame ?: return
        f.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f).setDuration(220).withEndAction { park() }.start()
    }

    /** Back to the parked state: 1 x 1 px, invisible, the scene kept. */
    private fun park() {
        shown = false; side = ""
        val f = frame ?: return
        f.animate().cancel()
        f.alpha = 0f
        resize(f, 1, 1)
        car?.paused = true   // parked: no frames until it is shown again
    }

    private fun resize(f: FrameLayout, w: Int, h: Int) {
        val lp = f.layoutParams as? WindowManager.LayoutParams ?: return
        lp.width = w; lp.height = h
        try { wm.updateViewLayout(f, lp) } catch (_: Exception) {}
    }

    /** The car's state; opens, turns or closes the window as its doors say. */
    fun update(s: CarState) {
        if (s.doors.isEmpty()) {
            if (shown && shutTimer.shut()) { main.removeCallbacks(hide); main.postDelayed(hide, CLOSE_MS) }
            car?.set(s)
            latest = s
            return
        }
        if (!AlertWindow.allowed(ctx)) return
        shutTimer.open()
        main.removeCallbacks(hide)
        val c = car ?: make() ?: return
        val f = frame ?: return
        if (!shown) {
            // shut first, then the news: the door opens in front of the driver
            shown = true
            c.paused = false
            val lk = look()
            applyLook(c, lk)
            val dm = ctx.resources.displayMetrics
            val w = widthPx(dm.widthPixels, dm.heightPixels, lk.doorSize)
            resize(f, w, w * 10 / 16)
            f.animate().cancel()
            f.alpha = 0f; f.scaleX = 0.9f; f.scaleY = 0.9f
            f.animate().alpha(lk.doorOpacity / 100f).scaleX(1f).scaleY(1f).setDuration(260).start()
            c.set(s.copy(doors = emptySet()))
            main.postDelayed({ car?.set(latest) }, OPEN_DELAY_MS)
        } else {
            f.animate().cancel(); f.alpha = opacity(); f.scaleX = 1f; f.scaleY = 1f   // reopened while fading
            c.set(s)
        }
        latest = s
        val want = when {
            s.doors.any { it == Door.FL || it == Door.RL } && s.doors.none { it == Door.FR || it == Door.RR } -> "left"
            s.doors.any { it == Door.FR || it == Door.RR } && s.doors.none { it == Door.FL || it == Door.RL } -> "right"
            s.doors == setOf(Door.BOOT) -> "rear"
            else -> "both"
        }
        if (want != side) {
            side = want
            // yaw: 0 the front, 90 the right side, 180 behind, 270 the left side
            when (want) {
                "left" -> c.lookFrom(250f, 22f, 7.6f)
                "right" -> c.lookFrom(110f, 22f, 7.6f)
                "rear" -> c.lookFrom(200f, 20f, 7.6f)
                else -> c.lookFrom(160f, 40f, 8.2f)
            }
        }
    }

    /** The popup away at once (the car screen is in front, or the car is moving); the built window stays. */
    fun dismiss() {
        shutTimer.reset()
        main.removeCallbacks(hide)
        if (shown) park()
    }

    /** The window destroyed (the service ends, the setting is off, the permission is gone). */
    fun remove() {
        shutTimer.reset()
        main.removeCallbacks(hide)
        main.removeCallbacks(warm)
        warming = false
        frame?.animate()?.cancel()
        val f = frame ?: return
        graphics?.close(); graphics = null
        frame = null; car = null; side = ""; shown = false; builtFor = ""
        try { wm.removeView(f) } catch (_: Exception) {}
    }

    /** The setting's opacity as an alpha. */
    private fun opacity() = look().doorOpacity / 100f

    private fun buildKey(l: CarLook) = "${l.body}/${l.doorCarOnly}"

    /** The look through the shared applier, the graphics of a small window (a popup over another app); a new body rebuilds the window. */
    private fun applyLook(c: FilamentCarView, look: CarLook) =
        LookApplier.apply(c, look, ctx.assets, graphics?.params ?: GfxParams())

    /** Builds the window parked (1 x 1 px, invisible). The slow part: do it ahead ([prewarm]). */
    private fun make(): FilamentCarView? {
        val look = look()
        val c = FilamentCarView(ctx).apply {
            model = CarModel.load(context.assets, look.body)
            carOnly = look.doorCarOnly
            graphics?.close()
            graphics = GfxController.of(ctx).view("door", Surface.SMALL).also { h ->
                FrameFeed.attach(this, h)
                h.onParams = { p -> LookApplier.gfx(this, p) }
            }
        }
        applyLook(c, look)
        val f = FrameLayout(ctx).apply {
            clipToOutline = !look.doorCarOnly
            if (!look.doorCarOnly) background = GradientDrawable().apply { setColor(0xFF0B0C0F.toInt()); cornerRadius = dp(18f).toFloat() }
            addView(c, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        val lp = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
        }
        return try {
            f.alpha = 0f
            wm.addView(f, lp)
            frame = f; car = c; builtFor = buildKey(look)
            c
        } catch (_: Exception) {
            graphics?.close(); graphics = null
            null      // the permission was taken back between the check and here
        }
    }

    private fun dp(x: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, x, ctx.resources.displayMetrics).toInt()

    companion object {
        /** A prewarmed window draws its first frames, then stops (FilamentCarView.paused). */
        private const val PARK_AFTER_MS = 1_500L
        /**
         * The window's width: its height is [pct] % of the screen's (never past 96 %: inside the
         * screen), 16:10, and never wider than 98 % of the screen; at least 240 px.
         */
        fun widthPx(screenW: Int, screenH: Int, pct: Int): Int {
            val h = screenH * (pct / 100f).coerceAtMost(0.96f)
            return minOf(h * 16 / 10, screenW * 0.98f).toInt().coerceAtLeast(240)
        }

        /**
         * By the setting (CarLook.doorWhen): "always" also over the app's own car screen (owner,
         * 2026-12-12), "auto" only while that screen is not really on screen (CarActivity), "off";
         * never while the car is moving.
         */
        fun wanted(mode: String, carShown: Boolean, speedKmh: Float) =
            mode != "off" && !(mode == "auto" && carShown) && speedKmh < MOVING_KMH

        /** Why the window is not up now (for the log), or null when it may be. Pure. */
        fun whyNot(mode: String, allowed: Boolean, real: Boolean, carShown: Boolean, speedKmh: Float): String? = when {
            mode == "off" -> "off in the settings"
            mode == "auto" && carShown -> "auto: the car screen is on screen"
            !allowed -> "no permission to draw over other apps"
            !real -> "demo or hand-set doors"
            speedKmh >= MOVING_KMH -> "the car is moving"
            else -> null
        }

        /** From this speed the car is "in motion": no window. */
        const val MOVING_KMH = 5f

        const val CLOSE_MS = 2_000L
        /** The car shows shut this long before the door opens on it. */
        const val OPEN_DELAY_MS = 600L
        /** The window is built this long after the service starts: not while the owner is tapping. */
        const val WARM_DELAY_MS = 4_000L
    }
}
