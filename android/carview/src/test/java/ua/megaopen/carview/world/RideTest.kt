package ua.megaopen.carview.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class RideTest {
    /** North 300 m, then east; one way, so the car goes along the line itself. */
    private val tile = CityTile(10, 10, 1000f, emptyList(), listOf(Road("minor", null, true, floatArrayOf(500f, 900f, 500f, 600f, 900f, 600f))))
    private fun fix(e: Double, s: Double, course: Float) = Place.of(listOf(tile), e, s, course, null)

    @Test fun itGoesByTheWheelsBetweenFixesAndTurnsWithTheRoad() {
        val r = Ride()
        r.take(fix(502.0, 880.0, 0f))
        r.move(0f, 10f)
        assertEquals(500.0, r.east, 0.01); assertEquals(0f, r.heading, 0.5f)
        var worst = 0.0; var turn = 0f; var last = r.heading
        // one fix, then 480 m on the wheels alone, round the corner
        repeat(960) {
            r.move(0.5f, 10f)
            worst = maxOf(worst, minOf(abs(r.east - 500) + maxOf(0.0, 600 - r.south), abs(r.south - 600) + maxOf(0.0, 500 - r.east)))
            turn = maxOf(turn, abs((r.heading - last + 540) % 360 - 180)); last = r.heading
        }
        assertTrue("off the road by $worst", worst < 6)
        assertTrue("turned by $turn at once", turn < 12)
        assertEquals(90f, r.heading, 1f)
        assertEquals(600.0, r.south, 0.5)
    }

    @Test fun aStandingCarStaysAndAFixIsTakenGently() {
        val r = Ride()
        r.take(fix(500.0, 880.0, 0f)); r.move(0f, 0f)
        r.take(fix(500.0, 870.0, 0f))
        repeat(50) { r.move(0f, 0f) }
        assertEquals(880.0, r.south, 0.01)
        var step = 0.0
        repeat(100) { val was = r.south; r.move(0.3f, 0f); step = maxOf(step, was - r.south) }
        assertTrue("a leap of $step", step < 0.7)
        assertEquals(840.0, r.south, 1.0)
    }

    @Test fun aFarFixIsJumpedTo() {
        val r = Ride()
        r.take(fix(500.0, 880.0, 0f)); r.move(0f, 0f)
        r.take(fix(700.0, 600.0, 90f)); r.move(0f, 0f)
        assertEquals(700.0, r.east, 0.5); assertEquals(90f, r.heading, 0.5f)
    }

    @Test fun aFixOffTheRoadsKeepsToTheStreetForAWhile() {
        val r = Ride()
        r.take(fix(500.0, 880.0, 0f)); r.move(0f, 10f)
        repeat(8) { i -> r.take(fix(530.0, 860.0 - i * 10, 0f)); repeat(20) { r.move(0.5f, 10f) } }
        assertEquals(500.0, r.east, 0.1)
        r.take(fix(600.0, 780.0, 0f)); repeat(200) { r.move(0.5f, 10f) }
        assertEquals(600.0, r.east, 0.5)
    }

    @Test fun onATwoWayRoadItKeepsToTheRight() {
        val both = CityTile(10, 10, 1000f, emptyList(), listOf(Road("secondary", null, false, floatArrayOf(500f, 900f, 500f, 100f))))
        for ((course, side) in listOf(0f to 1, 180f to -1)) {
            val r = Ride()
            r.take(Place.of(listOf(both), 500.0, 500.0, course, null)); r.move(0f, 0f)
            assertEquals(500 + side * 2.25, r.east, 0.05)
        }
    }

    @Test fun lampsAndTreesStandClearOfRoadsAndHouses() {
        val house = Building(floatArrayOf(505f, 700f, 530f, 700f, 530f, 760f, 505f, 760f), 0f, 12f)
        val t = CityTile(0, 0, 1000f, listOf(house), listOf(
            Road("secondary", null, false, floatArrayOf(500f, 900f, 500f, 500f)),
            Road("primary", null, false, floatArrayOf(300f, 650f, 700f, 650f))))
        val a = Streets.things(t, 0f, 0f, 1000f, 1000f)
        assertTrue(a.lamps.size > 10 && a.trees.size > 10)
        for ((x, z) in a.lamps.map { it.x to it.z } + a.trees.map { it.x to it.z }) {
            for (r in t.roads) assertTrue(Streets.distance(r.line, x, z, false) > Streets.width(r.cls) / 2)
            assertTrue(!Streets.holds(house.outline, x, z))
        }
        for (l in a.lamps) assertTrue(hypot(l.x - l.headX, l.z - l.headZ) in 1f..2f)
        // the cells share them out: none twice, none lost
        val parts = listOf(0f, 500f).flatMap { x -> listOf(0f, 500f).map { z -> Streets.things(t, x, z, x + 500, z + 500) } }
        assertEquals(a.lamps.size, parts.sumOf { it.lamps.size }); assertEquals(a.trees.size, parts.sumOf { it.trees.size })
    }
}
