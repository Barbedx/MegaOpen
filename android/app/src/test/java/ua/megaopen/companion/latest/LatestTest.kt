package ua.megaopen.companion.latest

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.gps.GpsTrack
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The board's page in the logs repository (#449): the values with where and when they came
 * from, the drive's journal with links to its point on the map and its raw logs, the map
 * itself as GeoJSON GitHub draws, and the charts.
 */
class LatestTest {
    private val t0 = 1_765_800_000_000L
    private val texts = Texts(uk = true)
    private val words = mapOf("k.sig.batt_v" to "Напруга акумулятора", "k.sig.rpm" to "Оберти", "k.sig.mil" to "Лампа Check Engine")
    private val render = Render(texts, words)

    /** The board's own reply shape (src/net/WebUiMap.cpp putLive / putMeta). */
    private val map = JSONObject("""
        {"send":true,"uart":true,"rows":[],
         "sigs":[[12.41,800,"c",1,0,1,"A 0x354"],[null,null,"o",0,0,1,""],[850,200,"c",1,0,1,"A 0x186"],[1,5000,"r",0,0,1,"A diag 0x7E0"],[99,null,"k",0,0,0,""]],
         "ruleStats":{"fired":0,"shown":0,"dropped":0},
         "meta":[["batt_v","V",2,0,9,"0","16",""],["speed","km/h",0,0,0,"0","655",""],["rpm","rpm",0,0,0,"0","8000",""],["mil","0-3",0,0,9,"0","3",""],["radar_fl","",0,0,5,"0","9",""]]}
    """.trimIndent())

    @Test fun signalsZipMetaWithLive() {
        val s = Snap.sigs(map)
        assertEquals(5, s.size)
        assertEquals(Snap.Sig("batt_v", "V", 2, false, 9, 12.41, 800, 'c', true, "A 0x354"), s[0])
        assertNull(s[1].value)
        assertEquals('r', s[3].src)
        assertFalse(s[4].car)
    }

    @Test fun diagCodes() {
        val d = Snap.diag(JSONObject("""{"state":"done","dtc":[{"code":"P0300","status":32,"name":"misfire"}]}"""))
        assertEquals("done", d.state)
        assertEquals(listOf(Snap.Dtc("P0300", "misfire", 32)), d.dtc)
    }

    @Test fun aDriveStartsOnTheEngineAndEndsStandingOrWithoutTheBoard() {
        val w = TripWatch()
        assertEquals(TripWatch.Step.None, w.step(t0, mapOf("rpm" to 0.0, "speed" to 0.0)))
        assertEquals(TripWatch.Step.Start, w.step(t0 + 2000, mapOf("rpm" to 800.0)))
        assertEquals(TripWatch.Step.None, w.step(t0 + 4000, mapOf("rpm" to 0.0, "speed" to 0.0)))   // a stall is not the end
        assertEquals(TripWatch.Step.None, w.step(t0 + 4000 + TripWatch.STILL_MS - 1, mapOf("rpm" to 0.0)))
        assertEquals(TripWatch.Step.End, w.step(t0 + 4000 + TripWatch.STILL_MS, mapOf("rpm" to 0.0)))
        assertEquals(TripWatch.Step.Start, w.step(t0 + 1_000_000, mapOf("speed" to 20.0)))
        assertEquals(TripWatch.Step.None, w.step(t0 + 1_002_000, null))
        assertEquals(TripWatch.Step.End, w.step(t0 + 1_002_000 + TripWatch.GONE_MS, null))
    }

    @Test fun theTableShowsNoOilLevelAsADash() {
        fun oil(v: Double?) = Snap.Sig("oil_level", "0-15", 0, false, 9, v, 100, 'c', true, "A 0x715")
        assertEquals(listOf("—", "—", "0", "8"), listOf(null, 15.0, 0.0, 8.0).map { render.value(oil(it)) })
        assertEquals("15", render.value(oil(15.0).copy(name = "ac_pressure")))                // the oil's rule only
        val row = render.latest(Render.Page("mo-4580", t0, listOf(oil(15.0)), null, null, emptyList())).lines().single { "`oil_level`" in it }
        assertTrue(row, "| **—** |" in row)
    }

