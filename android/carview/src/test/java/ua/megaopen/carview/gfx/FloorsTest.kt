package ua.megaopen.carview.gfx

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The floor's texture and what each effect gives the ground material. */
class FloorsTest {
    private val scenes = Scenes.parse(File("src/main/assets/${Scenes.FILE}").readText())
    private val off = GfxParams(noise = Noise.OFF, normal = Switch.OFF, rough = Switch.OFF)
    private val n = 64
    private val tile = NoiseTile.make(n)
    private fun at(x: Int, y: Int, c: Int) = tile[((y + n) % n * n + (x + n) % n) * 4 + c].toInt() and 255

    @Test fun theTileIsTheSameEachTime() = assertArrayEquals(tile, NoiseTile.make(n))

    @Test fun theTileHasNoSeam() {
        // the step across the edge is no larger than the largest step inside
        fun step(x: Int, c: Int) = (0 until n).maxOf { y -> Math.abs(at(x, y, c) - at(x + 1, y, c)) }
        for (c in listOf(0, 3)) assertTrue("channel $c", step(n - 1, c) <= (0 until n - 1).maxOf { step(it, c) })
    }

    @Test fun aPuddleLevelIsAShareOfTheFloor() {
        for (share in listOf(0.2, 0.5)) {
            val wet = (0 until n * n).count { (tile[it * 4 + 3].toInt() and 255) > 255 * (1 - share) }
            assertEquals(share, wet.toDouble() / (n * n), 0.02)
        }
    }

    @Test fun theSlopeIsFlatOnAverage() {
        for (c in 1..2) assertEquals(127.5, (0 until n * n).map { (tile[it * 4 + c].toInt() and 255).toDouble() }.average(), 3.0)
    }

    @Test fun withoutTheEffectsTheFloorIsPlain() {
        for (s in scenes.list) {
            val l = Floors.look(s, off)
            assertEquals(s.id, FloorLook(l.alpha, l.roughness, 0, 0f, 0f, 0f, 0f, l.dryAlpha, l.roughness, 0f), l)
            if (!s.floor.mirror) assertEquals("${s.id}: opaque", 1f, l.alpha)
        }
    }

    @Test fun eachEffectAloneShowsOnTheRainsFloor() {
        val rain = scenes["rain"]
        val plain = Floors.look(rain, off)
        assertTrue(Floors.look(rain, off.copy(noise = Noise.LOW)).let { it.detail == 1 && it.puddles > 0f && it.dryRoughness == it.roughness && it.ripples == 0f })
        assertTrue(Floors.look(rain, off.copy(normal = Switch.ON)).let { it.bump > 0f && it.puddles == 0f && it.ripples == 0f })
        assertTrue(Floors.look(rain, off.copy(rough = Switch.ON)).roughVary > 0f)
        assertEquals(plain, Floors.look(rain, off.copy(fog = Fog.OFF)))
        assertTrue(Floors.look(rain, off.copy(noise = Noise.HIGH, normal = Switch.ON)).let { it.detail == 2 && it.ripples > 0f })
        assertEquals(0f, Floors.look(scenes["night"], off.copy(noise = Noise.HIGH, normal = Switch.ON)).ripples)
    }
}
