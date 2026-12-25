package ua.megaopen.carview.world

import org.junit.Assert.*
import org.junit.Test

class CityTest {
    private fun mesh(vararg points: Float): CityMesh {
        val tile = CityTile(1, 2, 100f, listOf(Building(points, 0f, 10f)), emptyList())
        return City.mesh(tile, 0f, 0f, 100f, 100f, 42L)
    }

    /** Check every triangle, including the two halves of each wall. */
    private fun roofArea(m: CityMesh): Float {
        val v = m.vertices
        var area = 0f
        for (i in m.indices.indices step 3) {
            val a = m.indices[i] * 10
            val b = m.indices[i + 1] * 10
            val c = m.indices[i + 2] * 10
            fun cross(j: Int, k: Int) =
                (v[b + j] - v[a + j]) * (v[c + k] - v[a + k]) - (v[b + k] - v[a + k]) * (v[c + j] - v[a + j])
            val nx = cross(1, 2)
            val ny = cross(2, 0)
            val nz = cross(0, 1)
            assertTrue(nx * v[a + 3] + ny * v[a + 4] + nz * v[a + 5] > 0)
            if (v[a + 4] == 1f) {
                assertEquals(0f, v[a + 9], 0f)
                area += ny / 2
            } else {
                assertTrue(v[a + 9] in 0.15f..0.5f)
                assertTrue((v[a] - 20) * v[a + 3] + (v[a + 2] - 20) * v[a + 5] > 0)
            }
        }
        return area
    }

    @Test fun square() {
        val p = floatArrayOf(10f, 10f, 30f, 10f, 30f, 30f, 10f, 30f)
        val a = mesh(*p)
        assertEquals(200, a.vertices.size)
        assertEquals(30, a.indices.size)
        assertEquals(400f, roofArea(a), 0f)
        val b = mesh(*p)
        assertArrayEquals(a.vertices, b.vertices, 0f)
        assertArrayEquals(a.indices, b.indices)
    }

    @Test fun concave() {
        val m = mesh(10f, 10f, 50f, 10f, 50f, 30f, 30f, 30f, 30f, 50f, 10f, 50f)
        assertEquals(1200f, roofArea(m), 0f)
        assertEquals(48, m.indices.size)
    }

    @Test fun wallsOnUncutBoundary() {
        val m = mesh(0f, 0f, 20f, 0f, 20f, 20f, 0f, 20f)
        assertEquals(30, m.indices.size)
    }

    @Test fun cutAtWest() {
        val geometry = ints(9, 39, 200, 34, 100, 0, 100, 0, 0, 200, 199, 0, 15)
        val feature = ints(24, 3) + field(34, geometry)
        val t = City.of(layer("building", feature, emptyMap()), 8192, 8192)
        val b = t.buildings.single()
        assertEquals(6f, b.height, 0f)
        assertEquals(8, b.outline.size)
        assertEquals(0f, b.outline.minOrNull()!!, 0f)
        val mesh = City.mesh(t, 0f, 0f, t.size, t.size, 1)
        assertEquals(24, mesh.indices.size)
        assertTrue((3 until mesh.vertices.size step 10).none { mesh.vertices[it] == -1f })
    }

    @Test fun projection() {
        assertEquals(52.2, Geo.lat(Geo.tileY(52.2, 14), 14), 1e-9)
        assertEquals(21.1, Geo.lon(Geo.tileX(21.1, 14), 14), 1e-9)
        assertEquals(0.0, Geo.tileY(90.0, 14), 1e-8)
    }
}
