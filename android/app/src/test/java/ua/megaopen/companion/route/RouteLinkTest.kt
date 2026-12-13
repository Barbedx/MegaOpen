package ua.megaopen.companion.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteLinkTest {
    private fun ok(text: String): Destination {
        val r = RouteLink.parse(text)
        assertTrue("$text -> $r", r is Parsed.Ok)
        return (r as Parsed.Ok).dest
    }

    private fun point(d: Destination, lat: Double, lng: Double) {
        assertEquals(lat, d.lat!!, 1e-6)
        assertEquals(lng, d.lng!!, 1e-6)
    }

    private fun unknown(text: String, why: Why) {
        val r = RouteLink.parse(text)
        assertTrue("$text -> $r", r is Parsed.Unknown)
        assertEquals(text, why, (r as Parsed.Unknown).why)
    }

    // --- Google Maps

    @Test fun googleQCoordinates() {
        val d = ok("https://maps.google.com/maps?q=50.4501,30.5234")
        point(d, 50.4501, 30.5234)
        assertNull(d.query)
        assertEquals(Source.Google, d.source)
    }

    @Test fun googleQText() {
        val d = ok("https://maps.google.com/?q=Eiffel+Tower,+Paris")
        assertEquals("Eiffel Tower, Paris", d.query)
        assertTrue(!d.hasPoint)
    }

    @Test fun googleQLocPrefixAndOtherTld() {
        point(ok("https://maps.google.com.ua/maps?q=loc:48.8584,2.2945"), 48.8584, 2.2945)
        point(ok("https://www.google.de/maps?q=48.8584%2C2.2945"), 48.8584, 2.2945)
    }

    @Test fun googleDaddrWinsOverQ() {
        val d = ok("https://maps.google.com/maps?saddr=Current+Location&daddr=49.8441,24.0262&q=elsewhere")
        point(d, 49.8441, 24.0262)
        assertEquals("Lviv Opera", ok("http://maps.google.com/maps?daddr=Lviv+Opera").query)
        // several stops: the last one
        assertEquals("Lviv", ok("https://maps.google.com/maps?daddr=Kyiv+to:Lviv").query)
    }

    @Test fun googleApiLinks() {
        point(ok("https://www.google.com/maps/dir/?api=1&destination=50.4501%2C30.5234&travelmode=driving"), 50.4501, 30.5234)
        assertEquals("Eiffel Tower", ok("https://www.google.com/maps/search/?api=1&query=Eiffel%20Tower").query)
    }

    @Test fun googlePlaceUsesThePlacesOwnPoint() {
        val d = ok("https://www.google.com/maps/place/Eiffel+Tower/@48.8583701,2.2919064,17z/data=!3m1!4b1!4m6!3m5!1s0x47e66e2964e34e2d:0x8ddca9ee380ef7e0!8m2!3d48.8583701!4d2.2944813!16zL20vMDJqODE")
        point(d, 48.8583701, 2.2944813)   // !3d!4d, not the viewport's @
        assertEquals("Eiffel Tower", d.query)
    }

    @Test fun googlePlaceWithoutDataTakesTheViewport() {
        val d = ok("https://www.google.com/maps/place/Maidan+Nezalezhnosti/@50.4501,30.5234,16z")
        point(d, 50.4501, 30.5234)
        assertEquals("Maidan Nezalezhnosti", d.query)
    }

    @Test fun googlePlaceCyrillicName() {
        val d = ok("https://www.google.com/maps/place/%D0%9C%D0%B0%D0%B9%D0%B4%D0%B0%D0%BD/@50.4501,30.5234,16z")
        assertEquals("Майдан", d.query)
    }

    @Test fun googlePlaceWithCoordinatesAsName() {
        val d = ok("https://www.google.com/maps/place/50.4501,30.5234/@50.4501,30.5234,17z")
        point(d, 50.4501, 30.5234)
        assertNull(d.query)
    }

    @Test fun googleDirTakesTheLastStopNotTheViewport() {
        val d = ok("https://www.google.com/maps/dir/Kyiv/Lviv+Opera/@49.9,27.2,8z/data=!3m1!4b1!4m13!4m12!1m5!1m1!1s0x0:0x0!2m2!1d30.5234!2d50.4501!1m5!1m1!1s0x0:0x0!2m2!1d24.0262!2d49.8441")
        point(d, 49.8441, 24.0262)
        assertEquals("Lviv Opera", d.query)
        val e = ok("https://www.google.com/maps/dir/50.45,30.52/48.8584,2.2945/@49,10,5z")
        point(e, 48.8584, 2.2945)
        // no data: the words alone
        val f = ok("https://www.google.com/maps/dir/Kyiv/Eiffel+Tower/@49,10,5z")
        assertEquals("Eiffel Tower", f.query)
        assertTrue(!f.hasPoint)
    }

    @Test fun googleSearchAndBareViewport() {
        assertEquals("coffee near Maidan", ok("https://www.google.com/maps/search/coffee+near+Maidan/@50.45,30.52,15z").query)
        point(ok("https://www.google.com/maps/search/50.4501,+30.5234"), 50.4501, 30.5234)
        point(ok("https://www.google.com/maps/@50.4501,30.5234,15z"), 50.4501, 30.5234)
    }

    @Test fun googleShortLinksNeedAResolve() {
        assertEquals(Parsed.Short("https://maps.app.goo.gl/AbCdEf123?g_st=ic"), RouteLink.parse("https://maps.app.goo.gl/AbCdEf123?g_st=ic"))
        assertEquals(Parsed.Short("https://goo.gl/maps/AbCdEf123"), RouteLink.parse("https://goo.gl/maps/AbCdEf123"))
    }

    @Test fun googleConsentPageIsUnwrapped() {
        val d = ok("https://consent.google.com/ml?continue=https://www.google.com/maps/place/Eiffel%2BTower/@48.8584,2.2945,17z&gl=UA&hl=uk")
        point(d, 48.8584, 2.2945)
    }

    @Test fun googleMapsHomeHasNoPlace() {
        unknown("https://www.google.com/maps", Why.NoPlace)
        // google.com without /maps is not a map
        unknown("https://www.google.com/search?q=50.45,30.52", Why.UnknownSite)
    }

    @Test fun googleIosScheme() {
        point(ok("comgooglemaps://?daddr=50.4501,30.5234&directionsmode=driving"), 50.4501, 30.5234)
    }

    // --- Waze

    @Test fun wazeLl() {
        val d = ok("https://waze.com/ul?ll=50.4501%2C30.5234&navigate=yes&zoom=17")
        point(d, 50.4501, 30.5234)
        assertEquals(Source.Waze, d.source)
        point(ok("https://www.waze.com/ul?ll=48.8584,2.2945&navigate=yes"), 48.8584, 2.2945)
    }

    @Test fun wazeQ() {
        assertEquals("Lviv Opera", ok("https://waze.com/ul?q=Lviv%20Opera&navigate=yes").query)
        point(ok("https://waze.com/ul?q=49.8441,24.0262"), 49.8441, 24.0262)
    }

    @Test fun wazeLiveMapAndGeohash() {
        point(ok("https://www.waze.com/live-map/directions?to=ll.50.4501%2C30.5234"), 50.4501, 30.5234)
        // "u0" … a geohash in Paris: the cell's centre is within ~20 m of the tower at 8 characters
        val d = ok("https://waze.com/ul/hu09tunqu")
        assertEquals(48.8584, d.lat!!, 0.001)
        assertEquals(2.2945, d.lng!!, 0.001)
    }

    @Test fun wazeScheme() {
        point(ok("waze://?ll=50.4501,30.5234&navigate=yes"), 50.4501, 30.5234)
    }

    @Test fun wazeWithoutPlace() {
        unknown("https://www.waze.com/live-map/directions?to=place.ChIJabc", Why.NoPlace)
    }

    // --- Apple Maps

    @Test fun appleDaddrAndLl() {
        val d = ok("https://maps.apple.com/?daddr=50.4501,30.5234&dirflg=d")
        point(d, 50.4501, 30.5234)
        assertEquals(Source.Apple, d.source)
        assertEquals("Eiffel Tower", ok("http://maps.apple.com/?daddr=Eiffel+Tower").query)
        val l = ok("https://maps.apple.com/?ll=48.8584,2.2945&q=Eiffel%20Tower")
        point(l, 48.8584, 2.2945)
        assertEquals("Eiffel Tower", l.query)
    }

    @Test fun appleQAddressAndNewForms() {
        assertEquals("Lviv Opera", ok("https://maps.apple.com/?q=Lviv+Opera").query)
        assertEquals("Svobody Ave 28, Lviv", ok("https://maps.apple.com/?address=Svobody%20Ave%2028,%20Lviv&auid=1&ll=&lsp=9902&q=Lviv%20Opera").query)
        val p = ok("https://maps.apple.com/place?coordinate=49.8441,24.0262&name=Lviv%20Opera")
        point(p, 49.8441, 24.0262)
        assertEquals("Lviv Opera", p.query)
        point(ok("https://maps.apple.com/directions?destination=49.8441,24.0262&mode=driving"), 49.8441, 24.0262)
        assertEquals(Parsed.Short("https://maps.apple/p/AbC.dEf"), RouteLink.parse("https://maps.apple/p/AbC.dEf"))
    }

    @Test fun appleShareTextAroundTheLink() {
        val d = ok("Lviv Opera\nSvobody Ave 28, Lviv, Ukraine\nhttps://maps.apple.com/?ll=49.8441,24.0262&q=Lviv%20Opera")
        point(d, 49.8441, 24.0262)
    }

    @Test fun appleWithoutPlace() {
        unknown("https://maps.apple.com/", Why.NoPlace)
    }

    // --- geo: and plain coordinates

    @Test fun geoUris() {
        point(ok("geo:50.4501,30.5234"), 50.4501, 30.5234)
        point(ok("geo:50.4501,30.5234;u=35"), 50.4501, 30.5234)
        val l = ok("geo:0,0?q=48.8584,2.2945(Eiffel Tower)")
        point(l, 48.8584, 2.2945)
        assertEquals("Eiffel Tower", l.query)
        val q = ok("geo:0,0?q=Lviv+Opera")
        assertEquals("Lviv Opera", q.query)
        assertTrue(!q.hasPoint)
        assertEquals(Source.Geo, q.source)
        unknown("geo:0,0", Why.NoPlace)
    }

    @Test fun plainCoordinates() {
        val d = ok("50.4501, 30.5234")
        point(d, 50.4501, 30.5234)
        assertEquals(Source.Coords, d.source)
        point(ok("-33.8568,151.2153"), -33.8568, 151.2153)
        point(ok("Meet here: 48.8584 2.2945 please"), 48.8584, 2.2945)
    }

    @Test fun outOfRangeOrIntegerNumbersAreNotAPlace() {
        unknown("95.1, 30.5", Why.NotALink)
        unknown("Meet at 10,5", Why.NotALink)
        unknown("0.0, 0.0", Why.NotALink)
    }

    // --- not understood

    @Test fun notUnderstood() {
        unknown("", Why.Empty)
        unknown("   \n", Why.Empty)
        unknown("see you at the opera", Why.NotALink)
        unknown("https://example.com/maps?q=50.45,30.52", Why.UnknownSite)
        val r = RouteLink.parse("https://example.com/x?secret=1") as Parsed.Unknown
        assertEquals("example.com", r.detail)   // the host only, never the query
    }

    @Test fun theFirstLinkWithAPlaceWins() {
        point(ok("look https://example.com/a then https://waze.com/ul?ll=50.4501,30.5234"), 50.4501, 30.5234)
        point(ok("(https://maps.google.com/?q=50.4501,30.5234)."), 50.4501, 30.5234)
    }

    // --- short links through a resolver

    @Test fun shortLinkResolvedOnce() {
        val hops = mutableListOf<String>()
        val r = RouteLink.read("https://maps.app.goo.gl/AbC") { u ->
            hops += u
            "https://www.google.com/maps/place/Lviv+Opera/@49.8441,24.0262,17z"
        }
        assertEquals(listOf("https://maps.app.goo.gl/AbC"), hops)
        point((r as Parsed.Ok).dest, 49.8441, 24.0262)
    }

    @Test fun shortLinkThroughTheConsentPage() {
        val map = mapOf(
            "https://maps.app.goo.gl/AbC" to "https://maps.app.goo.gl/AbC?g_st=i",
            "https://maps.app.goo.gl/AbC?g_st=i" to "https://consent.google.com/ml?continue=https://maps.google.com/maps?q%3D48.8584,2.2945&gl=UA",
        )
        val r = RouteLink.read("https://maps.app.goo.gl/AbC", Resolver { map[it] })
        point((r as Parsed.Ok).dest, 48.8584, 2.2945)
    }

    @Test fun shortLinkFailures() {
        assertEquals(Parsed.Unknown(Why.ResolveFailed, "https://goo.gl/maps/x"), RouteLink.read("https://goo.gl/maps/x") { null })
        assertEquals(Parsed.Unknown(Why.ResolveFailed, "https://goo.gl/maps/x"),
            RouteLink.read("https://goo.gl/maps/x") { throw java.io.IOException("timeout") })
        // a loop stops after MAX_HOPS
        assertTrue(RouteLink.read("https://maps.app.goo.gl/a") { "https://maps.app.goo.gl/a" } is Parsed.Unknown)
        // a redirect somewhere else
        assertEquals(Parsed.Unknown(Why.UnknownSite, "example.com"), RouteLink.read("https://maps.app.goo.gl/a") { "https://example.com/" })
    }

    @Test fun aFullLinkNeverCallsTheResolver() {
        val r = RouteLink.read("https://waze.com/ul?ll=50.4501,30.5234") { throw AssertionError("no network for a full link") }
        assertTrue(r is Parsed.Ok)
    }

    // --- helpers

    @Test fun destinationText() {
        assertEquals("50.4501,30.5234 \"Maidan\"", Destination(50.4501, 30.5234, "Maidan", Source.Google).text())
        assertEquals("\"Lviv\"", Destination(null, null, "Lviv", Source.Waze).text())
        assertEquals("48.858371", RouteLink.fmt(48.8583712))
        assertEquals("2", RouteLink.fmt(2.0))
    }

    @Test fun geohashDecodes() {
        val p = RouteLink.geohash("u09tunq")!!
        assertEquals(48.858, p.first, 0.01)
        assertEquals(2.294, p.second, 0.01)
        assertNull(RouteLink.geohash("u0a"))       // too short
        assertNull(RouteLink.geohash("u09tunqa"))  // 'a' is not in the alphabet
    }
}