    @Test fun anOilLevelNotGivenIsNoLevelChange() {
        val w = EventWatch(render::label, texts)
        assertTrue(w.values(t0, mapOf("oil_level" to 2.0)).isEmpty())
        assertTrue(w.values(t0 + 2000, mapOf("oil_level" to 15.0)).isEmpty())
        assertTrue(w.values(t0 + 4000, mapOf("oil_level" to 2.0)).isEmpty())
        assertEquals(listOf(Trip.Kind.Level), w.values(t0 + 6000, mapOf("oil_level" to 1.0)).map { it.kind })
    }

    @Test fun theJournalSeesLampsLevelsDipsAndCodes() {
        val w = EventWatch(render::label, texts)
        assertTrue(w.values(t0, mapOf("mil" to 0.0, "oil_level" to 7.0, "fuel_level" to 20.0, "batt_v" to 12.6)).isEmpty())
        val lit = w.values(t0 + 2000, mapOf("mil" to 1.0, "batt_v" to 11.2))
        assertEquals(listOf(Trip.Kind.Warning), lit.map { it.kind })
        assertEquals("Лампа Check Engine", lit[0].text)
        assertTrue(w.values(t0 + 4000, mapOf("batt_v" to 10.9)).isEmpty())                 // still in the dip
        val back = w.values(t0 + 6000, mapOf("mil" to 0.0, "batt_v" to 12.3, "oil_level" to 6.0, "fuel_level" to 45.0))
        assertEquals(setOf(Trip.Kind.WarningOff, Trip.Kind.VoltageDip, Trip.Kind.Level), back.map { it.kind }.toSet())
        val dip = back.single { it.kind == Trip.Kind.VoltageDip }
        assertEquals(t0 + 2000, dip.t)                                                       // when it began
        assertTrue(dip.text, dip.text.contains("10.90 V") && dip.text.contains("4 с"))

        // codes: each change of any block's (the poller's CodeTrack) is a line with the block and the read before
        val rec = ua.megaopen.companion.diag.poll.CodeTrack.Rec("5013", "wheel sensor", listOf(0xE1), true)
        val on = w.code(ua.megaopen.companion.diag.poll.CodeTrack.Event(t0 + 60_000, "blk_abs", rec, ua.megaopen.companion.diag.poll.CodeTrack.Kind.Appeared, t0), "ABS")
        assertEquals(Trip.Kind.DtcOn, on.kind)
        assertEquals(t0 + 60_000, on.t)
        assertTrue(on.text, on.text.startsWith("ABS. ") && on.text.contains("5013 (wheel sensor)") && on.text.contains("E1"))
        val off = w.code(ua.megaopen.companion.diag.poll.CodeTrack.Event(t0 + 90_000, "blk_abs", rec.copy(present = false), ua.megaopen.companion.diag.poll.CodeTrack.Kind.Stored, t0 + 60_000), "ABS")
        assertEquals(Trip.Kind.DtcOff, off.kind)
    }

    @Test fun aRefuelIsTheTanksMinuteNotItsSlosh() {
        val w = EventWatch(render::label, texts)
        var t = t0
        val sloshing = listOf(48.0, 53.0, 50.0, 57.0, 51.0, 46.0)          // mo-4580 2026-12-16, driving
        val out = ArrayList<Trip.Event>()
        repeat(200) { i -> out += w.values(t, mapOf("fuel_level" to sloshing[i % sloshing.size], "speed" to 50.0)); t += 2000 }
        assertTrue(out.toString(), out.none { it.kind == Trip.Kind.Refuel })
        repeat(60) { out += w.values(t, mapOf("fuel_level" to 20.0, "speed" to 0.0)); t += 2000 }   // the tank low, standing
        repeat(60) { out += w.values(t, mapOf("fuel_level" to 45.0, "speed" to 0.0)); t += 2000 }   // filled
        assertEquals(1, out.count { it.kind == Trip.Kind.Refuel })
    }

