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

    /** A small window beside other apps (multi-window or PiP) that is narrower than tall: the launcher's vertical slot. A phone in portrait is full screen, not this. */
    private fun inCarSlot(): Boolean {
        val c = resources.configuration
        val small = if (Build.VERSION.SDK_INT >= 24) isInMultiWindowMode else false
        val pip = Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode
        return (small || pip) && c.screenWidthDp < 600 && c.screenHeightDp > c.screenWidthDp
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Put in the launcher's narrow tall slot (or PiP): that is the car, not the menu.
        if (inCarSlot()) {
            startActivity(Intent(this, ua.megaopen.companion.car.CarActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
