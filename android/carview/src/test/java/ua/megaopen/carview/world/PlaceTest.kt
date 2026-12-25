package ua.megaopen.carview.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceTest {
    private fun house(x: Float, z: Float, h: Float) = Building(floatArrayOf(x, z, x + 9, z, x + 9, z + 9, x, z + 9), 0f, h)
    /** North from z 900: a street with high houses, then a bridge from z 700, a tunnel from z 600. */
    private val tile = CityTile(5, 5, 1000f, (0..5).map { house(520f, 890f - it * 25, 15f) }, listOf(
        Road("secondary", null, false, floatArrayOf(500f, 900f, 500f, 700f)),
        Road("secondary", "bridge", false, floatArrayOf(500f, 700f, 500f, 600f)),
        Road("secondary", "tunnel", false, floatArrayOf(500f, 600f, 500f, 100f))))

    @Test fun theRoadAheadIsAsTheMapHasIt() {
        val p = Place.of(listOf(tile), 500.0, 850.0, 0f, null)
        assertEquals(Biome.CITY, p.at(10f, 50f).biome)
        assertTrue(p.at(180f, 50f).bridge && !p.at(180f, 50f).tunnel)
        assertTrue(p.at(280f, 50f).tunnel)
        // past what is known: the speed decides
        assertNull(p.at(2000f, 50f).biome)
        assertEquals(50f, p.at(2000f, 50f).speedKmh)
    }

    @Test fun offTheRoadNothingIsKnown() {
        val p = Place.of(listOf(tile), 100.0, 100.0, 0f, null)
        assertNull(p.road); assertNull(p.at(0f, 30f).biome)
    }

    @Test fun whatStandsBesideARoad() {
        fun road(c: String) = Road(c, null, false, FloatArray(0))
        assertEquals(Biome.HIGHWAY, Place.biome(road("motorway"), 9, 20f))
        assertEquals(Biome.CITY, Place.biome(road("minor"), 5, 15f))
        assertEquals(Biome.SUBURB, Place.biome(road("minor"), 5, 6f))
        assertEquals(Biome.HIGHWAY, Place.biome(road("primary"), 0, 0f))
        assertEquals(Biome.FOREST, Place.biome(road("minor"), 1, 6f))
    }
}