    private fun drive(): Trip {
        val tr = Trip(t0, boot = 2151, huDevice = "hu-abc123", huRun = "run-20251215-140000")
        for (i in 0 until 60) {
            val t = t0 + i * 2000L
            tr.samples += Trip.Sample(t, mapOf("speed" to i.toDouble(), "rpm" to 800.0 + i * 20, "batt_v" to 14.0))
            tr.track += GpsTrack.Fix(t, 50.45 + i * 0.0001, 30.52, acc = 5f, spd = i / 3.6f)
        }
        tr.events += Trip.Event(t0, Trip.Kind.Start, texts.tripStart())
        tr.events += Trip.Event(t0 + 50_000, Trip.Kind.VoltageDip, texts.dip(11.1, 3))
        tr.endMs = t0 + 118_000
        tr.events += Trip.Event(tr.endMs, Trip.Kind.End, texts.tripEnd(tr.km(), 1))
        return tr
    }

    private fun features(text: String) = JSONObject(text).getJSONArray("features").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    @Test fun theMapsAreGeoJson() {
        val tr = drive()
        val track = features(render.geojson(tr))
        val route = track[0].getJSONObject("geometry")
        assertEquals("LineString", route.getString("type"))
        assertEquals(60, route.getJSONArray("coordinates").length())
        // a point every 10 s with the values, then each event with its time and text
        val values = track.filter { it.getJSONObject("properties").has("rpm") }
        assertEquals(12, values.size)
        assertEquals(Render.clock(t0), values[0].getJSONObject("properties").getString("time"))
        val ev = track.filter { it.getJSONObject("properties").has("event") }
        assertEquals(tr.events.map { it.text }, ev.map { it.getJSONObject("properties").getString("event") })
        assertEquals("#cf222e", ev[1].getJSONObject("properties").getString("marker-color"))   // the dip: red
        // the events' map: the route and the events alone (each its own pin)
        val only = features(render.geojson(tr, values = false))
        assertEquals(1 + tr.events.size, only.size)
        assertTrue(only.none { it.getJSONObject("properties").has("rpm") })
    }

    @Test fun noGpsNoMapNoBrokenLinks() {
        val tr = drive().apply { track.clear() }
        assertEquals(0, JSONObject(render.geojson(tr)).getJSONArray("features").length())
        val md = render.latest(Render.Page("mo-4580", t0 + 120_000, Snap.sigs(map), null, tr, emptyList()))
        assertFalse(md.contains("track.geojson"))
    }

    @Test fun latestHasTheDriveTheCodesTheJournalAndEveryValue() {
        val tr = drive()
        val past = listOf(Trip.Summary("trip-x", "trips/2025-12/trip-x", t0 - 86_400_000, t0 - 86_400_000 + 1_800_000, 21.4, 2))
        val md = render.latest(Render.Page("mo-4580", t0 + 120_000, Snap.sigs(map),
            Snap.Diag("done", listOf(Snap.Dtc("P0300", "misfire", 0x20))), tr, past))
        val d = tr.dir
        assertTrue(md.contains("[карта]($d/track.geojson)"))
        assertTrue(md.contains("[сторінка поїздки]($d/README.md)"))
        assertTrue(md.contains("[лог плати](boot-02151/)"))
        assertTrue(md.contains("[лог апки](../hu-abc123/2025-12-15/run-20251215-140000/)"))
        assertTrue(md.contains("![Графіки поїздки]($d/charts.svg)"))
        assertTrue(md.contains("| **P0300** | misfire | 0x20 |"))
        // the journal newest first, the dip bold with its point on the map
        val end = md.indexOf("Кінець поїздки"); val dip = md.indexOf("Провал напруги"); val start = md.indexOf("- `" + Render.clock(t0) + "` Початок")
        assertTrue(end in 0 until dip && dip < start)
        assertTrue(md.contains("**Провал напруги до 11.10 V, 3 с** · [на карті]($d/events.geojson) · [лог](boot-02151/)"))
        assertTrue(md.contains("[карта]($d/track.geojson) ([лише події]($d/events.geojson))"))
        assertTrue(md.contains("[${Render.stamp(t0 - 86_400_000)}](trips/2025-12/trip-x/README.md) · 30 хв · 21.4 км · 2 ⚑"))
        // values: the car's with one, grouped, with where and when
        assertTrue(md.contains("### Акумулятор і бортмережа"))
        assertTrue(md.contains("| Напруга акумулятора <sub>`batt_v`</sub> | **12.41 V** | ${Render.clock(t0 + 120_000 - 800)} (0 с тому) | кадр CAN · `A 0x354` |"))
        assertTrue(md.contains("| Лампа Check Engine <sub>`mil`</sub> | **1** |"))           // a range is no unit
        assertTrue(md.contains("діагностика · `A diag 0x7E0`"))
        assertFalse(md.contains("`speed`"))                                                    // no value
        assertFalse(md.contains("radar_fl"))                                                   // the head unit's only
    }

