package ua.megaopen.carview.world

import org.junit.Assert.*
import org.junit.Test

class RoadsTest {
    private fun tile(vararg roads: Road) = CityTile(0, 0, 500f, emptyList(), roads.toList())
    private val north = Road("primary", null, false, floatArrayOf(50f, 100f, 50f, 0f))
    private val east = Road("secondary", null, false, floatArrayOf(0f, 50f, 100f, 50f))

    @Test fun crossing() {
        val tiles = listOf(tile(north, east))
        assertEquals("primary", Roads.match(tiles, 50.0, 50.0, 0f, null)!!.cls)
        val west = Roads.match(tiles, 50.0, 50.0, 270f, null)!!
        assertEquals("secondary", west.cls)
        assertEquals(270f, west.heading, 0.001f)
        assertArrayEquals(floatArrayOf(25f, 0f, 50f, 0f), west.aheadM, 0.001f)
        assertNull(Roads.match(tiles, 200.0, 200.0, 0f, null))
    }

    @Test fun junction() {
        val side = Road("secondary", null, false, floatArrayOf(100f, 50f, 100f, 150f))
        val straight = Road("primary", null, false, floatArrayOf(450f, 50f, 100.5f, 50f))
        val way = Roads.match(listOf(tile(east, side, straight)), 60.0, 50.0, 90f, null)!!
        assertEquals(24, way.aheadM.size)
        assertEquals(0f, way.aheadM.last(), 0.001f)
        assertEquals(300.5f, way.aheadM[22], 0.001f)
        assertEquals(0f, way.bend, 0.001f)
    }

    @Test fun rightAcrossTiles() {
        val turn = Road("primary", "bridge", true, floatArrayOf(50f, 500f, 150f, 500f))
        val adjacent = CityTile(0, -1, 500f, emptyList(), listOf(turn))
        val tiles = listOf(tile(north), adjacent)
        val way = Roads.match(tiles, 50.0, 30.0, 0f, null)!!
        assertTrue(way.bend > 0)
        assertEquals(20f, way.aheadM[3], 0.001f)
        assertNull(Roads.match(tiles, 110.0, 0.0, 270f, null))
    }
}
