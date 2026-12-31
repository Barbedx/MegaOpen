package ua.megaopen.companion.car.stage

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.unit.sp
import ua.megaopen.companion.car.CarHistory
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.AirlineSeatReclineNormal
import androidx.compose.material.icons.filled.Park
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.foundation.layout.width
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarFeed
import ua.megaopen.companion.car.Lamps
import ua.megaopen.companion.car.LinkBadgeView
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.rememberClock
import kotlin.math.roundToInt

/**
 * Over the car (architecture §3.4, «область сцени»): the link badge with its age and the
 * speed at the top left, the lamps as chips (the handbrake, a door, the lights, the PTC
 * heater) at the bottom left. Fills its box. Not over the portrait overview or the launcher's
 * slot: CompactOverview draws its own. [compact]: a small box (the scene beside a settings page). [note]: a line under the badge (the source and fps in developer
 * mode, a 3D error). [history]: the boost's 30 s graph under the chips ([BoostGraph]; not in a
 * [compact] box). Takes no touches: the car under it turns.
 */
@Composable
fun CarHud(frame: CarFeed.Frame?, link: CarFeed.Link, compact: Boolean, modifier: Modifier = Modifier,
           note: String? = null, history: CarHistory? = null) {
    Box(modifier.fillMaxSize()) {
        Speed(frame?.state, link, compact, note, Modifier.align(Alignment.TopStart))
        val s = frame?.state
        Column(Modifier.align(Alignment.BottomStart)) {
            if (frame != null && s != null) Chips(s, frame.values, compact, Modifier)
            if (history != null && !compact) BoostGraph(history, frame?.values, small = false,
                Modifier.padding(start = Dimens.Pad, end = Dimens.Pad, bottom = Dimens.Pad).widthIn(max = 520.dp).fillMaxWidth())
        }
    }
}

/**
 * Over the car in picture-in-picture (pip-dashboard.md, «Speed in figures and boost as a live
 * graph»): the speed in figures at the top left with the A/C ([AcRow]) and the tilt ([TiltRow]) under it and the boost's 30 s
 * at the bottom, at the window's edges so the car between stays seen. Sized for the DUDU's small portrait PiP.
 * Takes no touches: a tap goes to the car (it opens the app).
 */
@Composable
fun PipHud(frame: CarFeed.Frame?, history: CarHistory, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.TopStart).padding(6.dp).width(IntrinsicSize.Max)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(frame?.state?.speedKmh?.roundToInt()?.toString() ?: "–", color = Color.White, fontWeight = FontWeight.Light,
                    fontSize = 30.sp)
                Text(" " + stringResource(R.string.car_kmh), color = Palette.InkDim, fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 4.dp))
            }
            AcRow(frame?.values.orEmpty(), Modifier.fillMaxWidth().background(Palette.GlassChip, RoundedCornerShape(8.dp)))
            TiltRow(frame?.values.orEmpty(), small = true, Modifier.padding(top = 4.dp).fillMaxWidth().background(Palette.GlassChip, RoundedCornerShape(8.dp)).padding(3.dp))
        }
        BoostGraph(history, frame?.values, small = true, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp))
    }
}

/**
 * [CarHud]'s note for [stage]: the 3D error if any; in developer mode
 * (CarLook.dev) where the data comes from and the fps. Null: no note.
 */
@Composable
fun stageNote(stage: CarStage, frame: CarFeed.Frame?): String? {
    val look by stage.look.collectAsStateWithLifecycle()
    val fps by stage.fps.collectAsStateWithLifecycle()
    val error by stage.error.collectAsStateWithLifecycle()
    if (error.isNotEmpty()) return stringResource(R.string.car_error, error)
    val l = look ?: return null
    if (!l.dev) return null
    val src = when {
        frame?.byHand == true -> stringResource(R.string.car_src_manual)
        frame?.source == "board" -> stringResource(R.string.car_src_board)
        frame?.source == "held" -> stringResource(R.string.car_src_held)
        frame?.source == "demo" -> stringResource(R.string.car_src_demo)
        else -> stringResource(R.string.car_src_none)
    }
    return "$src · $fps fps"
}

/** A round button over the car (the «Машинка» section, CarActivity full screen). */
@Composable
fun StageButton(icon: ImageVector, what: String, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(Dimens.Target)) {
        Icon(icon, what, modifier = Modifier.size(32.dp))
    }
}

