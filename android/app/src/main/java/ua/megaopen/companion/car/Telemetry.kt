package ua.megaopen.companion.car

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import ua.megaopen.companion.service.CompanionService
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ua.megaopen.companion.R
import ua.megaopen.companion.itpms.ItpmsAuto
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import ua.megaopen.companion.ui.Palette

/**
 * The telemetry panel beside the car: the tyres (iTPMS) and the wheels (ABS)
 * from above, and one small graph per measure (no shared axis: each its own
 * scale). Colours: the series blue and the status four of the dataviz palette
 * (dark surface); a status colour always comes with its word. The data (the
 * measures, the history, the wheels' slips) is car/Measures.kt and car/CarHistory.kt.
 */
object Telemetry {
    val SERIES = Color(0xFF338CED)
    val GOOD = Color(0xFF0AAC23)
    val WARNING = Color(0xFFFBB315)
    val SERIOUS = Color(0xFFF18A59)
    val CRITICAL = Color(0xFFDC3C3D)
    private val INK = Palette.Ink
    private val INK_DIM = Palette.InkDim
    private val GRID = Color(0x22FFFFFF)
    private val SURFACE = Palette.Glass
    /** A page of the narrow window: its colour, the opacity is the setting's. */
    private val PAGE_BG = Palette.Page

    /** A wheel's word and colour from its iTPMS deviation (%) and slip (%). */
    data class WheelStatus(val text: Int, val color: Color)

    fun wheelStatus(dev: Double?, slip: Double?, low: Boolean): WheelStatus = when {
        low -> WheelStatus(R.string.tel_low, CRITICAL)
        slip != null && abs(slip) > 6 -> WheelStatus(R.string.tel_slip, SERIOUS)
        dev != null && abs(dev) > 3 -> WheelStatus(R.string.tel_check, WARNING)
        dev == null && slip == null -> WheelStatus(R.string.tel_nodata, INK_DIM)
        else -> WheelStatus(R.string.tel_ok, GOOD)
    }

    @Composable
    fun Panel(v0: Map<String, Double>, history: CarHistory, tyres: ItpmsAuto.View?, modifier: Modifier = Modifier) {
        val v = withDerived(v0)
        Column(modifier.width(300.dp).background(SURFACE, RoundedCornerShape(16.dp)).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TyresResettable { Wheels(v, tyres) }
            for (m in MEASURES) Spark(m, history.series(m.sig), v[m.sig]?.toFloat()?.times(m.scale))
        }
    }


