package ua.megaopen.companion.ui.overview

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ua.megaopen.carview.CarState
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarHistory
import ua.megaopen.companion.itpms.ItpmsAuto
import ua.megaopen.companion.media.NowPlaying
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.overview.blocks.LampsBlock
import ua.megaopen.companion.ui.overview.blocks.MediaBlock
import ua.megaopen.companion.ui.overview.blocks.TyresBlock
import ua.megaopen.companion.ui.overview.blocks.ValueBlock

/** How a set's places are laid out in the deck (landscape): one column, or two columns when the window is low. */
enum class Arrange { Column, Grid }

/**
 * One row of the deck. [cells]: one block across the whole row (a [Block.Tyres] in a grid, every
 * block in a column), or two side by side in a grid (null: an empty place). [weight]: the row's
 * share of the deck's height, in places.
 */
data class DeckRow(val cells: List<Block?>, val weight: Int)

/**
 * The deck's layout, pure (DeckLayoutTest). A set has at most [BlockSets.SLOTS] places and never
 * scrolls:
 *  - landscape, tall enough for every block of the set to show whole ([arrange], [needDp]): one
 *    column, each block a row as tall as its places, the unused places left empty at the bottom
 *    (a block never stretches past its share);
 *  - landscape, low: two columns, two rows; [Block.Tyres] takes a whole row; the graphs only
 *    while each row is still [ROW_MIN_DP] tall ([graphs]);
 *  - portrait ([compact]): up to four small cards 2×2; the tyres are four wheel cards, so the
 *    «Шини» set is the four wheels (what does not fit four cards is not shown there).
 */
object DeckLayout {
    /** A place with its graph: the label and the number (32 sp) in a line, the graph under them. */
    const val ROW_MIN_DP = 80
    /** The lamps: the label, the symbols and their words under them. */
    const val LAMPS_DP = 96
    /** The tyres: the label and two wheels each side (word over a 28 sp number). */
    const val TYRES_DP = 168
    /** Between two rows of the deck (Dimens.Gap). */
    const val GAP_DP = 8

    /** The height [b] needs to show whole, its padding included. */
    fun needDp(b: Block): Int = when (b) {
        is Block.Value, Block.Media -> ROW_MIN_DP
        Block.Lamps -> LAMPS_DP
        Block.Tyres -> TYRES_DP
    }

    /** Column when every block of [set] gets the height it needs there ([needDp]), else the grid. */
    fun arrange(set: BlockSet, deckHeightDp: Int): Arrange {
        val rows = rows(set, Arrange.Column)
        val free = deckHeightDp - GAP_DP * (rows.size - 1)
        return if (set.blocks.all { free * it.slots / BlockSets.SLOTS >= needDp(it) }) Arrange.Column else Arrange.Grid
    }

    /** A block shows its graph: always in a column; in the grid while each of its two rows is [ROW_MIN_DP] tall. */
    fun graphs(arrange: Arrange, deckHeightDp: Int): Boolean =
        arrange == Arrange.Column || (deckHeightDp - GAP_DP) / (BlockSets.SLOTS / 2) >= ROW_MIN_DP

    /** The track row (landscape) or chip (portrait) shows only on a set without its own [Block.Media]. */
    fun trackRow(set: BlockSet): Boolean = set.blocks.none { it is Block.Media }

    fun rows(set: BlockSet, arrange: Arrange): List<DeckRow> = when (arrange) {
        Arrange.Column -> {
            val rows = set.blocks.map { DeckRow(listOf(it), it.slots) }
            val free = BlockSets.SLOTS - set.slots
            if (free > 0) rows + DeckRow(emptyList(), free) else rows
        }
        Arrange.Grid -> {
            val rows = mutableListOf<DeckRow>()
            var single: Block? = null
            for (b in set.blocks) {
                if (b.slots >= 2) {
                    single?.let { rows += DeckRow(listOf(it, null), 1); single = null }
                    rows += DeckRow(listOf(b), 1)
                } else if (single == null) single = b
                else { rows += DeckRow(listOf(single, b), 1); single = null }
            }
            single?.let { rows += DeckRow(listOf(it, null), 1) }
            val want = BlockSets.SLOTS / 2
            while (rows.size < want) rows += DeckRow(emptyList(), 1)
            rows
        }
    }

}

/** The car's live data for the blocks, read once per frame by [OverviewScreen]. */
class Live(
    /** The frame's signals with the derived ones (car/Measures.withDerived); null: no frame yet. */
    val values: Map<String, Double>?,
    val state: CarState?,
    val tyres: ItpmsAuto.View?,
    val playing: NowPlaying?,
    val history: CarHistory,
)

/** The page dots under the deck: the current one lit. */
@Composable
fun Dots(count: Int, current: Int, modifier: Modifier = Modifier, dot: Dp = 8.dp) {
    if (count < 2) return
    val desc = stringResource(R.string.ov_page, current + 1, count)
    Row(modifier.semantics { contentDescription = desc }, horizontalArrangement = Arrangement.spacedBy(dot)) {
        repeat(count) { i ->
            Box(Modifier.size(dot).background(if (i == current) Palette.Ink else Palette.Muted.copy(alpha = 0.5f), CircleShape))
        }
    }
}

/** The landscape deck: a pager of [sets], each laid out by [DeckLayout] in the height it gets. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Deck(sets: List<BlockSet>, pager: PagerState, live: Live, modifier: Modifier = Modifier) {
    HorizontalPager(pager, modifier, pageSpacing = Dimens.Pad, key = { sets[it].id }) { page ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val h = maxHeight.value.toInt()
            val arrange = DeckLayout.arrange(sets[page], h)
            val graph = DeckLayout.graphs(arrange, h)
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                for (row in DeckLayout.rows(sets[page], arrange)) {
                    Row(Modifier.fillMaxWidth().weight(row.weight.toFloat()), horizontalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                        if (row.cells.size == 1) row.cells[0]?.let { FullBlock(it, graph, live, Modifier.weight(1f)) }
                        else for (c in row.cells) {
                            if (c == null) Spacer(Modifier.weight(1f)) else FullBlock(c, graph, live, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FullBlock(b: Block, graph: Boolean, live: Live, modifier: Modifier) {
    val m = modifier.fillMaxSize().background(CARD_TINT, RoundedCornerShape(Dimens.Corner)).padding(12.dp)
    when (b) {
        is Block.Value -> ValueBlock(b.measure, live, graph = graph, modifier = m)
        Block.Tyres -> TyresBlock(live, m)
        Block.Media -> MediaBlock(live.playing, m)
        Block.Lamps -> LampsBlock(live, m)
    }
}


/** A block over the deck's own glass. */
private val CARD_TINT = Color(0x1FFFFFFF)
