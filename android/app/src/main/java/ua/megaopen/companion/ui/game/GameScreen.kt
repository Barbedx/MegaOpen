package ua.megaopen.companion.ui.game

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ua.megaopen.carview.CarModel
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.carview.game.Phase
import ua.megaopen.carview.game.Race
import ua.megaopen.carview.game.RaceDrive
import ua.megaopen.carview.game.RaceWorld
import ua.megaopen.carview.game.Records
import ua.megaopen.carview.game.Track
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.carview.gfx.World
import ua.megaopen.carview.world.Place
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.car.gfx.FrameFeed
import ua.megaopen.companion.car.stage.LookApplier
import ua.megaopen.companion.car.stage.StageButton
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage
import java.io.File
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val TRACKS = 12
private const val LAPS = 3
private val FIGURES = TextStyle(fontFeatureSettings = "tnum")
/** The cars on the small map and in the table, as Rivals paints them. */
private val CARS = listOf(Color(0xFFE05050), Color(0xFF5B8DEF), Color(0xFFF0C040))

/**
 * «Гра» (docs/design/game.md): three laps against three cars on a made-up track, in the owner's own car. The view is
 * the 3D car's (FilamentCarView with a [RaceDrive] for a pilot), its graphics Settings › Graphics'.
 */
@Composable
fun GameScreen(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    if (!s.loaded) return
    val nav = LocalNav.current
    val context = LocalContext.current
    val file = remember { File(context.filesDir, "races.json") }
    val records = remember { runCatching { Records.fromJson(file.readText()) }.getOrElse { Records() } }
    var number by remember { mutableIntStateOf(1) }
    var round by remember { mutableIntStateOf(0) }
    var drive by remember { mutableStateOf<RaceDrive?>(null) }
    LaunchedEffect(number, round) {
        drive = withContext(Dispatchers.Default) {
            val t = Track(number.toLong())
            RaceDrive(Race(t, number * 100L + round, LAPS), Place.of(RaceWorld.tile(t)))
        }
    }

    Box(Modifier.fillMaxSize().background(Palette.Page)) {
        View3D(graph, s.car, drive)
        val d = drive ?: return@Box
        var started by remember(d) { mutableStateOf(false) }
        var record by remember(d) { mutableStateOf(false) }
        // the figures ten times a second; the picture goes by itself
        var beat by remember(d) { mutableIntStateOf(0) }
        LaunchedEffect(d, started) {
            while (started) {
                delay(100); beat++
                if (d.race.phase == Phase.FINISHED) {
                    val e = d.race.player
                    val was = records[number.toLong(), LAPS]
                    record = was == null || e.bestLap < was.lap || e.total < was.total
                    records.record(number.toLong(), LAPS, e.bestLap, e.total)
                    val text = records.toJson()
                    withContext(Dispatchers.IO) { runCatching { file.writeText(text) } }
                    beat++
                    break
                }
            }
        }
        val phase = beat.let { d.race.phase }
        if (started && phase != Phase.FINISHED) {
            Wheel(d, Modifier.align(Alignment.BottomStart))
            Pedals(d, Modifier.align(Alignment.BottomEnd))
            Figures(d, beat, Modifier.align(Alignment.TopStart))
            TrackMap(d, beat, Modifier.align(Alignment.TopEnd).padding(end = Dimens.Pad + Dimens.Target + Dimens.Gap, top = Dimens.Pad))
            Column(Modifier.align(Alignment.TopEnd).padding(Dimens.Pad), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                StageButton(Icons.Filled.Close, stringResource(R.string.game_stop)) { round++ }
                StageButton(Icons.Filled.Refresh, stringResource(R.string.game_reset)) { d.race.reset(d.race.player.car) }
            }
            val big = when {
                phase == Phase.COUNTDOWN -> ceil(d.race.countdown).toInt().toString()
                d.race.player.wrongWay -> stringResource(R.string.game_wrong)
                else -> null
            }
            if (big != null) Text(big, color = Color.White, fontSize = if (phase == Phase.COUNTDOWN) 96.sp else 40.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp).background(Palette.GlassChip, RoundedCornerShape(Dimens.Corner)).padding(horizontal = 28.dp, vertical = 4.dp))
        } else Panel(Modifier.align(Alignment.CenterEnd)) {
            if (phase == Phase.FINISHED) {
                Text(stringResource(R.string.game_place, d.race.player.position, d.race.entries.size), color = Palette.Ink, fontSize = Dimens.Value)
                if (record) Text(stringResource(R.string.game_record), color = Palette.Ok, fontSize = Dimens.Title)
                for (r in d.race.result()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val me = r.id == d.race.player.id
                    Text("${r.position}  " + if (me) stringResource(R.string.game_you) else stringResource(R.string.game_car, r.id + 1),
                        color = if (me) Palette.Ink else CARS[r.id % CARS.size], fontSize = Dimens.Body, fontWeight = if (me) FontWeight.Bold else null)
                    Text(time(r.time), color = Palette.InkDim, fontSize = Dimens.Body, style = FIGURES)
                }
            } else Text(stringResource(R.string.game_how), color = Palette.InkDim, fontSize = Dimens.Body)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                StageButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.game_prev)) { number = (number + TRACKS - 2) % TRACKS + 1 }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.game_other, number), color = Palette.Ink, fontSize = Dimens.Title)
                    TrackMap(d, 0, Modifier.padding(top = Dimens.Gap))
                }
                StageButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.game_next)) { number = number % TRACKS + 1 }
            }
            val best = records[number.toLong(), LAPS]
            Text(if (best == null) stringResource(R.string.game_nobest) else stringResource(R.string.game_best, time(best.lap), time(best.total)),
                color = Palette.InkDim, fontSize = Dimens.Label)
            Button(onClick = { if (phase == Phase.FINISHED) round++ else { d.paused = false; started = true } }, modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.Target)) {
                Text(stringResource(if (phase == Phase.FINISHED) R.string.game_again else R.string.game_start), fontSize = Dimens.Title)
            }
            OutlinedButton(onClick = { nav.go(Dest.Settings(SettingsPage.Graphics)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Text(stringResource(R.string.game_gfx), fontSize = Dimens.Body)
            }
        }
    }
}

