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

/**
 * The engine's stop read closely (#488), through the real scheduler and engine watch against a
 * small S3000: replies cut from the car's own (mo-4580 boot 2173, 2026-12-19 18:04).
 */
class StopRecordTest {
    private val sink = SigSink { _, _ -> }
    private val file = DdtAsset.ecu("S3000_A791_Can_1_X84")
    private val reads = listOf("21A0", "21A1", "21A2", "21A3", "21A6", "21A7").map { DdtAsset.req(file, it) }

    /** Another block, always due: it must wait while the record runs. */
    class Other : PollClient("other", 0x744) {
        val req = DiagReq(0x744, byteArrayOf(0x21, 0xC1.toByte()))
        override val signals = emptyList<String>()
        private var nextAt = 0L
        override fun due(now: Long) = if (on && now >= nextAt) req else null
        override fun done(req: DiagReq, r: DiagReply, now: Long, sig: SigSink) { nextAt = now + 500 }
        override fun reset(now: Long) {}
    }

    /** The car and the poller's loop on one clock; [rtt] a request's round trip. */
    inner class Car {
        var now = 0L
        var rpm = 800
        var key = true
        var rtt = 8L
        var reply: (DiagReq) -> DiagReply? = { null }
        val asked = ArrayList<Pair<Long, DiagReq>>()
        val said = ArrayList<String>()
        val lines = ArrayList<String>()
        /** The start's record (StartRecordTest): its own lines, apart from the stop's. */
        val startSaid = ArrayList<String>()
        val startLines = ArrayList<String>()
        var carRpm: Double? = 800.0
        val watch = EngineWatchClient { reads }.also {
            it.rpm = { carRpm }; it.stop.rpm = { carRpm }; it.start.rpm = { carRpm }
            it.stop.say = { s -> said += s }; it.stop.line = { s -> lines += s }
            it.start.say = { s -> startSaid += s }; it.start.line = { s -> startLines += s }
            it.configure(true, 250L, 0, sink)
        }
        val other = Other().also { it.configure(true, null, 0, sink) }
        val sched = PollScheduler(listOf(other, watch), only = { watch.takeIf { it.recording } })

        private fun answer(q: DiagReq): DiagReply = reply(q) ?: when (q.hex) {
            "10C0" -> DiagReply.Ok(DdtAsset.bytes("50C0"), 0x7E8)
            "3E01" -> DiagReply.Ok(DdtAsset.bytes("7E"), 0x7E8)
            "21A0" -> DiagReply.Ok(DdtAsset.bytes("61A0B4BE500CBA0B030002F00000003D305C0303110000000000").also {
                it[8] = (rpm shr 8).toByte(); it[9] = rpm.toByte() }, 0x7E8)
            "21A1" -> DiagReply.Ok(DdtAsset.bytes("61A1F00800000000C008000000000040000000000000000000000000").also {
                it[2] = if (key) 0xF0.toByte() else 0x70 }, 0x7E8)
            "17FF00" -> DiagReply.Ok(DdtAsset.bytes("570225024E0638CA"), 0x7E8)
            else -> DiagReply.Ok(q.bytes.copyOf(40).also { it[0] = 0x61 }, 0x7E8)
        }

        /** The loop until [until]; [each] looks at every step. */
        fun run(until: Long, each: () -> Unit = {}) {
            while (now < until) {
                each()
                val p = sched.next(now)
                if (p == null) { now += if (watch.recording) Poller.RECORD_IDLE_MS else Poller.IDLE_MS; continue }
                val at = now
                asked += at to p.req
                val r = if (p.req.tx == 0x7E0) answer(p.req) else DiagReply.Ok(byteArrayOf(0x61, 0xC1.toByte()), 0x764)
                now += if (r is DiagReply.Timeout) (p.req.timeoutMs.takeIf { it > 0 } ?: 1000).toLong() else rtt
                if (p.req.tx == 0x7E0) { if (!watch.stop.active) watch.start.heard(p.req, r, at, now); watch.stop.heard(p.req, r, at, now); if (watch.stop.active) watch.start.end(now, "the stop's record") }
                sched.done(r, now, sink)
            }
        }

        fun stopEngine() { key = false; rpm = 0; carRpm = 0.0 }
        fun during() = asked.filter { watch.stop.owns(it.second) }
        fun count(hex: String) = during().count { it.second.hex == hex }
    }

    private fun running() = Car().also { it.run(2_000); assertFalse(it.watch.stop.active) }

