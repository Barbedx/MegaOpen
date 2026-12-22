package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq
import ua.megaopen.companion.link.Mo

/** The poller's queue: priorities, one request in flight, each client's pace, the holds. */
class PollSchedulerTest {
    /** A client with one request every [everyMs]; [got] the replies it was told. */
    private class Every(id: String, val everyMs: Long) : PollClient(id, 0x700) {
        val req = DiagReq(0x700, byteArrayOf(0x21, 0x01))
        var nextAt = 0L
        val got = ArrayList<DiagReply>()
        override val signals = emptyList<String>()
        override fun due(now: Long) = if (on && now >= nextAt) req else null
        override fun done(req: DiagReq, r: DiagReply, now: Long, sig: SigSink) { got += r; nextAt = now + everyMs }
        override fun reset(now: Long) { nextAt = now }
    }

    private val sink = SigSink { _, _ -> }
    private fun on(vararg cs: PollClient) = cs.onEach { it.configure(true, null, 0, sink) }.toList()
    private val ok = DiagReply.Ok(byteArrayOf(0x61, 0x01), 0x760)

    @Test fun theFirstClientWithOneDueGoesFirst() {
        val (a, b) = on(Every("a", 1000), Every("b", 1000)).map { it as Every }
        val s = PollScheduler(listOf(a, b))
        assertSame(a, s.next(0)!!.client)
        s.done(ok, 10, sink)
        assertSame(b, s.next(10)!!.client)
        s.done(ok, 20, sink)
        assertNull(s.next(20))
        // a is due again first, though b waited as long
        assertSame(a, s.next(1010)!!.client)
    }

    @Test fun oneRequestInFlight() {
        val (a, b) = on(Every("a", 0), Every("b", 0)).map { it as Every }
        val s = PollScheduler(listOf(a, b))
        assertTrue(s.next(0) != null)
        assertTrue(s.busy)
        assertNull(s.next(0))
        assertNull(s.next(5000))
        s.done(ok, 5000, sink)
        assertFalse(s.busy)
        assertEquals(1, a.got.size)
        assertTrue(s.next(5000) != null)
    }

    @Test fun eachClientAtItsOwnPace() {
        val (fast, slow) = on(Every("fast", 300), Every("slow", 1000)).map { it as Every }
        val s = PollScheduler(listOf(slow, fast))
        val sent = ArrayList<String>()
        var t = 0L
        while (t < 3000) {
            s.next(t)?.let { sent += it.client.id; s.done(ok, t, sink) }
            t += 10
        }
        assertEquals(3, sent.count { it == "slow" })
        assertEquals(10, sent.count { it == "fast" })
    }

    @Test fun busyHoldsTheQueueAndTheSameRequestComesAgain() {
        val a = on(Every("a", 1000)).single() as Every
        val s = PollScheduler(listOf(a))
        val p = s.next(0)!!
        s.done(DiagReply.Refused(Mo.OBD_BUSY, "obd_busy"), 0, sink)
        assertTrue(a.got.isEmpty())
        assertEquals("obd_busy", s.held)
        assertNull(s.next(PollScheduler.HOLD_BUSY_MS - 1))
        assertSame(p.req, s.next(PollScheduler.HOLD_BUSY_MS)!!.req)
    }

    @Test fun aRefusalShowsOnItsClientUntilAnswered() {
        val (a, b) = on(Every("a", 1000), Every("b", 1000)).map { it as Every }
        val s = PollScheduler(listOf(a, b))
        s.next(0)
        s.done(DiagReply.Refused(Mo.OBD_OFF, "obd_off"), 0, sink)
        assertTrue(a.got.isEmpty())
        assertEquals("refused", a.state)
        assertEquals("obd_off", a.view(0).why)
        assertEquals("idle", b.state)
        assertNull(b.view(0).why)
        // answered: live again, no code
        assertSame(a, s.next(PollScheduler.HOLD_OFF_MS)!!.client)
        s.done(ok, PollScheduler.HOLD_OFF_MS, sink)
        assertNull(a.view(PollScheduler.HOLD_OFF_MS).why)
        // busy is a moment, not a refusal to show
        val c = on(Every("c", 1000)).single() as Every
        val s2 = PollScheduler(listOf(c))
        s2.next(0)
        s2.done(DiagReply.Refused(Mo.OBD_BUSY, "obd_busy"), 0, sink)
        assertEquals("idle", c.state)
    }

    @Test fun theAdapterOffOrNoLinkHoldLonger() {
        assertEquals(PollScheduler.HOLD_OFF_MS, PollScheduler.holdFor(DiagReply.Refused(Mo.OBD_OFF, "obd_off")))
        assertEquals(PollScheduler.HOLD_BUS_MS, PollScheduler.holdFor(DiagReply.Refused(Mo.OBD_QUIET, "obd_quiet")))
        assertEquals(PollScheduler.HOLD_BUS_MS, PollScheduler.holdFor(DiagReply.Refused(Mo.OBD_KEY_OFF, "obd_key_off")))
        assertEquals("obd_key_off", Mo.obdName(Mo.OBD_KEY_OFF))
        assertEquals(PollScheduler.HOLD_LOST_MS, PollScheduler.holdFor(DiagReply.Lost("no_link")))
        assertEquals(PollScheduler.HOLD_OFF_MS, PollScheduler.holdFor(DiagReply.Refused(Mo.NO_CAP, "mo_no_cap")))
        // a refusal of this request (the pair table, never, the tier) is the client's to judge
        assertEquals(0L, PollScheduler.holdFor(DiagReply.Refused(Mo.OBD_ADDR, "obd_addr")))
        assertEquals(0L, PollScheduler.holdFor(DiagReply.Timeout))
        assertEquals(0L, PollScheduler.holdFor(DiagReply.Negative(0x12)))
    }

