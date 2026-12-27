package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.diag.DiagReply

/** The misfires by cylinder from `21 A6`, with the engine's state, counted for the trip and the minute. */
class MisfireWatchTest {
    private val engine = DdtAsset.ecu("S3000_A791_Can_1_X84")
    private val a6 = DdtAsset.req(engine, "21A6")
    private val a0 = DdtAsset.req(engine, "21A0")

    /** mo-4580, 2026-12-16 16:10:00 (boot 2155, RenScan's read): warm idle, no misfire flag. */
    private val a6Real = DdtAsset.bytes("61A6A2000200A2000100FFEE06EB06E600001810A90C5A13000000000000470029000000000000")
    private val a0Real = DdtAsset.bytes("61A0B4BE500CBA0B030002F00000003D305C0303110000000000")

    /** [a6Real] with the cylinder flags of byte 4 (DDT bit offset from the MSB: cylinder 1 = 0x80). */
    private fun a6With(vararg cyl: Int): ByteArray = a6Real.copyOf().also { b ->
        var x = b[3].toInt() and 0x0F
        for (c in cyl) x = x or (0x80 shr (c - 1))
        b[3] = x.toByte()
    }

    @Test fun theCarsOwnReplyHasNoMisfireAndItsEngineState() {
        val w = MisfireWatch()
        val ctx = MisfireWatch.ctxOf(DdtDecode.decode(a0Real, a0).associateBy { it.item.name })
        assertEquals(MisfireWatch.Ctx(rpm = ctx.rpm, mapMb = ctx.mapMb, coolantC = ctx.coolantC), ctx)
        assertTrue("$ctx", ctx.rpm!! in 700..800)                          // idle
        assertTrue("$ctx", ctx.mapMb!! in 250..350)                       // ~300 mbar
        assertTrue("$ctx", ctx.coolantC!! in 70..85)                      // warm
        assertTrue(w.take(DdtDecode.decode(a6Real, a6), 0, ctx).isEmpty())
        assertEquals(listOf(0, 0, 0, 0), w.counts)
        // the four flags are the DDT's «Détection Misfire cylindre 1..4», byte 4
        val names = DdtDecode.decode(a6Real, a6).mapNotNull { MisfireWatch.cylinderOf(it.item.name) }
        assertEquals(listOf(1, 2, 3, 4), names.sorted())
    }

    @Test fun aRisingFlagIsOneDetectionWithTheTripAndMinuteCounts() {
        val w = MisfireWatch().also { it.endTrip() }                    // a trip from the ignition: the flags known
        val ctx = MisfireWatch.Ctx(760, 300, 78)
        fun at(ms: Long, vararg cyl: Int) = w.take(DdtDecode.decode(a6With(*cyl), a6), ms, ctx)
        assertEquals(listOf(1), at(0, 1).map { it.cyl })
        assertTrue(at(200, 1).isEmpty())                                  // still up: the same detection
        assertTrue(at(400).isEmpty())                                     // down
        val e = at(10_000, 1).single()                                    // up again: the second
        assertEquals(2, e.nTrip)
        assertEquals(2, e.perMin)
        assertEquals("misfire: cylinder 1 (2 this trip, 2 in the last minute) at 760 rpm, MAP 300 mb, coolant 78 C", e.text())
        assertTrue(w.counts[0] == 2)
        at(10_200)
        val both = at(70_500, 1, 3)                                       // a minute on: the first has left the minute
        assertEquals(listOf(1, 3), both.map { it.cyl })
        assertEquals(3, both[0].nTrip)
        assertEquals(1, both[1].nTrip)
        assertEquals(2, both[1].perMin)                                   // 70.5 s twice; 10.0 s is out of the minute
        assertEquals(listOf(3, 0, 1, 0), w.counts)
        assertEquals("1: 3, 2: 0, 3: 1, 4: 0", w.summary())
        w.endTrip()
        assertEquals(listOf(0, 0, 0, 0), w.counts)
    }

