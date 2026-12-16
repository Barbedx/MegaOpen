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

    @Test fun aColumnAtTheRightKeepsTheCarLeftOfIt() {
        // the car spans x -0.5..0.5 (25 %..75 % of the width); a column over the right 30 %: its right edge at 68 %
        val f = ClearTop.fit(id, id, floatArrayOf(0f, 0f, 0f), floatArrayOf(0.5f, 0.2f, 0.5f), 0.0, 0.0, 0.3)
        assertEquals(1.0, f.scale, 1e-6)
        assertEquals(1 - 2 * 0.32 - 0.5, f.shiftX, 1e-6)    // moved left, not smaller: there is room on the left
        assertEquals(0.0, f.shiftY, 1e-6)
    }

    @Test fun tooWideBesideTheColumnIsMadeSmaller() {
        // the car spans x -0.9..0.9; a column over the right 30 %: room 1.36 of 1.8
        val f = ClearTop.fit(id, id, floatArrayOf(0f, 0f, 0f), floatArrayOf(0.9f, 0.2f, 0.5f), 0.0, 0.0, 0.3)
        assertEquals(1.36 / 1.8, f.scale, 1e-6)
        assertEquals(0.36 - 0.9 * f.scale, f.shiftX, 1e-6)   // its right edge at the column (NDC 0.36)
    }

    @Test fun edges() {
        // all zero: nothing changes
        assertEquals(ClearTop.Fit.NONE, ClearTop.fit(id, id, floatArrayOf(0f, 0f, 0f), floatArrayOf(0.5f, 0.5f, 0.5f), 0.0, 0.0, 0.0))
        // negative ones count as none
        assertEquals(ClearTop.Fit.NONE, ClearTop.fit(id, id, floatArrayOf(0f, 0f, 0f), floatArrayOf(0.5f, 0.5f, 0.5f), -0.2, -0.1, -0.3))
        // boxes that leave no room at all: the car as drawn, never a negative scale or a jump off screen
        assertEquals(ClearTop.Fit.NONE, ClearTop.fit(id, id, floatArrayOf(0f, 0f, 0f), floatArrayOf(0.5f, 0.5f, 0.5f), 0.6, 0.5, 0.0))
        assertEquals(ClearTop.Fit.NONE, ClearTop.fit(id, id, floatArrayOf(0f, 0f, 0f), floatArrayOf(0.5f, 0.5f, 0.5f), 0.1, 0.1, 1.0))
        // a corner behind the eye: nothing to fit
        val behind = DoubleArray(16).also { it[0] = 1.0; it[5] = 1.0; it[10] = 1.0; it[11] = 1.0 }   // w = z
        assertEquals(ClearTop.Fit.NONE, ClearTop.fit(id, behind, floatArrayOf(0f, 0f, 0f), floatArrayOf(0.5f, 0.5f, 0.5f), 0.3, 0.0, 0.0))
    }

    @Test fun aTurnedScreenIsFittedAfresh() {
        // the same boxes on a wide window (the car takes less of the height) and a tall one: each fitted for itself
        val wide = DoubleArray(16).also { it[0] = 0.5; it[5] = 1.0; it[10] = 1.0; it[15] = 1.0 }   // x squeezed: a wide viewport
        val tall = DoubleArray(16).also { it[0] = 1.0; it[5] = 0.5; it[10] = 1.0; it[15] = 1.0 }   // y squeezed: a tall one
        val c = floatArrayOf(0f, 0f, 0f); val h = floatArrayOf(0.8f, 0.8f, 0.5f)
        val fw = ClearTop.fit(wide, id, c, h, 0.3, 0.1, 0.3)
        val ft = ClearTop.fit(tall, id, c, h, 0.3, 0.1, 0.3)
        assertTrue(fw.scale in ClearTop.MIN_SCALE..1.0 && ft.scale in ClearTop.MIN_SCALE..1.0)
        assertTrue(0.8 * 0.5 * fw.scale + fw.shiftX <= 1 - 2 * 0.32 + 1e-6)   // right of the car left of the column
        assertTrue(0.8 * 0.5 * ft.scale + ft.shiftY <= 1 - 2 * 0.32 + 1e-6)   // its top under the top box
    }

    @Test fun theCarStaysLeftOfA140dpColumn() {
        // the compact overview on the DUDU's slot: 441 dp wide, the right column 140 dp at a 12 dp margin
        val right = (140.0 + 12.0) / 441.0
        for (half in listOf(0.4f, 0.8f, 1.0f)) {   // a narrow, a wide and a full-width car (seen from the side, parked)
            val f = ClearTop.fit(id, id, floatArrayOf(0f, 0f, 0f), floatArrayOf(half, 0.4f, 0.5f), 0.3, 0.15, right)
            val carRight = half * f.scale + f.shiftX
            val carLeft = -half * f.scale + f.shiftX
            assertTrue("car right $carRight", carRight <= 1 - 2 * (right + ClearTop.MARGIN) + 1e-6)
            assertTrue("car left $carLeft on screen, or centred when it cannot fit", carLeft >= -1 - 1e-6 || f.scale == ClearTop.MIN_SCALE)
        }
    }
}
