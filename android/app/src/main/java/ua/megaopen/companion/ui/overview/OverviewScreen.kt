package ua.megaopen.companion.ui.overview

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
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
import ua.megaopen.companion.ui.overview.blocks.TyresMini
import ua.megaopen.companion.ui.rememberClock
import ua.megaopen.companion.car.stage.stageNote
import ua.megaopen.companion.car.stage.BoostGraph
import ua.megaopen.companion.car.stage.Chips
import ua.megaopen.companion.car.stage.Speed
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
 * - Over the scene (a bar, [StageSlot.Under]; owner, 2026-12-12): one compact semi-transparent
 *   block at the top at its own height (CompactOverview): header, up to
 *   four small cards 2×2 without graphs, dots, then the action line if there is one, else the
 *   track chip. Its opacity is `car.pageOpacity`. Every touch on the block stays on it (the cards
 *   swipe sets, the car does not turn); below it, touches reach the scene.
 *
 * The track row and chip show only on a set without its own Media block (DeckLayout.trackRow).
 * Nothing scrolls. The sets and their order are `settings.overview.sets` (never empty).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OverviewScreen(graph: AppGraph) {
    if (LocalShell.current.stage == StageSlot.Under) {
        val stage = LocalCarStage.current
        DisposableEffect(stage) { onDispose { stage?.clear(0f, 0f) } }
        CompactOverview(graph, onClear = { t, b -> stage?.clear(t, b) })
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
 *  - top left: the link badge and the speed (CarHud's), the boost's 30 s under them (BoostGraph);
 *  - top right: the tyres, the car from above with each wheel's deviation ([TyresMini]);
 *  - bottom: the action line in one running line, then one row of chips: the lamps, the heater,
 *    the engine speed, the coolant and the battery (CarHud's chips with their readings);
 *  - between them the car: [onClear] says how far the top and the bottom zones reach in (shares of
 *    the height), and the scene fits the car between (CarStage.clear).
 * No header, no sets: those are the wide overview's. Only the action line takes touches; the car
 * under the rest turns. Addresses go through [LocalNav].
 */
@Composable
fun CompactOverview(graph: AppGraph, modifier: Modifier = Modifier, onClear: (top: Float, bottom: Float) -> Unit = { _, _ -> }) {
    val nav = LocalNav.current
    val frame by graph.car.frames.collectAsStateWithLifecycle()
    val link by graph.car.links.collectAsStateWithLifecycle()
    val attention by graph.attention.collectAsStateWithLifecycle()
    val live = rememberLive(graph)
    val stage = LocalCarStage.current
    val note = stage?.let { stageNote(it, frame) }
    rememberClock()   // the badge's age moves once a second even on a parked car
    val report by rememberUpdatedState(onClear)
    var leftBottom by remember { mutableFloatStateOf(0f) }
    var rightBottom by remember { mutableFloatStateOf(0f) }
    var lowTop by remember { mutableFloatStateOf(1f) }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val tallPx = constraints.maxHeight.toFloat()
        fun share(px: Float) = if (tallPx > 0) (px / tallPx).coerceIn(0f, 1f) else 0f
        LaunchedEffect(leftBottom, rightBottom, lowTop) { report(maxOf(leftBottom, rightBottom), 1f - lowTop) }
        Column(Modifier.align(Alignment.TopStart).fillMaxWidth(LEFT)
            .onGloballyPositioned { c -> leftBottom = share(c.boundsInParent().bottom) }) {
            Speed(frame?.state, link, compact = true, note = note, modifier = Modifier)
            BoostGraph(graph.history, frame?.values, small = true, Modifier.padding(horizontal = 8.dp).fillMaxWidth())
        }
        TyresMini(live, Modifier.align(Alignment.TopEnd).onGloballyPositioned { c -> rightBottom = share(c.boundsInParent().bottom) }
            .padding(8.dp).background(Palette.Glass, RoundedCornerShape(Dimens.Corner)).padding(horizontal = 10.dp, vertical = 8.dp))
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .onGloballyPositioned { c -> lowTop = share(c.boundsInParent().top) }) {
            AttentionLine(attention, { a -> follow(graph, nav, a) },
                Modifier.padding(horizontal = 8.dp).background(Palette.Glass, RoundedCornerShape(12.dp)), height = 40.dp, narrow = true)
            frame?.state?.let { Chips(it, frame?.values.orEmpty(), compact = true, modifier = Modifier, readings = true) }
        }
    }
}

/** [CompactOverview]'s top left (the speed, the boost): this share of the width; the tyres take the right. */
private const val LEFT = 0.55f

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