    @Test fun aRefusalOfTheRequestGoesToItsClient() {
        val a = on(Every("a", 1000)).single() as Every
        val s = PollScheduler(listOf(a))
        s.next(0)
        s.done(DiagReply.Refused(Mo.OBD_NEVER, "obd_never"), 0, sink)
        assertEquals(1, a.got.size)
    }

    @Test fun resetDropsTheOneInFlightAndStartsEveryClientOver() {
        val a = on(Every("a", 100_000)).single() as Every
        val s = PollScheduler(listOf(a))
        s.next(0)
        s.reset(50)
        assertFalse(s.busy)
        assertTrue(s.next(50) != null)
    }

    @Test fun anOffClientIsNeverAsked() {
        val a = Every("a", 0)
        val s = PollScheduler(listOf(a))
        assertNull(s.next(0))
    }

    /**
     * The real clients at the owner's shortest engine pace (150 ms): the climate still reads on
     * its own pace (every 5 s) and every request is answered before the next one goes.
     */
    /** The engine watch's start window (50 ms, rpm 0): the climate's 21 C1 still lands every 5 s. */
    @Test fun aClimateReadLandsOnItsPaceBesideTheStartWindow() {
        val engine = EngineWatchClient { ua.megaopen.companion.ddt.DdtAsset.ecu("S3000_A791_Can_1_X84").reads }
        engine.rpm = { 0.0 }
        val climate = ClimateClient(DdtAsset::climate).also { it.session = false }
        engine.configure(true, 150L, 0, sink)
        climate.configure(true, 5_000L, 0, sink)
        val s = PollScheduler(listOf(engine, IndicatorsClient(DdtAsset::uch), climate))
        val c1At = ArrayList<Long>()
        var engines = 0
        var t = 0L
        while (t < 60_000) {
            val p = s.next(t)
            if (p == null) { t += 5; continue }
            if (p.client === engine) engines++
            if (p.req == ClimateClient.C1) c1At += t
            t += 40
            val r = if (p.req === EngineSession.OPEN) DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                    else if (p.req === EngineSession.TP) DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                    else if (p.client === engine) DiagReply.Ok(byteArrayOf(0x61, p.req.bytes[1]) + ByteArray(40), 0x7E8)
                    else DiagReply.Ok(byteArrayOf(0x61, 0xC1.toByte()) + ByteArray(10), 0x764)
            s.done(r, t, sink)
        }
        assertTrue("climate reads: $c1At", c1At.size >= 11)
        for (k in 1 until c1At.size) assertTrue("gap ${c1At[k] - c1At[k - 1]}", c1At[k] - c1At[k - 1] <= 5_200)
        assertTrue("engine reads $engines in 60 s", engines >= 600)
    }

    @Test fun aClimateReadLandsOnItsPaceBesideA150MsEngineWatch() {
        val engine = EngineWatchClient { ua.megaopen.companion.ddt.DdtAsset.ecu("S3000_A791_Can_1_X84").reads }
        val climate = ClimateClient(DdtAsset::climate).also { it.session = false }
        engine.configure(true, 150L, 0, sink)
        climate.configure(true, 5_000L, 0, sink)
        val s = PollScheduler(listOf(engine, IndicatorsClient(DdtAsset::uch), climate))
        val c1At = ArrayList<Long>()
        var engines = 0
        var t = 0L
        while (t < 60_000) {
            val p = s.next(t)
            if (p == null) { t += 50; continue }                     // the poller's idle step
            assertTrue(s.busy)
            assertNull(s.next(t))                                    // nothing more while it is out
            if (p.client === engine) engines++
            if (p.req == ClimateClient.C1) c1At += t
            t += 40                                                  // every ECU answers in 40 ms
            val r = if (p.req === EngineSession.OPEN) DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                    else if (p.req === EngineSession.TP) DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                    else if (p.client === engine) DiagReply.Ok(byteArrayOf(0x61, p.req.bytes[1]) + ByteArray(40), 0x7E8)
                    else DiagReply.Ok(byteArrayOf(0x61, 0xC1.toByte()) + ByteArray(10), 0x764)
            s.done(r, t, sink)
        }
        assertTrue("climate reads: $c1At", c1At.size >= 11)
        for (i in 1 until c1At.size) assertTrue("gap ${c1At[i] - c1At[i - 1]}", c1At[i] - c1At[i - 1] <= 5_000 + 300)
        assertTrue("engine reads: $engines", engines > 200)
    }
}