@Composable
internal fun Speed(shown: CarState?, link: CarFeed.Link, compact: Boolean, note: String?, modifier: Modifier) {
    Column(modifier.padding(if (compact) 8.dp else Dimens.Pad)) {
        rememberClock()   // read here: the badge's age moves once a second even with no frames (Speed is skipped otherwise)
        LinkBadgeView(link, System.currentTimeMillis(), small = compact)
        val kmh = shown?.speedKmh?.roundToInt()
        val size = if (compact) Dimens.Value else Dimens.ValueMax
        Row(verticalAlignment = Alignment.Bottom) {
            // tabular figures in a slot as wide as «888»: the unit never moves as the speed changes
            Text(kmh?.toString() ?: "–", color = Color.White, fontWeight = FontWeight.Light, fontSize = size, style = TNUM,
                textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(reserved("888", size, FontWeight.Light)))
            Text(" " + stringResource(R.string.car_kmh), color = Palette.InkDim, fontSize = Dimens.Label,
                modifier = Modifier.padding(bottom = 6.dp))
        }
        if (!note.isNullOrEmpty()) Text(note, color = Palette.Muted, fontSize = Dimens.Label)
    }
}

/**
 * The status chips, what switches on and off (lamps, fog, the handbrake, a door, the heater while it
 * heats): [values] are the frame's signals. The compact overview's row above the action line; the
 * steady readings are [Statics].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Chips(shown: CarState, values: Map<String, Double>, compact: Boolean, modifier: Modifier) {
    // (symbol, what it means, colour): the lamps as on a dashboard (Lamps.kt), the ISO colours
    val chips = buildList {
        val lamps = shown.lamps
        if (lamps.main) add(Triple(Lamps.main, R.string.car_st_main, Color(0xFF64B5F6)))
        else if (lamps.dipped) add(Triple(Lamps.dipped, R.string.car_st_dipped, Palette.Ok))
        else if (lamps.position) add(Triple(Lamps.position, R.string.car_st_position, Palette.Ok))
        if (lamps.fogFront) add(Triple(Lamps.fogFront, R.string.car_st_fog, Palette.Ok))
        if (lamps.fogRear) add(Triple(Lamps.fogRear, R.string.car_st_fog, Color(0xFFFFB74D)))
        if ((values[Sig.HANDBRAKE] ?: 0.0) != 0.0) add(Triple(Lamps.handbrake, R.string.car_st_handbrake, Palette.Bad))
        // Reverse (R): the source is unverified (CarFrame.reverse)
        if (lamps.reverse) add(Triple(Lamps.reverse, R.string.car_st_reverse, Color(0xFFF5F5F5)))
        if (shown.doors.isNotEmpty()) {
            val bootOnly = shown.doors == setOf(Door.BOOT)
            add(Triple(if (bootOnly) Lamps.boot else Lamps.door, if (bootOnly) R.string.car_st_boot else R.string.car_st_door, Palette.Bad))
        }
    }
    // The PTC heater (ТЕН): the power the UCH commands (0x35D, `heater_w`); 3100 W is the matrix's
    // "invalid". A chip only while it heats (owner, 2026-12-16: "ТЕН показувати тільки як включений").
    val heaterW = Sig.heaterW(values[Sig.HEATER_W])?.takeIf { it > 0 }
    if (chips.isEmpty() && heaterW == null) return
    val gap = Arrangement.spacedBy(if (compact) 6.dp else Dimens.Gap)
    val all: @Composable () -> Unit = {
        chips.forEach { (icon, what, c) -> Chip(icon, stringResource(what), c, null, compact) }
        if (heaterW != null) Chip(Lamps.heater, stringResource(R.string.car_st_heater_name), Palette.Hot, "$heaterW", compact)
    }
    FlowRow(modifier.padding(if (compact) 8.dp else Dimens.Pad), horizontalArrangement = gap, verticalArrangement = gap) { all() }
}

/** A status lamp: its symbol in its colour, and a value beside it when it has one (the heater's watts). */
@Composable
private fun Chip(icon: ImageVector, what: String, c: Color, value: String?, small: Boolean) {
    Row(Modifier.background(Palette.GlassChip, RoundedCornerShape(50))
        .border(1.dp, c.copy(alpha = 0.5f), RoundedCornerShape(50))
        .padding(horizontal = if (small) 6.dp else 10.dp, vertical = if (small) 3.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, what, tint = c, modifier = Modifier.size(if (small) 18.dp else 28.dp))
        // small: the compact overview's one row of five chips across a 441 dp slot at font scale 1.25
        if (value != null) Text(value, color = c, fontSize = if (small) 12.sp else Dimens.Label, maxLines = 1, modifier = Modifier.padding(start = 4.dp))
    }
}

