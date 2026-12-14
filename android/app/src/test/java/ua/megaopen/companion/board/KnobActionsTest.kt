package ua.megaopen.companion.board

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ua.megaopen.companion.link.Mo
import ua.megaopen.companion.ui.shell.Dest

class KnobActionsTest {
    private fun ev(knob: Int, kind: Int, action: Int) = Mo.KnobEv(knob, kind, 0, action, 0)

    @Test fun leftHoldTheBoardIgnoredOpensTheCar() {
        assertEquals(Dest.Car, KnobActions.screenFor(ev(Mo.KNOB_LEFT, Mo.KNOB_HOLD, 0)))
    }

    @Test fun whatTheBoardActedOnIsLeftToIt() {
        assertNull(KnobActions.screenFor(ev(Mo.KNOB_LEFT, Mo.KNOB_HOLD, 5)))
        assertNull(KnobActions.screenFor(ev(Mo.KNOB_RIGHT, Mo.KNOB_HOLD, 0)))
        assertNull(KnobActions.screenFor(ev(Mo.KNOB_LEFT, Mo.KNOB_CLICK, 0)))
        assertNull(KnobActions.screenFor(ev(Mo.KNOB_LEFT, Mo.KNOB_TURN, 0)))
    }

    @Test fun aBatchGivesItsFirstAsk() {
        val b = listOf(ev(0, Mo.KNOB_TURN, 1), ev(Mo.KNOB_LEFT, Mo.KNOB_HOLD, 0))
        assertEquals(Dest.Car, KnobActions.screenFor(b))
        assertNull(KnobActions.screenFor(listOf(ev(0, Mo.KNOB_TURN, 1))))
    }
}
