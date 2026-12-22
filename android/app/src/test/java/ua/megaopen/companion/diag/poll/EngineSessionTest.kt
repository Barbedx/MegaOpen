package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq

/**
 * The engine's `10 C0` session (owner, form #412, 2026-12-16: always, driving too, reads only,
 * `3E 01`, a stop of its own when the engine refuses). The ECU here is mo-4580's S3000 as boot 2155
 * recorded it: `7F 21 80` / `7F 17 80` in the default session, `50 C0` and every read inside it.
 */
class EngineSessionTest {
    private val sig = LinkedHashMap<String, Int?>()
    private val sink = SigSink { n, v -> sig[n] = v }
    private val engine = DdtAsset.ecu("S3000_A791_Can_1_X84")
    private fun ok(hex: String) = DiagReply.Ok(DdtDecode.parseHex(hex)!!, 0x7E8)

    /** The S3000 of boot 2155: reads only in its session; [lapse] drops it (its S3 ran out). */
    private class S3000 {
        var ses = false
        var refuseOpen = false
        val sent = ArrayList<String>()
        fun answer(q: DiagReq): DiagReply {
            sent += q.hex
            return when {
                q.hex == "10C0" -> if (refuseOpen) DiagReply.Negative(0x22) else { ses = true; DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8) }
                q.hex == "3E01" -> if (ses) DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8) else DiagReply.Negative(0x80)
                !ses -> DiagReply.Negative(0x80)
                q.hex == "17FF00" -> DiagReply.Ok(DdtDecode.parseHex("57040300FF0300DB0301FF0301DB")!!, 0x7E8)   // boot 2155, 16:27:05
                else -> DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(40), 0x7E8)
            }
        }
    }

    /** Run [clients] in priority order against [ecu] from [from] to [to], ECU replies in 30 ms. */
    private fun run(ecu: S3000, clients: List<PollClient>, from: Long, to: Long): Long {
        var t = from
        while (t < to) {
            // as PollScheduler: each client asked once, the first that gives a request sends it
            var pick: Pair<PollClient, DiagReq>? = null
            for (c in clients) { val q = c.due(t) ?: continue; pick = c to q; break }
            val (c, q) = pick ?: run { t += 10; null } ?: continue
            t += 30
            c.done(q, ecu.answer(q), t, sink)
        }
        return t
    }

    @Test fun theSessionIsOpenedFirstDrivingToo() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.standing = { false }; it.configure(true, 150L, 0, sink) }
        val ecu = S3000()
        run(ecu, listOf(w), 0, 2_000)
        assertEquals("10C0", ecu.sent.first())                          // not standing: opened all the same
        assertEquals(1, ecu.sent.count { it == "10C0" })                // one session, kept by the reads
        assertTrue(ecu.sent.count { it == "21A0" } >= 3)
        assertEquals("live", w.state)
    }

    @Test fun testerPresentKeepsItBetweenSlowReads() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 10_000L, 0, sink) }
        val ecu = S3000()
        run(ecu, listOf(w), 0, 30_000)
        assertEquals(1, ecu.sent.count { it == "10C0" })
        assertTrue("${ecu.sent}", ecu.sent.count { it == "3E01" } >= 10)  // every 2 s between reads 10 s apart
        assertTrue(ecu.sent.none { it == "1081" })                        // never closed
    }

    /** Boot 2155, 16:12:41.448: `7F 21 80` once RenScan's session had gone; now it is opened again. */
    @Test fun notInThisSessionOpensItAgainAndTheReadStays() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        val ecu = S3000()
        run(ecu, listOf(w), 0, 1_000)
        ecu.ses = false                                                   // the session lapsed in the ECU
        run(ecu, listOf(w), 1_000, 3_000)
        assertEquals(2, ecu.sent.count { it == "10C0" })
        assertTrue(ecu.sent.takeLast(5).all { it != "10C0" })
        assertEquals("live", w.state)
    }

    @Test fun theCodesShareTheWatchsSession() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        val block = ua.megaopen.companion.diag.CarFile.Block(0x7E0, "10088", "INJ", "STD_A", "S3000", "17FF00", "GB", emptyMap())
        val codes = BlockClient(Blocks.ENGINE, s) { block }.also { it.configure(true, 30_000L, 0, sink) }
        val ecu = S3000()
        run(ecu, listOf(codes, w), 0, 5_000)
        assertEquals(1, ecu.sent.count { it == "10C0" })
        assertEquals(2, sig["eng_dtc_n"])                     // four records, two codes
        assertEquals(listOf("0300", "0300", "0301", "0301"), codes.codes)
    }

    /**
     * An ECU that refuses the session every time: three tries, a back-off doubled each round
     * (30, 60, 120 s), stopped after four rounds; then one `10 C0` every 5 min, never more.
     */
    @Test fun aRefusedSessionStopsByItselfThenOnlyAProbeEvery5Min() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        val ecu = S3000().also { it.refuseOpen = true }
        run(ecu, listOf(w), 0, 220_000)                                  // 30 + 60 + 120 s of back-off
        assertEquals(EngineSession.FAILS_MAX * EngineSession.ROUNDS_MAX, ecu.sent.size)
        assertTrue(ecu.sent.all { it == "10C0" })
        assertTrue(s.stopped)
        assertEquals("stopped", w.state)
        assertEquals("7F 22", w.lastWhy)
        val before = ecu.sent.size
        run(ecu, listOf(w), 220_000, 220_000 + 3_600_000)               // an hour stopped
        val probes = ecu.sent.size - before
        assertTrue("$probes", probes in 11..12)                          // one a 5 min
        assertTrue(ecu.sent.all { it == "10C0" })
        // switched on again: it tries again at once
        w.configure(false, 150L, 4_000_000, sink); w.configure(true, 150L, 4_000_000, sink)
        assertSame(EngineSession.OPEN, w.due(4_000_000))
    }

    /** Stopped, then the ECU answers again (it woke, a tester left): the next probe brings it back. */
    @Test fun aStoppedEngineComesBackOnAProbe() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        val ecu = S3000().also { it.refuseOpen = true }
        run(ecu, listOf(w), 0, 220_000)
        assertTrue(s.stopped)
        ecu.refuseOpen = false
        run(ecu, listOf(w), 220_000, 220_000 + EngineSession.PROBE_MS + 2_000)
        assertFalse(s.stopped)
        assertEquals("live", w.state)
    }

    /** A new link session (PollScheduler.reset, Poller.run) starts the engine over at once. */
    @Test fun aNewLinkSessionStartsItOver() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        val sched = PollScheduler(listOf(w))
        run(S3000().also { it.refuseOpen = true }, listOf(w), 0, 220_000)
        assertTrue(s.stopped)
        sched.reset(220_000)
        assertFalse(s.stopped)
        assertSame(EngineSession.OPEN, w.due(220_000))
    }

    /**
     * Ignition off: the board refuses every request for a silent bus (obd_quiet, the poller asks
     * again every 2 s). Thirty seconds of it without a break start the engine over, once.
     */
    @Test fun ignitionOffStartsItOver() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        val climate = ClimateClient(DdtAsset::climate).also { it.session = false; it.configure(true, 5_000L, 0, sink) }
        val sched = PollScheduler(listOf(w, climate), onQuiet = { s.quiet(it) })
        run(S3000().also { it.refuseOpen = true }, listOf(w), 0, 220_000)
        assertTrue(s.stopped)
        var t = 230_000L
        while (t <= 230_000L + EngineSession.QUIET_RESET_MS) {           // the key out: every ask refused
            val p = sched.next(t)
            if (p == null) { t += 100; continue }
            sched.done(DiagReply.Refused(ua.megaopen.companion.link.Mo.OBD_QUIET, PollScheduler.QUIET), t, sink)
            t += 100
        }
        assertFalse(s.stopped)
        assertEquals(0, s.rounds)
        assertSame(EngineSession.OPEN, w.due(t + 2_000))                   // the key in again: the session at once
    }

    /** A bus that sleeps and wakes faster than 30 s resets nothing: the rounds' limit holds. */
    @Test fun aFlappingBusDoesNotLiftTheStop() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        val ecu = S3000().also { it.refuseOpen = true }
        run(ecu, listOf(w), 0, 220_000)
        assertTrue(s.stopped)
        // ten naps of 20 s, a minute awake between them (each nap a run of obd_quiet every 2 s)
        var t = 220_000L
        repeat(10) {
            for (k in 0..10) s.quiet(t + k * 2_000L)
            t += 20_000 + 60_000
        }
        assertTrue(s.stopped)
        val before = ecu.sent.size
        run(ecu, listOf(w), 220_000, t)                                  // all that time: probes only
        assertTrue("${ecu.sent.size - before}", ecu.sent.size - before <= (t - 220_000) / EngineSession.PROBE_MS + 1)
    }

    /** Only DIAG_RESP's obd_quiet is the silent bus; a RESULT's refusal (mo_*) with the same number is not. */
    @Test fun onlyTheBoardsObdQuietIsTheSilentBus() {
        var quiet = 0
        val climate = ClimateClient(DdtAsset::climate).also { it.session = false; it.configure(true, 5_000L, 0, sink) }
        val sched = PollScheduler(listOf(climate), onQuiet = { quiet++ })
        sched.next(0)!!
        sched.done(DiagReply.Refused(ua.megaopen.companion.link.Mo.OBD_QUIET, "mo_busy"), 0, sink)
        assertEquals(0, quiet)
        sched.next(20_000)!!
        sched.done(DiagReply.Refused(ua.megaopen.companion.link.Mo.OBD_QUIET, "obd_quiet"), 20_000, sink)
        assertEquals(1, quiet)
        assertEquals("obd_quiet", PollScheduler.QUIET)
    }

    /**
     * The start window (a Check Injection comes at the start): a silent engine is asked again every
     * ~2 s, never a long pause, never a stop; a stop from before does not hold it. Outside it, the
     * same silence stops after four rounds.
     */
    @Test fun inTheStartWindowASilentEngineIsAskedAgainIn2s() {
        val s = EngineSession()
        var rpm: Double? = 0.0
        val w = EngineWatchClient(s) { engine.reads }.also { it.rpm = { rpm }; it.configure(true, 150L, 0, sink) }
        val at = ArrayList<Long>()
        var t = 0L
        fun silent(end: Long) {
            while (t < end) {
                val q = w.due(t)
                if (q == null) { t += 10; continue }
                at += t
                t += 1_000                                                // the board's timeout
                w.done(q, DiagReply.Timeout, t, sink)
            }
        }
        silent(600_000)                                                   // ten minutes, key on, cranking, silent
        assertFalse(s.stopped)
        assertTrue("${at.size}", at.size > 150)
        val gaps = at.zipWithNext { a, b -> b - a }
        assertTrue("longest gap ${gaps.max()}", gaps.max() <= 1_000 + EngineSession.START_WAIT_MS + 50)
        // outside the window (no rpm): the same silence stops
        rpm = null
        silent(600_000 + 400_000)
        assertTrue(s.stopped)
        // the key turned again (rpm 0): the window asks at once, the stop does not hold it
        rpm = 0.0
        assertSame(EngineSession.OPEN, w.due(t + 10))
    }

    /** The engine's codes: no `21 80` first, and never before their interval, session or not. */
    @Test fun theEngineCodesSkipTheIdentAndKeepTheirInterval() {
        assertFalse(Blocks.ENGINE.ident)
        val s = EngineSession()
        val block = ua.megaopen.companion.diag.CarFile.Block(0x7E0, "10088", "INJ", "STD_A", "S3000", "17FF00", "GB", emptyMap())
        val c = BlockClient(Blocks.ENGINE, s) { block }.also { it.configure(true, 30_000L, 0, sink) }
        val ecu = S3000()
        run(ecu, listOf(c), 0, 1_000)
        assertEquals(listOf("10C0", "17FF00"), ecu.sent)                 // no 2180
        for (t in listOf(1_000L, 5_000L, 15_000L, 29_000L)) assertNull("at $t", c.due(t))   // nothing before the interval, not even 10 C0 / 3E 01
        ecu.sent.clear()
        run(ecu, listOf(c), 30_000, 31_000)
        assertEquals(listOf("10C0", "17FF00"), ecu.sent)                 // the session lapsed in 30 s: opened again, then the codes
    }

    /**
     * A read that times out is counted once (the session's failure), not also by the watch: an ECU
     * that opens its session but answers no read costs exactly one `10 C0` and one read a failure,
     * twelve of each before the stop, and the stop comes after the session's back-offs alone.
     */
    @Test fun aTimeoutIsCountedOnceNoExtraReopens() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        val sent = ArrayList<Pair<Long, String>>()
        var t = 0L
        while (!s.stopped && t < 3_600_000) {
            val q = w.due(t)
            if (q == null) { t += 10; continue }
            sent += t to q.hex
            t += 30
            w.done(q, if (q === EngineSession.OPEN) ok("50C0") else DiagReply.Timeout, t, sink)
        }
        val n = EngineSession.FAILS_MAX * EngineSession.ROUNDS_MAX
        assertEquals(n, sent.count { it.second == "10C0" })
        assertEquals(n, sent.count { it.second != "10C0" })
        assertEquals(2 * n, sent.size)
        assertTrue("stopped at $t", t < 30_000 + 60_000 + 120_000 + 5_000)   // the session's back-offs, nothing of the watch's
    }

    /** The session opens, but every read says "not in this session": that is no success, it stops too. */
    @Test fun anOpenSessionWhoseReadsAreRefusedStopsToo() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        val ecu = object { val sent = ArrayList<String>() }
        var t = 0L
        fun until(end: Long, stopAtStop: Boolean) {
            while (t < end && !(stopAtStop && s.stopped)) {
                val q = w.due(t)
                if (q == null) { t += 100; continue }
                ecu.sent += q.hex
                t += 30
                w.done(q, if (q === EngineSession.OPEN) ok("50C0") else DiagReply.Negative(0x80), t, sink)
            }
        }
        until(3_600_000, stopAtStop = true)
        assertTrue(s.stopped)
        assertEquals(2 * EngineSession.FAILS_MAX * EngineSession.ROUNDS_MAX, ecu.sent.size)   // 10 C0 + a refused read, 12 times
        val before = ecu.sent.size
        until(t + 3_600_000, stopAtStop = false)                                              // an hour stopped
        assertTrue("${ecu.sent.size - before}", ecu.sent.size - before <= 2 * 12)            // a probe (10 C0, one read) a 5 min
    }

    /** Cranking: the ECU may stay silent a while; in the start window ten silences, not three, end a round. */
    @Test fun aSilentEngineWhileCrankingDoesNotLoseTheStart() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.rpm = { 0.0 }; it.configure(true, 150L, 0, sink) }
        var t = 0L
        var silent = 8
        val sent = ArrayList<String>()
        while (t < 30_000) {
            val q = w.due(t)
            if (q == null) { t += 10; continue }
            sent += q.hex
            t += 30
            val r = if (silent > 0) { silent--; DiagReply.Timeout }
                    else if (q === EngineSession.OPEN) ok("50C0") else if (q === EngineSession.TP) ok("7E01")
                    else DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(40), 0x7E8)
            w.done(q, r, t, sink)
        }
        assertFalse(s.stopped)
        assertTrue("${sent.take(20)}", sent.count { it == "21A0" } > 20)
        assertEquals("live", w.state)
    }

    @Test fun backOffsDoubleAndASuccessClearsThem() {
        val s = EngineSession()
        var t = 0L
        repeat(EngineSession.FAILS_MAX) { s.session(EngineSession.OPEN, DiagReply.Timeout, t) }
        assertTrue(s.blocked(t + 29_999)); assertFalse(s.blocked(t + 30_000))
        t = 30_000
        repeat(EngineSession.FAILS_MAX) { s.session(EngineSession.OPEN, DiagReply.Timeout, t) }
        assertTrue(s.blocked(t + 59_999)); assertFalse(s.blocked(t + 60_000))
        t = 90_000
        s.session(EngineSession.OPEN, ok("50C0"), t)
        s.read(ok("61A0"), t + 30)
        assertEquals(0, s.rounds)
        assertNull(s.need(t + 100))
        assertSame(EngineSession.TP, s.need(t + 30 + EngineSession.TP_MS))
        assertSame(EngineSession.OPEN, s.need(t + 30 + EngineSession.EXPIRE_MS))
    }

    /**
     * Both engine clients through the real PollScheduler, as the Poller runs them: whoever's pick
     * carries the shared OPEN / TP, done() gets that very object back (the clients tell them apart
     * by identity, ===), and the session one of them opened serves the other.
     */
    @Test fun bothEngineClientsShareOneSessionThroughTheScheduler() {
        val s = EngineSession()
        val block = ua.megaopen.companion.diag.CarFile.Block(0x7E0, "10088", "INJ", "STD_A", "S3000", "17FF00", "GB", emptyMap())
        val codes = BlockClient(Blocks.ENGINE, s) { block }.also { it.configure(true, 30_000L, 0, sink) }
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 10_000L, 0, sink) }
        val sched = PollScheduler(listOf(codes, w))
        val ecu = S3000()
        var sesPicks = 0
        var t = 0L
        while (t < 65_000) {
            val p = sched.next(t)
            if (p == null) { t += 10; continue }
            if (p.req === EngineSession.OPEN || p.req === EngineSession.TP) sesPicks++
            // identity: the request the scheduler hands over is the shared object itself, not a copy
            if (p.req.hex == "10C0") assertSame(EngineSession.OPEN, p.req)
            if (p.req.hex == "3E01") assertSame(EngineSession.TP, p.req)
            t += 30
            sched.done(ecu.answer(p.req), t, sink)
        }
        assertEquals(1, ecu.sent.count { it == "10C0" })                // one session for both
        assertTrue(ecu.sent.count { it == "3E01" } >= 20)                // kept between the slow reads
        assertEquals(3, ecu.sent.count { it == "17FF00" })               // the codes at 0, 30 and 60 s, inside it
        assertEquals(2, sig["eng_dtc_n"])                     // four records, two codes
        assertEquals("live", codes.state)
        assertEquals("live", w.state)
        assertEquals(sesPicks, ecu.sent.count { it == "10C0" || it == "3E01" })
    }

    /**
     * The board says "busy" (obd_busy: it held the request, nothing went on the bus) to the shared
     * OPEN, and later to a TP: the request is not lost (it comes again after the hold, from
     * whichever engine client is asked first) and not doubled (one 10 C0 and one 3E 01 reach the
     * ECU for each one the session needs).
     */
    @Test fun aBusyBoardNeitherLosesNorDoublesTheSharedSessionRequests() {
        val s = EngineSession()
        val block = ua.megaopen.companion.diag.CarFile.Block(0x7E0, "10088", "INJ", "STD_A", "S3000", "17FF00", "GB", emptyMap())
        val codes = BlockClient(Blocks.ENGINE, s) { block }.also { it.configure(true, 30_000L, 0, sink) }
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 10_000L, 0, sink) }
        val sched = PollScheduler(listOf(codes, w))
        val ecu = S3000()
        val busy = DiagReply.Refused(ua.megaopen.companion.link.Mo.OBD_BUSY, "obd_busy")
        var busyOpen = 3                                                 // the first three OPEN picks: busy
        var busyTp = 2                                                   // the first two TP picks: busy
        val picked = HashMap<String, Int>()
        var t = 0L
        while (t < 15_000) {
            val p = sched.next(t)
            if (p == null) { t += 10; continue }
            picked.merge(p.req.hex, 1, Int::plus)
            t += 30
            val r = when {
                p.req === EngineSession.OPEN && busyOpen > 0 -> { busyOpen--; busy }
                p.req === EngineSession.TP && busyTp > 0 -> { busyTp--; busy }
                else -> ecu.answer(p.req)
            }
            sched.done(r, t, sink)
        }
        // not lost: the session opened after the holds, both clients read in it
        assertTrue(s.open)
        assertEquals("live", codes.state)
        assertEquals("live", w.state)
        assertEquals(4, picked["10C0"])                                   // 3 held + 1 that went
        assertEquals(1, ecu.sent.count { it == "10C0" })                 // not doubled on the bus
        assertTrue(ecu.sent.count { it == "3E01" } >= 3)                 // the held TPs came again: the session kept
        assertEquals(picked["3E01"]!! - 2, ecu.sent.count { it == "3E01" })
        // between the codes (0 s) and the watch's reads (every 10 s) no second 10 C0: the session never lapsed
        assertTrue(ecu.sent.indexOf("17FF00") > ecu.sent.indexOf("10C0"))
    }

    /** Reads only: nothing the engine's clients send writes, clears, resets or drives anything. */
    @Test fun onlyReadsReachTheEngine() {
        for (ok in listOf("10C0", "3E01", "21A0", "2180", "17FF00", "1902AF")) assertTrue(ok, EngineSession.readOnly(DdtDecode.parseHex(ok)!!))
        for (no in listOf("14FF00", "1081", "1001", "1085", "3B0101", "2E0101", "31010203", "300101", "1101", "2701", "3E00", "0110", "2101FF"))
            assertFalse(no, EngineSession.readOnly(DdtDecode.parseHex(no)!!))
        // a car file asking the engine's codes with a clear is never sent
        val bad = ua.megaopen.companion.diag.CarFile.Block(0x7E0, "10088", "INJ", "STD_A", "S3000", "14FF00", "GB", emptyMap())
        val codes = BlockClient(Blocks.ENGINE, EngineSession()) { bad }.also { it.configure(true, 30_000L, 0, sink) }
        assertNull(codes.due(0))
        // an hour of both clients: every request a read
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        val good = ua.megaopen.companion.diag.CarFile.Block(0x7E0, "10088", "INJ", "STD_A", "S3000", "17FF00", "GB", emptyMap())
        val c = BlockClient(Blocks.ENGINE, s) { good }.also { it.configure(true, 30_000L, 0, sink) }
        val ecu = S3000()
        run(ecu, listOf(c, w), 0, 600_000)
        assertTrue(ecu.sent.size > 1000)
        for (h in ecu.sent.toSet()) assertTrue(h, EngineSession.readOnly(DdtDecode.parseHex(h)!!))
    }
}
