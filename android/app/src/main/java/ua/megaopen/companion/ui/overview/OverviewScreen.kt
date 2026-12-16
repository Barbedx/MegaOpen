package ua.megaopen.companion.ui.overview

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ua.megaopen.companion.AppGraph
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
 *   block at the top at its own height (the shell caps it, StageSlot.UNDER_MAX): header, up to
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
    if (LocalShell.current.stage == StageSlot.Under) { CompactOverview(graph); return }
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
 * The compact block over the scene: the overview in portrait ([StageSlot.Under]) and the car in a
 * small window (CarActivity in the launcher's slot), the same block in both (owner, 2026-12-15:
 * a small screen is always this one dashboard, the sets swiped at the top). Header, up to four
 * small cards 2×2 without graphs, the dots, then the action line if there is one, else the track
 * chip. Its own height; the caller caps it ([StageSlot.UNDER_MAX]). Every touch on it stays on it
 * (the cards swipe sets, the car under it does not turn). Addresses go through [LocalNav].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CompactOverview(graph: AppGraph, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val live = rememberLive(graph)
    val attention by graph.attention.collectAsStateWithLifecycle()
    val update by graph.update.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val sets = rememberSets(s.overview.sets)
    key(s.overview.sets) {
        val pager = rememberPagerState { sets.size }
        val set = sets[pager.currentPage.coerceIn(0, sets.size - 1)]
        val note = if (set.blocks.any { it is Block.Tyres }) learning(live.tyres)?.let { stringResource(R.string.ov_learning_short, it) } else null
        Column(
            modifier.fillMaxWidth().padding(8.dp)
                .background(Palette.Page.copy(alpha = s.car.pageOpacity / 100f), RoundedCornerShape(Dimens.Corner))
                // the block keeps every touch on it: the scene under it never turns from here
                .pointerInput(Unit) { awaitEachGesture { do { val e = awaitPointerEvent() } while (e.changes.any { it.pressed }) } }
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Header(stringResource(set.title), s.voiceOn, { v -> scope.launch { graph.settings.setVoiceOn(v) } }, UpdateMark.of(update),
                { nav.go(Dest.Settings(SettingsPage.Updates)) }, target = 48.dp, note = note)
            CompactDeck(sets, pager, live, Modifier.fillMaxWidth())
            Dots(sets.size, pager.currentPage, Modifier.align(Alignment.CenterHorizontally), dot = 6.dp)
            if (attention != null) AttentionLine(attention, { a -> follow(graph, nav, a) }, height = 48.dp, lines = 2)
            else if (DeckLayout.trackRow(set)) TrackChip(live.playing, Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp))
        }
    }
}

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
