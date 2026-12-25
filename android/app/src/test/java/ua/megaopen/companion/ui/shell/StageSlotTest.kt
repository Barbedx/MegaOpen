package ua.megaopen.companion.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StageSlotTest {
    private val rail = OverviewLayout.Rail
    private val bar = OverviewLayout.Bar

    @Test fun overviewBesideOnRailUnderOnBar() {
        assertEquals(StageSlot.Side(StageSlot.OVERVIEW_SIDE, atStart = true), StageSlot.of(Dest.Overview, rail))
        // owner 2026-12-12: in portrait the scene fills the area, the cards lie over it
        assertEquals(StageSlot.Under, StageSlot.of(Dest.Overview, bar))
    }

    @Test fun carIsFullEitherWay() {
        assertEquals(StageSlot.Full, StageSlot.of(Dest.Car, rail))
        assertEquals(StageSlot.Full, StageSlot.of(Dest.Car, bar))
    }

    @Test fun carLookHasTheScene() {
        val d = Dest.Settings(SettingsPage.CarLook)
        assertEquals(StageSlot.Side(StageSlot.LOOK_SIDE, atStart = false), StageSlot.of(d, rail))
        assertEquals(StageSlot.Top(StageSlot.LOOK_TOP), StageSlot.of(d, bar))
    }

    /** The graphics pages show the live preview where car look does (surface side). */
    @Test fun graphicsPagesHaveTheScene() {
        for (p in listOf(SettingsPage.Graphics, SettingsPage.GraphicsManual)) {
            val d = Dest.Settings(p)
            assertEquals(StageSlot.Side(StageSlot.LOOK_SIDE, atStart = false), StageSlot.of(d, rail))
            assertEquals(StageSlot.Top(StageSlot.LOOK_TOP), StageSlot.of(d, bar))
        }
    }

    /** Compare draws its own tiles: the shell's scene stands still there. */
    @Test fun compareHasNoStage() {
        assertEquals(StageSlot.None, StageSlot.of(Dest.CarMap, rail))
        assertEquals(StageSlot.None, StageSlot.of(Dest.CarCompare, rail))
        assertEquals(StageSlot.None, StageSlot.of(Dest.CarCompare, bar))
        assertEquals(StageSlot.None, StageSlot.of(Dest.Game, rail))
    }

    @Test fun manualHasTheSceneOnTop() {
        val d = Dest.Service(ServicePage.Manual)
        assertTrue(StageSlot.of(d, rail) is StageSlot.Top)
        assertTrue(StageSlot.of(d, bar) is StageSlot.Top)
    }

    @Test fun everyOtherPageHasNone() {
        for (l in OverviewLayout.entries) {
            assertEquals(StageSlot.None, StageSlot.of(Dest.Settings(), l))
            assertEquals(StageSlot.None, StageSlot.of(Dest.Service(), l))
            for (p in SettingsPage.entries) if (p !in WITH_SCENE) assertEquals(p.id, StageSlot.None, StageSlot.of(Dest.Settings(p), l))
            for (p in ServicePage.entries) if (p != ServicePage.Manual) assertEquals(p.id, StageSlot.None, StageSlot.of(Dest.Service(p), l))
        }
    }

    private companion object {
        val WITH_SCENE = setOf(SettingsPage.CarLook, SettingsPage.Graphics, SettingsPage.GraphicsManual)
    }

    @Test fun fractionsLeaveRoomForTheScreen() {
        for (f in listOf(StageSlot.OVERVIEW_SIDE, StageSlot.LOOK_SIDE, StageSlot.LOOK_TOP, StageSlot.MANUAL_TOP, StageSlot.MANUAL_TOP_TALL))
            assertTrue("$f", f > 0.2f && f < 0.8f)
    }
}
