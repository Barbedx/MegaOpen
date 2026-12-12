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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ua.megaopen.carview.CarModel
import ua.megaopen.carview.CarState
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.companion.App
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.MainActivity
import ua.megaopen.companion.ui.slot
import ua.megaopen.companion.service.CompanionService
import ua.megaopen.companion.ui.CompanionTheme
import ua.megaopen.companion.ui.rememberClock

/**
 * The 3D car (module :carview) on the app's car stream (AppGraph.car, run by
 * the service); for the head unit's picture-in-picture window as much as full
 * screen. Its own task (manifest), so PiP takes only the car, not the rest of
 * the app. The parts: CarStatus (speed, source, chips), CarControls (the bar),
 * CarSettingsSheet, Telemetry.
 */
class CarActivity : ComponentActivity() {
    private companion object {
        const val PAGE_TYRES = 0
        const val PAGE_GRAPHS = 1
        const val PAGE_CAR = 2
        /** The graphs' sample period (Telemetry.History: 150 of them, 15 s). */
        const val HISTORY_MS = 100L
    }

    private val graph get() = (application as App).graph
    private lateinit var car: FilamentCarView
    private var look by mutableStateOf<CarLook?>(null)
    /** The CC model on screen: roof up (the sedan) or stowed; the view starts stowed. */
    private var roofUpShown = false
    private var pip by mutableStateOf(false)
    private var frame by mutableStateOf<CarFeed.Frame?>(null)
    private var fps by mutableIntStateOf(0)
    private var error by mutableStateOf("")
    /** The controls bar (and the adb test intent): while set, the car shows this, not the sources ([CarFeed.manual]). */
    private var manual by mutableStateOf<CarState?>(null)
    private val history = Telemetry.History()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The car's one stream runs in the service: opened from its own launcher icon, start it.
        CompanionService.start(this)
        if (Build.VERSION.SDK_INT >= 26) pip = isInPictureInPictureMode
        // The look is in the DataStore: the car view is built once it is read.
        lifecycleScope.launch {
            val stored = graph.settings.values.first { it.loaded }.car
            var l = stored
            // adb test hooks (debug builds only: the activity is exported, and a
            // release build must not take its look from any app's intent)
            if (BuildConfig.DEBUG) {
                intent?.getStringExtra("body")?.let { l = l.copy(body = it) }
                intent?.getStringExtra("doorSize")?.toIntOrNull()?.let { l = l.copy(doorSize = it.coerceIn(40, 120)) }
                intent?.getStringExtra("doorCarOnly")?.let { l = l.copy(doorCarOnly = it == "1") }
                intent?.getStringExtra("doorOpacity")?.toIntOrNull()?.let { l = l.copy(doorOpacity = it.coerceIn(30, 100)) }
            }
            if (l != stored) graph.settings.setCar(l)
            start(l)
        }
    }

    private fun start(l: CarLook) {
        look = l
        car = FilamentCarView(this).apply {
            model = CarModel.load(assets, l.body)
            quality = l.quality
            paint(l.paint, l.finish, l.rims)
            lampTint(l.head, l.position)
            plate(CarLook.plateOr(l, assets))
            road(l.road)   // at start too: the style was applied only when changed
            onFps = { fps = it }
            onError = { error = it }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.car.frames.filterNotNull().collect { f ->
                    frame = f
                    car.set(f.state)
                }
            }
        }
        // The graphs' samples on their own clock: a frame comes only on a change.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    graph.car.frames.value?.let { history.add(it.values) }
                    delay(HISTORY_MS)
                }
            }
        }
        testIntent(intent)
        setContent { CompanionTheme { Screen() } }
    }

    // adb: --es test "<CarDemo.parse spec>" --es view "<yaw>,<pitch>,<distance>": a fixed scene to look at.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (::car.isInitialized) testIntent(intent)
    }

    private fun testIntent(i: Intent?) {
        if (!BuildConfig.DEBUG) return   // adb test hooks: debug builds only
        i?.getStringExtra("test")?.let { hand(CarDemo.parse(it)) }
        i?.getStringExtra("view")?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.size == 3 }
            ?.let { car.lookFrom(it[0], it[1], it[2]) }
    }

    // Really on screen, for the door window's «Auto» (CarLook.doorWhen): resumed (full screen,
    // the launcher's slot while it is the page shown), or in PiP and not stashed at the edge.
    // onStart/onStop alone said "shown" for a PiP tucked away or a slot on another launcher page
    // (owner, 2026-12-12: the window never came while the car sat in PiP).
    private var resumed = false
    private var stashed = false
    private fun visibility() {
        val v = resumed || (pip && !stashed)
        if (graph.carScreen.value != v) graph.carScreen.value = v
    }

    override fun onResume() { super.onResume(); resumed = true; visibility() }
    override fun onPause() { resumed = false; visibility(); super.onPause() }
    override fun onStop() { resumed = false; pip = false; graph.carScreen.value = false; super.onStop() }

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

    /** The car by hand ([CarFeed.manual]), shown at once; null: back to the sources. */
    private fun hand(s: CarState?) {
        manual = s
        graph.car.manual.value = s
        s?.let { car.set(it) }
    }

    private fun applyLook(l: CarLook) {
        val bodyChanged = l.body != look?.body
        look = l
        lifecycleScope.launch {
            graph.settings.setCar(l)
            // the new view is built from the stored look: rebuild once it is there
            if (bodyChanged) recreate()
        }
        if (bodyChanged) return
        car.quality = l.quality
        car.paint(l.paint, l.finish, l.rims)
        car.lampTint(l.head, l.position)
        car.plate(CarLook.plateOr(l, assets))
        car.road(l.road)
    }

    /**
     * The app's menu (MainActivity, never redirected back to the car). [fullScreen]: from the car in
     * the launcher's slot, in a task of its own on the main display, so it does not open inside the
     * slot again.
     */
    private fun openMenu(fullScreen: Boolean) {
        val i = Intent(this, MainActivity::class.java).putExtra(MainActivity.MENU, true)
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
        if (look?.autoPip == true) enterPip()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        pip = inPip
        if (!inPip) stashed = false
        visibility()
    }

    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    @Composable
    private fun Screen() {
        // A wide PiP: the compact layout, no buttons or bars. A tall small window (PiP, the
        // launcher's slot) shows the car alone: see below.
        val compact = pip
        var settings by remember { mutableStateOf(false) }
        // the test-by-hand bar: developer mode only (CarLook.dev), hidden until its button is pressed
        var test by remember { mutableStateOf(false) }
        var tele by remember { mutableStateOf(false) }
        val tyres by graph.tyres.collectAsStateWithLifecycle()
        val link by graph.car.links.collectAsStateWithLifecycle()
        rememberClock()   // the badge's age and the graphs move once a second even on a parked car
        val f = frame
        val shown = manual ?: f?.state
        val l = look ?: return
        // No background here: the SurfaceView draws under the window, an opaque
        // parent would hide it.
        // The CC's roof does not fold yet: the model changes with the roof's state (the sedan with its
        // roof up, the CC stowed), behind a dip to black: fade out, swap, fade in.
        val veil = remember { Animatable(0f) }
        val roof = shown?.roofUp
        LaunchedEffect(roof) {
            // the bought CC folds its roof itself (CarScene): no swap
            if (look?.body != "cc" || car.model.roof.isNotEmpty() || roof == null || roof == roofUpShown) return@LaunchedEffect
            veil.animateTo(1f, tween(220))
            roofUpShown = roof
            car.model = CarModel.load(assets, if (roof) "sedan" else "cc_open")
            car.reload()
            delay(250)
            veil.animateTo(0f, tween(350))
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            AndroidView(factory = { car }, modifier = Modifier.fillMaxSize())
            if (veil.value > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = veil.value)))
            // A small tall window (PiP, the launcher's slot: ui/slot, as MainActivity tells it): the car
            // alone, nothing over it (owner, 2026-12-12); a tap on it opens the menu full screen. Full
            // screen in portrait keeps the buttons: 1.20.5 hid them there too and left no way to the
            // menu (owner). Measured live: resizing the window switches at once.
            val carOnly = maxHeight > maxWidth && slot(this@CarActivity).first
            SideEffect { car.onTap = if (carOnly) ({ openMenu(fullScreen = true) }) else null }
            if (carOnly) return@BoxWithConstraints

            // The narrow window (PiP, the launcher's slot): swipe between the pages, the car last and first shown
            val pager = rememberPagerState(initialPage = PAGE_CAR) { 3 }
            if (compact) {
                HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                    when (page) {
                        PAGE_TYRES -> Telemetry.TyresPage(f?.values.orEmpty(), tyres, l.pageOpacity / 100f, Modifier.fillMaxSize())
                        PAGE_GRAPHS -> Telemetry.GraphsPage(f?.values.orEmpty(), history, l.pageOpacity / 100f, Modifier.fillMaxSize())
                        else -> Box(Modifier.fillMaxSize())
                    }
                }
                Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(3) { Box(Modifier.size(6.dp).background(if (pager.currentPage == it) Color.White else Color(0x66FFFFFF), CircleShape)) }
                }
            }
            val carPage = !compact || pager.currentPage == PAGE_CAR

            if (carPage) CarSpeed(shown, f?.source, manual != null, fps.takeIf { l.dev && l.showFps }, error, compact, link, System.currentTimeMillis(), Modifier.align(Alignment.TopStart))

            // buttons, top right
            if (!compact) Column(Modifier.align(Alignment.TopEnd).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                RoundButton({ openMenu(fullScreen = false) }) { Icon(Icons.Filled.Menu, stringResource(R.string.car_menu)) }
                if (Build.VERSION.SDK_INT >= 26) RoundButton({ enterPip() }) { Icon(Icons.Filled.PictureInPictureAlt, stringResource(R.string.car_pip)) }
                RoundButton({ tele = !tele }) { Icon(Icons.Filled.ShowChart, stringResource(R.string.tel_title)) }
                if (l.dev) RoundButton({ test = !test; settings = false }) { Icon(Icons.Filled.Tune, stringResource(R.string.car_test)) }
                RoundButton({ settings = !settings; test = false }) { Icon(Icons.Filled.Settings, stringResource(R.string.car_settings)) }
                RoundButton({ car.resetView() }) { Icon(Icons.Filled.Refresh, stringResource(R.string.car_reset_view)) }
            }

            // status, bottom; in PiP the controls are gone: the status chips (the handbrake …) show there
            if (carPage && f != null && shown != null && (compact || !(l.dev && test))) CarChips(shown, f.values, compact, Modifier.align(Alignment.BottomStart))

            if (tele && !compact && f != null) Telemetry.Panel(f.values, history, tyres, Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 72.dp, bottom = 140.dp))
            if (settings && !compact) CarSettingsSheet(l, { applyLook(it) }) { settings = false }
            if (l.dev && test && !compact) CarControls(
                demo = l.demo, shown = shown ?: CarState(), byHand = manual != null, roofChip = l.body == "cc",
                put = { s -> if (l.demo) applyLook(l.copy(demo = false)); hand(s) },
                live = { hand(null); if (l.demo) applyLook(l.copy(demo = false)) },
                auto = { hand(null); applyLook(l.copy(demo = !l.demo)) },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}