/** The scenes with a world of their own have no town for the track: dusk instead; and the race needs some world at any preset. */
internal fun raceParams(p: GfxParams, graph: AppGraph): GfxParams {
    val d = graph.gfx.scenes[p.scene]
    val own = d.world == null || d.world?.biome != null || d.caustics != null
    return p.copy(scene = if (own) "dusk" else p.scene, world = if (p.world == World.OFF) World.NEAR else p.world)
}

@Composable
private fun View3D(graph: AppGraph, look: CarLook, drive: RaceDrive?) {
    val context = LocalContext.current
    val graphics = remember { graph.gfx.view("game", Surface.FULL) }
    val view = remember {
        FilamentCarView(context).apply {
            model = CarModel.load(context.assets, look.body)
            FrameFeed.attach(this, graphics)
            onError = { android.util.Log.w("MegaOpen", "game: 3D error: $it") }
            fun lamps() { (pilot as? RaceDrive)?.night = graph.gfx.scenes[gfx.scene].world?.night == true }
            graphics.onParams = { p -> LookApplier.gfx(this, raceParams(p, graph)); lamps() }
            onBuilt = { lamps() }
            LookApplier.apply(this, look, context.assets, raceParams(graphics.params, graph))
        }
    }
    DisposableEffect(Unit) { onDispose { graphics.close() } }
    if (drive == null) return
    LaunchedEffect(drive) { view.pilot = drive.also { it.night = graph.gfx.scenes[view.gfx.scene].world?.night == true } }
    AndroidView(factory = { view.pilot = drive; view }, modifier = Modifier.fillMaxSize())
}