/** A steady reading of the compact overview's right column, in its fixed order. */
internal enum class Reading { Coolant, Battery, Cabin, Outside, Sun }
/** A reading's colour: the usual ink, grey (cold, or no value), yellow (low), red (hot). */
internal enum class Level { Normal, Muted, Warn, Bad }
/** A reading as shown: [number] without its unit, «—» when the frame has none. */
internal data class ReadingChip(val kind: Reading, val number: String, val level: Level)

/**
 * The steady readings of [values], always all five in this order: the coolant, the battery, the cabin,
 * outside, the sun; one the frame lacks reads «—» in its place, never hidden (owner, 2026-12-16: the right
 * column must not jump). Pure: CompactTest.
 */
internal fun statics(values: Map<String, Double>): List<ReadingChip> {
    fun whole(kind: Reading, v: Double?) = v?.roundToInt()?.let { ReadingChip(kind, "$it", Level.Normal) } ?: ReadingChip(kind, DASH, Level.Muted)
    val coolant = values[Sig.ENG_TEMP]?.roundToInt()?.let { c ->
        ReadingChip(Reading.Coolant, "$c", when { c >= HOT_C -> Level.Bad; c < WARM_C -> Level.Muted; else -> Level.Normal })
    } ?: ReadingChip(Reading.Coolant, DASH, Level.Muted)
    val batt = values[Sig.BATT_V]?.let { v -> ReadingChip(Reading.Battery, "%.1f".format(v), if (v < LOW_V) Level.Warn else Level.Normal) }
        ?: ReadingChip(Reading.Battery, DASH, Level.Muted)
    return listOf(coolant, batt, whole(Reading.Cabin, values[Sig.CABIN_TEMP]), whole(Reading.Outside, values[Sig.OUT_TEMP]),
        whole(Reading.Sun, values[Sig.CLIM_SUN]))
}

/** The engine speed as the compact overview's small line under the speed: the number, «—» without one. */
internal fun rpmText(values: Map<String, Double>?): String = values?.get(Sig.RPM)?.roundToInt()?.toString() ?: DASH

private const val DASH = "—"

/**
 * The compact overview's steady readings ([statics]) as one panel, two by two: the coolant and the
 * battery, the cabin and outside, the sun under them, the A/C's row last ([AcRow]); each a symbol and its number (tabular, in a slot as wide as
 * «000°» / «00,0 В» / «0000 Вт/м²»), «—» in place without a value (owner, 2026-12-16: "температури й вольтаж
 * якось компактніше"). [modifier] gives the panel its width and background.
 */
@Composable
internal fun Statics(values: Map<String, Double>, modifier: Modifier = Modifier) {
    val r = statics(values)
    val tempW = reserved("000°", 13.sp)   // the coolant from 100 °C; a digit is wider than the minus
    val voltW = reserved("00,0 В", 13.sp)
    val sunW = reserved("0000 " + stringResource(R.string.unit_wm2), 13.sp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (pair in r.chunked(2)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            for (x in pair) {
                val (icon, name) = when (x.kind) {
                    Reading.Coolant -> Icons.Filled.Thermostat to R.string.tel_eng_temp
                    Reading.Battery -> Icons.Filled.BatteryStd to R.string.tel_batt
                    Reading.Cabin -> Icons.Filled.AirlineSeatReclineNormal to R.string.tel_cabin
                    Reading.Outside -> Icons.Filled.Park to R.string.tel_outside
                    Reading.Sun -> Icons.Filled.WbSunny to R.string.tel_sun
                }
                val c = when (x.level) { Level.Normal -> Palette.Ink; Level.Muted -> Palette.Muted; Level.Warn -> Palette.Warn; Level.Bad -> Palette.Bad }
                val (text, width) = when (x.kind) {
                    Reading.Battery -> "${x.number} " + stringResource(R.string.unit_volt) to voltW
                    Reading.Sun -> "${x.number} " + stringResource(R.string.unit_wm2) to sunW
                    else -> "${x.number}°" to tempW
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, stringResource(name), tint = c, modifier = Modifier.size(16.dp))
                    Text(text, color = c, fontSize = 13.sp, style = TNUM, maxLines = 1, textAlign = TextAlign.End,
                        modifier = Modifier.width(width))
                }
            }
        }
        AcRow(values, Modifier.fillMaxWidth())
    }
}

