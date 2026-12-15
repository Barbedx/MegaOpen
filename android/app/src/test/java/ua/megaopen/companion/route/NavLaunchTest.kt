package ua.megaopen.companion.route

import org.junit.Assert.assertEquals
import org.junit.Test
import ua.megaopen.companion.route.NavLaunch.GMAPS
import ua.megaopen.companion.route.NavLaunch.WAZE

class NavLaunchTest {
    private val pt = Destination(50.4501, 30.5234, "Maidan", Source.Google)
    private val q = Destination(null, null, "Lviv Opera, Svobody Ave 28", Source.Waze)

    private fun order(choice: NavApp, installed: Set<String>) = NavLaunch.plan(choice, installed, pt).map { it.app }

    // Task #410 (the owner, 2026-12-15): Waze first, Google Maps when Waze is missing.
    @Test fun autoTakesWazeThenGoogleThenGeo() {
        assertEquals(listOf(NavApp.Waze, NavApp.Google, NavApp.Geo), order(NavApp.Auto, setOf(GMAPS, WAZE)))
        assertEquals(listOf(NavApp.Waze, NavApp.Geo), order(NavApp.Auto, setOf(WAZE)))
        assertEquals(listOf(NavApp.Google, NavApp.Geo), order(NavApp.Auto, setOf(GMAPS)))
        assertEquals(listOf(NavApp.Geo), order(NavApp.Auto, emptySet()))
    }

    @Test fun skippedNamesTheMissingAppsInOrder() {
        assertEquals(listOf(NavApp.Waze), NavLaunch.skipped(NavApp.Auto, setOf(GMAPS)))
        assertEquals(listOf(NavApp.Waze, NavApp.Google), NavLaunch.skipped(NavApp.Auto, emptySet()))
        assertEquals(emptyList<NavApp>(), NavLaunch.skipped(NavApp.Auto, setOf(GMAPS, WAZE)))
        assertEquals(listOf(NavApp.Google), NavLaunch.skipped(NavApp.Google, setOf(WAZE)))
        assertEquals(listOf(NavApp.Google, NavApp.Waze), NavLaunch.skipped(NavApp.Google, emptySet()))
        assertEquals(emptyList<NavApp>(), NavLaunch.skipped(NavApp.Geo, emptySet()))
    }

    @Test fun theChosenAppGoesFirst() {
        assertEquals(listOf(NavApp.Waze, NavApp.Google, NavApp.Geo), order(NavApp.Waze, setOf(GMAPS, WAZE)))
        assertEquals(listOf(NavApp.Google, NavApp.Waze, NavApp.Geo), order(NavApp.Google, setOf(GMAPS, WAZE)))
        assertEquals(listOf(NavApp.Google, NavApp.Geo), order(NavApp.Google, setOf(GMAPS)))
    }

    @Test fun aChosenAppThatIsMissingFallsBack() {
        assertEquals(listOf(NavApp.Google, NavApp.Geo), order(NavApp.Waze, setOf(GMAPS)))
        assertEquals(listOf(NavApp.Geo), order(NavApp.Google, emptySet()))
    }

    @Test fun geoChosenIsGeoAlone() {
        assertEquals(listOf(NavApp.Geo), order(NavApp.Geo, setOf(GMAPS, WAZE)))
    }

    @Test fun namedAppsGoByPackage() {
        val p = NavLaunch.plan(NavApp.Auto, setOf(GMAPS, WAZE), pt)
        assertEquals(listOf(WAZE, GMAPS, null), p.map { it.pkg })
    }

    @Test fun uris() {
        assertEquals("google.navigation:q=50.4501,30.5234", NavLaunch.uri(NavApp.Google, pt))
        assertEquals("https://waze.com/ul?ll=50.4501,30.5234&navigate=yes", NavLaunch.uri(NavApp.Waze, pt))
        assertEquals("geo:50.4501,30.5234?q=50.4501,30.5234(Maidan)", NavLaunch.uri(NavApp.Geo, pt))
        assertEquals("geo:50.4501,30.5234?q=50.4501,30.5234", NavLaunch.uri(NavApp.Geo, pt.copy(query = null)))
        assertEquals("google.navigation:q=Lviv%20Opera%2C%20Svobody%20Ave%2028", NavLaunch.uri(NavApp.Google, q))
        assertEquals("https://waze.com/ul?q=Lviv%20Opera%2C%20Svobody%20Ave%2028&navigate=yes", NavLaunch.uri(NavApp.Waze, q))
        assertEquals("geo:0,0?q=Lviv%20Opera%2C%20Svobody%20Ave%2028", NavLaunch.uri(NavApp.Geo, q))
        assertEquals("geo:0,0?q=%D0%9C%D0%B0%D0%B9%D0%B4%D0%B0%D0%BD", NavLaunch.uri(NavApp.Geo, q.copy(query = "Майдан")))
    }

    @Test fun keys() {
        for (a in NavApp.entries) assertEquals(a, NavApp.of(a.key))
        assertEquals(NavApp.Auto, NavApp.of(null))
        assertEquals(NavApp.Auto, NavApp.of("carplay"))
    }
}
