package ua.megaopen.companion.service

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/**
 * An alert as a window over whatever is on the screen (the map, the player):
 * the board's text, large, gone by itself after [shownMs]. A newer alert
 * takes the window over. It takes no focus, and no touches but for a [tappable] one: a tap on it
 * closes it and runs what [show] was given; a touch beside it goes to the app under it.
 *
 * A found refuel has a window of its own ([refuel]), under the alerts' place, so an alert or a door
 * in its [REFUEL_MS] neither replaces it nor is covered by it; a taller alert moves it down ([moveUnder]).
 *
 * Needs "display over other apps" (Settings › Permissions)
 * and Android 8; without either nothing is shown. Main thread only.
 */
class AlertWindow(private val ctx: Context, private val shownMs: Long = SHOWN_MS, private val topDp: Float = TOP_DP,
                  private val tappable: Boolean = false) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var view: TextView? = null
    private val hide = Runnable { remove() }
    private var topPx = 0

    /** Called with [bottomPx] when the window has been laid out. */
    var onBottom: (Int) -> Unit = {}
    /** Its lower edge, px; 0 while it is not up. */
    val bottomPx: Int get() = view?.height?.takeIf { it > 0 }?.let { topPx + it } ?: 0

    /** Whether it is on the screen now (no without the permission). [under]: the lower edge of a window over it, or 0. */
    fun show(text: String, under: Int = 0, onTap: () -> Unit = {}): Boolean {
        if (!allowed(ctx)) return false
        main.removeCallbacks(hide)
        if (view == null) topPx = top(dp(topDp), under, dp(GAP_DP))
        val v = view ?: make()?.also { view = it } ?: return false
        v.text = text
        if (tappable) v.setOnClickListener { remove(); onTap() }
        main.postDelayed(hide, shownMs)
        return true
    }

    /** Down under a window whose lower edge is [bottom], if that is lower; it stays there (no jump back under a finger). */
    fun moveUnder(bottom: Int) {
        val v = view ?: return
        val y = top(topPx, bottom, dp(GAP_DP))
        if (y == topPx) return
        topPx = y
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        lp.y = y
        try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
    }

    fun remove() {
        main.removeCallbacks(hide)
        val v = view ?: return
        view = null
        try { wm.removeView(v) } catch (_: Exception) {}
    }

    private fun make(): TextView? {
        if (Build.VERSION.SDK_INT < 26) return null
        val pad = dp(20f)
        val v = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            gravity = Gravity.CENTER
            setPadding(pad * 2, pad, pad * 2, pad)
            background = GradientDrawable().apply {
                setColor(Color.argb(230, 20, 20, 24))
                cornerRadius = dp(18f).toFloat()
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags(tappable),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topPx
        }
        return try {
            v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> onBottom(bottomPx) }
            wm.addView(v, lp)
            v
        } catch (_: Exception) {
            null      // the permission was taken back between the check and here
        }
    }

    private fun dp(x: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, x, ctx.resources.displayMetrics).toInt()

    companion object {
        const val SHOWN_MS = 2_500L
        const val TOP_DP = 48f
        /** A found refuel is there this long (owner, form #627). */
        const val REFUEL_MS = 15_000L
        /** Under a one-line alert: [TOP_DP], the line and its padding, a gap. */
        const val REFUEL_TOP_DP = 152f
        const val GAP_DP = 12f

        /** A window's top: its [own], or [gap] under the lower edge [above] of the window over it if that is lower. */
        fun top(own: Int, above: Int, gap: Int) = if (above <= 0) own else maxOf(own, above + gap)

        /** The window of a found refuel: a tap opens its card. */
        fun refuel(ctx: Context) = AlertWindow(ctx, REFUEL_MS, REFUEL_TOP_DP, tappable = true)

        /** No focus (so a touch beside the window goes to the app under it), and no touches at all unless [tappable]. */
        fun flags(tappable: Boolean) = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            (if (tappable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)

        /** The window can be shown: Android 8+ and "display over other apps" granted. */
        fun allowed(ctx: Context) = Build.VERSION.SDK_INT >= 26 && Settings.canDrawOverlays(ctx)
    }
}
