package ua.megaopen.companion.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import ua.megaopen.companion.App
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.car.CarPresence
import ua.megaopen.companion.service.CompanionService
import ua.megaopen.companion.ui.shell.AppShell
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.StageSlot

/**
 * The app: [AppShell] with its four sections. Extras:
 *  - [MENU]: open the menu even in the launcher's slot (never redirected to the car);
 *  - [Dest.EXTRA] (`dest`, a String address, ui/shell/Dest): open there, at start or on a new intent;
 *  - [DEMO] (`demo`, a boolean, debug builds only): made-up driving for this process (AppGraph.demo).
 */
class MainActivity : ComponentActivity() {
    companion object {
        /** Extra: open the menu, even in the launcher's slot. */
        const val MENU = "menu"
        /** Debug extra: made-up driving for this process. */
        const val DEMO = "demo"
    }

    private val graph get() = (application as App).graph
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { graph.permissions.refresh() }
    /** Addresses for the shell: the `dest` extra at start and on each new intent. */
    private val links = Channel<Dest>(Channel.CONFLATED)
    private var resumed = false
    private var stageSlot: StageSlot = StageSlot.None

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Put in the launcher's slot: that is the car, not the menu (Settings: car_slotCar). In the same
        // task, so it stays in the slot (a new task would open full screen).
        val graph0 = graph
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
        extras(intent)
        setContent {
            CompanionTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AppShell(graph, stage = { m, _ -> StagePlaceholder(m) }, links = links.receiveAsFlow(),
                        onStage = { stageSlot = it; presence() })
                }
            }
        }
    }

    private fun extras(i: Intent?) {
        i ?: return
        i.getStringExtra(Dest.EXTRA)?.let { s ->
            val d = Dest.parse(s)
            android.util.Log.i("MegaOpen", "dest: $s -> ${d?.path ?: "unknown"}")
            if (d != null) links.trySend(d)
        }
        if (BuildConfig.DEBUG && i.hasExtra(DEMO)) graph.demo.value = i.getBooleanExtra(DEMO, false)
    }

    /** The scene really shows the car: resumed and the page gives it a place (the door window's «Auto»). */
    private fun presence() = graph.presence.set(CarPresence.Host.Main, resumed && stageSlot != StageSlot.None)

    // Back from the system's settings: the notification access and the other permissions may have changed.
    override fun onResume() {
        super.onResume()
        resumed = true
        presence()
        graph.media.refresh()
        graph.permissions.refresh()
    }

    override fun onPause() {
        resumed = false
        presence()
        super.onPause()
    }

    // The board plugged into USB opened us (USB_DEVICE_ATTACHED): the service connects. Or an address.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        CompanionService.start(this)
        extras(intent)
    }
}

/** The scene's place until the shared scene comes (package P02 replaces this with CarStageView). */
@Composable
private fun StagePlaceholder(modifier: Modifier) {
    Box(modifier.background(Palette.Page), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.DirectionsCar, contentDescription = null, tint = Palette.Muted, modifier = Modifier.size(96.dp))
    }
}
