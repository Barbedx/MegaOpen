package ua.megaopen.companion.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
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
import androidx.compose.runtime.LaunchedEffect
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
import ua.megaopen.companion.perm.Permissions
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
 * In a small window (the launcher's slot, a split screen: ui/slot) the app is the car's dashboard
 * ([CarActivity][ua.megaopen.companion.car.CarActivity]), never the menu, while Settings › car_slotCar
 * is on: checked at start, on each new intent and on each change of the window, since a running
 * MainActivity (singleTask, the window changes in its manifest) can be moved into the slot without
 * being created again (owner, 2026-12-15: the slot showed the menu with its bottom bar at times).
 *
 * Extras:
 *  - [Dest.EXTRA] (`dest`, a String address, ui/shell/Dest): open there, at start or on a new intent;
 *  - [DEMO] (`demo`, a boolean, debug builds only): made-up driving for this process (AppGraph.demo);
 *  - [BENCH] (`bench`, a String, debug builds only): the board over the PC's TCP bridge, kept (link/Bench).
 */
class MainActivity : ComponentActivity() {
    companion object {
        /** Debug extra: made-up driving for this process. */
        const val DEMO = "demo"
        /** Debug extra: the board over the PC's TCP bridge, `host:port` or "off" (link/Bench, docs/design/bench-avd.md). */
        const val BENCH = "bench"
        /** The permissions asked once ever at start: the file and the location's key. */
        private const val ASKED = "asked"
        private const val ASKED_LOCATION = "location"
    }

    private val graph get() = (application as App).graph
    private val firstAsk = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        graph.permissions.refresh()
        if (res[Manifest.permission.ACCESS_FINE_LOCATION] == true) CompanionService.retype(this)
    }
    /** Addresses for the shell: the `dest` extra at start and on each new intent. */
    private val links = Channel<Dest>(Channel.CONFLATED)
    private var resumed = false
    /** State: StageArea draws the boost graph only on the «Машинка» section ([StageSlot.Full]). */
    private var stageSlot: StageSlot by mutableStateOf(StageSlot.None)
    private lateinit var stage: CarStage
    /** The page has a place for the car (its slot is not None). */
    private var placed by mutableStateOf(false)
    /** The stage's box on the page, in the root's px (the last one while [placed] is false). */
    private var stageBox by mutableStateOf<Rect?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (toCarIfSlot()) return
        // One system dialog at start: the notifications (each start until given) and the location
        // (the GPS track: once ever; after that only Settings › Permissions asks)
        val prefs = getSharedPreferences(ASKED, MODE_PRIVATE)
        val ask = Permissions.firstAsk(
            notifications = Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED,
            location = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED,
            locationAsked = prefs.getBoolean(ASKED_LOCATION, false),
        )
        if (Manifest.permission.ACCESS_FINE_LOCATION in ask) prefs.edit().putBoolean(ASKED_LOCATION, true).apply()
        if (ask.isNotEmpty()) firstAsk.launch(ask)
        // on screen: the service takes the types a boot start was refused (the GPS track's location)
        CompanionService.retype(this)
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
                            AppShell(graph, stage = { m -> StageArea(m) }, links = links.receiveAsFlow(),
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
    private fun StageArea(modifier: Modifier) {
        val frame by graph.car.frames.collectAsStateWithLifecycle()
        val link by graph.car.links.collectAsStateWithLifecycle()
        BoxWithConstraints(modifier.onGloballyPositioned { c -> stageBox = Rect(c.positionInRoot(), c.size.toSize()) }) {
            // the scene beside a page (Settings › car look, Service › by hand): the small HUD
            val compact = maxWidth < COMPACT_W || maxHeight < COMPACT_H
            // the overview in portrait draws its own (CompactOverview: the speed, the chips, nothing twice)
            val slotNow = ua.megaopen.companion.ui.shell.LocalShell.current.stage
            // the «Машинка» section: the boost's 30 s under the chips (pip-dashboard.md)
            if (slotNow != StageSlot.Under) CarHud(frame, link, compact, Modifier.fillMaxSize(), note = stageNote(stage, frame),
                history = if (slotNow == StageSlot.Full) graph.history else null)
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
        // When to build (StageGate): in front (RESUMED) at once; seen but not in front (STARTED: a
        // permission dialog over us, a split screen on Android 9) after STAGE_WAIT_MS, unless CarActivity
        // shows the car by then. The scene is seconds of the main thread on a cold unit; built while
        // CarActivity came up over us (it builds its own) it held the one main thread both share past 5 s
        // («not responding», Findings 2026-12-16): a mitigation, the full fix is the glbs loaded async.
        val life by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
        val hosts by graph.presence.shown.collectAsStateWithLifecycle()
        var waited by remember { mutableStateOf(false) }
        LaunchedEffect(life) { waited = false; if (life == Lifecycle.State.STARTED) { kotlinx.coroutines.delay(StageGate.WAIT_MS); waited = true } }
        if (placed && box != null && StageGate.build(life, waited, CarPresence.Host.CarScreen in hosts)) ever = true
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

    // Moved into the launcher's slot or resized without being created again (the manifest's configChanges).
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isFinishing) toCarIfSlot()
    }

    /**
     * In the launcher's slot (a small window, ui/slot) with Settings › car_slotCar on: hand the window
     * to the car's dashboard and finish. Started from here with no launch display, so it opens on this
     * activity's display, the slot's (CarActivity's own task; seen on the emulator 2026-12-15). The
     * figures go to the board's log.
     */
    private fun toCarIfSlot(): Boolean {
        val (embedded, line) = slot(this)
        val toCar = embedded && graph.settings.values.value.car.slotCar
        val log = "$line${if (toCar) " car" else ""}"
        if (log != graph.slotLine) android.util.Log.i("MegaOpen", log)
        graph.slotLine = log
        if (!toCar) return false
        startActivity(Intent(this, ua.megaopen.companion.car.CarActivity::class.java))
        finish()
        return true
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
        if (toCarIfSlot()) return
        CompanionService.start(this)
        extras(intent)
    }
}

/** Under this the stage's box gets the compact HUD. */
private val COMPACT_W = 480.dp
private val COMPACT_H = 360.dp

/**
 * When MainActivity builds its 3D scene (Findings 2026-12-16): at once in front; when seen but not in
 * front, after [WAIT_MS] and only if CarActivity does not show the car (it builds its own scene on the
 * same main thread). Pure: StageGateTest.
 */
internal object StageGate {
    const val WAIT_MS = 1_500L

    fun build(life: Lifecycle.State, waited: Boolean, carScreenShown: Boolean): Boolean = when {
        life.isAtLeast(Lifecycle.State.RESUMED) -> true
        life == Lifecycle.State.STARTED -> waited && !carScreenShown
        else -> false
    }
}
