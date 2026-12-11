package ua.megaopen.companion.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import ua.megaopen.companion.App
import ua.megaopen.companion.service.CompanionService

class MainActivity : ComponentActivity() {
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /**
     * Where this activity was put: in the launcher's slot (DUDU's dashboard embeds the app's launch
     * activity in a small window, which is neither multi-window nor PiP on some units), or full screen.
     * Embedded = on another display than the default one (an ActivityView's virtual display), or
     * multi-window / PiP, or a window much smaller than the screen. The figures go to the board's log.
     */
    private fun slot(): Pair<Boolean, String> {
        val c = resources.configuration
        val multi = Build.VERSION.SDK_INT >= 24 && isInMultiWindowMode
        val pip = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode
        @Suppress("DEPRECATION")
        val displayId = windowManager.defaultDisplay.displayId
        val screen = (getSystemService(DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.let { d ->
                val m = android.util.DisplayMetrics().also { @Suppress("DEPRECATION") d.getRealMetrics(it) }
                (m.widthPixels / m.density).toInt() to (m.heightPixels / m.density).toInt()
            } ?: (c.screenWidthDp to c.screenHeightDp)
        val small = c.screenWidthDp * c.screenHeightDp < screen.first * screen.second * 6 / 10
        val embedded = displayId != android.view.Display.DEFAULT_DISPLAY || multi || pip || small
        val line = "slot: referrer=${referrer?.host ?: "-"} display=$displayId window=${c.screenWidthDp}x${c.screenHeightDp}dp " +
            "screen=${screen.first}x${screen.second}dp multi=$multi pip=$pip -> ${if (embedded) "embedded" else "full"}"
        return embedded to line
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Put in the launcher's slot: that is the car, not the menu (Settings: car_slotCar). In the same
        // task, so it stays in the slot (a new task would open full screen).
        val graph0 = (application as App).graph
        val (embedded, line) = slot()
        val toCar = embedded && graph0.settings.values.value.car.slotCar
        graph0.slotLine = "$line${if (toCar) " car" else ""}"
        android.util.Log.i("MegaOpen", graph0.slotLine)
        if (toCar) {
            startActivity(Intent(this, ua.megaopen.companion.car.CarActivity::class.java))
            finish()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        CompanionService.start(this)
        val graph = (application as App).graph
        setContent {
            CompanionTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { CompanionApp(graph) }
            }
        }
    }


    // Back from the system's settings: the notification access may have changed.
    override fun onResume() {
        super.onResume()
        (application as App).graph.media.refresh()
    }

    // The board plugged into USB opened us (USB_DEVICE_ATTACHED): the service connects.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        CompanionService.start(this)
    }
}
