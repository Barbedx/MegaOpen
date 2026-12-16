package ua.megaopen.companion.car.stage

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.BatteryStd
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
 * heater) at the bottom left. Fills its box; [top]: how far down the speed starts (the
 * portrait overview's cards lie over the scene above it). [compact]: a small box (the scene
 * beside a settings page). [note]: a line under the badge (the source and fps in developer
 * mode, a 3D error). [history]: the boost's 30 s graph under the chips ([BoostGraph]; not in a
 * [compact] box). Takes no touches: the car under it turns.
 */
@Composable
fun CarHud(frame: CarFeed.Frame?, link: CarFeed.Link, compact: Boolean, modifier: Modifier = Modifier, top: Dp = 0.dp,
           note: String? = null, history: CarHistory? = null) {
    rememberClock()   // the badge's age moves once a second even on a parked car
    Box(modifier.fillMaxSize()) {
        Speed(frame?.state, link, compact, note, Modifier.align(Alignment.TopStart).padding(top = top))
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
 * graph»): the speed in figures at the top left and the boost's 30 s at the bottom, both at the
 * window's edges so the car between stays seen. Sized for the DUDU's small portrait PiP.
 * Takes no touches: a tap goes to the car (it opens the app).
 */
@Composable
fun PipHud(frame: CarFeed.Frame?, history: CarHistory, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize()) {
        Row(Modifier.align(Alignment.TopStart).padding(6.dp), verticalAlignment = Alignment.Bottom) {
            Text(frame?.state?.speedKmh?.roundToInt()?.toString() ?: "–", color = Color.White, fontWeight = FontWeight.Light,
                fontSize = 30.sp)
            Text(" " + stringResource(R.string.car_kmh), color = Palette.InkDim, fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 4.dp))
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
        LinkBadgeView(link, System.currentTimeMillis(), small = compact)
        val kmh = shown?.speedKmh?.roundToInt()
        Row(verticalAlignment = Alignment.Bottom) {
            Text(kmh?.toString() ?: "–", color = Color.White, fontWeight = FontWeight.Light,
                fontSize = if (compact) Dimens.Value else Dimens.ValueMax)
            Text(" " + stringResource(R.string.car_kmh), color = Palette.InkDim, fontSize = Dimens.Label,
                modifier = Modifier.padding(bottom = 6.dp))
        }
        if (!note.isNullOrEmpty()) Text(note, color = Palette.Muted, fontSize = Dimens.Label)
    }
}

/**
 * The status chips (lamps, fog, the handbrake, a door, the heater): [values] are the frame's signals.
 * [readings]: also the engine speed, the coolant and the battery, each a symbol and its number (the
 * compact overview, #421: "оберти знизу, акум іконка з вольтажом"). [column]: one under another
 * at the right edge (owner, 2026-12-16: "статичні перенести справа збоку в стовпчик").
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Chips(shown: CarState, values: Map<String, Double>, compact: Boolean, modifier: Modifier, readings: Boolean = false, column: Boolean = false) {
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
    val more = if (readings) readings(values) else emptyList()
    if (chips.isEmpty() && heaterW == null && more.isEmpty()) return
    val gap = Arrangement.spacedBy(if (compact) 6.dp else Dimens.Gap)
    val all: @Composable () -> Unit = {
        chips.forEach { (icon, what, c) -> Chip(icon, stringResource(what), c, null, compact) }
        if (heaterW != null) Chip(Lamps.heater, stringResource(R.string.car_st_heater_name), Palette.Hot, "$heaterW", compact)
        for (r in more) {
            val (icon, name, unit) = when (r.kind) {
                Reading.Rpm -> Triple(Icons.Filled.Speed, R.string.tel_rpm, stringResource(R.string.unit_rpm))
                Reading.Coolant -> Triple(Icons.Filled.Thermostat, R.string.tel_eng_temp, "°C")
                Reading.Battery -> Triple(Icons.Filled.BatteryStd, R.string.tel_batt, stringResource(R.string.unit_volt))
            }
            val c = when (r.level) { Level.Normal -> Palette.Ink; Level.Muted -> Palette.Muted; Level.Warn -> Palette.Warn; Level.Bad -> Palette.Bad }
            Chip(icon, stringResource(name), c, "${r.number} $unit", compact)
        }
    }
    // [column]: one under another, right-aligned (the compact overview's right edge); else a wrapping row
    if (column) Column(modifier.padding(if (compact) 8.dp else Dimens.Pad), verticalArrangement = gap, horizontalAlignment = Alignment.End) { all() }
    else FlowRow(modifier.padding(if (compact) 8.dp else Dimens.Pad), horizontalArrangement = gap, verticalArrangement = gap) { all() }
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

/** What a reading chip is. */
internal enum class Reading { Rpm, Coolant, Battery }
/** A reading chip's colour: the usual ink, grey (cold), yellow (low), red (hot). */
internal enum class Level { Normal, Muted, Warn, Bad }
/** A reading chip as shown: [number] without its unit (the chip adds it from the strings). */
internal data class ReadingChip(val kind: Reading, val number: String, val level: Level)

/**
 * The reading chips of [values], in this order: the engine speed, the coolant, the battery; a
 * signal the frame lacks has no chip. Pure: CompactTest.
 */
internal fun readings(values: Map<String, Double>): List<ReadingChip> = buildList {
    values[Sig.RPM]?.let { add(ReadingChip(Reading.Rpm, "${it.roundToInt()}", Level.Normal)) }
    values[Sig.ENG_TEMP]?.roundToInt()?.let { c ->
        add(ReadingChip(Reading.Coolant, "$c", when { c >= HOT_C -> Level.Bad; c < WARM_C -> Level.Muted; else -> Level.Normal }))
    }
    values[Sig.BATT_V]?.let { v -> add(ReadingChip(Reading.Battery, "%.1f".format(v), if (v < LOW_V) Level.Warn else Level.Normal)) }
}

/** The coolant chip: grey under [WARM_C] (cold engine), red from [HOT_C]. */
private const val WARM_C = 60
private const val HOT_C = 105
/** The battery chip turns yellow under this (no charge, engine off for long). */
private const val LOW_V = 12.0
