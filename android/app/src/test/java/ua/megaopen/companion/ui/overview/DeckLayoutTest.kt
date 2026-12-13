package ua.megaopen.companion.ui.overview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.car.measure

class DeckLayoutTest {
    private fun set(id: String) = BlockSets.byId(id)!!

    @Test fun placesTaken() {
        assertEquals(4, set("trip").slots)
        assertEquals(3, set("tyres").slots)   // tyres (2) + the wheels' spread
        assertEquals(4, set("engine").slots)
        assertEquals(4, set("dynamics").slots)
    }

    @Test fun columnGivesEachBlockItsPlacesAndLeavesTheRestEmpty() {
        for (s in BlockSets.ALL) {
            val rows = DeckLayout.rows(s, Arrange.Column)
            assertEquals(s.id, BlockSets.SLOTS, rows.sumOf { it.weight })
            assertEquals(s.id, s.blocks, rows.flatMap { it.cells }.filterNotNull())
            assertTrue(s.id, rows.all { it.cells.size <= 1 })
        }
        val tyres = DeckLayout.rows(set("tyres"), Arrange.Column)
        assertEquals(listOf(2, 1, 1), tyres.map { it.weight })
        assertEquals(listOf(Block.Tyres), tyres[0].cells)
        assertTrue(tyres[2].cells.isEmpty())   // the free place: the blocks do not stretch
    }

    @Test fun gridIsTwoByTwoAndTyresTakeARow() {
        for (s in BlockSets.ALL) {
            val rows = DeckLayout.rows(s, Arrange.Grid)
            assertEquals(s.id, 2, rows.size)
            assertTrue(s.id, rows.all { it.weight == 1 })
            assertEquals(s.id, s.blocks, rows.flatMap { it.cells }.filterNotNull())
        }
        val trip = DeckLayout.rows(set("trip"), Arrange.Grid)
        assertEquals(listOf(Block.Value(measure(Sig.SPEED)), Block.Value(measure(Sig.RPM))), trip[0].cells)
        assertEquals(listOf(Block.Media, Block.Lamps), trip[1].cells)
        val tyres = DeckLayout.rows(set("tyres"), Arrange.Grid)
        assertEquals(listOf(Block.Tyres), tyres[0].cells)
        assertEquals(listOf(Block.Value(measure(Sig.WHEEL_SPREAD)), null), tyres[1].cells)
    }

    @Test fun aSingleBeforeTheTyresKeepsItsOwnRow() {
        val s = BlockSet("x", 0, listOf(Block.Media, Block.Tyres, Block.Lamps))
        val rows = DeckLayout.rows(s, Arrange.Grid)
        assertEquals(listOf(listOf(Block.Media, null), listOf(Block.Tyres), listOf(Block.Lamps, null)), rows.map { it.cells })
    }

    @Test fun aLowWindowTurnsTheColumnIntoTheGrid() {
        // four rows of 80 dp and three gaps of 8
        assertEquals(Arrange.Column, DeckLayout.arrange(set("engine"), 344))
        assertEquals(Arrange.Grid, DeckLayout.arrange(set("engine"), 343))
        for (s in BlockSets.ALL) {
            assertEquals(s.id, Arrange.Column, DeckLayout.arrange(s, 600))
            assertEquals(s.id, Arrange.Grid, DeckLayout.arrange(s, 200))
            assertEquals(s.id, Arrange.Grid, DeckLayout.arrange(s, 0))
        }
    }

    @Test fun theColumnFitsEveryBlockWhole() {
        // the lamps need more than a number with its graph (2026-12-13: their words were cut on 1280×720)
        assertEquals(Arrange.Column, DeckLayout.arrange(set("trip"), 4 * DeckLayout.LAMPS_DP + 3 * DeckLayout.GAP_DP))
        assertEquals(Arrange.Grid, DeckLayout.arrange(set("trip"), 4 * DeckLayout.LAMPS_DP + 3 * DeckLayout.GAP_DP - 1))
        // the tyres: half of three rows' height less two gaps
        assertEquals(Arrange.Column, DeckLayout.arrange(set("tyres"), 2 * DeckLayout.TYRES_DP + 2 * DeckLayout.GAP_DP))
        assertEquals(Arrange.Grid, DeckLayout.arrange(set("tyres"), 2 * DeckLayout.TYRES_DP + 2 * DeckLayout.GAP_DP - 1))
        for (s in BlockSets.ALL) for (h in 0..800) {
            if (DeckLayout.arrange(s, h) != Arrange.Column) continue
            val rows = DeckLayout.rows(s, Arrange.Column)
            val free = h - DeckLayout.GAP_DP * (rows.size - 1)
            for (r in rows) for (b in r.cells.filterNotNull())
                assertTrue("${s.id} at $h: $b", free * r.weight / BlockSets.SLOTS >= DeckLayout.needDp(b))
        }
    }

    @Test fun graphsWhileAPlaceHasTheHeight() {
        assertTrue(DeckLayout.graphs(Arrange.Column, 600))
        assertTrue(DeckLayout.graphs(Arrange.Grid, 2 * DeckLayout.ROW_MIN_DP + DeckLayout.GAP_DP))
        assertTrue(!DeckLayout.graphs(Arrange.Grid, 2 * DeckLayout.ROW_MIN_DP + DeckLayout.GAP_DP - 1))
    }

    @Test fun theTrackRowOnlyWhereNoBlockShowsTheTrack() {
        assertTrue(!DeckLayout.trackRow(set("trip")))
        assertTrue(DeckLayout.trackRow(set("tyres")))
        assertTrue(DeckLayout.trackRow(set("engine")))
        assertTrue(DeckLayout.trackRow(set("dynamics")))
    }

    @Test fun portraitCardsAreAtMostFourAndTheTyresAreFourWheels() {
        for (s in BlockSets.ALL) assertTrue(s.id, DeckLayout.compact(s).size in 1..BlockSets.SLOTS)
        assertEquals((0..3).map { Card.Wheel(it) }, DeckLayout.compact(set("tyres")))
        assertEquals(set("trip").blocks.map { Card.Of(it) }, DeckLayout.compact(set("trip")))
        val few = BlockSet("x", 0, listOf(Block.Lamps))
        assertEquals(listOf(Card.Of(Block.Lamps)), DeckLayout.compact(few))
        assertNull(DeckLayout.compact(set("engine")).firstOrNull { it is Card.Wheel })
    }
}
