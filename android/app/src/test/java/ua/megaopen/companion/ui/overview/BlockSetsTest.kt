package ua.megaopen.companion.ui.overview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockSetsTest {
    @Test fun theFiveSets() {
        assertEquals(listOf("trip", "tyres", "engine", "climate", "dynamics"), BlockSets.ALL.map { it.id })
        assertEquals(listOf("trip", "tyres", "engine", "climate"), BlockSets.DEFAULT)
        assertTrue(BlockSets.DEFAULT.all { BlockSets.byId(it) != null })
    }

    @Test fun everySetFitsTheDeck() {
        for (s in BlockSets.ALL) {
            assertTrue("${s.id}: ${s.slots} places", s.slots in 1..BlockSets.SLOTS)
            assertTrue(s.id, s.blocks.isNotEmpty())
        }
        assertEquals(2, Block.Tyres.slots)
        assertEquals(1, Block.Media.slots)
    }

    @Test fun parse() {
        assertEquals(listOf("engine", "trip"), BlockSets.parse("engine,trip"))
        assertEquals(listOf("engine", "trip"), BlockSets.parse(" engine , nope,trip,engine,"))
        assertEquals(BlockSets.DEFAULT, BlockSets.parse(""))
        assertEquals(BlockSets.DEFAULT, BlockSets.parse(null))
        assertEquals(BlockSets.DEFAULT, BlockSets.parse("nope,,"))
    }

    @Test fun encode() {
        assertEquals("dynamics,trip", BlockSets.encode(listOf("dynamics", "trip")))
        assertEquals("trip", BlockSets.encode(listOf("trip", "nope", "trip")))
        assertEquals("", BlockSets.encode(emptyList()))
        // all off reads back as the default
        assertEquals(BlockSets.DEFAULT, BlockSets.parse(BlockSets.encode(emptyList())))
    }

    @Test fun roundTrip() {
        val ids = listOf("tyres", "dynamics", "trip")
        assertEquals(ids, BlockSets.parse(BlockSets.encode(ids)))
        assertEquals(ids.map { BlockSets.byId(it) }, BlockSets.sets(ids + "nope"))
    }
}
