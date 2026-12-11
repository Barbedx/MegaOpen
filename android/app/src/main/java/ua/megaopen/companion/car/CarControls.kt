package ua.megaopen.companion.car

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.carview.Window
import ua.megaopen.companion.R
import kotlin.math.roundToInt
import ua.megaopen.companion.ui.Palette

/**
 * Live controls on the car screen, no menu: speed, steering, auto drive (the
 * demo), back to the car's data, every door, lamp and indicator. Touching one
 * takes the car over by hand ([put]) from what it shows now ([shown]).
 * [byHand]: the car is on the hand now; [live]: back to the sources; [auto]: the demo on / off.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CarControls(
    demo: Boolean, shown: CarState, byHand: Boolean, roofChip: Boolean,
    put: (CarState) -> Unit, live: () -> Unit, auto: () -> Unit, modifier: Modifier = Modifier,
) {
    val m = shown
    @Composable
    fun chip(on: Boolean, text: Int, suffix: String = "", click: () -> Unit) =
        FilterChip(selected = on, onClick = click, label = { Text(stringResource(text) + suffix, fontSize = 12.sp) }, modifier = Modifier.height(30.dp))
    Surface(modifier.fillMaxWidth().padding(8.dp), shape = RoundedCornerShape(16.dp), color = Palette.Glass) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.car_t_speed, m.speedKmh.roundToInt()), color = Palette.Ink, fontSize = 12.sp, modifier = Modifier.widthIn(min = 96.dp))
                Slider(m.speedKmh, { put(m.copy(speedKmh = it)) }, valueRange = 0f..160f, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.car_t_steer, m.steeringDeg.roundToInt()), color = Palette.Ink, fontSize = 12.sp, modifier = Modifier.widthIn(min = 96.dp))
                Slider(m.steeringDeg, { put(m.copy(steeringDeg = it)) }, valueRange = -540f..540f, modifier = Modifier.weight(1f))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                chip(demo, R.string.car_t_auto, click = auto)
                chip(!byHand && !demo, R.string.car_t_live, click = live)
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
                if (roofChip) chip(m.roofUp == true, R.string.car_t_roof) { put(m.copy(roofUp = m.roofUp != true)) }
                // each window (the CC): with the roof -> down -> up -> with the roof
                if (roofChip) listOf(Window.FL to R.string.car_t_win_fl, Window.FR to R.string.car_t_win_fr, Window.RL to R.string.car_t_win_rl, Window.RR to R.string.car_t_win_rr).forEach { (w, name) ->
                    val v = m.windows[w]
                    chip(v != null, name, if (v == true) " ↓" else if (v == false) " ↑" else "") {
                        put(m.copy(windows = when (v) { null -> m.windows + (w to true); true -> m.windows + (w to false); false -> m.windows - w }))
                    }
                }
            }
        }
    }
}
