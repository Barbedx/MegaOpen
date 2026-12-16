package ua.megaopen.companion.car

import android.app.ActivityOptions
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ua.megaopen.carview.CarState
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.companion.App
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.R
import ua.megaopen.companion.car.stage.CarHud
import ua.megaopen.companion.car.stage.CarStage
import ua.megaopen.companion.car.stage.CarStageView
import ua.megaopen.companion.car.stage.PipHud
import ua.megaopen.companion.car.stage.StageButton
import ua.megaopen.companion.car.stage.stageNote
import ua.megaopen.companion.service.CompanionService
import ua.megaopen.companion.ui.CompanionTheme
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.MainActivity
import ua.megaopen.companion.ui.overview.CompactOverview
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.Nav
import ua.megaopen.companion.ui.shell.StageSlot
import ua.megaopen.companion.ui.slot

/**
 * The 3D car in its own task (manifest), so the head unit's picture-in-picture and the
 * launcher's slot take only the car (architecture §3.6). Its own [CarStage].
 *  - The launcher's slot or a split screen (a small window, ui/slot): the overview's compact
 *    block over the car, the same in every small window (owner, 2026-12-15: the small screen is
 *    one dashboard, the sets swiped at the top, no menu); an address from it and a tap on the car
 *    open the app full screen.
 *  - PiP of any shape: the speed in figures and the boost's 30 s graph at the window's edges
 *    ([PipHud]; pip-dashboard.md), the car between them; a tap opens the app full screen.
 *  - Full screen: as the «Машинка» section (CarHud over the car, the boost graph under the
 *    chips) with the buttons App, PiP and reset the view.
 *  - [EXTRA_PIP]: go into PiP as soon as the scene is ready (the «Машинка» section's PiP button).
 *    «PiP on leaving» (CarLook.autoPip) stays.
 * Debug extras (debug builds only): `test` (a CarDemo.parse spec: the car by hand), `view`
 * ("<yaw>,<pitch>,<distance>"), `slot` (boolean: draw as in the launcher's slot, for the emulator,
 * whose screen can be the slot's size but never embeds it), `gfxLoad` (int, ms added to each frame's time: the governor
 * steps down; 0 takes it off), and `body`, `doorSize`, `doorCarOnly`, `doorOpacity` (written to
 * the settings at start).
 * A small window draws under the small windows' graphics budget ([Surface.SMALL]).
 */
class CarActivity : ComponentActivity() {
    companion object {
        /** Extra (boolean): enter picture-in-picture as soon as the scene is ready. */
        const val EXTRA_PIP = "pip"
    }

