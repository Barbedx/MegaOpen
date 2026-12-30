package ua.megaopen.companion.car.stage

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ua.megaopen.companion.R
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.ui.Palette
import kotlin.math.abs
import kotlin.math.roundToInt

/** One figure of the tilt: the [degrees] as read («—»: none) and the drawing's turn, clockwise on the screen. */
internal data class TiltFigure(val degrees: String, val turn: Float, val known: Boolean)

/**
 * The tilt of [values] as drawn: from the side (the nose to the right: a climb turns it
 * anticlockwise) and from behind (the right side lower: clockwise). Drawn twice as steep as it is,
 * 2–3 degrees would not be seen; the number is the true one, no sign: the picture has the side. Pure: TiltTest.
 */
internal fun tiltFigures(values: Map<String, Double>): Pair<TiltFigure, TiltFigure> {
    fun of(v: Double?, sign: Int) = if (v == null) TiltFigure("—", 0f, false)
        else TiltFigure("${abs(v.roundToInt())}°", (sign * v * GAIN).coerceIn(-MAX_TURN, MAX_TURN).toFloat(), true)
    return of(values[Sig.TILT_PITCH], -1) to of(values[Sig.TILT_ROLL], 1)
}

/**
 * The car on its slope, from the side and from behind, the degrees under each (owner, 2026-12-30:
 * «C але додати цифри»). No angle: dim, level and «—». [small]: PiP's size. [hint] stands in place
 * of the two dashes: the zero is not set yet.
 */
@Composable
internal fun TiltRow(values: Map<String, Double>, small: Boolean, modifier: Modifier = Modifier, hint: String? = null) {
    val (pitch, roll) = tiltFigures(values)
    val say = hint?.takeIf { !pitch.known }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Figure(pitch, ImageBitmap.imageResource(R.drawable.tilt_side), 0.82f, stringResource(R.string.tilt_pitch), small, say == null)
            Figure(roll, ImageBitmap.imageResource(R.drawable.tilt_rear), 0.48f, stringResource(R.string.tilt_roll), small, say == null)
        }
        if (say != null) Text(say, color = Palette.Warn, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun RowScope.Figure(f: TiltFigure, car: ImageBitmap, share: Float, what: String, small: Boolean, number: Boolean) {
    val turn by animateFloatAsState(f.turn, tween(500), label = "tilt")
    val ink = if (f.known) 1f else 0.35f
    Column(Modifier.weight(1f).semantics { contentDescription = "$what ${f.degrees}" }, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.fillMaxWidth().height(if (small) 34.dp else 46.dp).clip(RoundedCornerShape(6.dp))) {
            val ground = size.height * 0.76f
            val pivot = Offset(size.width / 2, ground)
            rotate(turn, pivot) {
                drawRect(GROUND.copy(alpha = ink), Offset(-size.width, ground), Size(size.width * 3, size.height * 2))
                drawLine(Color.White.copy(alpha = ink), Offset(-size.width, ground), Offset(size.width * 2, ground), 1.2.dp.toPx())
                val w = minOf(size.width, size.height * 1.4f) * share
                val h = w * car.height / car.width
                drawImage(car, dstOffset = IntOffset((pivot.x - w / 2).roundToInt(), (ground - h).roundToInt()),
                    dstSize = IntSize(w.roundToInt(), h.roundToInt()), alpha = ink, filterQuality = FilterQuality.Medium)
            }
        }
        if (number) Text(f.degrees, color = if (f.known) Color.White else Palette.Muted, fontSize = if (small) 14.sp else 16.sp,
            fontWeight = FontWeight.SemiBold, style = TNUM, maxLines = 1)
    }
}

private val GROUND = Color(0xFF78848E)
private const val GAIN = 2
private const val MAX_TURN = 32.0