    /** #471: the machine's block, the file's last line, for Home Assistant. */
    @Test fun latestEndsWithTheBodysStateForHomeAssistant() {
        fun sig(name: String, v: Double?) = Snap.Sig(name, "", 0, false, 0, v, 100, 'c', true, "")
        val sigs = listOf(sig("locked", 3.0), sig("door_fl", 0.0), sig("door_fr", 1.0), sig("door_rl", 0.0), sig("door_rr", 0.0),
            sig("boot", 0.0), sig("key_on", 0.0), sig("key_acc", 1.0), sig("batt_v", 12.4375))
        val md = render.latest(Render.Page("mo-4580", t0, sigs, null, null, emptyList()))
        val last = md.trimEnd().lines().last()
        val t = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.ROOT).format(java.util.Date(t0))
        assertEquals("""<!-- mo-state {"t":"$t","locked":3,"doors":[0,1,0,0],"boot":0,"key":1,"batt_v":12.44} -->""", last)
        val j = JSONObject(last.removePrefix("<!-- mo-state ").removeSuffix(" -->"))
        assertEquals(3, j.getInt("locked"))
        // nothing known: nulls, not zeros (Home Assistant must not read "unlocked" from no data)
        assertEquals("""<!-- mo-state {"t":"$t","locked":null,"doors":[null,null,null,null],"boot":null,"key":null,"batt_v":null} -->""",
            render.state(t0, emptyList()))
        assertEquals(2, JSONObject(render.state(t0, listOf(sig("key_on", 1.0), sig("key_acc", 1.0))).removePrefix("<!-- mo-state ").removeSuffix(" -->")).getInt("key"))
    }

    /** #471: a change of the lock, a door, the boot or the key sends the page ~10 s later, once. */
    @Test fun theBodysChangesSendThePageAfterTenSeconds() {
        val w = LatestPublisher.BodyWatch()
        val parked = mapOf("locked" to 0.0, "door_fl" to 0.0, "key_on" to 0.0, "key_acc" to 1.0, "speed" to 0.0)
        assertFalse(w.step(0, parked))                                    // the first sample only learns
        assertFalse(w.step(2_000, parked + ("speed" to 3.0)))             // not the body
        assertFalse(w.step(4_000, parked + ("door_fl" to 1.0)))           // the door opens: due at 14 s
        assertFalse(w.step(6_000, parked + ("key_acc" to 0.0)))           // goes with it
        assertFalse(w.step(8_000, null))                                  // no board: nothing changes
        assertFalse(w.step(12_000, parked + ("key_acc" to 0.0) + ("locked" to 3.0)))
        assertTrue(w.step(14_000, parked + ("key_acc" to 0.0) + ("locked" to 3.0)))
        assertFalse(w.step(16_000, parked + ("key_acc" to 0.0) + ("locked" to 3.0)))
        assertFalse(w.step(60_000, null))
        assertTrue(LatestPublisher.BodyWatch.BODY.all { it in LatestPublisher.NAMES })
    }

    @Test fun theCurrentCodesAreTheAppsAndTheStopFrameIsASnapshot() {
        // #467: cleared at 12:23:10, the board's stop-frame of 12:22:42 still held two codes
        val stop = Snap.Diag("done", listOf(Snap.Dtc("P0638", "throttle", 0x4E)))
        val clear = render.latest(Render.Page("mo-4580", t0 + 120_000, emptyList(), stop, null, emptyList(),
            Snap.Codes(t0 + 60_000, emptyList()), t0))
        val codes = clear.substringAfter("## Коди помилок").substringBefore("###")
        assertTrue(codes.contains("Немає (мотор, прочитано о ${Render.clock(t0 + 60_000)})"))
        assertFalse(codes.contains("P0638"))
        assertTrue(clear.contains("### Стоп-кадр двигуна ${Render.stamp(t0)}: знімок того моменту, не поточні коди"))
        assertTrue(clear.contains("| **P0638** | throttle | 0x4E |"))
        val now = render.latest(Render.Page("mo-4580", t0, emptyList(), null, null, emptyList(),
            Snap.Codes(t0, listOf(Snap.Dtc("0638", "DF079 THROTTLE", 0))), null))
        assertTrue(now.contains("| **0638** | DF079 THROTTLE |"))
        // every code with its state, one with no name too, and the other blocks' (#554)
        val all = render.latest(Render.Page("mo-4580", t0, emptyList(), null, null, emptyList(),
            Snap.Codes(t0, listOf(Snap.Dtc("2502", "Alternateur", 0x6E, note = "Мотор заглушено"), Snap.Dtc("F00D", "", 0x4E))), null,
            otherCodes = mapOf("blk_upc" to Snap.Codes(t0, listOf(Snap.Dtc("920F", "NOT a default", 0x47))), "blk_uch" to Snap.Codes(t0, emptyList()))))
        assertTrue(all.contains("| **2502** | Alternateur. Мотор заглушено | є зараз (0x6E) |"))
        assertTrue(all.contains("| **F00D** | назви в базі нема | збережений (0x4E) |"))
        assertTrue(all.contains("blk_upc, прочитано о ${Render.clock(t0)}:"))
        assertTrue(all.contains("| **920F** | NOT a default | збережений (0x47) |"))
        assertFalse(all.contains("blk_uch"))
        assertTrue(render.latest(Render.Page("mo-4580", t0, emptyList(), null, null, emptyList())).contains("Апка ще не читала коди мотора"))
    }

    @Test fun aDrivesOwnPageLinksUpToTheBoardsFolder() {
        val tr = drive()
        val md = render.tripPage(Render.Page("mo-4580", t0 + 120_000, emptyList(), null, tr, emptyList()))
        assertTrue(md.contains("[карта](track.geojson)"))
        assertTrue(md.contains("[лог плати](../../../boot-02151/)"))
        assertTrue(md.contains("[лог апки](../../../../hu-abc123/"))
        assertFalse(md.contains("README.md"))
    }

    @Test fun theChartsAreOneWellFormedSvg() {
        val svg = render.svg(drive())!!
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(svg.byteInputStream())
        assertEquals("svg", doc.documentElement.tagName)
        assertEquals(3, doc.getElementsByTagName("polyline").length)    // speed, rpm, batt_v
        assertNull(render.svg(Trip(t0, 0, "", "")))
    }

    @Test fun theIndexAndTheThinning() {
        val s = listOf(Trip.Summary("a", "trips/x/a", 1, 2, 3.5, 4))
        assertEquals(s, LatestPublisher.Index.decode(LatestPublisher.Index.encode(s)))
        val l = (0 until 10).map { Trip.Sample(it.toLong(), emptyMap()) }.toMutableList()
        LatestPublisher.thin(l)
        assertEquals(listOf(0L, 2L, 4L, 5L, 6L, 7L, 8L, 9L), l.map { it.t })
    }

    @Test fun units() {
        assertEquals("°C", Render.unit("C"))
        assertEquals("", Render.unit("0-15"))
        assertEquals("", Render.unit("-5..5"))
        assertEquals("km/h", Render.unit("km/h"))
    }
}
