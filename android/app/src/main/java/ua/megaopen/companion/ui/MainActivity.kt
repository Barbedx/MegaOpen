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
    companion object {
        /** Extra: open the menu, even in the launcher's slot. */
        const val MENU = "menu"
    }

    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Put in the launcher's slot: that is the car, not the menu (Settings: car_slotCar). In the same
        // task, so it stays in the slot (a new task would open full screen).
        val graph0 = (application as App).graph
        val (embedded, line) = slot(this)
        // MENU: asked for the menu (the car's tap in the slot, its menu button): never sent back to the car
        val toCar = embedded && graph0.settings.values.value.car.slotCar && !intent.getBooleanExtra(MENU, false)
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