    @Test fun fiveSecondsOfTheFiveReadsAtTheirRates() {
        val c = running()
        c.stopEngine()
        c.run(9_000)
        assertFalse(c.watch.stop.active)
        assertEquals(2, c.said.size)
        assertTrue(c.said[0], c.said[0].startsWith("stop-record: start ("))
        assertTrue(c.said[1], c.said[1].startsWith("stop-record: end (done)"))
        assertTrue("A2 ${c.count("21A2")}", c.count("21A2") in 38..43)
        assertTrue("A1 ${c.count("21A1")}", c.count("21A1") in 14..17)
        assertTrue("A0 ${c.count("21A0")}", c.count("21A0") in 9..12)
        assertTrue("A7 ${c.count("21A7")}", c.count("21A7") in 9..12)
        assertTrue("17 ${c.count("17FF00")}", c.count("17FF00") in 4..6)
        // nothing else meanwhile, and reads only ever
        val from = c.during().first().first
        val to = c.during().last().first
        assertTrue(c.asked.filter { it.first in from..to }.all { c.watch.stop.owns(it.second) })
        assertTrue(c.asked.filter { it.second.tx == 0x7E0 }.all { EngineSession.readOnly(it.second.bytes) })
        // the ordinary round is back, the other block too
        assertTrue(c.asked.any { it.first > to && it.second === c.other.req })
        assertTrue(c.asked.any { it.first > to && it.second.hex == "21A6" })
    }

    @Test fun eachReplyIsALineWithItsTimeAndBytes() {
        val c = running()
        c.stopEngine()
        c.run(9_000)
        assertEquals(c.during().size + 1, c.lines.size)        // and the reply that started it
        assertTrue(c.lines[1], Regex("""stop-record \+0\.\d{3} \d\d:\d\d:\d\d\.\d{3} 21A2 rtt 8: 61A2[0-9A-F]+""").matches(c.lines[1]))
        assertTrue(c.lines.all { it.length < ua.megaopen.companion.cloud.HuLog.LINE_MAX })
        assertEquals(c.lines[1], ua.megaopen.companion.cloud.HuLog.scrub(c.lines[1]))
    }

    /** The ignition goes off about a second before the engine stands: the record is on already, its 5 s from the stand. */
    @Test fun itStartsWithTheIgnitionOffAndCountsFromTheStand() {
        val c = running()
        c.key = false
        c.run(3_000)
        assertTrue(c.watch.stop.active)
        assertTrue(c.said.single().contains("ignition off"))
        c.rpm = 0; c.carRpm = 0.0
        val stood = c.now
        c.run(12_000)
        val last = c.during().last().first
        assertTrue("$last after $stood", last - stood in 4_500..5_600)
    }

    @Test fun aStartNeverRecordsAndTheRecordIsOnceAStop() {
        val c = Car().also { it.rpm = 0; it.carRpm = 0.0 }
        c.run(5_000)                                            // ignition on, engine not started
        assertTrue(c.said.isEmpty())
        c.rpm = 800; c.carRpm = 800.0
        c.run(8_000)
        c.stopEngine()
        c.run(30_000)
        assertEquals(1, c.said.count { it.startsWith("stop-record: start") })
    }

    /** Started again inside the 5 s: the ordinary round within half a second, and the next stop is recorded again. */
    @Test fun aQuickRestartEndsItAtOnce() {
        val c = running()
        c.stopEngine()
        c.run(4_000)
        assertTrue(c.watch.stop.active)
        c.key = true; c.rpm = 900; c.carRpm = null              // the broadcast not known: the replies say it
        val at = c.now
        c.run(6_000)
        assertFalse(c.watch.stop.active)
        assertTrue(c.said.last(), c.said.last().contains("again"))
        assertTrue(c.asked.first { it.first >= at && !c.watch.stop.owns(it.second) }.first - at < 600)
        c.run(8_000); c.stopEngine(); c.run(15_000)
        assertEquals(2, c.said.count { it.startsWith("stop-record: start") })
    }

    /** Cranking, the ECU silent: the broadcast's rpm ends it. A broadcast still old (never at zero) does not. */
    @Test fun theBroadcastEndsItWhileTheEcuIsSilent() {
        val c = running()
        c.key = false; c.rpm = 0                                // carRpm still 800: an old value
        c.run(3_000)
        assertTrue(c.watch.stop.active)
        c.carRpm = 0.0
        c.run(3_100)
        c.reply = { DiagReply.Timeout }
        c.carRpm = 250.0
        c.run(3_700)
        assertFalse(c.watch.stop.active)
        assertTrue(c.said.last(), c.said.last().contains("engine turns again"))
    }

