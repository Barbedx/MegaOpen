package ua.megaopen.companion.ui.service.pages

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.carview.Window
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarHistory
import ua.megaopen.companion.car.Measure
import ua.megaopen.companion.car.stage.LocalCarStage
import ua.megaopen.companion.car.valueOf
import ua.megaopen.companion.car.withDerived
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.overview.Block
import ua.megaopen.companion.ui.overview.BlockSets
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Service › Car by hand (developer mode; the shell puts the scene over this page,
 * StageSlot.Top). Touching a control takes the car over by hand ([ua.megaopen.companion.car.CarFeed.manual])
 * from what it shows now; «Car data» gives it back; «Auto drive» is the demo (CarLook.demo,
 * the one demo switch, audit §3). Leaving the page gives the car back to the board (here and
 * in ServiceScreen). Under the controls: where the frame comes from and the «Dynamics» set's
 * graphs (AppGraph.history); the scene's fps when there is a stage (LocalCarStage). Copied from the
 * old car controls and CarActivity.hand.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ManualPage(graph: AppGraph) {
    val frame by graph.car.frames.collectAsStateWithLifecycle()
    val manual by graph.car.manual.collectAsStateWithLifecycle()
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val forcedDemo by graph.demo.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { onDispose { graph.car.manual.value = null } }
    val look = s.car
    val m = manual ?: frame?.state ?: CarState()
    val setDemo = { on: Boolean -> if (look.demo != on) graph.scope.launch { graph.settings.setCar(look.copy(demo = on)) } }
    // The hand over whatever shows now; the demo stops (the hand and a moving demo under it would fight).
    val put = { st: CarState -> setDemo(false); graph.car.manual.value = st }

    ServicePageColumn {
        Line(stringResource(R.string.svc_manual_note))
        Line(stringResource(R.string.svc_manual_source, when {
            manual != null -> stringResource(R.string.car_src_manual)
            frame?.source == "board" -> stringResource(R.string.car_src_board)
            frame?.source == "held" -> stringResource(R.string.car_src_held)
            frame?.source == "demo" -> stringResource(R.string.car_src_demo)
            else -> stringResource(R.string.car_src_none)
        }), main = true)
        if (forcedDemo) Line(stringResource(R.string.svc_manual_forced_demo))
        LocalCarStage.current?.let { stage ->
            val fps by stage.fps.collectAsStateWithLifecycle()
            Line(stringResource(R.string.svc_manual_fps, fps))
        }

        Group(stringResource(R.string.svc_manual_drive)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                Chip(look.demo, R.string.car_t_auto) { graph.car.manual.value = null; setDemo(!look.demo) }
                Chip(manual == null && !look.demo, R.string.car_t_live) { graph.car.manual.value = null; setDemo(false) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                Text(stringResource(R.string.car_t_speed, m.speedKmh.roundToInt()), color = Palette.Ink, fontSize = Dimens.Label,
                    modifier = Modifier.widthIn(min = 120.dp))
                Slider(m.speedKmh, { put(m.copy(speedKmh = it)) }, valueRange = 0f..160f, modifier = Modifier.weight(1f))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                Text(stringResource(R.string.car_t_steer, m.steeringDeg.roundToInt()), color = Palette.Ink, fontSize = Dimens.Label,
                    modifier = Modifier.widthIn(min = 120.dp))
                Slider(m.steeringDeg, { put(m.copy(steeringDeg = it)) }, valueRange = -540f..540f, modifier = Modifier.weight(1f))
            }
        }

        Group(stringResource(R.string.svc_manual_doors)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                listOf(Door.FL to R.string.car_t_fl, Door.FR to R.string.car_t_fr, Door.RL to R.string.car_t_rl,
                    Door.RR to R.string.car_t_rr, Door.BOOT to R.string.car_t_boot, Door.HOOD to R.string.car_t_hood).forEach { (d, name) ->
                    Chip(d in m.doors, name) { put(m.copy(doors = if (d in m.doors) m.doors - d else m.doors + d)) }
                }
                if (look.body == "cc") {
                    Chip(m.roofUp == true, R.string.car_t_roof) { put(m.copy(roofUp = m.roofUp != true)) }
                    // each window (the CC): with the roof -> down -> up -> with the roof
                    listOf(Window.FL to R.string.car_t_win_fl, Window.FR to R.string.car_t_win_fr,
                        Window.RL to R.string.car_t_win_rl, Window.RR to R.string.car_t_win_rr).forEach { (w, name) ->
                        val v = m.windows[w]
                        Chip(v != null, name, if (v == true) " ↓" else if (v == false) " ↑" else "") {
                            put(m.copy(windows = when (v) { null -> m.windows + (w to true); true -> m.windows + (w to false); false -> m.windows - w }))
                        }
                    }
                }
            }
        }

        Group(stringResource(R.string.svc_manual_lights)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                val lp = m.lamps
                Chip(lp.position, R.string.car_st_position) { put(m.copy(lamps = lp.copy(position = !lp.position))) }
                Chip(lp.dipped, R.string.car_st_dipped) { put(m.copy(lamps = lp.copy(dipped = !lp.dipped))) }
                Chip(lp.main, R.string.car_st_main) { put(m.copy(lamps = lp.copy(main = !lp.main))) }
                Chip(lp.fogFront, R.string.car_t_fog_f) { put(m.copy(lamps = lp.copy(fogFront = !lp.fogFront))) }
                Chip(lp.fogRear, R.string.car_t_fog_r) { put(m.copy(lamps = lp.copy(fogRear = !lp.fogRear))) }
                Chip(lp.brake, R.string.car_t_brake) { put(m.copy(lamps = lp.copy(brake = !lp.brake))) }
                Chip(lp.reverse, R.string.car_t_reverse) { put(m.copy(lamps = lp.copy(reverse = !lp.reverse))) }
                Chip(m.indicatorLeft, R.string.car_t_left) { put(m.copy(indicatorLeft = !m.indicatorLeft)) }
                Chip(m.indicatorRight, R.string.car_t_right) { put(m.copy(indicatorRight = !m.indicatorRight)) }
                Chip(m.hazard, R.string.car_t_hazard) { put(m.copy(hazard = !m.hazard)) }
            }
        }

        Group(stringResource(R.string.set_dynamics)) {
            val version by graph.history.version.collectAsStateWithLifecycle()
            val values = withDerived(frame?.values.orEmpty())
            BlockSets.byId("dynamics")?.blocks?.filterIsInstance<Block.Value>()?.forEach { b ->
                // reading version makes each sample redraw the graphs
                Graph(b.measure, if (version >= 0) graph.history.series(b.measure.sig, CarHistory.SPARK) else FloatArray(0), valueOf(b.measure, values))
            }
        }
    }
}

