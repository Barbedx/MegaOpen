package ua.megaopen.companion.journal

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.car.gfx.GfxUpload
import java.util.TimeZone

class JournalTest {
    private val kyiv = TimeZone.getTimeZone("Europe/Kyiv")
    // 2026-12-14 20:42:15 in Kyiv (UTC+2)
    private val at = 1_797_273_735_000L

    @Test fun idAndPathFitTheBoardsCheck() {
        val id = Journal.id(Kind.Refuel, at, kyiv)
        assertEquals("20261214-204215_refuel", id)
        val p = Journal.path(Entry(id, Kind.Refuel, at, Status.Confirmed, rev = 2))
        assertEquals("journal/2026-12/20261214-204215_refuel_r2.json", p)
        // src/net/Cloud.h upPathCheck: two segments of [A-Za-z0-9_.-], at most 63 characters
        assertTrue(p.length <= 63)
        assertTrue(Regex("journal/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+\\.json").matches(p))
        assertTrue(Journal.path(Entry(Journal.id(Kind.Service, at, kyiv), Kind.Service, at, rev = 999)).length <= 63)
    }

    @Test fun theUploadIsOneLineOfJson() {
        val e = Entry(Journal.id(Kind.Refuel, at, kyiv), Kind.Refuel, at, Status.Confirmed, auto = true, odoKm = 123456,
            parkedS = 360, fuel = Span(30.0, 55.0), range = Span(null, 520.0), litres = 25.0, pricePerL = 52.49, rev = 1)
        val s = Journal.upload(e, kyiv)
        assertFalse(s.contains('\n'))
        val o = JSONObject(s)
        assertEquals("refuel", o.getString("kind"))
        assertEquals("2026-12-14T20:42:15+02:00", o.getString("at"))
        assertEquals(123456L, o.getLong("odo_km"))
        assertEquals(1312.25, o.getDouble("total"), 0.001)
        assertEquals(30.0, o.getJSONArray("fuel_l").getDouble(0), 0.0)
        assertTrue(o.getJSONArray("range_km").isNull(0))
        assertFalse(o.has("deleted"))
        assertFalse(o.has("oil_ml"))
    }

    @Test fun oilAndServiceAndDeleted() {
        val oil = JSONObject(Journal.upload(Entry("20261214-204215_oil", Kind.Oil, at, Status.Confirmed, oilMl = 500, oil = Span(1.0, 3.0), rev = 1), kyiv))
        assertEquals(500, oil.getInt("oil_ml"))
        val svc = JSONObject(Journal.upload(Entry("20261214-204215_service", Kind.Service, at, Status.Deleted, service = Span(450.0, 30000.0), rev = 3), kyiv))
        assertTrue(svc.getBoolean("deleted"))
        assertEquals(30000.0, svc.getJSONArray("service_km").getDouble(1), 0.0)
    }

    @Test fun theFileRoundTrips() {
        val list = listOf(
            Entry("20261214-204215_refuel", Kind.Refuel, at, Status.Pending, auto = true, odoKm = 1, parkedS = 70, noise = true,
                fuel = Span(30.0, 36.0), litres = 6.0, note = "АЗС", rev = 0),
            Entry("20261201-080000_oil", Kind.Oil, at - 1_000_000, Status.Confirmed, oilMl = 300, rev = 2, sentRev = 1),
        )
        assertEquals(list, Journal.decode(Journal.encode(list)))
        assertEquals(emptyList<Entry>(), Journal.decode("{broken"))
        assertEquals(emptyList<Entry>(), Journal.decode(null))
    }

    @Test fun whatIsUnsent() {
        val e = Entry("20261214-204215_refuel", Kind.Refuel, at)
        assertFalse(e.unsent)                                         // pending: never sent
        assertTrue(e.copy(status = Status.Confirmed, rev = 1).unsent)
        assertFalse(e.copy(status = Status.Confirmed, rev = 1, sentRev = 1).unsent)
        assertTrue(e.copy(status = Status.Deleted, rev = 2, sentRev = 1).unsent)
    }

    @Test fun typedNumbers() {
        assertEquals(1.5, Journal.number("1,5")!!, 0.0)
        assertEquals(52.49, Journal.number(" 52.49 ")!!, 0.0)
        assertNull(Journal.number(""))
        assertNull(Journal.number("-3"))
        assertNull(Journal.number("abc"))
    }

    @Test fun anOldBoardKeepsTheEntry() {
        // 1.23.3 and older refuse journal/ with 400 cl_up_path: wait for an update, never drop
        assertEquals(GfxUpload.Queue.Outcome.Wait(GfxUpload.Why.OldBoard), CarJournal.outcome(400, "cl_up_path"))
        assertEquals(GfxUpload.Queue.Outcome.Done, CarJournal.outcome(202, "{}"))
        assertEquals(GfxUpload.Queue.Outcome.Wait(GfxUpload.Why.LogsOff), CarJournal.outcome(409, "cl_up_off"))
    }
}
