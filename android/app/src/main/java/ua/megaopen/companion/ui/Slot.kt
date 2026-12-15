package ua.megaopen.companion.ui

import android.app.Activity
import android.os.Build

/**
 * Where an activity was put: in the launcher's slot (DUDU's dashboard embeds the app's launch
 * activity in a small window, which is neither multi-window nor PiP on some units), or full screen.
 * Embedded = on another display than the default one (an ActivityView's virtual display), or
 * multi-window / PiP, or a window much smaller than the screen. The figures go to the board's log.
 */
fun slot(a: Activity): Pair<Boolean, String> = with(a) {
    val c = resources.configuration
    val multi = Build.VERSION.SDK_INT >= 24 && isInMultiWindowMode
    val pip = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode
    @Suppress("DEPRECATION")
    val displayId = windowManager.defaultDisplay.displayId
    val screen = (getSystemService(android.content.Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
        .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.let { d ->
            val m = android.util.DisplayMetrics().also { @Suppress("DEPRECATION") d.getRealMetrics(it) }
            (m.widthPixels / m.density).toInt() to (m.heightPixels / m.density).toInt()
        } ?: (c.screenWidthDp to c.screenHeightDp)
    val small = c.screenWidthDp * c.screenHeightDp < screen.first * screen.second * 6 / 10
    val embedded = displayId != android.view.Display.DEFAULT_DISPLAY || multi || pip || small
    val line = "slot: referrer=${referrer?.host ?: "-"} display=$displayId window=${c.screenWidthDp}x${c.screenHeightDp}dp " +
        "screen=${screen.first}x${screen.second}dp multi=$multi pip=$pip -> ${if (embedded) "embedded" else "full"}"
    embedded to line
}
