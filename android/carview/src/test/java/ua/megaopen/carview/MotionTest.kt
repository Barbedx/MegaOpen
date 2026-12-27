package ua.megaopen.carview

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MotionTest {
    @Test fun aParkedLivingSceneSlowsDown() {
        assertEquals(60, idleFps(60, 59_999))
        assertEquals(20, idleFps(60, 60_000))
        assertEquals(15, idleFps(15, 600_000))
    }

    @Test fun easingFollowsElapsedTimeAndLandsExactly() {
        val one = Motion.ease(10f, -10f, 0.25f, 0.25f, 0.02f)
        assertEquals(-2.642411f, one, 1e-5f)
        var v = 10f
        repeat(15) { v = Motion.ease(v, -10f, 1f / 60, 0.25f, 0.02f) }
        assertEquals(one, v, 1e-5f)
        assertEquals(0f, Motion.ease(-0.2f, 0f, 0.15f, 0.15f, 0.1f), 0f)
        assertEquals(2f, Motion.ease(2f, 10f, 0f, 0.25f, 0.02f), 0f)
    }

    @Test fun reusedMatricesMatchTheProducts() {
        val m = FloatArray(16)
        val out = FloatArray(16)
        val base = Motion.mul(Motion.translation(1f, 2f, -3f), Motion.rotation('x', 0.4f))
        for (a in listOf(-0.3f, 0f, 0.5f)) for (spin in listOf(2f, -4f, 0f)) {
            val wheel = Motion.mul(Motion.rotation('y', a), Motion.rotation('z', spin))
            Motion.wheelInto(m, a, spin)
            Motion.mulInto(out, base, m)
            assertArrayEquals(Motion.mul(base, wheel), out, 1e-6f)
        }
    }

    @Test fun sleepsOnlyAfterTheLastDrawAndPoll() {
        fun sleep(moving: Boolean = false, frames: Int = 0, still: Boolean = false, fence: Boolean = false,
                  scene: Boolean = false, extra: Boolean = false, parking: Boolean = false) =
            canSleep(moving, frames, still, fence, scene, extra, parking)
        assertTrue(sleep())
        assertFalse(sleep(moving = true))
        assertFalse(sleep(frames = 1))
        assertFalse(sleep(still = true))
        assertFalse(sleep(fence = true))
        assertFalse(sleep(scene = true))
        assertFalse(sleep(extra = true))
        assertFalse(sleep(parking = true))
    }

    @Test fun leftTurnBendsTheRoadToTheLeft() {
        val k = Motion.curvature(90f, 2.7f)
        assertTrue(k < 0)   // z = k x²: to the left, ahead and behind
        assertEquals(0f, Motion.curvature(0f, 2.7f), 0f)
    }

    @Test fun approachStopsAtTheTarget() {
        var v = 0f
        repeat(100) { v = Motion.approach(v, 1f, 1.4f, 0.016f) }
        assertEquals(1f, v, 0f)
    }

    @Test fun rotationsCompose() {
        val r = Motion.mul(Motion.rotation('y', 0.5f), Motion.rotation('y', -0.5f))
        val id = Motion.identity()
        for (i in 0 until 16) assertEquals(id[i], r[i], 1e-5f)
        // +y rotation turns +x toward -z (a left door opens outward)
        val m = Motion.rotation('y', 0.3f)
        assertTrue(m[2] < 0)
    }

    @Test fun orbitStaysInBounds() {
        val o = Orbit()
        o.drag(0f, 100000f, 800); o.zoom(100f)
        val e = o.eye(floatArrayOf(0f, 0.6f, 0f))
        assertTrue(e[1] > 0.6f)
        assertTrue(abs(o.dist - 4.2f) < 1e-4f)
    }
    @Test fun reverseGoesBackwards() {
        assertEquals(10f, Motion.groundSpeed(36f, reverse = false), 1e-4f)
        assertEquals(-10f, Motion.groundSpeed(36f, reverse = true), 1e-4f)    // the reverse gear: backwards
        assertEquals(-10f, Motion.groundSpeed(-36f, reverse = false), 1e-4f)  // a signed speed: backwards too
        assertEquals(-10f, Motion.groundSpeed(-36f, reverse = true), 1e-4f)   // not twice
        assertEquals(0f, Motion.groundSpeed(0f, reverse = true), 0f)
    }
}

class TallSlotZoomTest {
    @org.junit.Test fun aTallSlotIsZoomedInAndOthersAreNot() {
        val tall = Motion.narrowFovH(9.0 / 16.0)
        org.junit.Assert.assertTrue(tall < 45.0)                                   // zoomed in against the 52 degrees of a plain narrow window
        org.junit.Assert.assertTrue(Motion.narrowFovH(1.0) > tall)                 // a squarer window keeps the wide view
        // just under the limit: the narrow view, zoomed by TALL_ZOOM; just over: not
        val narrowAt = { a: Double -> Motion.narrowFovH(a) }
        org.junit.Assert.assertTrue(narrowAt(Motion.TALL_ASPECT + 0.01) > narrowAt(Motion.TALL_ASPECT - 0.01))
    }


    @Test fun lateIsAQuarterOverTheStep() {
        val step = 33_333_333L
        val p = Pace()
        assertNull("the first", p.drawn(100_000_000L, step))
        assertFalse(p.drawn(133_400_000L, step)!!)
        assertTrue("20 fps at a cap of 30", p.drawn(183_400_000L, step)!!)
        assertFalse("each against the one before it, late or not", p.drawn(216_800_000L, step)!!)
        assertFalse("20 fps at the idle cap of 20", p.drawn(266_800_000L, 50_000_000L)!!)
        p.sleep()
        assertNull("the first after a sleep", p.drawn(900_000_000L, step))
        assertTrue(p.drawn(950_000_000L, step)!!)
    }
}