    /**
     * DDT S3000_A791, `21 A6`: «Détection Misfire cylindre 1..4» at byte 4, bit offsets 0..3 from
     * the MSB (DdtDecode, big-endian: shift = 8 - offset - 1), so 0x80, 0x40, 0x20, 0x10; byte 27's
     * «Misfire cylindre N au GAZ» (offsets 1..4: 0x40..0x08) are the LPG's and count nothing.
     */
    @Test fun eachCylindersBitIsItsOwn() {
        fun fresh() = MisfireWatch().also { it.endTrip() }
        for (c in 1..4) {
            val w = fresh()
            val b = a6Real.copyOf().also { it[3] = (0x80 shr (c - 1)).toByte() }
            assertEquals("cylinder $c", listOf(c), w.take(DdtDecode.decode(b, a6), 0, MisfireWatch.Ctx()).map { it.cyl })
            val gas = a6Real.copyOf().also { it[26] = (0x40 shr (c - 1)).toByte() }
            assertTrue("gas $c", fresh().take(DdtDecode.decode(gas, a6), 0, MisfireWatch.Ctx()).isEmpty())
        }
        val all = a6Real.copyOf().also { it[3] = 0xF0.toByte() }
        assertEquals(listOf(1, 2, 3, 4), fresh().take(DdtDecode.decode(all, a6), 0, MisfireWatch.Ctx()).map { it.cyl })
    }

    /**
     * A flag still up in the ECU after an app restart or a USB reconnect is the one already counted:
     * the first read only learns it. One that rises after it counts.
     */
    @Test fun aFlagStillUpAfterARestartOrAReconnectIsNotCountedAgain() {
        var wall = 1_000_000L
        val mem = Mem()
        val w = MisfireWatch(mem) { wall }.also { it.endTrip() }
        assertEquals(1, w.take(DdtDecode.decode(a6With(1), a6), 0, MisfireWatch.Ctx()).size)
        wall += 60_000
        val again = MisfireWatch(mem) { wall }                           // the app restarted, the flag still up
        assertTrue(again.take(DdtDecode.decode(a6With(1), a6), 0, MisfireWatch.Ctx()).isEmpty())
        assertEquals(listOf(1, 0, 0, 0), again.counts)
        again.linkReset()                                                // a USB reconnect, still up
        assertTrue(again.take(DdtDecode.decode(a6With(1), a6), 100, MisfireWatch.Ctx()).isEmpty())
        assertTrue(again.take(DdtDecode.decode(a6With(1, 2), a6), 200, MisfireWatch.Ctx()).map { it.cyl } == listOf(2))
        again.take(DdtDecode.decode(a6Real, a6), 300, MisfireWatch.Ctx())
        assertEquals(2, again.take(DdtDecode.decode(a6With(1), a6), 400, MisfireWatch.Ctx()).single().nTrip)
        assertEquals(listOf(2, 1, 0, 0), again.counts)
    }

    /** A flag, not a counter: the trip's first detection says so in the log once; the rest do not. */
    @Test fun theFirstDetectionOfATripSaysItIsAFlagNotACount() {
        val w = MisfireWatch().also { it.endTrip() }
        val first = w.take(DdtDecode.decode(a6With(1), a6), 0, MisfireWatch.Ctx()).single()
        assertTrue(first.first)
        assertTrue(first.text(), first.text().endsWith("[" + MisfireWatch.LIMIT + "]"))
        w.take(DdtDecode.decode(a6Real, a6), 100, MisfireWatch.Ctx())
        val next = w.take(DdtDecode.decode(a6With(1), a6), 200, MisfireWatch.Ctx()).single()
        assertTrue(!next.first && !next.text().contains(MisfireWatch.LIMIT))
        assertTrue(MisfireWatch.LIMIT.contains("not every misfire"))
    }

    private class Mem(var text: String? = null) : MisfireWatch.Store {
        override fun load() = text
        override fun save(text: String) { this.text = text }
    }

