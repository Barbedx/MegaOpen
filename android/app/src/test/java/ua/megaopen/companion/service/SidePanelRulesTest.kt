package ua.megaopen.companion.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.itpms.ItpmsAuto
import ua.megaopen.companion.itpms.ItpmsAuto.State.LOW
import ua.megaopen.companion.itpms.ItpmsAuto.State.OK
import ua.megaopen.companion.itpms.ItpmsAuto.State.WATCH
import ua.megaopen.companion.service.SidePanelRules.Tyres.Kind

class SidePanelRulesTest {
    @Test fun sideFromTheSetting() {
        assertEquals(PanelSide.LEFT, SidePanelRules.side("left"))
        assertEquals(PanelSide.RIGHT, SidePanelRules.side("right"))
        assertNull(SidePanelRules.side("off"))
        assertNull(SidePanelRules.side(""))
    }

    @Test fun shownOnlyWithASidePermissionAndNoCarScreen() {
        assertTrue(SidePanelRules.shown(PanelSide.LEFT, allowed = true, carScreen = false))
        assertFalse(SidePanelRules.shown(null, allowed = true, carScreen = false))
        assertFalse(SidePanelRules.shown(PanelSide.RIGHT, allowed = false, carScreen = false))
        assertFalse(SidePanelRules.shown(PanelSide.RIGHT, allowed = true, carScreen = true))
    }

    @Test fun aThirdByDefaultAHalfAsAnOption() {
        assertEquals(426, SidePanelRules.width(1280, 3))
        assertEquals(640, SidePanelRules.width(1280, 2))
        assertEquals(426, SidePanelRules.width(1280, 0))   // anything else: a third
        assertEquals(666, SidePanelRules.width(2000, 3))
    }

    private fun view(vararg s: ItpmsAuto.State, learned: Double = 1.0) =
        ItpmsAuto.View(s.toList(), List(4) { null }, learned, 100.0)

    @Test fun tyresWorstWins() {
        assertEquals(Kind.NONE, SidePanelRules.tyres(null).kind)
        assertEquals(SidePanelRules.Tyres(Kind.LEARNING, pct = 42), SidePanelRules.tyres(view(OK, OK, OK, OK, learned = 0.42)))
        assertEquals(Kind.OK, SidePanelRules.tyres(view(OK, OK, OK, OK)).kind)
        assertEquals(SidePanelRules.Tyres(Kind.WATCH, wheels = listOf(1, 3)), SidePanelRules.tyres(view(OK, WATCH, OK, WATCH)))
        assertEquals(SidePanelRules.Tyres(Kind.LOW, wheels = listOf(2)), SidePanelRules.tyres(view(OK, WATCH, LOW, OK)))
    }
}
