package ua.megaopen.carview.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadWindowTest {
    private val city = { _: Float -> RoadContext(40f) }

    private fun covers(w: RoadWindow, behind: Float, ahead: Float) {
        val i = w.all.map { it.index }
        assertEquals("no gap", i, (i.first()..i.last()).toList())
        assertTrue(w.start(i.first()) <= -behind && w.start(i.last()) + RoadGen.LENGTH >= ahead)
        assertTrue("dropped when far", i.size <= (behind + ahead) / RoadGen.LENGTH + 4)
    }

    @Test fun theRoadIsFilledRoundTheCarAndEachSegmentIsMadeOnce() {
        val w = RoadWindow(1)
        w.move(0f, 64f)
        val seen = HashSet<Int>()
        var t = 0f
        repeat(400) {
            for (s in w.fill(70f, 192f, city)) assertTrue("made twice: ${s.index}", seen.add(s.index))
            covers(w, 70f, 192f)
            t = (t + 3f) % 64f
            w.move(t, 64f)
        }
        assertTrue(seen.max() > 40)
    }

    @Test fun reversingFillsTheRoadBehind() {
        val w = RoadWindow(1)
        w.move(10f, 64f)
        var t = 10f
        repeat(200) {
            w.fill(70f, 96f, city)
            covers(w, 70f, 96f)
            t = (t - 2f + 64f) % 64f
            w.move(t, 64f)
        }
        assertTrue(w.here!!.index < 0)
    }

    @Test fun whatIsAheadIsAskedByItsDistance() {
        val w = RoadWindow(1)
        w.fill(0f, 192f) { RoadContext(40f, tunnel = it > 100f) }
        for (s in w.all) assertEquals(w.start(s.index) > 100f, s.biome == Biome.TUNNEL)
    }

    @Test fun theWorldStaysUnderItsTriangleBudget() {
        var most = 0
        for (b in Biome.entries) for (seed in 1L..4L) {
            val w = RoadWindow(seed)
            val n = w.fill(70f, 192f) { RoadContext(60f, b) }.sumOf { s -> PropMesh.segment(s, true).also { Verge.add(it, s) }.triangleCount }
            most = maxOf(most, n)
            assertTrue("$b: $n", n <= 45_000)
        }
        println("most triangles: $most")
    }

    @Test fun theVergeLeavesTheRoadAndTheWaterFree() {
        for (b in Biome.entries) {
            val out = MeshOut()
            Verge.add(out, Segment(3, b, emptyList()), toZ = 9f)
            for (v in 0 until out.vertexCount) {
                val z = out.vertices[v * 10 + 2]
                assertTrue("$b: on the road", kotlin.math.abs(z) >= 6f)
                assertTrue("$b: over the water", z <= 9f)
                // Filament draws front faces alone: the ground's look up, the kerbs' to the road
                assertTrue("$b: $v", out.vertices[v * 10 + 4] == 1f || out.vertices[v * 10 + 5] * z < 0)
            }
        }
    }
}