    /** The trip is the ignition's: a USB reconnect and an app restart keep it; ten minutes gone or the ignition off end it. */
    @Test fun theTripSurvivesAReconnectAndARestartAndEndsWithTheIgnition() {
        var wall = 1_000_000L
        val mem = Mem()
        val w = MisfireWatch(mem) { wall }.also { it.endTrip() }
        w.take(DdtDecode.decode(a6With(1), a6), 0, MisfireWatch.Ctx())
        w.take(DdtDecode.decode(a6Real, a6), 100, MisfireWatch.Ctx())
        w.linkReset()                                                    // USB reconnect
        w.take(DdtDecode.decode(a6Real, a6), 150, MisfireWatch.Ctx())    // the first read after it: learnt
        w.take(DdtDecode.decode(a6With(1), a6), 200, MisfireWatch.Ctx())
        assertEquals(listOf(2, 0, 0, 0), w.counts)
        wall += 5 * 60_000                                               // the app restarted 5 min later
        val again = MisfireWatch(mem) { wall }
        assertEquals(listOf(2, 0, 0, 0), again.counts)
        again.take(DdtDecode.decode(a6Real, a6), 0, MisfireWatch.Ctx())
        assertEquals(3, again.take(DdtDecode.decode(a6With(1), a6), 10, MisfireWatch.Ctx()).single().nTrip)
        wall += MisfireWatch.TRIP_GAP_MS + 1                             // an app started much later: another trip
        assertEquals(listOf(0, 0, 0, 0), MisfireWatch(mem) { wall }.counts)
        // the ignition off (the board's silent bus for 30 s, as the Poller wires it) ends the trip
        val s = EngineSession()
        val trip = MisfireWatch().also { it.endTrip() }
        trip.take(DdtDecode.decode(a6With(2), a6), 0, MisfireWatch.Ctx())
        val climate = ClimateClient(DdtAsset::climate).also { it.session = false; it.configure(true, 5_000L, 0, SigSink { _, _ -> }) }
        val sched = PollScheduler(listOf(climate), onQuiet = { if (s.quiet(it)) trip.endTrip() })
        var t = 0L
        while (t < 20_000) {                                             // 20 s of a silent bus: not yet
            sched.next(t)?.let { sched.done(DiagReply.Refused(ua.megaopen.companion.link.Mo.OBD_QUIET, PollScheduler.QUIET), t, SigSink { _, _ -> }) }
            t += 100
        }
        assertEquals(listOf(0, 1, 0, 0), trip.counts)
        while (t < 35_000) {
            sched.next(t)?.let { sched.done(DiagReply.Refused(ua.megaopen.companion.link.Mo.OBD_QUIET, PollScheduler.QUIET), t, SigSink { _, _ -> }) }
            t += 100
        }
        assertEquals(listOf(0, 0, 0, 0), trip.counts)
    }

