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
 *   block at the top at its own height (the shell caps it at a third of the area): header, up to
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
    val nav = LocalNav.current
    val shell = LocalShell.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val frame by graph.car.frames.collectAsStateWithLifecycle()
    val tyres by graph.tyres.collectAsStateWithLifecycle()
    val np by graph.media.now.collectAsStateWithLifecycle()
    val attention by graph.attention.collectAsStateWithLifecycle()
    val update by graph.update.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val ids = s.overview.sets
    val sets = remember(ids) { BlockSets.sets(ids).ifEmpty { BlockSets.sets(BlockSets.DEFAULT) } }
    val values = remember(frame) { frame?.values?.let(::withDerived) }
    val live = Live(values, frame?.state, tyres, np, graph.history)
    val setVoice: (Boolean) -> Unit = { v -> scope.launch { graph.settings.setVoiceOn(v) } }
    val openUpdates = { nav.go(Dest.Settings(SettingsPage.Updates)) }
    val mark = UpdateMark.of(update)

    // a new choice of sets starts the deck afresh (its page count changes)
    key(ids) {
        val pager = rememberPagerState { sets.size }
        val set = sets[pager.currentPage.coerceIn(0, sets.size - 1)]
        if (shell.stage == StageSlot.Under) {
            val note = if (set.blocks.any { it is Block.Tyres }) learning(tyres)?.let { stringResource(R.string.ov_learning_short, it) } else null
            Column(
                Modifier.fillMaxWidth().padding(8.dp)
                    .background(Palette.Page.copy(alpha = s.car.pageOpacity / 100f), RoundedCornerShape(Dimens.Corner))
                    // the block keeps every touch on it: the scene under it never turns from here
                    .pointerInput(Unit) { awaitEachGesture { do { val e = awaitPointerEvent() } while (e.changes.any { it.pressed }) } }
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Header(stringResource(set.title), s.voiceOn, setVoice, mark, openUpdates, target = 48.dp, note = note)
                CompactDeck(sets, pager, live, Modifier.fillMaxWidth().weight(1f, fill = false))
                Dots(sets.size, pager.currentPage, Modifier.align(Alignment.CenterHorizontally), dot = 6.dp)
                if (attention != null) AttentionLine(attention, nav::go, height = 48.dp)
                else if (DeckLayout.trackRow(set)) TrackChip(np, Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp))
            }
        } else {
            Wide(sets, pager, live, s.voiceOn, setVoice, mark, openUpdates, attention, nav::go)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Wide(
    sets: List<BlockSet>, pager: PagerState, live: Live, voiceOn: Boolean, setVoice: (Boolean) -> Unit,
    mark: UpdateMark?, openUpdates: () -> Unit, attention: Attention?, go: (Dest) -> Unit,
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
