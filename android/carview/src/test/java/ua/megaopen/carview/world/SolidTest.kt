package ua.megaopen.carview.world

import org.junit.Assert.assertEquals
import org.junit.Test


/** The camera and what it may not go into. */
class SolidTest {
    private val car = floatArrayOf(0f, 0.7f, 0f)
    private val house = Solid.house(floatArrayOf(-10f, 5f, 10f, 5f, 10f, 15f, -10f, 15f), 0f, 9f)

    @Test fun aHouseStopsItAtTheWall() {
        assertEquals(0.5f, house.free(car, floatArrayOf(0f, 2f, 10f)), 1e-4f)
        // right through it and out behind: the first wall still
        assertEquals(0.25f, house.free(car, floatArrayOf(0f, 2f, 20f)), 1e-4f)
        assertEquals(1f, house.free(car, floatArrayOf(0f, 2f, 4.9f)), 0f)
        assertEquals(1f, house.free(car, floatArrayOf(0f, 2f, -10f)), 0f)
        assertEquals(1f, house.free(car, floatArrayOf(0f, 30f, 10f)), 0f)   // over the roof
    }

    @Test fun aCrownStopsItOnlyAtItsHeight() {
        val tree = Solid.crown(0f, 6f, 2f, 2f, 6f)
        assertEquals(1f, tree.free(car, floatArrayOf(0f, 1.5f, 10f)), 0f)   // under the leaves
        assertEquals(0.4f, tree.free(floatArrayOf(0f, 3f, 0f), floatArrayOf(0f, 3f, 10f)), 1e-4f)
        // up into them from below: at 2 m up, already under them
        assertEquals(0.5f, tree.free(floatArrayOf(0f, 1f, 5f), floatArrayOf(0f, 3f, 7f)), 1e-4f)
        assertEquals(1f, tree.free(floatArrayOf(0f, 3f, 0f), floatArrayOf(5f, 3f, 0f)), 0f)
    }

    @Test fun aTunnelHoldsItInside() {
        val ring = Solid.of(Prop(PropKind.TUNNEL_RING, 4f, 0f, 0f, 8f, 6f, 14.6f, 0), -4f) { 0f }
        fun free(vararg eye: Float) = ring.minOf { it.free(car, eye) }
        assertEquals(1f, free(0f, 2f, 5f), 0f)
        assertEquals(7.3f, 12f * free(0f, 2f, 12f), 1e-3f)
        assertEquals(4.6f, 0.7f + 9f * free(1f, 9.7f, 0f), 1e-3f)
    }

    @Test fun theBendTakesAHouseAside() {
        val p = Prop(PropKind.HOUSE, 0f, 10f, 0f, 4f, 8f, 4f, 0)
        assertEquals(0.4f, Solid.of(p, 0f) { 0f }.single().free(car, floatArrayOf(0f, 2f, 20f)), 1e-4f)
        assertEquals(0.6f, Solid.of(p, 0f) { 4f }.single().free(car, floatArrayOf(0f, 2f, 20f)), 1e-4f)
    }

    @Test fun roomIsLeftAndTheCarIsNotEntered() {
        val eye = floatArrayOf(0f, 0.7f, 10f)
        assertEquals(1f, Solid.keep(car, eye, 1f), 0f)
        assertEquals(0.46f, Solid.keep(car, eye, 0.5f), 1e-4f)
        assertEquals(0.28f, Solid.keep(car, eye, 0.05f), 1e-4f)
    }

    /** At the wheel, from behind, nothing beside the made-up road is in the way: the view does not jump by itself. */
    @Test fun theViewFromBehindIsNeverMoved() {
        val gen = RoadGen(3)
        val eye = floatArrayOf(-8.3f, 3.1f, 0f)
        for (b in listOf(Biome.CITY, Biome.SUBURB, Biome.HIGHWAY, Biome.FOREST, Biome.WINTER, Biome.TUNNEL, Biome.SYNTH, Biome.BRIDGE)) for (i in 0..60) {
            val s = gen.next(null, i, RoadContext(60f, b))
            for (p in s.props) for (q in Solid.of(p, -16f) { x -> 0.003f * x * x }) assertEquals("$b ${p.kind}", 1f, q.free(car, eye), 0f)
        }
    }
}
