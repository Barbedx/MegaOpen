package ua.megaopen.companion.ui.overview

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ua.megaopen.companion.R
import ua.megaopen.companion.car.OilLevel
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.car.stage.TNUM
import ua.megaopen.companion.ui.Palette
import kotlin.math.roundToInt

/**
 * The compact overview's extra pages (owner, 2026-12-16; the climate 2026-12-23): what
 * the right column shows on page 1 («Мотор»), 2 («Поїздка») and 3 («Клімат»);
 * page 0 is the steady column (the tyres and [ua.megaopen.companion.car.stage.Statics]). Each page
 * is always the same six slots in the same order; a signal the frame lacks is «—» in its place.
 */
internal object ExtraPages {
    /**
     * The width probe's number for every slot: at least as long as any slot's widest value in either
     * language (tabular digits, so the length decides): «65535» min, «999,9» L/100, «+1,60» bar, «-40» °C.
     * The labels need no sample: the probe draws the real ones. Pure: CompactTest.
     */
    const val SAMPLE = "-88,88"

    /** Pages in all, the steady one first. */
    const val COUNT = 4

    /** The page after a swipe by [d] (+1 next, −1 back) from [page]: round, so either way gets everywhere. Pure: CompactTest. */
    fun turn(page: Int, d: Int): Int = Math.floorMod(page + d, COUNT)

    /** A slot as shown: its label, [number] without the unit («—» with none), the unit; [warn]: a warning, in its colour. */
    data class Slot(@StringRes val label: Int, val number: String, @StringRes val unit: Int, val warn: Boolean = false)

    /** The cluster's oil level of 8 elements; 0 is its warning: «! 0». */
    private fun oil(n: Int?) = Slot(R.string.pg_oil, when (n) { null -> DASH; 0 -> "! 0"; else -> n.toString() }, R.string.unit_oil, warn = n == 0)

    private fun f(v: Double?, decimals: Int, sign: Boolean = false): String =
        v?.let { (if (sign) "%+.${decimals}f" else "%.${decimals}f").format(it) } ?: DASH

    /** The slots of [page] (1 to 3) from the frame's [values]. Pure: CompactTest. */
    fun slots(page: Int, values: Map<String, Double>): List<Slot> = when (page) {
        1 -> listOf(
            Slot(R.string.pg_intake, values[Sig.INTAKE_TEMP]?.roundToInt()?.toString() ?: DASH, R.string.unit_c),
            oil(OilLevel.of(values[Sig.OIL_LEVEL])),
            Slot(R.string.pg_throttle, values[Sig.THROTTLE]?.roundToInt()?.toString() ?: DASH, R.string.unit_pct),
            Slot(R.string.pg_fuel_rate, f(values[Sig.FUEL_RATE], 1), R.string.unit_lh),
            Slot(R.string.pg_batt, f(values[Sig.BATT_V], 1), R.string.unit_volt),
            Slot(R.string.pg_boost, f(values[Sig.BOOST], 2, sign = true), R.string.unit_bar),
        )
        2 -> listOf(
            Slot(R.string.pg_cons, f(values[Sig.CONS_INST], 1), R.string.unit_l100),
            Slot(R.string.pg_cons_avg, f(values[Sig.CONS_AVG], 1), R.string.unit_l100),
            Slot(R.string.pg_avg_speed, values[Sig.AVG_SPEED]?.roundToInt()?.toString() ?: DASH, R.string.car_kmh),
            Slot(R.string.pg_trip_time, values[Sig.TRIP_MIN]?.roundToInt()?.toString() ?: DASH, R.string.unit_min),
            Slot(R.string.pg_lat_g, f(values[Sig.ACCEL_LAT], 2, sign = true), R.string.unit_g),
            Slot(R.string.pg_yaw, f(values[Sig.YAW_RATE], 1, sign = true), R.string.unit_dps),
        )
        3 -> listOf(
            Slot(R.string.tel_cabin, f(values[Sig.CABIN_TEMP], 1), R.string.unit_c),
            Slot(R.string.tel_clim_set, f(values[Sig.CLIM_SET], 1), R.string.unit_c),
            Slot(R.string.tel_outside, values[Sig.OUT_TEMP]?.roundToInt()?.toString() ?: DASH, R.string.unit_c),
            Slot(R.string.tel_sun, values[Sig.CLIM_SUN]?.roundToInt()?.toString() ?: DASH, R.string.unit_wm2),
            Slot(R.string.tel_eng_temp, values[Sig.ENG_TEMP]?.roundToInt()?.toString() ?: DASH, R.string.unit_c),
            Slot(R.string.tel_heater, Sig.heaterW(values[Sig.HEATER_W])?.toString() ?: DASH, R.string.unit_w),
        )
        else -> emptyList()
    }

    private const val DASH = "—"
}

/** [ExtraPages]' page [page] in the right column's panel ([modifier]: its width and background): six slots one under another, each its label over its number. */
@Composable
internal fun ExtraColumn(page: Int, values: Map<String, Double>, modifier: Modifier = Modifier, sample: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (s in ExtraPages.slots(page, values)) {
            val c = if (s.number == "—") Palette.Muted else if (s.warn) Palette.Warn else Palette.Ink
            Text(stringResource(s.label), color = Palette.InkDim, fontSize = 11.sp, maxLines = 1)
            // sample: the widest a slot's number gets, for the width probe (ExtraPages.SAMPLE)
            Text((if (sample) ExtraPages.SAMPLE else s.number) + " " + stringResource(s.unit), color = c, fontSize = 15.sp, style = TNUM, maxLines = 1,
                textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp))
        }
    }
}

