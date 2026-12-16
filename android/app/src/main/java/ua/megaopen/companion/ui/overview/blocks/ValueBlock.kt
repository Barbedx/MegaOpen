package ua.megaopen.companion.ui.overview.blocks

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.car.CarHistory
import ua.megaopen.companion.car.Measure
import ua.megaopen.companion.car.valueOf
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.overview.COMPACT_LABEL
import ua.megaopen.companion.ui.overview.COMPACT_VALUE
import ua.megaopen.companion.ui.overview.Live
import kotlin.math.max
import kotlin.math.min

/** A measure's number as shown, or «—» when the frame has none. */
internal fun shown(m: Measure, live: Live): String =
    live.values?.let { valueOf(m, it) }?.let { "%.${m.decimals}f".format(it) } ?: DASH

internal const val DASH = "—"

/** A number and its unit, the unit smaller beside it. */
@Composable
internal fun Number(text: String, unit: String?, size: TextUnit, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.Bottom) {
        Text(text, color = Palette.Ink, fontSize = size, maxLines = 1)
        if (unit != null && text != DASH)
            Text(" $unit", color = Palette.InkDim, fontSize = Dimens.Label, maxLines = 1, modifier = Modifier.padding(bottom = 4.dp))
    }
}

/**
 * The landscape block of one measure: its label, the number (Dimens.Value) and, in a column
 * ([graph]), the last 15 s as a line (copied from the old car/Telemetry.kt's Spark; each measure its own fixed range).
 */
@Composable
fun ValueBlock(m: Measure, live: Live, graph: Boolean, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(m.title), color = Palette.InkDim, fontSize = Dimens.Label, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Number(shown(m, live), m.unit, Dimens.Value)
        }
        if (graph) Spark(m, live.history, Modifier.fillMaxWidth().weight(1f))
    }
}

/** The portrait card of one measure: the label over the number, no graph. */
@Composable
fun ValueCard(m: Measure, live: Live, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Text(stringResource(m.title), color = Palette.InkDim, fontSize = COMPACT_LABEL, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Number(shown(m, live), m.unit, COMPACT_VALUE)
    }
}

private val SERIES = Color(0xFF338CED)
private val GRID = Color(0x22FFFFFF)

/** [m]'s series from [history], redrawn on each sample (copied from the old car/Telemetry.kt's Spark). */
@Composable
private fun Spark(m: Measure, history: CarHistory, modifier: Modifier) {
    val version by history.version.collectAsStateWithLifecycle()
    val s = remember(version, m.sig) { history.series(m.sig) }
    Canvas(modifier) {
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
