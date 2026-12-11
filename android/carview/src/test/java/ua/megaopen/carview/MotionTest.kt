package ua.megaopen.carview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MotionTest {
    @Test fun dashesWrapInsideTheSpan() {
        val span = Motion.DASH_SPACING * Motion.DASHES
        for (travel in listOf(0f, 1.3f, 63.9f, 64f, 1000.5f)) for (i in 0 until Motion.DASHES) {
            val x = Motion.dashX(i, travel)
            assertTrue("x=$x", x >= -span / 2 && x < span / 2)
        }
        // moving forward pulls the marks back
        assertEquals(Motion.dashX(10, 0f) - 1f, Motion.dashX(10, 1f), 1e-4f)
    }

    @Test fun leftTurnBendsTheRoadToTheLeft() {
        val k = Motion.curvature(90f, 2.7f)
        val (_, zAhead, _) = Motion.dash(12, -1, 0f, k)   // a left dash ahead of the car
        assertTrue(k < 0)
        assertTrue(zAhead < -Motion.LANE_HALF)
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
        // the road moves the other way: a dash ahead comes towards the car going forwards, goes away in reverse
        val fwd = Motion.dashX(2, 1f); val back = Motion.dashX(2, -1f)
        assertTrue(fwd < Motion.dashX(2, 0f) && back > Motion.dashX(2, 0f))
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

}
