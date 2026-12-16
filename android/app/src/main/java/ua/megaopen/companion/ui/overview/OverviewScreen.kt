package ua.megaopen.companion.ui.overview

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import ua.megaopen.companion.car.stage.LocalCarStage
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ua.megaopen.companion.AppGraph
import androidx.compose.ui.unit.sp
import ua.megaopen.companion.car.LinkBadgeView
import kotlin.math.roundToInt
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.style.TextAlign
import ua.megaopen.companion.car.stage.reserved
import ua.megaopen.companion.car.stage.TNUM
import ua.megaopen.companion.car.stage.Telltales
import androidx.compose.material3.Text
import ua.megaopen.companion.car.stage.rpmText
import ua.megaopen.companion.car.stage.Statics
import ua.megaopen.companion.ui.overview.blocks.TyresMini
import ua.megaopen.companion.ui.rememberClock
import ua.megaopen.companion.car.stage.stageNote
import ua.megaopen.companion.car.stage.BoostGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.withDerived
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.overview.blocks.learning
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.LocalShell
import ua.megaopen.companion.ui.shell.SettingsPage
import ua.megaopen.companion.ui.shell.StageSlot

/**
 * The overview's indicator area (architecture §3.4): the header, the action line
 * ([AppGraph.attention]), the deck of block sets ([Deck]) with its dots, the track.
 *
 * - Beside the scene (a rail, StageSlot.Side): the whole area, mockup 1: header, action line,
 *   the deck in a column (two columns when the window is low, DeckLayout), dots, the track row.
 * - Over the scene (a bar, [StageSlot.Under]): [CompactOverview], zones round the car.
 *
 * The track row and chip show only on a set without its own Media block (DeckLayout.trackRow).
 * Nothing scrolls. The sets and their order are `settings.overview.sets` (never empty).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OverviewScreen(graph: AppGraph) {
    if (LocalShell.current.stage == StageSlot.Under) {
        val stage = LocalCarStage.current
        CompactOverview(graph, onClear = { t, b, r -> stage?.clear(t, b, r) })
        return
    }
    val nav = LocalNav.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val live = rememberLive(graph)
    val attention by graph.attention.collectAsStateWithLifecycle()
    val update by graph.update.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val sets = rememberSets(s.overview.sets)
    // a new choice of sets starts the deck afresh (its page count changes)
    key(s.overview.sets) {
        val pager = rememberPagerState { sets.size }
        Wide(sets, pager, live, s.voiceOn, { v -> scope.launch { graph.settings.setVoiceOn(v) } }, UpdateMark.of(update),
            { nav.go(Dest.Settings(SettingsPage.Updates)) }, attention, { a -> follow(graph, nav, a) })
    }
}

/**
 * The overview over the scene when there is little room: MainActivity's overview in portrait
 * ([StageSlot.Under]) and the car in the launcher's slot (CarActivity), the same in both (owner,
 * 2026-12-15: a small screen is always this one dashboard). Laid out in zones round the car,
 * nothing shown twice (owner, 2026-12-16: "забрати заголовок … вийде компактно і без
 * дублювання"):
 *  - top left: the link badge and the speed (CarHud's), the engine speed as a small line under
 *    it, the boost's 30 s under them (BoostGraph);
 *  - the right edge, one column of what is always there, each in its place, nothing coming or
 *    going (owner, 2026-12-16: "поділити, де статичні, а де звичайні … воно ж усе скаче"): the
 *    voice switch and the update mark ([HeaderActions]), the tyres ([TyresMini]), the coolant,
 *    the battery, the cabin and outside ([Statics]; «—» where the frame has none);
 *  - the bottom: what switches on and off, one row (the lamps, the heater while it heats, a door:
 *    CarHud's chips; its height kept even when empty), and under it the action line, one line
 *    that runs only when it does not fit;
 *  - the car in what is left: [onClear] says how far the top left zone and the bottom line reach in
 *    (shares of the height) and the right column (a share of the width); the scene fits the car
 *    inside (CarStage.clear).
 * No header, no sets: those are the wide overview's. The zones' glass has the opacity
 * `car.pageOpacity` (Settings › Огляд, «Прозорість карток»). Only the action line takes touches;
 * the car under the rest turns. Addresses go through [LocalNav]. Leaving the composition it says
 * (0, 0): the car is drawn whole again (PiP, full screen, another page).
 */
