package ua.megaopen.companion.car

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.companion.R
import kotlin.math.roundToInt

/**
 * The car screen's top left: the speed; full screen also where the data comes
 * from ([source]: a [CarFeed.Frame.source], or the hand), the fps and the view's error.
 */
@Composable
internal fun CarSpeed(shown: CarState?, source: String?, byHand: Boolean, fps: Int?, error: String, pip: Boolean, link: CarFeed.Link, nowMs: Long, modifier: Modifier = Modifier) {
    Column(modifier.padding(if (pip) 6.dp else 18.dp)) {
        val kmh = shown?.speedKmh?.roundToInt()
        Row(verticalAlignment = Alignment.Bottom) {
            Text(kmh?.toString() ?: "–", color = Color.White, fontWeight = FontWeight.Light,
                fontSize = if (pip) 28.sp else 56.sp)
            Text(" " + stringResource(R.string.car_kmh), color = Color(0xFF9AA1AB),
                fontSize = if (pip) 11.sp else 16.sp, modifier = Modifier.padding(bottom = if (pip) 4.dp else 10.dp))
        }
        LinkBadgeView(link, nowMs, Modifier.padding(top = if (pip) 2.dp else 6.dp), small = pip)
        if (!pip) {
            val src = if (byHand) stringResource(R.string.car_src_manual) else when (source) {
                "canbox" -> stringResource(R.string.car_src_canbox)
                "board" -> stringResource(R.string.car_src_board)
                "canbox+board" -> stringResource(R.string.car_src_both)
                "demo" -> stringResource(R.string.car_src_demo)
                else -> stringResource(R.string.car_src_none)
            }
            Text(if (fps != null) "$src · $fps fps" else src, color = Color(0xFF7D8490), fontSize = 12.sp)
            if (error.isNotEmpty()) Text(stringResource(R.string.car_error, error), color = Color(0xFFEF9A9A), fontSize = 12.sp)
        }
    }
}

/** The status chips (lamps, fog, the handbrake, a door): [values] are the frame's signals. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CarChips(shown: CarState, values: Map<String, Double>, pip: Boolean, modifier: Modifier = Modifier) {
    // (symbol, what it means, colour): the lamps as on a dashboard (Lamps.kt), the ISO colours
    val chips = buildList {
        val lamps = shown.lamps
        if (lamps.main) add(Triple(Lamps.main, R.string.car_st_main, Color(0xFF64B5F6)))
        else if (lamps.dipped) add(Triple(Lamps.dipped, R.string.car_st_dipped, Color(0xFF81C784)))
        else if (lamps.position) add(Triple(Lamps.position, R.string.car_st_position, Color(0xFF81C784)))
        if (lamps.fogFront) add(Triple(Lamps.fogFront, R.string.car_st_fog, Color(0xFF81C784)))
        if (lamps.fogRear) add(Triple(Lamps.fogRear, R.string.car_st_fog, Color(0xFFFFB74D)))
        if ((values["handbrake"] ?: 0.0) != 0.0) add(Triple(Lamps.handbrake, R.string.car_st_handbrake, Color(0xFFE57373)))
        // Reverse (R): the source is unverified (CarFrame.reverse)
        if (lamps.reverse) add(Triple(Lamps.reverse, R.string.car_st_reverse, Color(0xFFF5F5F5)))
        if (shown.doors.isNotEmpty()) {
            val bootOnly = shown.doors == setOf(Door.BOOT)
            add(Triple(if (bootOnly) Lamps.boot else Lamps.door, if (bootOnly) R.string.car_st_boot else R.string.car_st_door, Color(0xFFE57373)))
        }
    }
    // The PTC heater (ТЕН): the power the UCH commands (0x35D, `heater_w`), grey at 0 W;
    // 3100 W is the matrix's "invalid". Shown whenever the board sends the signal.
    val heaterW = values["heater_w"]?.roundToInt()?.takeIf { it in 0..3000 }
    if (chips.isNotEmpty() || heaterW != null) FlowRow(
        modifier.padding(if (pip) 4.dp else 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        chips.forEach { (icon, what, c) -> Chip(icon, stringResource(what), c, null, small = pip) }
        if (heaterW != null) Chip(Lamps.heater, stringResource(R.string.car_st_heater_name), if (heaterW > 0) Color(0xFFFF8A65) else Color(0xFF7D8490), "$heaterW", small = pip)
    }
}

@Composable
internal fun RoundButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(46.dp)) { content() }
}


/** A status lamp: its symbol in its colour, and a value beside it when it has one (the heater's watts). */
@Composable
private fun Chip(icon: ImageVector, what: String, c: Color, value: String?, small: Boolean) {
    Row(Modifier.background(Color(0xCC14161B), RoundedCornerShape(50))
        .border(1.dp, c.copy(alpha = 0.5f), RoundedCornerShape(50))
        .padding(horizontal = if (small) 6.dp else 9.dp, vertical = if (small) 3.dp else 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, what, tint = c, modifier = Modifier.size(if (small) 18.dp else 26.dp))
        if (value != null) Text(value, color = c, fontSize = if (small) 11.sp else 14.sp, modifier = Modifier.padding(start = 4.dp))
    }
}
