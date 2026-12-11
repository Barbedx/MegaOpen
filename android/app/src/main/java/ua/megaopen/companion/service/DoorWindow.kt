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
import ua.megaopen.carview.Quality
import ua.megaopen.companion.car.CarLook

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
 */
class DoorWindow(private val ctx: Context, private val look: () -> CarLook) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var frame: FrameLayout? = null
    private var car: FilamentCarView? = null
    private var side = ""
    private var latest = CarState()
    private val hide = Runnable { fadeOut() }
    private val shutTimer = ShutTimer()

    private fun fadeOut() {
        val f = frame ?: return
        f.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f).setDuration(220).withEndAction { remove() }.start()
    }

    /** The car's state; opens, turns or closes the window as its doors say. */
    fun update(s: CarState) {
        if (s.doors.isEmpty()) {
            if (frame != null && shutTimer.shut()) { main.removeCallbacks(hide); main.postDelayed(hide, CLOSE_MS) }
            car?.set(s)
            latest = s
            return
        }
        if (!AlertWindow.allowed(ctx)) return
        shutTimer.open()
        main.removeCallbacks(hide)
        frame?.let { it.animate().cancel(); it.alpha = opacity(); it.scaleX = 1f; it.scaleY = 1f }   // reopened while fading
        val fresh = car == null
        val c = car ?: make() ?: return
        if (fresh) {
            // shut first, then the news: the door opens in front of the driver
            c.set(s.copy(doors = emptySet()))
            main.postDelayed({ car?.set(latest) }, OPEN_DELAY_MS)
        } else c.set(s)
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

    fun remove() {
        shutTimer.reset()
        main.removeCallbacks(hide)
        frame?.animate()?.cancel()
        val f = frame ?: return
        frame = null; car = null; side = ""
        try { wm.removeView(f) } catch (_: Exception) {}
    }

    /** The setting's opacity as an alpha. */
    private fun opacity() = look().doorOpacity / 100f

    private fun make(): FilamentCarView? {
        val look = look()
        val c = FilamentCarView(ctx).apply {
            model = when (look.body) { "sedan" -> CarModel.MEGANE_SEDAN; "cc" -> CarModel.MEGANE_CC_OPEN; else -> CarModel.MEGANE_ESTATE }
            quality = if (look.quality == Quality.HIGH) Quality.MID else look.quality
            paint(look.paint, look.finish, look.rims)
            lampTint(look.head, look.position)
        }
        val f = FrameLayout(ctx).apply {
            clipToOutline = true
            background = GradientDrawable().apply { setColor(0xFF0B0C0F.toInt()); cornerRadius = dp(18f).toFloat() }
            addView(c, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        // in the middle, 16:10, sized by the setting (the first version was 0.55 of the base; 100 % is 0.95)
        val dm = ctx.resources.displayMetrics
        val w = widthPx(dm.widthPixels, dm.heightPixels, look.doorSize)
        val lp = WindowManager.LayoutParams(
            w, w * 10 / 16,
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
            f.alpha = 0f; f.scaleX = 0.9f; f.scaleY = 0.9f
            wm.addView(f, lp)
            f.animate().alpha(look.doorOpacity / 100f).scaleX(1f).scaleY(1f).setDuration(260).start()
            frame = f; car = c
            c
        } catch (_: Exception) {
            null      // the permission was taken back between the check and here
        }
    }

    private fun dp(x: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, x, ctx.resources.displayMetrics).toInt()

    companion object {
        /** Off by the setting; not while the car screen is itself shown (it has the doors); not while the car is moving. */
        /** The window's width: [pct] % of 0.95 of the screen's base (the narrower of its width and 1.6 x its height), never past 0.98 of it, never under 320 dp-ish (240 px). */
        fun widthPx(screenW: Int, screenH: Int, pct: Int): Int {
            val base = minOf(screenW, screenH * 16 / 10)
            return (base * (pct / 100f * 0.95f).coerceAtMost(0.98f)).toInt().coerceAtLeast(240)
        }

        fun wanted(enabled: Boolean, ownScreenShown: Boolean, speedKmh: Float) = enabled && !ownScreenShown && speedKmh < MOVING_KMH

        /** From this speed the car is "in motion": no window. */
        const val MOVING_KMH = 5f

        const val CLOSE_MS = 2_000L
        /** The car shows shut this long before the door opens on it. */
        const val OPEN_DELAY_MS = 600L
    }
}