@Composable
fun CompactOverview(graph: AppGraph, modifier: Modifier = Modifier, onClear: (top: Float, bottom: Float, right: Float) -> Unit = { _, _, _ -> }) {
    val nav = LocalNav.current
    val frame by graph.car.frames.collectAsStateWithLifecycle()
    val link by graph.car.links.collectAsStateWithLifecycle()
    val attention by graph.attention.collectAsStateWithLifecycle()
    val live = rememberLive(graph)
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val glass = Palette.Page.copy(alpha = s.car.pageOpacity / 100f)
    val update by graph.update.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val stage = LocalCarStage.current
    val note = stage?.let { stageNote(it, frame) }
    val report by rememberUpdatedState(onClear)
    // NaN until measured: no fit is said before all three zones have their place (no jump at start)
    var leftBottom by remember { mutableFloatStateOf(Float.NaN) }
    var rightLeft by remember { mutableFloatStateOf(Float.NaN) }
    var lowTop by remember { mutableFloatStateOf(Float.NaN) }
    DisposableEffect(Unit) { onDispose { report(0f, 0f, 0f) } }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val tallPx = constraints.maxHeight.toFloat()
        val widePx = constraints.maxWidth.toFloat()
        // a new window size measures afresh; within one the zones only grow (CompactZones.keep)
        remember(tallPx, widePx) { leftBottom = Float.NaN; rightLeft = Float.NaN; lowTop = Float.NaN; 0 }
        fun share(px: Float) = if (tallPx > 0) (px / tallPx).coerceIn(0f, 1f) else 0f
        LaunchedEffect(leftBottom, rightLeft, lowTop) { CompactZones.clear(leftBottom, rightLeft, lowTop)?.let { (t, b, r) -> report(t, b, r) } }
        // The grid (owner, 2026-12-16: "вирівняти … ніби я надристав зверху"): [EDGE] margins on both
        // sides, one top line for both columns, [GAP] between everything; the left column's items all on
        // its left edge, the right column's all [RIGHT_W] wide.
        // the right column as wide as its widest panel needs at this font scale (never under RIGHT_W),
        // the left column the rest: no value is cut at font 1.3-1.5 or on a narrower window
        val rightW = CompactZones.rightWidth(RIGHT_W.value, listOf(
            STATIC_PAD + 2 * (STATIC_ICON + reserved("00,0 В", 13.sp).value) + STATIC_GAP,
            TYRES_PAD + 2 * reserved("+00,0%", 12.sp).value + TYRES_CAR,
        )).dp
        val leftW = (maxWidth - rightW - EDGE * 3).coerceAtLeast(0.dp)
        Column(Modifier.align(Alignment.TopStart).width(leftW + EDGE).padding(start = EDGE, top = EDGE)
            .onGloballyPositioned { c -> leftBottom = CompactZones.keep(leftBottom, share(c.boundsInParent().bottom), larger = true) },
            verticalArrangement = Arrangement.spacedBy(GAP)) {
            // the clock read here, in the scope that draws the badge: its age moves once a second even
            // with no frames (a parked car, a silent board); read above, this scope was skipped
            rememberClock()
            LinkBadgeView(link, System.currentTimeMillis(), small = true)
            if (!note.isNullOrEmpty()) Text(note, color = Palette.Muted, fontSize = Dimens.Label)
            // the speed and the engine speed on the column's edge, the unit right after the number: nothing
            // stands to their right, so a changing number moves nothing else (tabular figures)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(frame?.state?.speedKmh?.roundToInt()?.toString() ?: "–", color = Color.White, fontWeight = FontWeight.Light,
                    fontSize = Dimens.Value, style = TNUM, maxLines = 1)
                Text(" " + stringResource(R.string.car_kmh), color = Palette.InkDim, fontSize = Dimens.Label, maxLines = 1, modifier = Modifier.padding(bottom = 6.dp))
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(rpmText(frame?.values), color = Palette.Ink, fontSize = Dimens.Label, style = TNUM, maxLines = 1)
                Text(" " + stringResource(R.string.unit_rpm), color = Palette.InkDim, fontSize = Dimens.Label, maxLines = 1)
            }
            BoostGraph(graph.history, frame?.values, small = true, Modifier.fillMaxWidth(), glass = glass)
        }
        Column(Modifier.align(Alignment.TopEnd).padding(end = EDGE, top = EDGE).width(rightW)
            .onGloballyPositioned { c -> if (widePx > 0) rightLeft = CompactZones.keep(rightLeft, (c.boundsInParent().left / widePx).coerceIn(0f, 1f), larger = false) },
            verticalArrangement = Arrangement.spacedBy(GAP)) {
            Row(Modifier.fillMaxWidth().height(28.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                HeaderActions(s.voiceOn, { v -> scope.launch { graph.settings.setVoiceOn(v) } }, UpdateMark.of(update),
                    { nav.go(Dest.Settings(SettingsPage.Updates)) }, target = 32.dp)
            }
            TyresMini(live, Modifier.fillMaxWidth().background(PANEL, RoundedCornerShape(12.dp)).padding(vertical = 8.dp))
            Statics(frame?.values.orEmpty(), Modifier.fillMaxWidth().background(PANEL, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 8.dp))
        }
        // the bottom: the row of what switches on and off (its height kept: nothing jumps when a lamp
        // goes off), the action line under it
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .onGloballyPositioned { c -> lowTop = CompactZones.keep(lowTop, share(c.boundsInParent().top), larger = false) }) {
            Telltales(frame?.state, frame?.values.orEmpty(), Modifier.padding(bottom = GAP))
            // the action line's slot is there even with nothing to say: the lamp row above never moves
            Box(Modifier.fillMaxWidth().height(ACTION_SLOT)) {
                AttentionLine(attention, { a -> follow(graph, nav, a) },
                    Modifier.padding(start = EDGE, end = EDGE, bottom = GAP).background(glass, RoundedCornerShape(12.dp)), height = 40.dp, narrow = true)
            }
        }
    }
}

