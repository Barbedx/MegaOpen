package ua.megaopen.companion.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Test

class OverviewLayoutTest {
    @Test fun headUnitLandscapeIsRail() {
        assertEquals(OverviewLayout.Rail, OverviewLayout.of(1280, 720))
        assertEquals(OverviewLayout.Rail, OverviewLayout.of(960, 600))
        assertEquals(OverviewLayout.Rail, OverviewLayout.of(600, 400))
    }

    @Test fun portraitIsBar() {
        assertEquals(OverviewLayout.Bar, OverviewLayout.of(800, 1280))
        assertEquals(OverviewLayout.Bar, OverviewLayout.of(360, 640))
    }

    @Test fun squareAndNarrowLandscapeAreBar() {
        assertEquals(OverviewLayout.Bar, OverviewLayout.of(700, 700))
        assertEquals(OverviewLayout.Bar, OverviewLayout.of(599, 300))
    }
}