    private val graph get() = (application as App).graph
    private lateinit var stage: CarStage
    private var pip by mutableStateOf(false)
    /** [EXTRA_PIP] asked and not done yet. */
    private var pipWanted = false
    /** Debug extra `slot`: draw as in the launcher's slot. */
    private var asSlot by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The car's one stream runs in the service: opened from its own launcher icon, start it;
        // on screen (the launcher's slot after a boot), it may take the types a boot start was refused (the GPS track)
        CompanionService.retype(this)
        if (Build.VERSION.SDK_INT >= 26) pip = isInPictureInPictureMode
        pipWanted = intent?.getBooleanExtra(EXTRA_PIP, false) == true
        // adb test hooks (debug builds only: the activity is exported, and a release build must
        // not take its look from any app's intent): into the stored look before the stage reads it
        if (BuildConfig.DEBUG) lifecycleScope.launch {
            val stored = graph.settings.values.first { it.loaded }.car
            var l = stored
            intent?.getStringExtra("body")?.let { l = l.copy(body = it) }
            intent?.getStringExtra("doorSize")?.toIntOrNull()?.let { l = l.copy(doorSize = it.coerceIn(40, 120)) }
            intent?.getStringExtra("doorCarOnly")?.let { l = l.copy(doorCarOnly = it == "1") }
            intent?.getStringExtra("doorOpacity")?.toIntOrNull()?.let { l = l.copy(doorOpacity = it.coerceIn(30, 100)) }
            if (l != stored) graph.settings.setCar(l)
        }
        stage = CarStage(this, graph, "car")
        lifecycleScope.launch {
            stage.view.filterNotNull().first()
            testIntent(intent)
            // the scene is there: PiP if asked, once resumed
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (pipWanted) { pipWanted = false; enterPip() }
            }
        }
        setContent { CompanionTheme { Screen() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        testIntent(intent)
        // already running (singleTask): the «Машинка» section's PiP button again
        if (intent.getBooleanExtra(EXTRA_PIP, false)) {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && stage.view.value != null) enterPip() else pipWanted = true
        }
    }

    // adb: --es test "<CarDemo.parse spec>" --es view "<yaw>,<pitch>,<distance>": a fixed scene to look at.
    private fun testIntent(i: Intent?) {
        if (!BuildConfig.DEBUG) return   // adb test hooks: debug builds only
        if (i?.hasExtra("slot") == true) asSlot = i.getBooleanExtra("slot", false)
        // --ei gfxLoad N: N ms added to every frame's time of every car view (the governor's check); 0: off
        if (i?.hasExtra("gfxLoad") == true) graph.gfx.loadMs = i.getIntExtra("gfxLoad", 0)
        i?.getStringExtra("test")?.let { hand(CarDemo.parse(it)) }
        i?.getStringExtra("view")?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.size == 3 }
            ?.let { stage.lookFrom(it[0], it[1], it[2]) }
    }

    /** The car by hand ([CarFeed.manual]), shown at once; null: back to the sources. */
    private fun hand(s: CarState?) {
        graph.car.manual.value = s
        s?.let { stage.show(it) }
    }

    // Really on screen, for the door window's «Auto» (CarLook.doorWhen): resumed (full screen,
    // the launcher's slot while it is the page shown), or in PiP and not stashed at the edge.
    // onStart/onStop alone said "shown" for a PiP tucked away or a slot on another launcher page
    // (owner, 2026-12-12: the window never came while the car sat in PiP).
    private var resumed = false
    private var stashed = false
    private fun visibility() {
        graph.presence.set(CarPresence.Host.CarScreen, resumed || (pip && !stashed))
    }

    override fun onResume() { super.onResume(); resumed = true; visibility() }
    override fun onPause() { resumed = false; visibility(); super.onPause() }
    override fun onStop() { resumed = false; pip = false; graph.presence.set(CarPresence.Host.CarScreen, false); super.onStop() }

    @androidx.annotation.RequiresApi(31)
    override fun onPictureInPictureUiStateChanged(state: android.app.PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(state)
        stashed = state.isStashed
        visibility()
    }

    override fun onDestroy() {
        graph.car.manual.value = null
        super.onDestroy()
    }

    /**
     * The app's menu (MainActivity), at [dest] if given. [fullScreen]: from the car in a small
     * window, in a task of its own on the main display, so it does not open inside the slot (if
     * the head unit puts it there anyway, MainActivity hands the slot back to the car).
     */
    private fun openMenu(fullScreen: Boolean, dest: Dest? = null) {
        val i = Intent(this, MainActivity::class.java)
        dest?.let { i.putExtra(Dest.EXTRA, it.path) }
        // the page's button: MainActivity is singleTask, so it opens in its own task either way
        if (!fullScreen) { startActivity(i); return }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val o = if (Build.VERSION.SDK_INT >= 26) ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY).toBundle() else null
        startActivity(i, o)
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(9, 16)).build())
        } catch (e: IllegalStateException) {
            // the head unit's firmware may not allow PiP for this app
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (stage.look.value?.autoPip == true) enterPip()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        pip = inPip
        if (!inPip) stashed = false
        visibility()
    }

    @Composable
    private fun Screen() {
        val frame by graph.car.frames.collectAsStateWithLifecycle()
        val link by graph.car.links.collectAsStateWithLifecycle()
        // No background: the car's view paints the whole window.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            CarStageView(stage, Modifier.fillMaxSize())
            // A small window (PiP, the launcher's slot, a split screen: ui/slot): PiP the speed and
            // the boost graph, the slot its dashboard; a tap on the car opens the app full screen. Measured live: resizing the
            // window switches at once (maxWidth/maxHeight are read for that).
            val small = pip || asSlot || (maxWidth.value > 0f && maxHeight.value > 0f && slot(this@CarActivity).first)
            SideEffect {
                stage.onTap(if (small) ({ openMenu(fullScreen = true) }) else null)
                stage.surface(if (small) Surface.SMALL else Surface.FULL)   // the small windows' graphics budget
            }
            if (pip) {
                PipHud(frame, graph.history, Modifier.fillMaxSize())
                return@BoxWithConstraints
            }
            if (small) {
                SlotDashboard(frame, link, maxHeight)
                return@BoxWithConstraints
            }
            CarHud(frame, link, compact = false, modifier = Modifier.fillMaxSize(), note = stageNote(stage, frame),
                history = graph.history)
            Column(Modifier.align(Alignment.TopEnd).padding(Dimens.Pad), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                StageButton(Icons.Filled.Apps, stringResource(R.string.car_menu)) { openMenu(fullScreen = false) }
                if (Build.VERSION.SDK_INT >= 26) StageButton(Icons.Filled.PictureInPictureAlt, stringResource(R.string.car_pip)) { enterPip() }
                StageButton(Icons.Filled.Refresh, stringResource(R.string.car_reset_view)) { stage.resetView() }
            }
        }
    }

    /**
     * The launcher's slot: the overview's compact block at the top (at most [StageSlot.UNDER_MAX] of
     * the height, as MainActivity's overview in portrait) and the compact CarHud below it. The block's
     * addresses open the app full screen there.
     */
    @Composable
    private fun SlotDashboard(frame: CarFeed.Frame?, link: CarFeed.Link, height: Dp) {
        val nav = remember {
            object : Nav {
                override val here: Dest = Dest.START
                override fun go(dest: Dest) = openMenu(fullScreen = true, dest = dest)
                override fun back() {}
            }
        }
        var blockPx by remember { mutableIntStateOf(0) }
        CarHud(frame, link, compact = true, modifier = Modifier.fillMaxSize(), top = with(LocalDensity.current) { blockPx.toDp() },
            note = stageNote(stage, frame))
        CompositionLocalProvider(LocalNav provides nav) {
            CompactOverview(graph, Modifier.heightIn(max = height * StageSlot.UNDER_MAX).onSizeChanged { blockPx = it.height })
        }
    }
}
