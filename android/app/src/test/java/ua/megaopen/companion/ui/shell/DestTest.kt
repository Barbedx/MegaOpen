package ua.megaopen.companion.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DestTest {
    @Test fun sections() {
        assertEquals(Dest.Overview, Dest.parse("overview"))
        assertEquals(Dest.Car, Dest.parse("car"))
        assertEquals(Dest.Settings(null), Dest.parse("settings"))
        assertEquals(Dest.Service(null), Dest.parse("service"))
    }

    @Test fun pages() {
        assertEquals(Dest.Settings(SettingsPage.Updates), Dest.parse("settings/updates"))
        assertEquals(Dest.Settings(SettingsPage.CarLook), Dest.parse("settings/car-look"))
        assertEquals(Dest.Settings(SettingsPage.Permissions), Dest.parse("settings/permissions"))
        assertEquals(Dest.Settings(SettingsPage.ShareRoute), Dest.parse("settings/share-route"))
        assertEquals("settings/share-route", Dest.Settings(SettingsPage.ShareRoute).path)
        assertEquals(Dest.Service(ServicePage.Manual), Dest.parse("service/manual"))
        assertEquals(Dest.Service(ServicePage.TestAlerts), Dest.parse("service/test-alerts"))
    }

    @Test fun forgiving() {
        assertEquals(Dest.Settings(SettingsPage.Updates), Dest.parse("  /Settings/Updates/ "))
        // a known section with an unknown page lands on the section
        assertEquals(Dest.Settings(null), Dest.parse("settings/nope"))
        // a page under overview or car is ignored
        assertEquals(Dest.Car, Dest.parse("car/whatever"))
        // an unknown sub-page lands on its parent; a sub-page id alone is no page
        assertEquals(Dest.Settings(SettingsPage.Graphics), Dest.parse("settings/graphics/nope"))
        assertEquals(Dest.Settings(null), Dest.parse("settings/manual"))
        assertEquals(Dest.Settings(SettingsPage.Updates), Dest.parse("settings/updates/more"))
    }

    @Test fun graphicsAddresses() {
        assertEquals(Dest.Settings(SettingsPage.Graphics), Dest.parse("settings/graphics"))
        assertEquals(Dest.Settings(SettingsPage.GraphicsManual), Dest.parse("settings/graphics/manual"))
        assertEquals(Dest.Settings(SettingsPage.GraphicsManual), Dest.parse(" /Settings/Graphics/Manual/ "))
        assertEquals("settings/graphics/manual", Dest.Settings(SettingsPage.GraphicsManual).path)
        assertEquals(Dest.CarCompare, Dest.parse("car/compare"))
        assertEquals("car/compare", Dest.CarCompare.path)
        assertEquals(Section.Car, Dest.CarCompare.section)
    }

    @Test fun subPagesNameTheirParent() {
        for (p in SettingsPage.entries) p.parent?.let { parent ->
            assertEquals(parent.id, p.id.substringBeforeLast('/'))
            assertNull(parent.parent)
        }
        assertEquals(SettingsPage.Graphics, SettingsPage.GraphicsManual.parent)
    }

    @Test fun unknown() {
        assertNull(Dest.parse(null))
        assertNull(Dest.parse(""))
        assertNull(Dest.parse("  / "))
        assertNull(Dest.parse("home"))
    }

    @Test fun everyAddressRoundTrips() {
        val all = listOf(Dest.Overview, Dest.Car, Dest.CarCompare, Dest.CarMap, Dest.Game, Dest.Settings(), Dest.Service()) +
            SettingsPage.entries.map { Dest.Settings(it) } + ServicePage.entries.map { Dest.Service(it) }
        for (d in all) assertEquals(d.path, d, Dest.parse(d.path))
        assertEquals("settings/updates", Dest.Settings(SettingsPage.Updates).path)
    }

    @Test fun idsAreUnique() {
        assertEquals(SettingsPage.entries.size, SettingsPage.entries.map { it.id }.toSet().size)
        assertEquals(ServicePage.entries.size, ServicePage.entries.map { it.id }.toSet().size)
    }

    @Test fun sectionRoots() {
        for (s in Section.entries) assertEquals(s, Dest.of(s).section)
        assertEquals(Dest.Overview, Dest.START)
    }
}
