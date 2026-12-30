package ua.megaopen.companion.ui.overview

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.Density
import androidx.compose.ui.layout.SubcomposeLayout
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
import ua.megaopen.companion.car.CarFeed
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
import ua.megaopen.companion.car.stage.TiltRow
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
 * nothing shown twice (owner, 2026-12-16: no header, compact):
 *  - top left: the link badge and the speed (CarHud's), the engine speed as a small line under
 *    it, the boost's 30 s under them (BoostGraph);
 *  - the right edge, one column of what is always there, each in its place, nothing coming or
 *    going, so nothing jumps (owner, 2026-12-16): the
 *    voice switch and the update mark ([HeaderActions]), the tyres ([TyresMini]), the coolant,
 *    the battery, the cabin, outside and the sun ([Statics]; «—» where the frame has none), the tilt ([TiltRow]); swiped, three more
 *    pages of six fixed slots each ([ExtraPages]: «Мотор», «Поїздка й динаміка», «Клімат»), dots by the buttons;
 *  - the bottom: what switches on and off, one row (the lamps, the heater while it heats, a door:
 *    CarHud's chips; its height kept even when empty), and under it the action line, one line
 *    that runs only when it does not fit;
 *  - the car in what is left: [onClear] says how far the top left zone and the bottom line reach in
 *    (shares of the height) and the right column (a share of the width); the scene fits the car
 *    inside (CarStage.clear).
 * No header, no sets: those are the wide overview's. The zones' glass has the opacity
 * `car.pageOpacity` (Settings › Огляд, «Прозорість карток»). Only the action line and the tilt take touches;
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
    val tilt by graph.tilt.view.collectAsStateWithLifecycle()
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val glass = Palette.Page.copy(alpha = s.car.pageOpacity / 100f)
    val update by graph.update.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val stage = LocalCarStage.current
    val note = stage?.let { stageNote(it, frame) }
    val report by rememberUpdatedState(onClear)
    // the page of the right column (0: the steady readings; 1 to 3: ExtraPages), kept while the window lives
    var page by rememberSaveable { mutableIntStateOf(0) }
    val onPage: (Int) -> Unit = { d -> page = ExtraPages.turn(page, d) }
    // NaN until measured: no fit is said before all three zones have their place (no jump at start)
    var leftBottom by remember { mutableFloatStateOf(Float.NaN) }
    var rightLeft by remember { mutableFloatStateOf(Float.NaN) }
    var lowTop by remember { mutableFloatStateOf(Float.NaN) }
    DisposableEffect(Unit) { onDispose { report(0f, 0f, 0f) } }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val tallPx = constraints.maxHeight.toFloat()
        val widePx = constraints.maxWidth.toFloat()
        val roomy = maxHeight >= TILT_MIN_H
        // a new window size measures afresh; within one the zones only grow (CompactZones.keep)
        remember(tallPx, widePx) { leftBottom = Float.NaN; rightLeft = Float.NaN; lowTop = Float.NaN; 0 }
        fun share(px: Float) = if (tallPx > 0) (px / tallPx).coerceIn(0f, 1f) else 0f
        LaunchedEffect(leftBottom, rightLeft, lowTop) { CompactZones.clear(leftBottom, rightLeft, lowTop)?.let { (t, b, r) -> report(t, b, r) } }
        // The grid (owner, 2026-12-16: keep it aligned): [EDGE] margins on both
        // sides, one top line for both columns, [GAP] between everything; the left column's items all on
        // its left edge, the right column's all as wide. The widths are measured, not assumed: the right
        // column as wide as its content, never under RIGHT_W while the left has room for its words; on a
        // narrower window the words go first (units, the boost's title, the badge's text), then everything
        // is drawn smaller; a number is never cut (CompactFit).
        // sample: the widest the column ever is («888», «8888», «немає плати»), for the width probe
        val left: @Composable (Boolean, Boolean, Modifier) -> Unit = { short, sample, m ->
            Column(m, verticalArrangement = Arrangement.spacedBy(GAP)) {
                // the clock read here, in the scope that draws the badge: its age moves once a second even
                // with no frames (a parked car, a silent board); read above, this scope was skipped
                rememberClock()
                LinkBadgeView(if (sample) CompactProbe.LINK else link, System.currentTimeMillis(), small = true, iconOnly = short)
                // the note (developer mode, a 3D error) wraps inside the column's width and is no part of its need
                if (!note.isNullOrEmpty() && !short && !sample) Text(note, color = Palette.Muted, fontSize = Dimens.Label, maxLines = 3)
                // the speed and the engine speed on the column's edge, the unit right after the number: nothing
                // stands to their right, so a changing number moves nothing else (tabular figures)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(if (sample) CompactProbe.SPEED else frame?.state?.speedKmh?.roundToInt()?.toString() ?: "–", color = Color.White, fontWeight = FontWeight.Light,
                        fontSize = Dimens.Value, style = TNUM, maxLines = 1, softWrap = false)
                    if (!short) Text(" " + stringResource(R.string.car_kmh), color = Palette.InkDim, fontSize = Dimens.Label, maxLines = 1,
                        softWrap = false, modifier = Modifier.padding(bottom = 6.dp))
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(if (sample) CompactProbe.RPM else rpmText(frame?.values), color = Palette.Ink, fontSize = Dimens.Label, style = TNUM, maxLines = 1, softWrap = false)
                    if (!short) Text(" " + stringResource(R.string.unit_rpm), color = Palette.InkDim, fontSize = Dimens.Label, maxLines = 1, softWrap = false)
                }
                BoostGraph(graph.history, frame?.values, small = true, Modifier.fillMaxWidth(), glass = glass, bare = short)
            }
        }
        // [p]: the page to draw; [sample]: the extra pages with their widest values (the width probe)
        val right: @Composable (Int, Boolean, Modifier) -> Unit = { p, sample, m ->
            Column(m, verticalArrangement = Arrangement.spacedBy(GAP)) {
                Row(Modifier.fillMaxWidth().height(28.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    Dots(ExtraPages.COUNT, p, Modifier.padding(end = 6.dp), dot = 6.dp)
                    // the probe with the update mark shown: it comes later, and must not widen a column measured without it
                    HeaderActions(s.voiceOn, { v -> scope.launch { graph.settings.setVoiceOn(v) } }, if (sample) CompactProbe.UPDATE else UpdateMark.of(update),
                        { nav.go(Dest.Settings(SettingsPage.Updates)) }, target = 32.dp)
                }
                if (p == 0) {
                    TyresMini(live, Modifier.fillMaxWidth().background(PANEL, RoundedCornerShape(12.dp)).padding(vertical = 8.dp))
                    Statics(frame?.values.orEmpty(), Modifier.fillMaxWidth().background(PANEL, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 8.dp))
                    // a window too low for it keeps the panels above whole; a tap opens «Тут рівно»
                    if (roomy) TiltRow(frame?.values.orEmpty(), small = false, Modifier.fillMaxWidth().background(PANEL, RoundedCornerShape(12.dp))
                        .clickable { nav.go(Dest.Settings(SettingsPage.OverviewSets)) }.padding(4.dp),
                        hint = if (tilt.comes && !tilt.level) stringResource(R.string.tilt_hint) else null)
                } else ExtraColumn(p, frame?.values.orEmpty(), Modifier.fillMaxWidth().background(PANEL, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp), sample = sample)
            }
        }
        val telltales: @Composable (Modifier) -> Unit = { m -> Telltales(frame?.state, frame?.values.orEmpty(), m) }
        val d = LocalDensity.current
        // the fit is measured once per window size and font scale (the probes draw the widest samples, so a
        // value never flips it), not on each frame: the probes leave the composition after that
        val fitCache = remember { arrayOfNulls<Any>(2) }
        SubcomposeLayout(Modifier.fillMaxSize()) { cs ->
            val key = Triple(cs.maxWidth, d.fontScale, d.density)
            val fit = (fitCache[1] as? CompactFit.Fit)?.takeIf { fitCache[0] == key } ?: run {
                // what each part needs, measured as it is drawn (its widest content), in dp
                fun need(slot: String, part: @Composable () -> Unit) =
                    subcompose(slot to key, part).maxOfOrNull { it.maxIntrinsicWidth(cs.maxHeight) }?.toDp()?.value ?: 0f
                CompactFit.decide(
                    avail = cs.maxWidth.toDp().value,
                    // the widest of the pages: turning a page never refits the car
                    rightNeed = (0 until ExtraPages.COUNT).maxOf { p -> need("right$p") { right(p, true, Modifier) } },
                    leftFull = need("leftFull") { left(false, true, Modifier) },
                    leftShort = need("leftShort") { left(true, true, Modifier) },
                    bottomNeed = need("bottom") { telltales(Modifier) },
                    floor = RIGHT_W.value, edge = EDGE.value,
                ).also { fitCache[0] = key; fitCache[1] = it }
            }
            val zones = subcompose("zones") {
                // smaller everything when even the short words do not fit (fit.scale < 1): one density for all zones
                CompositionLocalProvider(LocalDensity provides Density(d.density * fit.scale, d.fontScale)) {
                    Box(Modifier.fillMaxSize()) {
                        left(fit.short, false, Modifier.align(Alignment.TopStart).swipePages(onPage).padding(start = EDGE, top = EDGE).width(fit.leftW.dp)
                            .onGloballyPositioned { c -> leftBottom = CompactZones.keep(leftBottom, share(c.boundsInParent().bottom), larger = true) })
                        right(page, false, Modifier.align(Alignment.TopEnd).swipePages(onPage).padding(end = EDGE, top = EDGE).width(fit.rightW.dp)
                            .onGloballyPositioned { c -> if (widePx > 0) rightLeft = CompactZones.keep(rightLeft, (c.boundsInParent().left / widePx).coerceIn(0f, 1f), larger = false) })
                        // the bottom: the row of what switches on and off (its height kept: nothing jumps when a lamp
                        // goes off), the action line under it
                        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                            .onGloballyPositioned { c -> lowTop = CompactZones.keep(lowTop, share(c.boundsInParent().top), larger = false) }) {
                            telltales(Modifier.padding(bottom = GAP))
                            // the action line's slot is there even with nothing to say: the lamp row above never moves
                            Box(Modifier.fillMaxWidth().height(ACTION_SLOT)) {
                                AttentionLine(attention, { a -> follow(graph, nav, a) },
                                    Modifier.padding(start = EDGE, end = EDGE, bottom = GAP).background(glass, RoundedCornerShape(12.dp)), height = 40.dp, narrow = true)
                            }
                        }
                    }
                }
            }.map { it.measure(cs) }
            layout(cs.maxWidth, cs.maxHeight) { zones.forEach { it.place(0, 0) } }
        }
    }
}