    @Test fun aSilentEcuSlowsItThenEndsIt() {
        val c = running()
        c.stopEngine()
        c.run(3_000)
        c.reply = { DiagReply.Timeout }
        val at = c.now
        c.run(12_000)
        assertEquals(2, c.said.count { it.contains("slower") })
        assertTrue(c.said.last { it.contains("stop-record") }, c.said.last().contains("in trouble (timeout)"))
        assertTrue(c.asked.filter { it.first >= at && c.watch.stop.owns(it.second) }.size <= 3)
    }

    @Test fun refusalsAndSlowRepliesHalveThePace() {
        val c = running()
        c.stopEngine()
        c.run(3_000)
        var n = 0
        c.reply = { q -> if (q.hex == "21A7" && n++ == 0) DiagReply.Negative(0x22) else null }
        c.run(4_000)
        assertTrue(c.said.last(), c.said.last().contains("1/2 of the pace (7F 22)"))
        val a = c.count("21A2")
        c.run(5_000)
        assertTrue("${c.count("21A2") - a}", c.count("21A2") - a in 3..5)
        c.rtt = 200
        c.run(6_000)
        assertTrue(c.said.last(), c.said.last().contains("1/4 of the pace (slow replies"))
        c.run(9_000)
        assertFalse(c.watch.stop.active)
    }

    /** The board loses its power (or USB goes) mid-record: over at once, what was read is already written. */
    @Test fun aLostLinkEndsItWithItsLinesKept() {
        val c = running()
        c.stopEngine()
        c.run(4_000)
        val kept = c.lines.size
        assertTrue(kept > 20)
        c.reply = { DiagReply.Lost("no_link") }
        c.run(4_300)
        assertFalse(c.watch.stop.active)
        assertTrue(c.said.last(), c.said.last().contains("link lost (no_link)"))
        assertEquals(kept + 1, c.lines.size)
        // the link back with the engine off: nothing starts by itself
        c.reply = { null }
        c.sched.reset(c.now)
        c.run(12_000)
        assertEquals(1, c.said.count { it.startsWith("stop-record: start") })
    }

    @Test fun aNewSessionAndTheSwitchOffEndIt() {
        val c = running()
        c.stopEngine(); c.run(3_000)
        c.sched.reset(c.now)
        assertFalse(c.watch.stop.active)
        val d = running()
        d.stopEngine(); d.run(3_000)
        d.watch.configure(false, 250L, d.now, sink)
        d.run(3_200)
        assertFalse(d.watch.stop.active)
        assertTrue(d.asked.last().second === d.other.req)
    }

    /** The board's word that the key is off (#469: the car may sleep) ends it: nothing more is asked of the ECU for it. */
    @Test fun theKeyOffEndsIt() {
        val c = running()
        c.stopEngine(); c.run(3_000)
        c.reply = { DiagReply.Refused(Mo.OBD_KEY_OFF, "obd_key_off") }
        c.run(3_300)
        assertFalse(c.watch.stop.active)
        assertTrue(c.said.last(), c.said.last().contains("obd_key_off"))
    }

    @Test fun nothingIsMadeUpAfterAGap() {
        val s = EngineRecord(EngineRecord.Kind.STOP) { 0L }
        val a0 = DiagReq(0x7E0, DdtAsset.bytes("21A0"))
        s.heard(a0, DiagReply.Ok(DdtAsset.bytes("61A00000000000000320"), 0x7E8), 0, 5)
        s.heard(a0, DiagReply.Ok(DdtAsset.bytes("61A00000000000000000"), 0x7E8), 10, 15)
        assertTrue(s.active)
        val first = s.due(15)!!
        s.heard(first, DiagReply.Ok(DdtAsset.bytes("61A2"), 0x7E8), 15, 1_000)      // a second lost on the link
        assertTrue(s.due(1_000) !== first)                                          // its eight slots are dropped
        assertNull(EngineRecord(EngineRecord.Kind.STOP).due(0))
        assertSame(first, s.due(1_016)!!.takeIf { it === first } ?: run {
            var q: DiagReq
            do { q = s.due(1_016)!!; if (q !== first) s.heard(q, DiagReply.Ok(DdtAsset.bytes("61A7"), 0x7E8), 1_016, 1_016) } while (q !== first)
            q
        })
    }
}
