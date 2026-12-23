package ua.megaopen.companion.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import ua.megaopen.companion.ui.overview.BlockSets
import ua.megaopen.companion.ui.settings.pages.OverviewSetsOrder
import ua.megaopen.companion.ui.settings.pages.OverviewSetsOrder.Item

/** Settings › Overview: what a switch or an arrow stores (plan P04: «перестановка й вимикання дають очікуваний encode»). */
class OverviewSetsOrderTest {
    private val def = BlockSets.DEFAULT   // trip, tyres, engine, climate

    @Test fun theRowsAreTheSetsOnThenTheRest() {
        assertEquals(listOf(Item("trip", true), Item("tyres", true), Item("engine", true), Item("climate", true), Item("dynamics", false)),
            OverviewSetsOrder.items(def))
        assertEquals(listOf(Item("engine", true), Item("trip", true), Item("tyres", false), Item("climate", false), Item("dynamics", false)),
            OverviewSetsOrder.items(listOf("engine", "trip")))
    }

    @Test fun movingUpAndDown() {
        assertEquals("tyres,trip,engine,climate", BlockSets.encode(OverviewSetsOrder.move(def, "tyres", -1)))
        assertEquals("trip,engine,tyres,climate", BlockSets.encode(OverviewSetsOrder.move(def, "tyres", 1)))
        assertEquals("tyres,engine,trip,climate", BlockSets.encode(OverviewSetsOrder.move(OverviewSetsOrder.move(def, "trip", 1), "trip", 1)))
    }

    @Test fun anEdgeOrASetOffMovesNothing() {
        assertSame(def, OverviewSetsOrder.move(def, "trip", -1))
        assertSame(def, OverviewSetsOrder.move(def, "climate", 1))
        assertSame(def, OverviewSetsOrder.move(def, "dynamics", -1))
    }

    @Test fun switchingOffDropsSwitchingOnAppends() {
        assertEquals("trip,engine,climate", BlockSets.encode(OverviewSetsOrder.toggle(def, "tyres")))
        assertEquals("trip,tyres,engine,climate,dynamics", BlockSets.encode(OverviewSetsOrder.toggle(def, "dynamics")))
        val off = OverviewSetsOrder.toggle(def, "tyres")
        assertEquals("trip,engine,climate,tyres", BlockSets.encode(OverviewSetsOrder.toggle(off, "tyres")))
    }

    @Test fun theLastSetStaysOn() {
        val one = listOf("engine")
        assertSame(one, OverviewSetsOrder.toggle(one, "engine"))
        assertEquals("engine", BlockSets.encode(OverviewSetsOrder.toggle(one, "engine")))
    }

    @Test fun anUnknownSetIsIgnored() {
        assertSame(def, OverviewSetsOrder.toggle(def, "nope"))
        assertSame(def, OverviewSetsOrder.move(def, "nope", 1))
    }

    @Test fun whatIsStoredReadsBack() {
        val after = OverviewSetsOrder.move(OverviewSetsOrder.toggle(def, "dynamics"), "dynamics", -4)
        assertEquals("dynamics,trip,tyres,engine,climate", BlockSets.encode(after))
        assertEquals(after, BlockSets.parse(BlockSets.encode(after)))
    }
}
