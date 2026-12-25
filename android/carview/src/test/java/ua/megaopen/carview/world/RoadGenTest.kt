package ua.megaopen.carview.world

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import ua.megaopen.carview.world.Biome.*
import ua.megaopen.carview.world.PropKind.*

class RoadGenTest {
    private val road = RoadGen(73251L)

    @Test fun repeatableEvenOutOfOrder() {
        val c = RoadContext(85f)
        val prev = road.next(null, 22, c)
        val expected = road.next(prev, 23, c)
        road.next(null, 100, c)
        assertEquals(expected, road.next(prev, 23, c))
        assertEquals(expected, RoadGen(road.seed).next(prev, 23, c))
        assertNotEquals(expected, RoadGen(1).next(prev, 23, c))
        val a = PropMesh.segment(expected, true).toArrays()
        val b = PropMesh.segment(expected, true).toArrays()
        assertArrayEquals(a.first, b.first, 0f)
        assertArrayEquals(a.second, b.second)
    }

    @Test fun speedAndMap() {
        var s = road.next(null, 0, RoadContext(55f))
        for (i in 1..30) {
            s = road.next(s, i, RoadContext(if (i % 2 == 0) 55f else 61f))
            assertEquals(CITY, s.biome)
        }
        assertEquals(SUBURB, road.next(null, 0, RoadContext(58f)).biome)
        assertEquals(SUBURB, road.next(null, 0, RoadContext(90f)).biome)
        assertEquals(HIGHWAY, road.next(null, 0, RoadContext(91f)).biome)
        assertEquals(CITY, road.next(s, 31, RoadContext(120f, CITY)).biome)
        val start = road.next(null, 0, RoadContext(25f))
        assertEquals(CITY, road.next(start, 2, RoadContext(105f)).biome)
        assertEquals(BRIDGE, road.next(start, 1, RoadContext(0f, CITY, bridge = true)).biome)
        assertEquals(TUNNEL, road.next(start, 1, RoadContext(0f, CITY, tunnel = true)).biome)
    }

    @Test fun forestRunsAndGantrySpacing() {
        var prev: Segment? = null
        var forests = 0
        var last = -1
        for (i in 0..500) {
            val s = road.next(prev, i, RoadContext(110f))
            if (prev != null && s.biome != prev.biome) {
                val length = i - prev.since
                assertTrue(length >= 3)
                if (prev.biome == FOREST) {
                    assertTrue(length in 4..10)
                    forests++
                }
            }
            prev = s
            val highway = road.next(null, i, RoadContext(0f, HIGHWAY))
            if (highway.props.any { it.kind == GANTRY }) {
                if (last >= 0) assertTrue(i - last in 8..14)
                last = i
            }
        }
        assertTrue(forests > 0 && last >= 486)
    }

    @Test fun windowsAndTunnelLights() {
        for (biome in listOf(CITY, TUNNEL)) {
            val s = road.next(null, 0, RoadContext(0f, biome))
            val buildings = s.copy(props = s.props.filter { it.kind in listOf(BLOCK, TOWER, TUNNEL_RING) })
            fun glowing(night: Boolean): Int {
                val mesh = PropMesh.segment(buildings, night)
                return (0 until mesh.vertexCount).count { mesh.vertices[it * 10 + 9] > 0 }
            }
            assertTrue(glowing(true) > 0)
            if (biome == CITY) assertEquals(0, glowing(false))
        }
    }

    @Test fun everyMeshFits() {
        val seen = mutableSetOf<PropKind>()
        for (biome in Biome.values()) for (index in 0 until 300) {
            val s = road.next(null, index, RoadContext(0f, biome))
            assertEquals(biome, s.biome)
            assertTrue(s.props.size in 6..40)
            val mesh = MeshOut()
            val buildings = mutableListOf<Prop>()
            for (p in s.props) {
                seen += p.kind
                assertTrue(p.x in 0f..RoadGen.LENGTH)
                if (p.kind == BLOCK || p.kind == TOWER) {
                    for (other in buildings) if (p.z * other.z > 0)
                        assertTrue(abs(p.x - other.x) >= (p.width + other.width) / 2 + .08f)
                    buildings += p
                }
                val start = mesh.vertexCount
                PropMesh.add(mesh, p, index % 2 == 0)
                assertTrue(mesh.vertexCount > start)
                val overhead = p.kind in listOf(TUNNEL_RING, BRIDGE_ARCH, GANTRY)
                for (i in start until mesh.vertexCount) {
                    val y = mesh.vertices[i * 10 + 1]
                    val lateral = mesh.vertices[i * 10 + 2]
                    val z = abs(lateral)
                    val normal = mesh.vertices[i * 10 + 5]
                    if (p.kind == RAIL && abs(lateral - p.z) > .1f)
                        assertTrue((lateral - p.z) * normal > 0f)
                    if (p.kind == TUNNEL_RING && z > 7f) assertTrue(lateral * normal < 0f)
                    if (p.kind != RAIL && z in RoadGen.LAMP_CLEAR) fail("Lamp at $z in $p")
                    if (z < RoadGen.ROAD_HALF && !(overhead && (z >= 5.6f || y >= 4.6f)))
                        fail("Road at $y, $z in $p")
                }
            }
            assertTrue(mesh.vertexCount <= 12000 && mesh.triangleCount <= 6000)
            checkTriangles(mesh)
        }
        assertEquals(PropKind.values().toSet() - PropKind.LAMP, seen) // the lamps of the map: Streets
    }

    private fun checkTriangles(mesh: MeshOut) {
        val v = mesh.vertices
        for (i in 0 until mesh.vertexCount * 10) assertTrue(v[i].isFinite())
        for (i in 0 until mesh.vertexCount) {
            val n = 10 * i + 3
            assertEquals(1f, v[n] * v[n] + v[n + 1] * v[n + 1] + v[n + 2] * v[n + 2], .0001f)
        }
        fun offset(i: Int): Int {
            val index = mesh.indices[i]
            assertTrue(index in 0 until mesh.vertexCount)
            return index * 10
        }
        for (i in 0 until mesh.triangleCount * 3 step 3) {
            val a = offset(i)
            val b = offset(i + 1)
            val c = offset(i + 2)
            val x = v[b] - v[a]
            val y = v[b + 1] - v[a + 1]
            val z = v[b + 2] - v[a + 2]
            val u = v[c] - v[a]
            val t = v[c + 1] - v[a + 1]
            val r = v[c + 2] - v[a + 2]
            for (j in i..i + 2) {
                val n = offset(j) + 3
                assertTrue((y * r - z * t) * v[n] + (z * u - x * r) * v[n + 1] + (x * t - y * u) * v[n + 2] > 0f)
            }
        }
    }
}
