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

/**
 * The telemetry panel beside the car: the tyres (iTPMS) and the wheels (ABS)
 * from above, and one small graph per measure (no shared axis: each its own
 * scale). Colours: the series blue and the status four of the dataviz palette
 * (dark surface); a status colour always comes with its word.
 */
object Telemetry {
    val SERIES = Color(0xFF338CED)
    val GOOD = Color(0xFF0AAC23)
    val WARNING = Color(0xFFFBB315)
    val SERIOUS = Color(0xFFF18A59)
    val CRITICAL = Color(0xFFDC3C3D)
    private val INK = Color(0xFFD7DBE1)
    private val INK_DIM = Color(0xFF8A919C)
    private val GRID = Color(0x22FFFFFF)
    private val SURFACE = Color(0xD914161B)
    /** A page of the narrow window: its colour, the opacity is the setting's. */
    private val PAGE_BG = Color(0xFF14161B)

    /** One measure: its signal, a title, a unit, a fixed range (the graph never rescales mid-drive). */
    data class Measure(val sig: String, val title: Int, val unit: String, val min: Float, val max: Float, val decimals: Int = 0, val scale: Float = 1f)

    val MEASURES = listOf(
        Measure("speed", R.string.tel_speed, "km/h", 0f, 160f),
        Measure("rpm", R.string.tel_rpm, "rpm", 0f, 7000f),
        Measure("throttle", R.string.tel_throttle, "%", 0f, 100f),
        Measure("boost", R.string.tel_boost, "bar", -0.8f, 1.6f, 2),
        Measure("eng_temp", R.string.tel_eng_temp, "°C", 20f, 120f),
        Measure("batt_v", R.string.tel_batt, "V", 11f, 15f, 1),
        Measure("heater_w", R.string.tel_heater, "W", 0f, 1000f),
        Measure("accel_lat", R.string.tel_accel_lat, "g", -1f, 1f, 2),
        Measure("yaw_rate", R.string.tel_yaw, "°/s", -40f, 40f, 1),        // the ESP yaw sensor
        Measure("wheel_spread", R.string.tel_spread, "%", 0f, 6f, 1),      // the ABS wheel speeds: fastest vs slowest
    )

    /** The last [n] samples of each signal, newest last; NaN where a sample had none. */
    class History(private val n: Int = 150) {
        private val data = HashMap<String, FloatArray>()
        private var at = 0
        var count = 0; private set

        fun add(v0: Map<String, Double>) {
            val v = withDerived(v0)
            for (m in MEASURES) {
                val a = data.getOrPut(m.sig) { FloatArray(n) { Float.NaN } }
                a[at] = v[m.sig]?.toFloat()?.times(m.scale) ?: Float.NaN
            }
            at = (at + 1) % n
            count++
        }

        /** Oldest to newest. */
        fun series(sig: String): FloatArray {
            val a = data[sig] ?: return FloatArray(0)
            return FloatArray(n) { a[(at + it) % n] }
        }
    }

    /** A wheel's word and colour from its iTPMS deviation (%) and slip (%). */
    data class WheelStatus(val text: Int, val color: Color)

    fun wheelStatus(dev: Double?, slip: Double?, low: Boolean): WheelStatus = when {
        low -> WheelStatus(R.string.tel_low, CRITICAL)
        slip != null && abs(slip) > 6 -> WheelStatus(R.string.tel_slip, SERIOUS)
        dev != null && abs(dev) > 3 -> WheelStatus(R.string.tel_check, WARNING)
        dev == null && slip == null -> WheelStatus(R.string.tel_nodata, INK_DIM)
        else -> WheelStatus(R.string.tel_ok, GOOD)
    }

    /** Each wheel's speed against the four's mean, in %; null when stopped or unknown. */
    fun slips(v: Map<String, Double>): List<Double?> {
        val w = listOf("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr").map { v[it] }
        if (w.any { it == null }) return listOf(null, null, null, null)
        val mean = w.sumOf { it!! } / 4
        if (mean < 50) return listOf(null, null, null, null)   // raw counts: a crawl reads as noise
        return w.map { (it!! - mean) / mean * 100 }
    }

    /** [v] plus "wheel_spread": the four wheels' fastest-to-slowest gap, % of the mean (the ABS's speeds). */
    fun withDerived(v: Map<String, Double>): Map<String, Double> {
        val w = listOf("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr").map { v[it] ?: return v }
        val mean = w.average()
        if (mean < 50) return v   // raw counts: a crawl reads as noise
        return v + ("wheel_spread" to (w.max() - w.min()) / mean * 100)
    }

    @Composable
    fun Panel(v0: Map<String, Double>, history: History, tyres: ItpmsAuto.View?, modifier: Modifier = Modifier) {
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
    fun GraphsPage(v0: Map<String, Double>, history: History, opacity: Float, modifier: Modifier = Modifier) {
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
        val names = listOf("fl", "fr", "rl", "rr")
        val slips = slips(v)
        val lowIdx = (v["tyre_low"] ?: 0.0).toInt()   // 1…4: the wheel the iTPMS flags, 0 none
        Text(stringResource(R.string.tel_wheels), color = INK, fontSize = 12.sp)
        if (tyres != null && tyres.learned < 1.0)
            Text(stringResource(R.string.tel_learning, (tyres.learned * 100).toInt()), color = INK_DIM, fontSize = 10.sp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(18.dp)) { Wheel(0, names, v, slips, lowIdx, tyres); Wheel(2, names, v, slips, lowIdx, tyres) }
            // the car from above, the front up
            Box(Modifier.size(width = 54.dp, height = 104.dp).border(1.5.dp, INK_DIM, RoundedCornerShape(18.dp, 18.dp, 10.dp, 10.dp)))
            Column(verticalArrangement = Arrangement.spacedBy(18.dp), horizontalAlignment = Alignment.End) { Wheel(1, names, v, slips, lowIdx, tyres); Wheel(3, names, v, slips, lowIdx, tyres) }
        }
    }

    @Composable
    private fun Wheel(i: Int, names: List<String>, v: Map<String, Double>, slips: List<Double?>, lowIdx: Int, tyres: ItpmsAuto.View?) {
        // the app's own check first (learns by itself), the board's iTPMS otherwise
        val own = tyres?.takeIf { it.learned >= 1.0 }
        val dev = own?.devPct?.get(i) ?: v["tyre_" + names[i]]
        val st = when (own?.state?.get(i)) {
            ItpmsAuto.State.LOW -> WheelStatus(R.string.tel_low, SERIOUS)
            ItpmsAuto.State.WATCH -> WheelStatus(R.string.tel_check, WARNING)
            ItpmsAuto.State.OK -> if (slips[i]?.let { abs(it) > 6 } == true) WheelStatus(R.string.tel_slip, SERIOUS) else WheelStatus(R.string.tel_ok, GOOD)
            else -> wheelStatus(dev, slips[i], lowIdx == i + 1)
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
