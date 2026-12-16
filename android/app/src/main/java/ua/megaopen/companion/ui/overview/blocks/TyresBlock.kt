package ua.megaopen.companion.ui.overview.blocks

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import ua.megaopen.companion.R
import ua.megaopen.companion.car.slips
import ua.megaopen.companion.itpms.ItpmsAuto
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.overview.Live
import kotlin.math.abs

/** The tyre states' colours: the telemetry's severity scale (copied from the old car/Telemetry.kt, GOOD … CRITICAL). */
private val GOOD = Color(0xFF0AAC23)
private val WARNING = Color(0xFFFBB315)
private val SERIOUS = Color(0xFFF18A59)
private val CRITICAL = Color(0xFFDC3C3D)

/** A wheel as shown: its word and colour (never one without the other), and the deviation % (null: not known). */
internal class WheelView(@StringRes val word: Int, val color: Color, val dev: Double?)

/**
 * Wheel [i] (FL, FR, RL, RR): the app's own tyre check once it has learned (the board has none
 * since 1.12.16), the ABS slip on top of it; before that, the slip alone. Copied from
 * the old car/Telemetry.kt's Wheel / wheelStatus.
 */
internal fun wheel(i: Int, live: Live): WheelView {
    val slip = live.values?.let { slips(it)[i] }
    val own = live.tyres?.takeIf { it.learned >= 1.0 }
    val dev = own?.devPct?.get(i)
    return when (own?.state?.get(i)) {
        ItpmsAuto.State.LOW -> WheelView(R.string.tel_low, SERIOUS, dev)
        ItpmsAuto.State.WATCH -> WheelView(R.string.tel_check, WARNING, dev)
        ItpmsAuto.State.OK -> if (slip != null && abs(slip) > 6) WheelView(R.string.tel_slip, SERIOUS, dev) else WheelView(R.string.tel_ok, GOOD, dev)
        else -> when {
            slip != null && abs(slip) > 6 -> WheelView(R.string.tel_slip, SERIOUS, dev)
            dev != null && abs(dev) > 3 -> WheelView(R.string.tel_check, WARNING, dev)
            dev == null && slip == null -> WheelView(R.string.tel_nodata, Palette.InkDim, dev)
            else -> WheelView(R.string.tel_ok, GOOD, dev)
        }
    }
}

internal fun devText(dev: Double?): String = dev?.let { "%+.1f".format(it) } ?: DASH

/** [TyresMini]'s text by a wheel: the deviation with its sign and «%», «—» while it is not known. */
internal fun miniText(dev: Double?): String = dev?.let { "%+.1f%%".format(it) } ?: DASH

private val WHEEL_NAMES = listOf(R.string.ov_wheel_fl, R.string.ov_wheel_fr, R.string.ov_wheel_rl, R.string.ov_wheel_rr)

/** The learning's progress 0..100, or null once learned (or with no check running). */
internal fun learning(tyres: ItpmsAuto.View?): Int? = tyres?.takeIf { it.learned < 1.0 }?.let { (it.learned * 100).toInt() }

/**
 * The landscape tyres block (two places): the four tyres from above round the car's outline,
 * each its colour, its word and its deviation (copied from the old car/Telemetry.kt's Wheels), and the
 * learning's progress while it learns.
 */
@Composable
fun TyresBlock(live: Live, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.SpaceBetween) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.set_tyres), color = Palette.InkDim, fontSize = Dimens.Label)
            learning(live.tyres)?.let { Text(stringResource(R.string.ov_learning, it), color = Palette.Warn, fontSize = Dimens.Label) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) { BigWheel(0, live); BigWheel(2, live) }
            // the car from above, the front up
            Box(Modifier.size(width = 44.dp, height = 88.dp).border(1.5.dp, Palette.InkDim, RoundedCornerShape(16.dp, 16.dp, 8.dp, 8.dp)))
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.Gap), horizontalAlignment = Alignment.End) { BigWheel(1, live); BigWheel(3, live) }
        }
    }
}

@Composable
private fun BigWheel(i: Int, live: Live) {
    val w = wheel(i, live)
    Column(horizontalAlignment = if (i % 2 == 0) Alignment.Start else Alignment.End) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(10.dp).background(w.color, RoundedCornerShape(2.dp)))
            Text(stringResource(w.word), color = w.color, fontSize = Dimens.Label, maxLines = 1)
        }
        Number(devText(w.dev), "%", Dimens.ValueMin)
    }
}

/**
 * The compact overview's tyres (#421, owner 2026-12-16: "шини — намалювати машинку і написи біля
 * коліс"): the car from above, front up, and by each wheel its deviation in its state's colour
 * (the colour's word is the description), the learning's progress under it while it learns.
 */
@Composable
fun TyresMini(live: Live, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) { MiniWheel(0, live); MiniWheel(2, live) }
            Box(Modifier.size(width = 18.dp, height = 38.dp).border(1.5.dp, Palette.InkDim, RoundedCornerShape(7.dp, 7.dp, 4.dp, 4.dp)))
            Column(horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(12.dp)) { MiniWheel(1, live); MiniWheel(3, live) }
        }
        // the learning's line has its place always (empty once learned): the panel never changes height
        Text(learning(live.tyres)?.let { stringResource(R.string.ov_learning_short, it) } ?: "", color = Palette.Warn, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun MiniWheel(i: Int, live: Live) {
    val w = wheel(i, live)
    val what = stringResource(WHEEL_NAMES[i]) + " · " + stringResource(w.word)
    // tabular figures in a slot as wide as «+00,0%»: the car outline beside never moves
    Text(miniText(w.dev), color = w.color, fontSize = 12.sp, style = ua.megaopen.companion.car.stage.TNUM, maxLines = 1,
        textAlign = if (i % 2 == 0) androidx.compose.ui.text.style.TextAlign.End else androidx.compose.ui.text.style.TextAlign.Start,
        modifier = Modifier.width(ua.megaopen.companion.car.stage.reserved("+00,0%", 12.sp)).semantics { contentDescription = what })
}
