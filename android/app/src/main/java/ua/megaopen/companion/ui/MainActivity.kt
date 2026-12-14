package ua.megaopen.companion.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import ua.megaopen.carview.gfx.Surface as GfxSurface
import ua.megaopen.companion.App
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.car.CarPresence
import ua.megaopen.companion.car.stage.CarHud
import ua.megaopen.companion.car.stage.CarStage
import ua.megaopen.companion.car.stage.CarStageView
import ua.megaopen.companion.car.stage.LocalCarStage
import ua.megaopen.companion.car.stage.stageNote
import ua.megaopen.companion.service.CompanionService
import ua.megaopen.companion.ui.shell.AppShell
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.StageSlot

/**
 * The app: [AppShell] with its four sections, and this activity's one 3D car ([CarStage]).
 *
 * The car's view lives under the shell, not inside it ([StageLayer]): the shell composes its
 * `stage` box only on pages that have one, and a view taken out of the window loses its engine
 * (FilamentCarView stops its scene on detach). So the view stays attached for the activity's
 * life and follows the box the shell gives the stage ([StageArea], which also draws CarHud);
 * on a page with no box it is moved off screen, not drawn and paused. Moving between the
 * overview, the «Машинка» section and Settings › car look never rebuilds it (the log shows one
 * `startScene` per activity). Touches the shell's screens leave alone fall through to it.
 *
 * Extras:
 *  - [MENU]: open the menu even in the launcher's slot (never redirected to the car);
 *  - [Dest.EXTRA] (`dest`, a String address, ui/shell/Dest): open there, at start or on a new intent;
 *  - [DEMO] (`demo`, a boolean, debug builds only): made-up driving for this process (AppGraph.demo);
 *  - [BENCH] (`bench`, a String, debug builds only): the board over the PC's TCP bridge, kept (link/Bench).
 */
class MainActivity : ComponentActivity() {
    companion object {
        /** Extra: open the menu, even in the launcher's slot. */
        const val MENU = "menu"
        /** Debug extra: made-up driving for this process. */
        const val DEMO = "demo"
        /** Debug extra: the board over the PC's TCP bridge, `host:port` or "off" (link/Bench, docs/design/bench-avd.md). */
        const val BENCH = "bench"
    }

    private val graph get() = (application as App).graph
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { graph.permissions.refresh() }
    /** Addresses for the shell: the `dest` extra at start and on each new intent. */
    private val links = Channel<Dest>(Channel.CONFLATED)
    private var resumed = false
    private var stageSlot: StageSlot = StageSlot.None
    private lateinit var stage: CarStage
    /** The page has a place for the car (its slot is not None). */
    private var placed by mutableStateOf(false)
    /** The stage's box on the page, in the root's px (the last one while [placed] is false). */
    private var stageBox by mutableStateOf<Rect?>(null)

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
        // A knob gesture of the board that asks for a screen (board/KnobActions): while the app is on screen.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.RESUMED) { graph.knobs.screens.collect { links.trySend(it) } } }
        stage = CarStage(this, graph, "main")
        setContent {
            CompanionTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    CompositionLocalProvider(LocalCarStage provides stage) {
                        Box(Modifier.fillMaxSize()) {
                            StageLayer()
                            AppShell(graph, stage = { m, hudTop -> StageArea(m, hudTop) }, links = links.receiveAsFlow(),
                                onStage = { onSlot(it) })
                        }
                    }
                }
            }
        }
    }

    private fun onSlot(s: StageSlot) {
        stageSlot = s
        placed = s != StageSlot.None
        stage.pause(!placed)
        // beside a page (overview, car look, the graphics preview): the side budget
        stage.surface(if (s is StageSlot.Side || s is StageSlot.Top) GfxSurface.SIDE else GfxSurface.FULL)
        presence()
    }

    /** The stage's box in the shell: says where it is and draws CarHud; the car itself is [StageLayer]'s. */
    @Composable
    private fun StageArea(modifier: Modifier, hudTop: Dp) {
        val frame by graph.car.frames.collectAsStateWithLifecycle()
        val link by graph.car.links.collectAsStateWithLifecycle()
        BoxWithConstraints(modifier.onGloballyPositioned { c -> stageBox = Rect(c.positionInRoot(), c.size.toSize()) }) {
            // the scene beside a page (Settings › car look, Service › by hand): the small HUD
            val compact = maxWidth < COMPACT_W || maxHeight < COMPACT_H
            CarHud(frame, link, compact, Modifier.fillMaxSize(), top = hudTop, note = stageNote(stage, frame))
        }
    }

    /**
     * The car's view at the stage's box, under the shell. Built the first time a page has a
     * place for it; from then on always attached: off screen and not drawn (and paused,
     * [onSlot]) while the page has none.
     */
    @Composable
    private fun StageLayer() {
        var ever by remember { mutableStateOf(false) }
        val box = stageBox
        if (placed && box != null) ever = true
        if (!ever || box == null) return
        val shown = placed
        CarStageView(stage, Modifier
            .layout { m, c ->
                val p = m.measure(Constraints.fixed(box.width.toInt().coerceAtLeast(1), box.height.toInt().coerceAtLeast(1)))
                layout(c.maxWidth, c.maxHeight) {
                    // hidden: off screen at its size (the surface is not resized), out of the touches' way
                    if (shown) p.place(box.left.toInt(), box.top.toInt()) else p.place(-4 * p.width - c.maxWidth, 0)
                }
            }
            .drawWithContent { if (shown) drawContent() })
    }

    private fun extras(i: Intent?) {
        i ?: return
        i.getStringExtra(Dest.EXTRA)?.let { s ->
            val d = Dest.parse(s)
            android.util.Log.i("MegaOpen", "dest: $s -> ${d?.path ?: "unknown"}")
            if (d != null) links.trySend(d)
        }
        if (BuildConfig.DEBUG && i.hasExtra(DEMO)) graph.demo.value = i.getBooleanExtra(DEMO, false)
        if (BuildConfig.DEBUG && i.hasExtra(BENCH)) {
            ua.megaopen.companion.link.Bench.set(this, graph.usb, i.getStringExtra(BENCH))
            graph.connection.poke()
        }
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

/** Under this the stage's box gets the compact HUD. */
private val COMPACT_W = 480.dp
private val COMPACT_H = 360.dp