/** A lamp of the A/C's row: [None] no data, never shown as off. */
internal enum class AcLamp { None, Off, On }
/** The A/C as shown: asked for, the compressor switched on, the evaporator in whole °C and the gas pressure in bar («—» without one). */
internal data class Ac(val request: AcLamp, val compressor: AcLamp, val evap: String, val bar: String) {
    /** Asked for, and the compressor stands. */
    val waits get() = request == AcLamp.On && compressor == AcLamp.Off
}

/**
 * The A/C of [values]: the request is the climate panel's or the UCH's, whichever asks; the
 * compressor is the UPC's word for it (0x625), not a clutch sensor. Pure: CompactTest.
 */
internal fun ac(values: Map<String, Double>): Ac {
    fun lamp(vararg v: Double?) = when { v.any { it != null && it != 0.0 } -> AcLamp.On; v.all { it == null } -> AcLamp.None; else -> AcLamp.Off }
    return Ac(lamp(values[Sig.AC_REQUEST], values[Sig.CLIM_AC_SEL]), lamp(values[Sig.AC_COMP]),
        values[Sig.CLIM_EVAP]?.roundToInt()?.toString() ?: DASH,
        values[Sig.AC_PRESS]?.let { "%.1f".format(it) } ?: DASH)
}

/**
 * The A/C in one row of fixed slots: the snowflake (asked for), the compressor (switched on), the
 * evaporator's temperature, the gas pressure. The whole row is blue while the compressor works, and has a yellow frame while it is
 * asked for and stands; a lamp with no data is dim with «—» beside it.
 */