/**
 * How [CompactOverview]'s top zones share a window's width (all in dp). [rightNeed], [leftFull],
 * [leftShort], [bottomNeed]: the parts' widths as measured (the left column with its words, and
 * without: no units, no boost title, the badge's symbol alone; the lamp row). In order, as long as
 * it fits: the right column at its need, at least [floor] while the left keeps its words; the left
 * without its words, the right at its need; then everything smaller ([Fit.scale]), the short left
 * column and the lamp row at their needs. A number is never cut. Pure: CompactTest.
 */
internal object CompactFit {
    /** [short]: the left column without its words; [scale]: the zones' size (1: as designed); the columns' widths in the zones' dp. */
    data class Fit(val short: Boolean, val scale: Float, val rightW: Float, val leftW: Float)

    fun decide(avail: Float, rightNeed: Float, leftFull: Float, leftShort: Float, bottomNeed: Float, floor: Float, edge: Float): Fit {
        val room = avail - 3 * edge
        val lowFits = bottomNeed + 2 * edge <= avail
        if (lowFits && rightNeed + leftFull <= room) {
            val r = maxOf(rightNeed, minOf(floor, room - leftFull))
            return Fit(false, 1f, r, room - r)
        }
        if (lowFits && rightNeed + leftShort <= room) return Fit(true, 1f, rightNeed, room - rightNeed)
        val s = minOf(1f, avail / (rightNeed + leftShort + 3 * edge), avail / (bottomNeed + 2 * edge))
        val scaledRoom = avail / s - 3 * edge
        return Fit(true, s, rightNeed, scaledRoom - rightNeed)
    }
}