@Composable
private fun Panel(modifier: Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(modifier.padding(Dimens.Pad).widthIn(max = 380.dp).background(Palette.Glass, RoundedCornerShape(Dimens.Corner)).padding(Dimens.Pad),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/** The place, the lap, the times, the speed. */
@Composable
private fun Figures(d: RaceDrive, beat: Int, modifier: Modifier) {
    val e = beat.let { d.race.player }
    Column(modifier.padding(Dimens.Pad).background(Palette.GlassChip, RoundedCornerShape(Dimens.Corner)).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("${e.position}/${d.race.entries.size}", color = Color.White, fontSize = Dimens.ValueMax, fontWeight = FontWeight.Bold, style = FIGURES)
        Text(stringResource(R.string.game_lap) + " ${e.lap}/${d.race.laps}", color = Palette.Ink, fontSize = Dimens.Title, style = FIGURES)
        Text(time(e.currentLap), color = Palette.Ink, fontSize = Dimens.Title, style = FIGURES)
        if (e.bestLap > 0) Text(time(e.bestLap), color = Palette.Ok, fontSize = Dimens.Body, style = FIGURES)
        Text("${(kotlin.math.abs(e.car.speed) * 3.6f).roundToInt()} " + stringResource(R.string.car_kmh), color = Color.White, fontSize = Dimens.Value, style = FIGURES)
    }
}

private fun time(s: Float): String = String.format(Locale.ROOT, "%d:%04.1f", (s / 60).toInt(), s % 60)

/** The ring from above, north up, with the cars on it. */
@Composable
private fun TrackMap(d: RaceDrive, beat: Int, modifier: Modifier) {
    val t = d.race.track
    Canvas(modifier.size(120.dp)) {
        beat.let { }
        val x = t.points.x; val z = t.points.z
        val x0 = x.min(); val z0 = z.min()
        val k = (size.minDimension - 20) / maxOf(x.max() - x0, z.max() - z0)
        fun at(px: Float, pz: Float) = Offset(10 + (px - x0) * k, 10 + (pz - z0) * k)
        val p = Path()
        for (i in x.indices) at(x[i], z[i]).let { if (i == 0) p.moveTo(it.x, it.y) else p.lineTo(it.x, it.y) }
        p.close()
        drawPath(p, Color.Black.copy(alpha = 0.5f), style = Stroke(9.dp.toPx()))
        drawPath(p, Color.White.copy(alpha = 0.85f), style = Stroke(4.dp.toPx()))
        for (e in d.race.entries) if (e !== d.race.player) drawCircle(CARS[e.id % CARS.size], 5.dp.toPx(), at(e.car.x, e.car.z))
        drawCircle(Palette.Ok, 6.dp.toPx(), at(d.race.player.car.x, d.race.player.car.z))
    }
}

/** Each frame of a finger's stay here: where it is, null when it left. */
private fun Modifier.finger(key: Any, f: androidx.compose.ui.unit.Density.(down: Offset, now: Offset?) -> Unit) = pointerInput(key) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false)
        first.consume()
        f(first.position, first.position)
        try {
            while (true) {
                val c = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                if (!c.pressed) break
                c.consume()
                f(first.position, c.position)
            }
        } finally { f(first.position, null) }
    }
}

/** The left side of the screen is the wheel: from where the finger came down, [TRAVEL] each way. */
@Composable
private fun Wheel(d: RaceDrive, modifier: Modifier) {
    var shown by remember(d) { mutableStateOf(0f) }
    Box(modifier.fillMaxWidth(0.5f).fillMaxHeight(0.62f).finger(d) { down, now ->
        val v = if (now == null) 0f else ((now.x - down.x) / TRAVEL.toPx()).coerceIn(-1f, 1f)
        d.steer = v; shown = v
    }) {
        val what = stringResource(R.string.game_steer)
        Canvas(Modifier.align(Alignment.BottomStart).padding(28.dp).size(TRAVEL * 2 + 56.dp, 72.dp).semantics { contentDescription = what }) {
            val r = size.height / 2
            drawRoundRect(Palette.GlassChip, cornerRadius = androidx.compose.ui.geometry.CornerRadius(r))
            drawCircle(Color.White.copy(alpha = 0.8f), r * 0.72f, Offset(size.width / 2 + shown * (size.width / 2 - r), r))
        }
    }
}

private val TRAVEL: Dp = 90.dp

@Composable
private fun Pedals(d: RaceDrive, modifier: Modifier) {
    Row(modifier.padding(28.dp), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Bottom) {
        Pedal(stringResource(R.string.game_brake), Palette.Bad, 110.dp, d) { d.brake = it }
        Pedal(stringResource(R.string.game_gas), Palette.Ok, 170.dp, d) { d.gas = it }
    }
}

@Composable
private fun Pedal(label: String, color: Color, height: Dp, key: Any, press: (Float) -> Unit) {
    var on by remember(key) { mutableStateOf(false) }
    Box(Modifier.width(120.dp).heightIn(min = height).background(if (on) color.copy(alpha = 0.75f) else Palette.GlassChip, RoundedCornerShape(24.dp))
        .finger(key) { _, now -> on = now != null; press(if (now != null) 1f else 0f) }, contentAlignment = Alignment.Center) {
        Text(label, color = Color.White, fontSize = Dimens.Title, fontWeight = FontWeight.Bold)
    }
}