@Composable
internal fun AcRow(values: Map<String, Double>, modifier: Modifier = Modifier) {
    val a = ac(values)
    val runs = a.compressor == AcLamp.On
    val shape = RoundedCornerShape(8.dp)
    val dashW = reserved(DASH, 11.sp)
    Row(modifier.background(if (runs) Color(ISO_BLUE).copy(alpha = 0.35f) else Color.Transparent, shape)
        .border(1.5.dp, if (runs) Color(ISO_BLUE) else if (a.waits) Palette.Warn else Color.Transparent, shape)
        .padding(horizontal = 4.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        @Composable fun lamp(icon: ImageVector, what: Int, l: AcLamp, on: Color) {
            Icon(icon, stringResource(what), tint = if (l == AcLamp.On) on else Palette.Muted.copy(alpha = 0.45f), modifier = Modifier.size(18.dp))
            Text(if (l == AcLamp.None) DASH else "", color = Palette.Muted, fontSize = 11.sp, maxLines = 1, modifier = Modifier.width(dashW))
        }
        lamp(Icons.Filled.AcUnit, R.string.tel_ac_request, a.request, if (a.waits) Palette.Warn else Color.White)
        lamp(Lamps.compressor, R.string.tel_ac_comp, a.compressor, Color.White)
        val evapName = stringResource(R.string.tel_ac_evap)
        Text(a.evap + "°", color = if (a.evap == DASH) Palette.Muted else Palette.Ink, fontSize = 13.sp, style = TNUM,
            maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.width(reserved("00°", 13.sp)).semantics { contentDescription = evapName + " " + a.evap + "°" })
        Text(a.bar + " " + stringResource(R.string.unit_bar), color = if (a.bar == DASH) Palette.Muted else Palette.Ink, fontSize = 13.sp, style = TNUM,
            maxLines = 1, textAlign = TextAlign.End, modifier = Modifier.padding(start = 6.dp).width(reserved("00,0 " + stringResource(R.string.unit_bar), 13.sp)))
    }
}

/** Tabular figures: every digit as wide, so a number changing never moves what stands beside it. */
internal val TNUM = TextStyle(fontFeatureSettings = "tnum")

/** The width [sample] takes at [size] (a value's widest form, «888»): the slot reserved for the value. */
@Composable
internal fun reserved(sample: String, size: TextUnit, weight: FontWeight = FontWeight.Normal): Dp {
    val m = rememberTextMeasurer()
    val d = LocalDensity.current
    return remember(sample, size, weight, d) {
        with(d) { m.measure(sample, TextStyle(fontSize = size, fontWeight = weight, fontFeatureSettings = "tnum")).size.width.toDp() + 1.dp }
    }
}

/** A dashboard telltale of the compact overview's lamp row: what it is and whether it is lit (in [color]), [value] beside it. */
internal data class Telltale(val kind: Tell, val lit: Boolean, val color: Long, val value: String? = null)
/** The row's slots, in their fixed order (ISO 2575 telltales: each always in its place). */
internal enum class Tell { Lights, FogFront, FogRear, Handbrake, Reverse, Door, Heater }

private const val ISO_GREEN = 0xFF66BB6AL
private const val ISO_BLUE = 0xFF64B5F6L
private const val ISO_AMBER = 0xFFFFB74DL
private const val ISO_RED = 0xFFE57373L
private const val ISO_WHITE = 0xFFF5F5F5L
private const val HOT = 0xFFFF8A65L

/**
 * The lamp row as telltales: always the same seven slots in the same order, lit or dim, never
 * coming or going (owner, 2026-12-16: "воно ж усе скаче"). The lights slot shows the strongest on
 * (main, dipped, position); the door slot the boot alone as the boot; the heater its watts while
 * it heats. Pure: CompactTest.
 */
internal fun telltales(shown: CarState?, values: Map<String, Double>): List<Telltale> {
    val l = shown?.lamps
    val lights = when {
        l?.main == true -> Telltale(Tell.Lights, true, ISO_BLUE)
        l?.dipped == true || l?.position == true -> Telltale(Tell.Lights, true, ISO_GREEN)
        else -> Telltale(Tell.Lights, false, 0)
    }
    val heaterW = Sig.heaterW(values[Sig.HEATER_W])?.takeIf { it > 0 }
    return listOf(
        lights,
        Telltale(Tell.FogFront, l?.fogFront == true, ISO_GREEN),
        Telltale(Tell.FogRear, l?.fogRear == true, ISO_AMBER),
        Telltale(Tell.Handbrake, (values[Sig.HANDBRAKE] ?: 0.0) != 0.0, ISO_RED),
        Telltale(Tell.Reverse, l?.reverse == true, ISO_WHITE),
        Telltale(Tell.Door, shown?.doors?.isNotEmpty() == true, ISO_RED),
        Telltale(Tell.Heater, heaterW != null, HOT, heaterW?.toString()),
    )
}

/**
 * [telltales] as the compact overview's row: each slot the same size, the symbol lit in its colour
 * or dim grey; the heater's slot keeps room for «0000» W beside it, shown only while it heats.
 */
@Composable
internal fun Telltales(shown: CarState?, values: Map<String, Double>, modifier: Modifier = Modifier) {
    val heatW = reserved("0000", 12.sp)
    Row(modifier.padding(horizontal = 12.dp).background(Palette.GlassChip, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        for (t in telltales(shown, values)) {
            val c = if (t.lit) Color(t.color) else Palette.Muted.copy(alpha = 0.45f)
            val (icon, what) = when (t.kind) {
                Tell.Lights -> (if (shown?.lamps?.main == true) Lamps.main else if (shown?.lamps?.dipped == true) Lamps.dipped else Lamps.position) to R.string.car_st_dipped
                Tell.FogFront -> Lamps.fogFront to R.string.car_st_fog
                Tell.FogRear -> Lamps.fogRear to R.string.car_st_fog
                Tell.Handbrake -> Lamps.handbrake to R.string.car_st_handbrake
                Tell.Reverse -> Lamps.reverse to R.string.car_st_reverse
                Tell.Door -> (if (shown?.doors == setOf(Door.BOOT)) Lamps.boot else Lamps.door) to R.string.car_st_door
                Tell.Heater -> Lamps.heater to R.string.car_st_heater_name
            }
            Icon(icon, stringResource(what), tint = c, modifier = Modifier.size(22.dp))
            if (t.kind == Tell.Heater) Text(t.value.orEmpty(), color = c, fontSize = 12.sp, style = TNUM, maxLines = 1,
                modifier = Modifier.width(heatW).padding(start = 0.dp))
        }
    }
}

/** The coolant chip: grey under [WARM_C] (cold engine), red from [HOT_C]. */
private const val WARM_C = 60
private const val HOT_C = 105
/** The battery chip turns yellow under this (no charge, engine off for long). */
private const val LOW_V = 12.0