/**
 * What [CompactOverview]'s width probe draws instead of the live values: each the widest its slot
 * ever shows, so the fit measured once per window size never goes stale when a value, a late
 * update mark or a word comes (the speed's 3 digits, the engine's 4, the badge's longest text: no
 * board, the update mark shown). The note (developer mode, a 3D error) is left out: it wraps.
 * The right column's panels hold their numbers in slots reserved for the widest already (Statics,
 * TyresMini). Pure: CompactTest.
 */
internal object CompactProbe {
    const val SPEED = "888"
    const val RPM = "8888"
    val LINK = CarFeed.Link()
    val UPDATE: UpdateMark = UpdateMark.Ready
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
     * never make the car jump while driving. NaN (not measured): [now].
     */
    fun keep(old: Float, now: Float, larger: Boolean): Float =
        if (old.isNaN()) now else if (larger) maxOf(old, now) else minOf(old, now)

    /** Kept inside the block, to whole per cents: no fit for a sub-pixel change. */
    private fun q(f: Float): Float = kotlin.math.ceil(f.coerceIn(0f, 1f) * 100f - 1e-3f) / 100f   // up: the zone never loses a pixel
}

/** The least height of the window that has the tilt under the readings. */
private val TILT_MIN_H = 480.dp

/** [CompactOverview]'s action line slot: the line (40) and its margin, reserved with or without a line. */
private val ACTION_SLOT = 48.dp

/** A horizontal swipe of at least [SWIPE] turns the page: [turn] −1 (to the right) or +1 (to the left). */
private fun Modifier.swipePages(turn: (Int) -> Unit): Modifier = pointerInput(Unit) {
    var dx = 0f
    detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = {
        if (kotlin.math.abs(dx) > SWIPE.toPx()) turn(if (dx < 0) 1 else -1)
    }) { change, d -> change.consume(); dx += d }
}
private val SWIPE = 40.dp

/** [CompactOverview]'s grid: the margin at both sides and the top, the gap between items. */
private val EDGE = 12.dp
private val GAP = 8.dp
/** The right column's least width, every item in it as wide: the tyres, the steady readings 2×2 (at font 1.25). */
private val RIGHT_W = 140.dp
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
