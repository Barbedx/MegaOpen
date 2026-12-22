package ua.megaopen.companion.latest

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.diag.poll.MisfireWatch
import ua.megaopen.companion.gps.GpsTrack

/**
 * Misfires and the ECU's MIL in the drive's journal (task #452): each detection a line and a
 * pin with its data, the lamp's blinking counted for the drive from the board's counts (as on
 * 2026-12-16: twice, ~15 s each, at idle), the lamp test of each start left out.
 */
class EngineJournalTest {
    private val t0 = 1_765_900_000_000L
    private val texts = Texts(uk = true)
    private fun diag(mil: String, blinks: Int, ms: Long) = Snap.Diag("idle", emptyList(), mil, blinks, ms)

    @Test fun aMisfireIsALineAndAPinWithItsData() {
        val tr = Trip(t0, 2155, "", "")
        val j = EngineJournal(texts)
        val e = MisfireWatch.Event(t0 + 5000, 1, 1, 2, MisfireWatch.Ctx(760, 300, 78))
        val ev = j.misfire(tr, e, 2155)
        tr.events += ev
        tr.events += j.misfire(tr, e.copy(atMs = t0 + 9000, nTrip = 2), 2155)
        assertEquals(listOf(2, 0, 0, 0), tr.misfires.toList())
        assertEquals(mapOf<String, Any?>("type" to "misfire", "at" to t0 + 5000, "cyl" to 1, "n_trip" to 1, "per_min" to 2,
            "rpm" to 760, "map_mb" to 300, "coolant_c" to 78, "boot" to 2155L), ev.props)
        assertTrue(ev.text, ev.text.startsWith("Пропуск запалювання, циліндр 1 (1 за поїздку, 2 за хвилину, 760 об/хв"))
        // on the map: the pin carries the same fields
        tr.track += GpsTrack.Fix(t0 + 5000, 50.45, 30.52)
        val feats = JSONObject(Geo.render(tr, values = false)).getJSONArray("features")
        val pin = feats.getJSONObject(1).getJSONObject("properties")
        assertEquals("misfire", pin.getString("type"))
        assertEquals(1, pin.getInt("cyl"))
        assertEquals(300, pin.getInt("map_mb"))
        assertEquals("#cf222e", pin.getString("marker-color"))
    }

    @Test fun theLampsBlinkingIsCountedForTheDrive() {
        val tr = Trip(t0, 2155, "", "")
        val j = EngineJournal(texts)
        j.start()
        // the board's counts this boot: one blink before the drive began
        assertTrue(j.diag(tr, t0, diag("off", 1, 14_000), 2155).isEmpty())
        assertTrue(j.diag(tr, t0 + 4000, diag("lamp test", 1, 14_000), 2155).isEmpty())     // a restart's lamp test
        assertTrue(j.diag(tr, t0 + 8000, diag("off", 1, 14_000), 2155).isEmpty())
        val lit = j.diag(tr, t0 + 12_000, diag("blinking", 2, 14_000), 2155)
        assertEquals("blinking", lit.single().props["to"])
        assertTrue(Render.loud(lit.single()))
        j.diag(tr, t0 + 20_000, diag("blinking", 2, 14_000), 2155)
        assertEquals(1, tr.milBlinks)
        assertEquals(8_000L, tr.milBlinkMs)                                              // the blink going on, by the app's clock
        val out = j.diag(tr, t0 + 28_000, diag("off", 2, 30_000), 2155)
        assertEquals("off", out.single().props["to"])
        assertEquals(16_000L, tr.milBlinkMs)                                             // the board's total less the drive's start
        assertTrue(out.single().text.contains("блимала 1×, 16 с"))
        // a board restart: its counts from 0
        j.diag(tr, t0 + 40_000, diag("off", 0, 0), 2155)
        j.diag(tr, t0 + 44_000, diag("blinking", 1, 0), 2155)
        j.diag(tr, t0 + 60_000, diag("off", 1, 15_000), 2155)
        assertEquals(1, tr.milBlinks)                                                    // the restart began the drive's count again (the board's are gone)
    }

    @Test fun thePageSaysMisfiresByCylinderAndTheBlinks() {
        val tr = Trip(t0, 2155, "", "").apply {
            misfires[0] = 3; misfires[2] = 1; milBlinks = 2; milBlinkMs = 31_000; endMs = t0 + 600_000
        }
        val md = Render(texts, emptyMap()).latest(Render.Page("mo-4580", t0 + 600_000, emptyList(), null, tr, emptyList()))
        assertTrue(md, md.contains("**Пропуски 1/2/3/4:** 3/0/1/0 · **Check Injection блимала:** 2× (31 с)"))
        // what the count is, beside it, in both languages (MisfireWatch.LIMIT)
        assertTrue(md, md.contains("<sub>Пропуски 1/2/3/4: виявлення, а не кожен пропуск"))
        val en = Render(Texts(uk = false), emptyMap()).latest(Render.Page("mo-4580", t0 + 600_000, emptyList(), null, tr, emptyList()))
        assertTrue(en, en.contains("<sub>Misfires 1/2/3/4: " + MisfireWatch.LIMIT + "</sub>"))
        // what the drive's polling recorded: a table, a source that gave nothing in bold
        val cov = ua.megaopen.companion.diag.poll.Coverage().also {
            it.start(t0); it.sources(listOf(Triple("engine_watch", "7E0", true), Triple("blk_roof", "74B", true)))
            it.asked("engine_watch", "7E0", ua.megaopen.companion.diag.DiagReply.Ok(byteArrayOf(0x61), 0), t0 + 1000)
            it.asked("engine_watch", "7E0", ua.megaopen.companion.diag.DiagReply.Ok(byteArrayOf(0x61), 0), t0 + 1250)
            it.asked("blk_roof", "74B", ua.megaopen.companion.diag.DiagReply.Timeout, t0 + 2000)
        }.report(t0 + 5000)
        val withCov = Render(texts, emptyMap()).latest(Render.Page("mo-4580", t0 + 600_000, emptyList(), null, tr, emptyList(), coverage = cov,
            source = { id -> texts.source(id, "Дах") }))
        assertTrue(withCov, withCov.contains("## Що записано") && withCov.contains("| Мотор: параметри | 2 / 2 | 4.00 |"))
        assertTrue(withCov, withCov.contains("| Дах: коди помилок | **жодної відповіді** / 1 | | | | блок мовчав |") && withCov.contains("**не записано**"))
        val none = Render(texts, emptyMap()).latest(Render.Page("mo-4580", t0, emptyList(), null, Trip(t0, 1, "", ""), emptyList()))
        assertTrue(none.contains("**Check Injection блимала:** не читалось"))
    }

    @Test fun theBoardsDiagCarriesTheLamp() {
        val d = Snap.diag(JSONObject("""{"state":"idle","dtc":[],"mil":"blinking","milBlinks":2,"milBlinkMs":15900}"""))
        assertEquals(Snap.Diag("idle", emptyList(), "blinking", 2, 15_900), d)
    }
}