/**
 * [CompactOverview]'s zones as the scene needs them. Pure: CompactTest.
 */
internal object CompactZones {
    /**
     * How far the zones reach in, as CarStage.clear takes it: (top, bottom, right). From the top the
     * top left zone's bottom, from the bottom the action line's top (shares of the height), from the
     * right the right column's left edge (a share of the width); null while any is not measured
     * yet (NaN), so the car does not jump at start.
     */
    fun clear(leftBottom: Float, rightLeft: Float, lowTop: Float): Triple<Float, Float, Float>? =
        if (leftBottom.isNaN() || rightLeft.isNaN() || lowTop.isNaN()) null
        else Triple(q(leftBottom), q(1f - lowTop), q(1f - rightLeft))

    /**
     * A zone's edge as kept: within one window size it only moves to give the zone more room
     * ([larger]: a bottom edge moves down, else a left / top edge moves up or left), so a chip whose
     * digits change (980 -> 2500 об/хв), the boost strip's note or the action line coming and going
     * never make the car jump while driving (seen on the emulator 2026-12-16: the right column
     * 0.30 -> 0.28 -> 0.30 in 40 s). NaN (not measured): [now].
     */
    /** The right column's width (dp): [min], or the widest of [needs] (each panel's need at this font scale). */
    fun rightWidth(min: Float, needs: List<Float>): Float = maxOf(min, needs.maxOrNull() ?: 0f)

    fun keep(old: Float, now: Float, larger: Boolean): Float =
        if (old.isNaN()) now else if (larger) maxOf(old, now) else minOf(old, now)

    /** Kept inside the block, to whole per cents: no fit for a sub-pixel change. */
    private fun q(f: Float): Float = kotlin.math.ceil(f.coerceIn(0f, 1f) * 100f - 1e-3f) / 100f   // up: the zone never loses a pixel
}

/** [CompactOverview]'s action line slot: the line (40) and its margin, reserved with or without a line. */
private val ACTION_SLOT = 48.dp

/** [CompactOverview]'s grid: the margin at both sides and the top, the gap between items. */
private val EDGE = 12.dp
private val GAP = 8.dp
/** The right column's least width, every item in it as wide: the tyres, the steady readings 2×2 (at font 1.25). */
private val RIGHT_W = 140.dp
/** What the panels need beside their values (CompactZones.rightWidth): the 2×2 panel's padding, symbols and gap; the tyres' padding and outline. */
private const val STATIC_PAD = 20f
private const val STATIC_ICON = 16f
private const val STATIC_GAP = 12f
private const val TYRES_PAD = 20f
private const val TYRES_CAR = 18f + 12f
/** The right column's panels: lighter than the scene behind them, so the tyres and the readings stand out. */
private val PANEL = Color(0xB3363C47)


/** The sets to show: `settings.overview.sets`, never empty. */
@Composable
private fun rememberSets(ids: List<String>): List<BlockSet> =
    remember(ids) { BlockSets.sets(ids).ifEmpty { BlockSets.sets(BlockSets.DEFAULT) } }

/** The car's live data for the blocks, once per frame. */
@Composable
private fun rememberLive(graph: AppGraph): Live {
    val frame by graph.car.frames.collectAsStateWithLifecycle()
    val tyres by graph.tyres.collectAsStateWithLifecycle()
    val np by graph.media.now.collectAsStateWithLifecycle()
    val values = remember(frame) { frame?.values?.let(::withDerived) }
    return Live(values, frame?.state, tyres, np, graph.history)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Wide(
    sets: List<BlockSet>, pager: PagerState, live: Live, voiceOn: Boolean, setVoice: (Boolean) -> Unit,
    mark: UpdateMark?, openUpdates: () -> Unit, attention: Attention?, go: (Attention) -> Unit,
) {
    val set = sets[pager.currentPage.coerceIn(0, sets.size - 1)]
    Column(Modifier.fillMaxSize().background(Palette.Page).padding(horizontal = Dimens.Pad, vertical = Dimens.Gap),
        verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
        Header(stringResource(set.title), voiceOn, setVoice, mark, openUpdates, target = Dimens.Target)
        AttentionLine(attention, go)
        Deck(sets, pager, live, Modifier.fillMaxWidth().weight(1f))
        Dots(sets.size, pager.currentPage, Modifier.align(Alignment.CenterHorizontally))
        if (DeckLayout.trackRow(set)) TrackRow(live.playing, Modifier.fillMaxWidth())
    }
}

/** The attention line's tap: to its page; for a block's faults, «Діагностика» opens on that block. */
private fun follow(graph: AppGraph, nav: ua.megaopen.companion.ui.shell.Nav, a: Attention) {
    if (a.block.isNotEmpty()) graph.renscan.target = a.block
    nav.go(a.dest)
}
