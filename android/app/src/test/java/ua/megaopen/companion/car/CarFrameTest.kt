package ua.megaopen.companion.car

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door

class CarFrameTest {
    private fun v(code: Int, x: Int) = code to SyuCanbus.Value(code, intArrayOf(x), null, null, 0, 1)

    @Test fun theBoardsDippedBeamIsLightDip() {
        // The board's name (src/vehicle/Signals.cpp): its value lights the model, and the canbox's lands on the same key.
        assertTrue(CarFrame.state(mapOf(Sig.LIGHT_DIP to 1.0), false, false).lamps.dipped)
        assertEquals(1.0, CarFrame.fromSyu(mapOf(v(SyuCanbus.LAMP_DIPPED, 1)))[Sig.LIGHT_DIP])
        assertEquals("light_dip", Sig.LIGHT_DIP)
    }

    @Test fun nothingKnown() {
        assertFalse(CarFrame.known(emptyMap()))
        val s = CarFrame.state(emptyMap(), false, false)
        assertEquals(0f, s.speedKmh, 0f)
        assertTrue(s.doors.isEmpty())
    }

    @Test fun canboxCodesMapToTheView() {
        val syu = mapOf(
            v(SyuCanbus.SPEED_KMH, 57), v(SyuCanbus.DOOR_FL, 1), v(SyuCanbus.DOOR_BOOT, 1), v(SyuCanbus.DOOR_RR, 0),
            v(SyuCanbus.LAMP_DIPPED, 1), v(SyuCanbus.LAMP_POS, 1), v(SyuCanbus.LAMP_MAIN, 0), v(SyuCanbus.IND_LEFT, 1),
        )
        val m = CarFrame.fromSyu(syu)
        assertTrue(CarFrame.known(m))
        val s = CarFrame.state(m, leftOn = true, rightOn = false)
        assertEquals(57f, s.speedKmh, 0f)
        assertEquals(setOf(Door.FL, Door.BOOT), s.doors)
        assertTrue(s.lamps.dipped); assertTrue(s.lamps.position); assertFalse(s.lamps.main)
        assertTrue(s.indicatorLeft); assertFalse(s.hazard)
    }

    @Test fun bothIndicatorsAreHazards() {
        val s = CarFrame.state(emptyMap(), leftOn = true, rightOn = true)
        assertTrue(s.hazard); assertFalse(s.indicatorLeft); assertFalse(s.indicatorRight)
    }

    @Test fun canboxWinsBoardFillsTheRest() {
        val canbox = mapOf("speed" to 50.0, "door_fl" to 0.0)
        val board = mapOf("speed" to 49.5, "door_fl" to 1.0, "steering" to -12.5, "fog_front" to 1.0)
        val s = CarFrame.state(CarFrame.merge(canbox, board), false, false)
        assertEquals(50f, s.speedKmh, 0f)
        assertFalse(Door.FL in s.doors)
        assertEquals(12.5f, s.steeringDeg, 0f)   // the board's -12.5 (left) is the view's +12.5 (left)
        assertTrue(s.lamps.fogFront)
    }

    @Test fun roofGoesWhereTheBoardSaysItIsGoing() {
        fun roof(p: Double?) = CarFrame.state(if (p == null) emptyMap() else mapOf("roof_pos" to p), false, false).roofUp
        assertEquals(true, roof(0.0))
        assertEquals(false, roof(1.0))
        assertEquals(true, roof(2.0))      // closing: raise now
        assertEquals(false, roof(3.0))     // opening: fold now, not at "stowed"
        assertEquals(null, roof(null))     // no signal (the canbox has none)
    }

    @Test fun latchHoldsThroughTheBlink() {
        val l = IndicatorLatch(800)
        assertTrue(l.update(true, 1000))
        assertTrue(l.update(false, 1300))    // the off half of a blink
        assertTrue(l.update(false, 1800))
        assertFalse(l.update(false, 1801))
    }

    @Test fun boardLiveRows() {
        val meta = JSONObject("""{"meta":[["speed","km/h",2,0,0,"0","655.35",""],["door_fl","",0,1,0,"0","1",""]]}""")
        val live = JSONObject("""{"sigs":[[12.34,10,"c",1,0,1],[null,null,"c",0,0,1]]}""")
        assertEquals(mapOf("speed" to 12.34), CarFrame.values(CarFrame.names(meta), live))
    }

    @Test fun sourceNamesWhoGaveData() {
        val one = mapOf("speed" to 1.0)
        assertEquals("none", CarFrame.source(emptyMap(), emptyMap()))
        assertEquals("canbox", CarFrame.source(one, emptyMap()))
        assertEquals("board", CarFrame.source(emptyMap(), one))
        assertEquals("canbox+board", CarFrame.source(one, one))
    }

    @Test fun theHandOverridesTheStateNotTheValues() {
        val f = CarFeed.Frame(CarState(speedKmh = 50f), mapOf("speed" to 50.0), "board")
        assertEquals(f, CarFeed.byHand(f, null))
        val h = CarFeed.byHand(f, CarState(doors = setOf(Door.FL)))
        assertTrue(h.byHand)
        assertEquals(setOf(Door.FL), h.state.doors)
        assertEquals(f.values, h.values)
        assertEquals("board", h.source)
    }
}

class CarFrameReverseTest {
    @org.junit.Test fun reverseFromAnyOfItsThreeWords() {
        org.junit.Assert.assertFalse(CarFrame.reverse(mapOf("reverse" to 0.0, "gear" to 1.0)))
        org.junit.Assert.assertTrue(CarFrame.reverse(mapOf("reverse" to 1.0)))
        org.junit.Assert.assertTrue(CarFrame.reverse(mapOf("reverse_upc" to 1.0)))
        org.junit.Assert.assertTrue(CarFrame.reverse(mapOf("gear" to -1.0)))
        org.junit.Assert.assertTrue(CarFrame.state(mapOf("gear" to -1.0), false, false).lamps.reverse)
    }
}
