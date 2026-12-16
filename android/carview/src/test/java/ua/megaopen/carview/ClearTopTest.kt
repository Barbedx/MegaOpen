package ua.megaopen.carview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClearTopTest {
    // identity view; an orthographic-like projection: NDC y = world y (w = 1)
    private val id = DoubleArray(16).also { it[0] = 1.0; it[5] = 1.0; it[10] = 1.0; it[15] = 1.0 }
    private fun fit(cy: Float, hy: Float, top: Double, bottom: Double) =
        ClearTop.fit(id, id, floatArrayOf(0f, cy, 0f), floatArrayOf(0.5f, hy, 0.5f), top, bottom)

    @Test fun noBoxesNoChange() = assertEquals(ClearTop.Fit.NONE, fit(0f, 0.5f, 0.0, 0.0))

    @Test fun aCarAlreadyClearStays() {
        // the car spans NDC -0.6..0.0 (30 %..80 % from the top); a box over the top 25 %, nothing below
        assertEquals(ClearTop.Fit(1.0, 0.0), fit(-0.3f, 0.3f, 0.25, 0.0))
    }

    @Test fun theCarGoesDownBelowTheColumn() {
        // the car spans -0.3..0.3 (35 %..65 %); a box down to 50 %: its top must be at 52 %, NDC -0.04
        val f = fit(0f, 0.3f, 0.5, 0.0)
        assertEquals(1.0, f.scale, 1e-6)
        assertEquals(-0.34, f.shiftY, 1e-6)
    }

    @Test fun tooTallForTheRoomIsMadeSmallerToFitExactly() {
        // the car spans -0.5..0.5; boxes from the top to 50 % and from the bottom up to 15 %: room 0.62
        val f = fit(0f, 0.5f, 0.5, 0.15)
        assertEquals(0.62, f.scale, 1e-6)
        assertEquals(-0.04, 0.5 * f.scale + f.shiftY, 1e-6)    // its top at 52 %
        assertEquals(-0.66, -0.5 * f.scale + f.shiftY, 1e-6)   // its bottom at 83 %
    }

    @Test fun neverSmallerThanTheFloorThenCentredInTheRoom() {
        // room 0.32 for a car of 1.0: kept at 0.6 and centred between the boxes
        val f = fit(0f, 0.5f, 0.6, 0.2)
        assertEquals(ClearTop.MIN_SCALE, f.scale, 1e-6)
        assertEquals(-0.4, f.shiftY, 1e-6)
    }

    @Test fun fitsBetweenWhenItCan() {
        // the car spans -0.4..0.4; boxes to 40 % from the top and 20 % from the bottom: room 0.72 of 0.8
        val f = fit(0f, 0.4f, 0.4, 0.2)
        assertEquals(0.9, f.scale, 1e-6)
        assertTrue(0.4 * f.scale + f.shiftY <= 1 - 2 * 0.42 + 1e-6)
        assertTrue(-0.4 * f.scale + f.shiftY >= -1 + 2 * 0.22 - 1e-6)
    }
}
