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
        assertEquals(Arrange.Column, DeckLayout.arrange(BlockSets.SLOTS * DeckLayout.ROW_MIN_DP))
        assertEquals(Arrange.Column, DeckLayout.arrange(600))
        assertEquals(Arrange.Grid, DeckLayout.arrange(BlockSets.SLOTS * DeckLayout.ROW_MIN_DP - 1))
        assertEquals(Arrange.Grid, DeckLayout.arrange(200))
        assertEquals(Arrange.Grid, DeckLayout.arrange(0))
    }

    @Test fun graphsWhileAPlaceHasTheHeight() {
        assertTrue(DeckLayout.graphs(Arrange.Column, 600))
        assertTrue(DeckLayout.graphs(Arrange.Grid, 2 * DeckLayout.ROW_MIN_DP))
        assertTrue(!DeckLayout.graphs(Arrange.Grid, 2 * DeckLayout.ROW_MIN_DP - 1))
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