@Composable
private fun Chip(on: Boolean, text: Int, suffix: String = "", click: () -> Unit) =
    FilterChip(selected = on, onClick = click, label = { Text(stringResource(text) + suffix, fontSize = Dimens.Label) },
        modifier = Modifier.heightIn(min = 48.dp))

/** One measure: its name and value now, and its last 15 s on a fixed range (as ValueBlock's spark, larger). */
@Composable
private fun Graph(m: Measure, s: FloatArray, now: Float?) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(m.title), color = Palette.InkDim, fontSize = Dimens.Label)
            Text(if (now == null) stringResource(R.string.tel_no_source) else "%.${m.decimals}f %s".format(now, m.unit),
                color = Palette.Ink, fontSize = Dimens.Label)
        }
        Canvas(Modifier.fillMaxWidth().height(40.dp)) {
            // the range's edges, recessive; zero too when the range spans it
            drawLine(Palette.Muted, Offset(0f, 0f), Offset(size.width, 0f), 1f)
            drawLine(Palette.Muted, Offset(0f, size.height), Offset(size.width, size.height), 1f)
            if (m.min < 0 && m.max > 0) {
                val y0 = size.height * (1 - (0 - m.min) / (m.max - m.min))
                drawLine(Palette.Muted, Offset(0f, y0), Offset(size.width, y0), 1f)
            }
            if (s.isEmpty()) return@Canvas
            val path = Path()
            var pen = false
            val dx = size.width / max(1, s.size - 1)
            for (k in s.indices) {
                val x = s[k]
                if (x.isNaN()) { pen = false; continue }
                val t = (min(max(x, m.min), m.max) - m.min) / (m.max - m.min)
                val px = k * dx
                val py = size.height * (1 - t)
                if (pen) path.lineTo(px, py) else path.moveTo(px, py)
                pen = true
            }
            drawPath(path, Palette.Ok, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
