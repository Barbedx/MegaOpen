package ua.megaopen.companion.car.stage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarHistory
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.car.measure
import ua.megaopen.companion.car.valueOf
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import kotlin.math.max
import kotlin.math.min

/**
 * What [BoostGraph] draws: [history] (the 30 s, oldest first), or null when there is nothing
 * to draw (no value now and none in the window: the engine gives no boost), so the strip says
 * so in one line instead of an empty graph. Pure: BoostGraphTest.
 */
internal fun boostSeries(history: FloatArray, now: Float?): FloatArray? =
    if (now == null && history.all { it.isNaN() }) null else history

/**
 * The strip's one row: the title (null: none, [bare]) and the number. No data ([series] null:
 * no board, or the engine does not answer): «—», one line, no graph, so a narrow window or PiP
 * never wraps it over the car; the words «Наддув: немає даних» only when not [small] (in PiP
 * they were cut to «Наддув: нем…»; there «Наддув —» says it). Pure: BoostGraphTest.
 */
internal fun boostRow(series: FloatArray?, now: Float?, bare: Boolean, small: Boolean, decimals: Int): Pair<Int?, String> {
    val title = when {
        bare -> null
        series == null && !small -> R.string.boost_no_source
        else -> R.string.tel_boost
    }
    return title to (now?.let { "%+.${decimals}f".format(it) } ?: NO_VALUE)
}

internal const val NO_VALUE = "—"

private val LINE = Color(0xFF64B5F6)
private val GRID = Color(0x33FFFFFF)

/**
 * The boost over the last 30 s (the whole [CarHistory]) on the car screen and in PiP
 * (pip-dashboard.md, «Speed in figures and boost as a live graph»): the name and the value now
 * over a line on the measure's fixed range (-0.8..1.6 bar, never rescaled), the atmosphere
 * (0) as a line, boost above it filled warm. A dark glass strip, so it reads over the road.
 * [values]: the frame's signals (the number now); [small]: PiP's sizes; [glass]: the strip's
 * background (the compact overview's takes `car.pageOpacity`); [bare]: the number without the title
 * and the unit.
 */
@Composable
fun BoostGraph(history: CarHistory, values: Map<String, Double>?, small: Boolean, modifier: Modifier = Modifier, glass: Color = Palette.Glass,
               bare: Boolean = false) {
    val m = remember { measure(Sig.BOOST) }
    val version by history.version.collectAsStateWithLifecycle()
    val now = values?.let { valueOf(m, it) }
    val s = remember(version, now == null) { boostSeries(history.series(m.sig), now) }
    Column(modifier.background(glass, RoundedCornerShape(if (small) 8.dp else 12.dp))
        .padding(horizontal = if (small) 6.dp else 10.dp, vertical = if (small) 4.dp else 6.dp)) {
        val (title, number) = boostRow(s, now, bare, small, m.decimals)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            // bare (a window too narrow for the words): the number alone, the title and the unit left out;
            // the title is one line, cut with «…» in a narrow window (never wrapped over the car)
            if (title == null) Box(Modifier.weight(1f)) else Text(stringResource(title), color = Palette.InkDim,
                fontSize = if (small) 12.sp else Dimens.Label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            Text(number, color = if (now == null) Palette.InkDim else Color.White, fontWeight = FontWeight.Medium,
                fontSize = if (small) 18.sp else 24.sp, style = TNUM, maxLines = 1)
            if (!bare && now != null) Text(" " + stringResource(R.string.unit_bar), color = Palette.InkDim,
                fontSize = if (small) 12.sp else Dimens.Label, maxLines = 1, modifier = Modifier.padding(bottom = 2.dp))
        }
        // no data: the row alone, no empty graph
        if (s == null) return@Column
        Canvas(Modifier.fillMaxWidth().height(if (small) 40.dp else 64.dp).padding(top = 2.dp)) {
            val span = m.max - m.min
            fun y(v: Float) = size.height * (1 - (min(max(v, m.min), m.max) - m.min) / span)
            val y0 = y(0f)
            drawLine(GRID, Offset(0f, 0f), Offset(size.width, 0f), 1f)
            drawLine(GRID, Offset(0f, size.height), Offset(size.width, size.height), 1f)
            drawLine(Palette.Muted, Offset(0f, y0), Offset(size.width, y0), 1.dp.toPx())
            val dx = size.width / max(1, s.size - 1)
            // the boost above the atmosphere, filled: one thin bar a sample
            for (k in s.indices) {
                val v = s[k]
                if (v.isNaN() || v <= 0f) continue
                drawLine(Palette.Hot.copy(alpha = 0.35f), Offset(k * dx, y0), Offset(k * dx, y(v)), dx + 0.5f)
            }
            val path = Path()
            var pen = false
            for (k in s.indices) {
                val v = s[k]
                if (v.isNaN()) { pen = false; continue }
                if (pen) path.lineTo(k * dx, y(v)) else path.moveTo(k * dx, y(v))
                pen = true
            }
            drawPath(path, LINE, style = Stroke(width = (if (small) 2 else 3).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
