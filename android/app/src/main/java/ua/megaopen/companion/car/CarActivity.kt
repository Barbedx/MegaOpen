package ua.megaopen.companion.car

import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ua.megaopen.carview.CarDisplay
import ua.megaopen.carview.CarModel
import ua.megaopen.carview.CarState
import ua.megaopen.carview.CarView
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.carview.Door
import ua.megaopen.carview.Window
import ua.megaopen.carview.Finish
import ua.megaopen.carview.LampTint
import ua.megaopen.carview.Quality
import ua.megaopen.companion.App
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.CompanionTheme
import kotlin.math.roundToInt

/**
 * The 3D car (module :carview) fed from the canbox and the board (CarFeed); for
 * the head unit's picture-in-picture window as much as full screen. Its own task
 * (manifest), so PiP takes only the car, not the rest of the app.
 */
class CarActivity : ComponentActivity() {
    private lateinit var car: CarDisplay
    private lateinit var prefs: CarPrefs
    private var look by mutableStateOf<CarPrefs.Look?>(null)
    /** The CC model on screen: roof up (the sedan) or stowed; the view starts stowed. */
    private var roofUpShown = false
    private var pip by mutableStateOf(false)
    private var frame by mutableStateOf<CarFeed.Frame?>(null)
    private var fps by mutableIntStateOf(0)
    private var error by mutableStateOf("")
    /** The test panel: while set, the car shows this, not the sources. */
    private var manual by mutableStateOf<CarState?>(null)
    private val history = Telemetry.History()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = CarPrefs(this)
        var l = prefs.read()
        intent?.getStringExtra("engine")?.let { e -> l = l.copy(engine = e); prefs.write(l) }
        intent?.getStringExtra("body")?.let { b -> l = l.copy(body = b); prefs.write(l) }
        look = l
        car = (if (l.engine == "filament") FilamentCarView(this) else CarView(this)).apply {
            model = CarModel.load(assets, l.body)
            quality = l.quality
            paint(l.paint, l.finish, l.rims)
            lampTint(l.head, l.position)
            plate(l.plate)
            onFps = { fps = it }
            onError = { error = it }
        }
        val graph = (application as App).graph
        val feed = CarFeed(SyuCanbus(applicationContext), graph.connection.board)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                feed.run(demo = { look?.demo == true }) { f ->
                    history.add(f.values)
                    frame = f
                    val shown = manual ?: f.state
                    car.set(shown)
                    graph.carOverride.value = if (manual != null || f.source == "demo") shown else null
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 26) pip = isInPictureInPictureMode
        testIntent(intent)
        setContent { CompanionTheme { Screen() } }
    }

    // adb: --es test "<CarDemo.parse spec>" --es view "<yaw>,<pitch>,<distance>": a fixed scene to look at.
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        testIntent(intent)
    }

    private fun testIntent(i: android.content.Intent?) {
        i?.getStringExtra("test")?.let { manual = CarDemo.parse(it); car.set(manual!!) }
        i?.getStringExtra("view")?.split(',')?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.size == 3 }
            ?.let { car.lookFrom(it[0], it[1], it[2]) }
    }

    override fun onDestroy() {
        (application as App).graph.carOverride.value = null
        super.onDestroy()
    }

    private fun applyLook(l: CarPrefs.Look) {
        val engineChanged = l.engine != look?.engine || l.body != look?.body
        look = l
        prefs.write(l)
        if (engineChanged) { recreate(); return }
        car.quality = l.quality
        car.paint(l.paint, l.finish, l.rims)
        car.lampTint(l.head, l.position)
        car.plate(l.plate)
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(if (look?.pipTall == true) Rational(9, 16) else Rational(16, 10)).build())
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
    }

    private val graph get() = (application as App).graph

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Screen() {
        var settings by remember { mutableStateOf(false) }
        // the controls bar: on screen from the start (the owner tests with it); the tune button hides it
        var test by remember { mutableStateOf(true) }
        var tele by remember { mutableStateOf(false) }
        val tyres by graph.tyres.collectAsStateWithLifecycle()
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
            val fv = car as? FilamentCarView
            // the bought CC folds its roof itself (CarScene): no swap
            if (fv == null || look?.body != "cc" || fv.model.roof.isNotEmpty() || roof == null || roof == roofUpShown) return@LaunchedEffect
            veil.animateTo(1f, tween(220))
            roofUpShown = roof
            fv.model = CarModel.load(assets, if (roof) "sedan" else "cc_open")
            fv.reload()
            delay(250)
            veil.animateTo(0f, tween(350))
        }
        Box(Modifier.fillMaxSize()) {
            AndroidView(factory = { car.view }, modifier = Modifier.fillMaxSize())
            if (veil.value > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = veil.value)))

            // speed, top left
            Column(Modifier.align(Alignment.TopStart).padding(if (pip) 6.dp else 18.dp)) {
                val kmh = shown?.speedKmh?.roundToInt()
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(kmh?.toString() ?: "–", color = Color.White, fontWeight = FontWeight.Light,
                        fontSize = if (pip) 28.sp else 56.sp)
                    Text(" " + stringResource(R.string.car_kmh), color = Color(0xFF9AA1AB),
                        fontSize = if (pip) 11.sp else 16.sp, modifier = Modifier.padding(bottom = if (pip) 4.dp else 10.dp))
                }
                if (!pip) {
                    val src = if (manual != null) stringResource(R.string.car_src_manual) else when (f?.source) {
                        "canbox" -> stringResource(R.string.car_src_canbox)
                        "board" -> stringResource(R.string.car_src_board)
                        "canbox+board" -> stringResource(R.string.car_src_both)
                        "demo" -> stringResource(R.string.car_src_demo)
                        else -> stringResource(R.string.car_src_none)
                    }
                    Text(if (l.showFps) "$src · $fps fps" else src, color = Color(0xFF7D8490), fontSize = 12.sp)
                    if (error.isNotEmpty()) Text(stringResource(R.string.car_error, error), color = Color(0xFFEF9A9A), fontSize = 12.sp)
                }
            }

            // buttons, top right
            if (!pip) Column(Modifier.align(Alignment.TopEnd).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (Build.VERSION.SDK_INT >= 26) RoundButton({ enterPip() }) { Icon(Icons.Filled.PictureInPictureAlt, stringResource(R.string.car_pip)) }
                RoundButton({ tele = !tele }) { Icon(Icons.Filled.ShowChart, stringResource(R.string.tel_title)) }
                RoundButton({ test = !test; settings = false }) { Icon(Icons.Filled.Tune, stringResource(R.string.car_test)) }
                RoundButton({ settings = !settings; test = false }) { Icon(Icons.Filled.Settings, stringResource(R.string.car_settings)) }
                RoundButton({ car.resetView() }) { Icon(Icons.Filled.Refresh, stringResource(R.string.car_reset_view)) }
            }

            // status, bottom
            // in PiP the controls are gone: the status chips (the handbrake …) show there
            if (f != null && shown != null && (pip || !test)) {
                val v = f.values
                val chips = buildList {
                    val lamps = shown.lamps
                    if (lamps.main) add(R.string.car_st_main to Color(0xFF64B5F6))
                    else if (lamps.dipped) add(R.string.car_st_dipped to Color(0xFF81C784))
                    else if (lamps.position) add(R.string.car_st_position to Color(0xFF81C784))
                    if (lamps.fogFront || lamps.fogRear) add(R.string.car_st_fog to Color(0xFFFFD54F))
                    if ((v["handbrake"] ?: 0.0) != 0.0) add(R.string.car_st_handbrake to Color(0xFFE57373))
                    if (shown.doors.isNotEmpty()) add(
                        (if (shown.doors == setOf(Door.BOOT)) R.string.car_st_boot else R.string.car_st_door) to Color(0xFFE57373))
                }
                if (chips.isNotEmpty()) FlowRow(
                    Modifier.align(Alignment.BottomStart).padding(if (pip) 4.dp else 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    chips.forEach { (text, c) -> Chip(stringResource(text), c, small = pip) }
                }
            }

            if (tele && !pip && f != null) Telemetry.Panel(f.values, history, tyres, Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 72.dp))
            if (settings && !pip) Settings(l, { applyLook(it) }) { settings = false }
            if (test && !pip) Controls(Modifier.align(Alignment.BottomCenter))
        }
    }

    /**
     * Live controls on screen, no menu: speed, steering, auto drive (the demo),
     * back to the car's data, every door, lamp and indicator. Touching one takes
     * the car over by hand from what it shows now.
     */
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Controls(modifier: Modifier) {
        val l = look ?: return
        val m = manual ?: frame?.state ?: CarState()
        fun put(s: CarState) {
            if (l.demo) applyLook(l.copy(demo = false))
            manual = s; car.set(s)
            (application as App).graph.carOverride.value = s
        }
        @Composable
        fun chip(on: Boolean, text: Int, suffix: String = "", click: () -> Unit) =
            FilterChip(selected = on, onClick = click, label = { Text(stringResource(text) + suffix, fontSize = 12.sp) }, modifier = Modifier.height(30.dp))
        Surface(modifier.fillMaxWidth().padding(8.dp), shape = RoundedCornerShape(16.dp), color = Color(0xD914161B)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.car_t_speed, m.speedKmh.roundToInt()), color = Color(0xFFD7DBE1), fontSize = 12.sp, modifier = Modifier.widthIn(min = 96.dp))
                    Slider(m.speedKmh, { put(m.copy(speedKmh = it)) }, valueRange = 0f..160f, modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.car_t_steer, m.steeringDeg.roundToInt()), color = Color(0xFFD7DBE1), fontSize = 12.sp, modifier = Modifier.widthIn(min = 96.dp))
                    Slider(m.steeringDeg, { put(m.copy(steeringDeg = it)) }, valueRange = -540f..540f, modifier = Modifier.weight(1f))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    chip(l.demo, R.string.car_t_auto) { manual = null; applyLook(l.copy(demo = !l.demo)) }
                    chip(manual == null && !l.demo, R.string.car_t_live) { manual = null; if (l.demo) applyLook(l.copy(demo = false)); car.set(frame?.state ?: CarState()) }
                    listOf(Door.FL to R.string.car_t_fl, Door.FR to R.string.car_t_fr, Door.RL to R.string.car_t_rl,
                        Door.RR to R.string.car_t_rr, Door.BOOT to R.string.car_t_boot, Door.HOOD to R.string.car_t_hood).forEach { (d, name) ->
                        chip(d in m.doors, name) { put(m.copy(doors = if (d in m.doors) m.doors - d else m.doors + d)) }
                    }
                    val lp = m.lamps
                    chip(lp.position, R.string.car_st_position) { put(m.copy(lamps = lp.copy(position = !lp.position))) }
                    chip(lp.dipped, R.string.car_st_dipped) { put(m.copy(lamps = lp.copy(dipped = !lp.dipped))) }
                    chip(lp.main, R.string.car_st_main) { put(m.copy(lamps = lp.copy(main = !lp.main))) }
                    chip(lp.fogFront, R.string.car_t_fog_f) { put(m.copy(lamps = lp.copy(fogFront = !lp.fogFront))) }
                    chip(lp.fogRear, R.string.car_t_fog_r) { put(m.copy(lamps = lp.copy(fogRear = !lp.fogRear))) }
                    chip(lp.brake, R.string.car_t_brake) { put(m.copy(lamps = lp.copy(brake = !lp.brake))) }
                    chip(lp.reverse, R.string.car_t_reverse) { put(m.copy(lamps = lp.copy(reverse = !lp.reverse))) }
                    chip(m.indicatorLeft, R.string.car_t_left) { put(m.copy(indicatorLeft = !m.indicatorLeft)) }
                    chip(m.indicatorRight, R.string.car_t_right) { put(m.copy(indicatorRight = !m.indicatorRight)) }
                    chip(m.hazard, R.string.car_t_hazard) { put(m.copy(hazard = !m.hazard)) }
                    if (l.body == "cc") chip(m.roofUp == true, R.string.car_t_roof) { put(m.copy(roofUp = m.roofUp != true)) }
                    // each window: with the roof -> down -> up -> with the roof
                    if (l.body == "cc") listOf(Window.FL to R.string.car_t_win_fl, Window.FR to R.string.car_t_win_fr, Window.RL to R.string.car_t_win_rl, Window.RR to R.string.car_t_win_rr).forEach { (w, name) ->
                        val v = m.windows[w]
                        chip(v != null, name, if (v == true) " ↓" else if (v == false) " ↑" else "") {
                            put(m.copy(windows = when (v) { null -> m.windows + (w to true); true -> m.windows + (w to false); false -> m.windows - w }))
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun RoundButton(onClick: () -> Unit, content: @Composable () -> Unit) {
        FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(46.dp)) { content() }
    }

    @Composable
    private fun Chip(text: String, c: Color, small: Boolean) {
        Text(text, color = c, fontSize = if (small) 10.sp else 13.sp,
            modifier = Modifier.background(Color(0xCC14161B), RoundedCornerShape(50))
                .border(1.dp, c.copy(alpha = 0.5f), RoundedCornerShape(50))
                .padding(horizontal = if (small) 6.dp else 10.dp, vertical = if (small) 2.dp else 5.dp))
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Settings(l: CarPrefs.Look, set: (CarPrefs.Look) -> Unit, close: () -> Unit) {
        Box(Modifier.fillMaxSize().background(Color(0x66000000)).clickable { close() }) {
            Surface(
                Modifier.align(Alignment.CenterEnd).padding(12.dp).widthIn(max = 460.dp).clickable(enabled = false) {},
                shape = RoundedCornerShape(20.dp), color = Color(0xF214161B),
            ) {
                Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.car_settings), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        FilledTonalIconButton(onClick = close) { Icon(Icons.Filled.Close, stringResource(R.string.car_close)) }
                    }
                    Label(R.string.car_paint)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CarPrefs.PALETTE.forEach { (name, c) -> Swatch(stringResource(name), c, l.paint == c) { set(l.copy(paint = c)) } }
                    }
                    Choice(R.string.car_finish, Finish.entries, l.finish, {
                        when (it) { Finish.METALLIC -> R.string.car_fin_metallic; Finish.PEARL -> R.string.car_fin_pearl
                            Finish.SOLID -> R.string.car_fin_solid; Finish.MATTE -> R.string.car_fin_matte }
                    }) { set(l.copy(finish = it)) }
                    Label(R.string.car_rims)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CarPrefs.RIMS.forEach { (name, c) -> Swatch(stringResource(name), c, l.rims == c) { set(l.copy(rims = c)) } }
                    }
                    Choice(R.string.car_head_tint, LampTint.entries, l.head, ::tintName) { set(l.copy(head = it)) }
                    Choice(R.string.car_pos_tint, LampTint.entries, l.position, ::tintName) { set(l.copy(position = it)) }
                    Choice(R.string.car_quality, Quality.entries, l.quality, {
                        when (it) { Quality.LOW -> R.string.car_q_low; Quality.MID -> R.string.car_q_mid; Quality.HIGH -> R.string.car_q_high }
                    }) { set(l.copy(quality = it)) }
                    Text(stringResource(R.string.car_quality_note), color = Color(0xFF7D8490), fontSize = 12.sp)
                    Toggle(R.string.car_show_fps, l.showFps) { set(l.copy(showFps = it)) }
                    Toggle(R.string.car_auto_pip, l.autoPip) { set(l.copy(autoPip = it)) }
                    Toggle(R.string.car_demo, l.demo) { set(l.copy(demo = it)) }
                    Toggle(R.string.car_pip_tall, l.pipTall) { set(l.copy(pipTall = it)) }
                    Toggle(R.string.car_door_window, l.doorWindow) { set(l.copy(doorWindow = it)) }
                    Choice(R.string.car_body, listOf("estate", "sedan", "cc"), l.body, { when (it) { "sedan" -> R.string.car_body_sedan; "cc" -> R.string.car_body_cc; else -> R.string.car_body_estate } }) { set(l.copy(body = it)) }
                    if (l.body == "cc") {
                        Label(R.string.car_plate)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            androidx.compose.material3.OutlinedTextField(value = l.plate.text, singleLine = true, modifier = Modifier.weight(1f),
                                onValueChange = { set(l.copy(plate = l.plate.copy(text = it.take(12)))) })
                            androidx.compose.material3.OutlinedTextField(value = l.plate.country, singleLine = true, modifier = Modifier.width(72.dp),
                                onValueChange = { set(l.copy(plate = l.plate.copy(country = it.take(3)))) })
                        }
                    }
                    Choice(R.string.car_engine, listOf("web", "filament"), l.engine, { if (it == "filament") R.string.car_engine_filament else R.string.car_engine_web }) { set(l.copy(engine = it)) }
                }
            }
        }
    }

    private fun tintName(t: LampTint) = if (t == LampTint.WARM) R.string.car_tint_warm else R.string.car_tint_cold

    @Composable
    private fun Label(id: Int) = Text(stringResource(id), color = Color(0xFFD7DBE1), fontSize = 14.sp)

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun <E> Choice(label: Int, all: List<E>, cur: E, name: (E) -> Int, pick: (E) -> Unit) {
        Label(label)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            all.forEach { e -> FilterChip(selected = e == cur, onClick = { pick(e) }, label = { Text(stringResource(name(e))) }) }
        }
    }

    @Composable
    private fun Toggle(label: Int, on: Boolean, set: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(label), color = Color(0xFFD7DBE1), fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = set)
        }
    }

    @Composable
    private fun Swatch(name: String, c: Int, on: Boolean, pick: () -> Unit) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { pick() }) {
            Box(Modifier.size(34.dp).background(Color(c), CircleShape)
                .border(if (on) 3.dp else 1.dp, if (on) Color(0xFF3D7BFF) else Color(0x33FFFFFF), CircleShape))
            Text(name, fontSize = 10.sp, color = Color(0xFFB8BEC8))
        }
    }
}