    /**
     * The S3000 of boot 2155 answers in ~3 ms (its 61 Ax whole within 3-4 ms of the request, every
     * Ax of the ring). The cycle counts from its start (owner 2026-12-17): A0/A1/A2 at 4 Hz
     * at the default 250 ms whether A6 comes every third cycle or every cycle, A6 and the rest in
     * the cycle's spare time. Modelled: 5 ms ECU + 30 ms link a read, 60 s; the start window
     * (the three alone) faster still.
     */
    @Test fun a0KeepsItsRateWhateverA6Does() {
        fun a0PerS(withA6: Boolean, hot: Boolean, rpm: Double?): Double {
            val reads = engine.reads.filter { withA6 || it.bytes != "21A6" }
            val w = EngineWatchClient(EngineSession()) { reads }.also { it.rpm = { rpm }; it.configure(true, 250L, 0, SigSink { _, _ -> }) }
            var t = 0L; var a0 = 0; var flip = false
            while (t < 60_000) {
                val q = w.due(t)
                if (q == null) { t += 5; continue }
                t += 35
                val r = when {
                    q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                    q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                    q.hex == "21A6" -> { flip = !flip; DiagReply.Ok(if (hot && flip) a6With(1) else a6Real, 0x7E8) }
                    else -> { if (q.hex == "21A0") a0++; DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(40), 0x7E8) }
                }
                w.done(q, r, t, SigSink { _, _ -> })
            }
            return a0 / 60.0
        }
        for (rpm in listOf<Double?>(null, 0.0)) {                        // the interval, the start window
            val none = a0PerS(false, false, rpm)
            val third = a0PerS(true, false, rpm)
            val every = a0PerS(true, true, rpm)
            val where = if (rpm == null) "interval" else "start window"
            for ((what, x) in listOf("without A6" to none, "A6 every 3rd cycle" to third, "A6 every cycle" to every))
                assertTrue("$where: A0 $x/s, $what", x >= 3.95)
            if (rpm == null) assertEquals("$where: A0 $none/s vs $every/s", none, every, 0.05)   // A6 takes spare time only
        }
    }

    /** The times [MisfireWatch.LIMIT] names: A6's mean gap at 250 ms a cycle, the same model of a read (35 ms). */
    @Test fun theLimitsTimesAreTheWatchs() {
        fun gapMs(hot: Boolean, rpm: Double?): Double {
            val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.rpm = { rpm }; it.configure(true, 250L, 0, SigSink { _, _ -> }) }
            var t = 0L; var n = 0; var flip = false
            while (t < 50_000) {
                val q = w.due(t)
                if (q == null) { t += 5; continue }
                t += 35
                val r = when {
                    q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                    q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                    q.hex == "21A6" -> { n++; flip = !flip; DiagReply.Ok(if (hot && flip) a6With(1) else a6Real, 0x7E8) }
                    else -> DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(40), 0x7E8)
                }
                w.done(q, r, t, SigSink { _, _ -> })
            }
            return 50_000.0 / n
        }
        assertEquals("the interval", 750.0, gapMs(false, null), 60.0)
        assertEquals("after a misfire", 250.0, gapMs(true, null), 30.0)
        assertEquals("the start window", 500.0, gapMs(false, 0.0), 100.0)
        for (s in listOf("~0.75 s", "~0.25 s for a minute", "~0.5 s at the start")) assertTrue(s, MisfireWatch.LIMIT.contains(s))
    }

    /** A6 every third cycle; after a detection every cycle for a minute, then every third again. */
    @Test fun a6IsReadEveryThirdCycleAndEveryCycleAfterAMisfire() {
        val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.configure(true, 250L, 0, SigSink { _, _ -> }) }
        val events = ArrayList<MisfireWatch.Event>()
        w.onMisfire = { events += it }
        val asked = ArrayList<Pair<Long, String>>()
        var t = 0L; var misfireOnce = true
        while (t < 120_000) {
            val q = w.due(t)
            if (q == null) { t += 10; continue }
            t += 35
            val r = when {
                q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                q.hex == "21A0" -> DiagReply.Ok(a0Real, 0x7E8)
                q.hex == "21A6" -> DiagReply.Ok(if (t > 30_000 && misfireOnce) { misfireOnce = false; a6With(1) } else a6Real, 0x7E8)
                else -> DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(40), 0x7E8)
            }
            asked += t to q.hex
            w.done(q, r, t, SigSink { _, _ -> })
        }
        assertEquals(1, events.size)
        val hit = events.single().atMs
        fun a6Share(from: Long, to: Long): Double {
            val a0 = asked.count { it.first in from until to && it.second == "21A0" }
            val a6 = asked.count { it.first in from until to && it.second == "21A6" }
            return a6.toDouble() / a0
        }
        assertEquals(1.0 / 3, a6Share(0, 30_000), 0.05)                  // before: every third cycle
        assertEquals(1.0, a6Share(hit + 1_000, hit + 59_000), 0.05)       // the minute after: every cycle
        assertEquals(1.0 / 3, a6Share(hit + 62_000, 120_000), 0.06)       // then every third again
        assertTrue(events.single().ctx.rpm!! in 700..800)
    }
}