    /** The wheels page of the narrow window (the launcher's slot, PiP): the four tyres from above, alone. */
    @Composable
    fun TyresPage(v0: Map<String, Double>, tyres: ItpmsAuto.View?, opacity: Float, modifier: Modifier = Modifier) {
        val v = withDerived(v0)
        Column(modifier.background(PAGE_BG.copy(alpha = opacity)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TyresResettable { Wheels(v, tyres) }
        }
    }

    /** The graphs page of the narrow window: every measure's trace, scrolling. */
    @Composable
    fun GraphsPage(v0: Map<String, Double>, history: CarHistory, opacity: Float, modifier: Modifier = Modifier) {
        val v = withDerived(v0)
        Column(modifier.background(PAGE_BG.copy(alpha = opacity)).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (m in MEASURES) Spark(m, history.series(m.sig), v[m.sig]?.toFloat()?.times(m.scale))
        }
    }
    /**
     * Long press on the tyres: «pressure set, remember it» for all four wheels, after
     * a question (a slip would hide a leak). Same hand-over as the alert's action.
     */
    @Composable
    private fun TyresResettable(content: @Composable () -> Unit) {
        val ctx = LocalContext.current
        var ask by remember { mutableStateOf(false) }
        Column(Modifier.pointerInput(Unit) { detectTapGestures(onLongPress = { ask = true }) },
            verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        if (ask) AlertDialog(
            onDismissRequest = { ask = false },
            title = { Text(stringResource(R.string.tel_reset_title)) },
            text = { Text(stringResource(R.string.tel_reset_text)) },
            confirmButton = {
                TextButton(onClick = {
                    ask = false
                    ctx.startService(Intent(ctx, CompanionService::class.java).setAction(CompanionService.ACTION_TYRE_CHANGED))
                }) { Text(stringResource(R.string.tel_reset_yes)) }
            },
            dismissButton = { TextButton(onClick = { ask = false }) { Text(stringResource(R.string.tel_reset_no)) } },
        )
    }

    @Composable
    private fun Wheels(v: Map<String, Double>, tyres: ItpmsAuto.View?) {
        val slips = slips(v)
        Text(stringResource(R.string.tel_wheels), color = INK, fontSize = 12.sp)
        if (tyres != null && tyres.learned < 1.0)
            Text(stringResource(R.string.tel_learning, (tyres.learned * 100).toInt()), color = INK_DIM, fontSize = 10.sp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(18.dp)) { Wheel(0, slips, tyres); Wheel(2, slips, tyres) }
            // the car from above, the front up
            Box(Modifier.size(width = 54.dp, height = 104.dp).border(1.5.dp, INK_DIM, RoundedCornerShape(18.dp, 18.dp, 10.dp, 10.dp)))
            Column(verticalArrangement = Arrangement.spacedBy(18.dp), horizontalAlignment = Alignment.End) { Wheel(1, slips, tyres); Wheel(3, slips, tyres) }
        }
    }

    @Composable
    private fun Wheel(i: Int, slips: List<Double?>, tyres: ItpmsAuto.View?) {
        // the app's own check (the board has none since 1.12.16)
        val own = tyres?.takeIf { it.learned >= 1.0 }
        val dev = own?.devPct?.get(i)
        val st = when (own?.state?.get(i)) {
            ItpmsAuto.State.LOW -> WheelStatus(R.string.tel_low, SERIOUS)
            ItpmsAuto.State.WATCH -> WheelStatus(R.string.tel_check, WARNING)
            ItpmsAuto.State.OK -> if (slips[i]?.let { abs(it) > 6 } == true) WheelStatus(R.string.tel_slip, SERIOUS) else WheelStatus(R.string.tel_ok, GOOD)
            else -> wheelStatus(dev, slips[i], false)
        }
        Column(horizontalAlignment = if (i % 2 == 0) Alignment.Start else Alignment.End) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(8.dp).background(st.color, RoundedCornerShape(2.dp)))
                Text(stringResource(st.text), color = INK, fontSize = 11.sp)
            }
            Text(stringResource(R.string.tel_wheel_line, dev?.let { "%+.1f".format(it) } ?: "–", slips[i]?.let { "%+.1f".format(it) } ?: "–"),
                color = INK_DIM, fontSize = 10.sp)
        }
    }

    @Composable
    private fun Spark(m: Measure, s: FloatArray, now: Float?) {
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(m.title), color = INK_DIM, fontSize = 11.sp)
                Text(if (now == null) stringResource(R.string.tel_no_source) else "%.${m.decimals}f %s".format(now, m.unit),
                    color = INK, fontSize = 11.sp)
            }
            Canvas(Modifier.fillMaxWidth().height(26.dp)) {
                // the range's edges, recessive; zero too when the range spans it
                drawLine(GRID, Offset(0f, 0f), Offset(size.width, 0f), 1f)
                drawLine(GRID, Offset(0f, size.height), Offset(size.width, size.height), 1f)
                if (m.min < 0 && m.max > 0) {
                    val y0 = size.height * (1 - (0 - m.min) / (m.max - m.min))
                    drawLine(GRID, Offset(0f, y0), Offset(size.width, y0), 1f)
                }
                if (s.isEmpty()) return@Canvas
                val path = Path()
                var pen = false
                val dx = size.width / max(1, s.size - 1)
                for (k in s.indices) {
                    val x = s[k]
                    if (x.isNaN()) { pen = false; continue }
                    val t = ((min(max(x, m.min), m.max) - m.min) / (m.max - m.min))
                    val px = k * dx; val py = size.height * (1 - t)
                    if (pen) path.lineTo(px, py) else path.moveTo(px, py)
                    pen = true
                }
                drawPath(path, SERIES, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
