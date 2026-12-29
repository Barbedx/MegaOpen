package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.ddt.WatchRow
import ua.megaopen.companion.diag.CarFile
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq

/** The poller's sources: what each asks, in what order and at what pace, and what it puts. */
class PollClientsTest {
    private val sig = LinkedHashMap<String, Int?>()
    private val sink = SigSink { n, v -> sig[n] = v }

    private fun ok(hex: String) = DiagReply.Ok(DdtDecode.parseHex(hex)!!, 0)

    /** [def] as a scan of the car gives it (diag/CarFile): asked with `17 FF 00`, no names. */
    private fun onCar(def: Blocks.Def) = BlockClient(def) { CarFile.Block(def.tx, "10000", "X", "STD_A", "X", "17FF00", "GB", emptyMap()) }
    /** The car file RenScan's own code made from the Mégane II base (engine 10088, ABS, UCH), texts in Russian. */
    private val car = CarFile.parse(java.io.File("src/test/resources/car-x84.json").readText())!!

    /** Ask [c] at [now] and answer with [r]; the request asked. The engine's session (10 C0, 3E 01) is answered on its own. */
    private fun step(c: PollClient, now: Long, r: (DiagReq) -> DiagReply): DiagReq? {
        var t = now
        var q = c.due(t) ?: return null
        while (q === EngineSession.OPEN || q === EngineSession.TP) {
            c.done(q, sesOk(q), t, sink)
            t += EngineWatchClient.GAP_MS                       // the engine watch's read comes GAP_MS after the session's reply
            q = c.due(t) ?: return null
        }
        c.done(q, r(q), t, sink)
        return q
    }

    /** The S3000's answer to its session requests. */
    private fun sesOk(q: DiagReq) = if (q === EngineSession.OPEN) ok("50C0") else ok("7E01")

    /** The S3000 in its session: 50 C0, 7E 01, 61 xx for a read. */
    private fun s3000(q: DiagReq): DiagReply =
        if (q === EngineSession.OPEN || q === EngineSession.TP) sesOk(q) else DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(40), 0x7E8)

    private fun isSes(q: DiagReq) = q === EngineSession.OPEN || q === EngineSession.TP

    // ---- the climate ------------------------------------------------------------------------

    private val c1 = "61C1" + "00".repeat(6) + "8C" + "64" + "00"    // cabin byte 9 = 0x8C: 30.0 °C; sun 0x64*3
    private val p90 = "6190" + "0A" + "00" + "00"                    // AUTO, 20.0 °C

    private fun climateEcu(q: DiagReq): DiagReply = when (q) {
        ClimateClient.C1 -> ok(c1)
        ClimateClient.OPEN -> ok("50C0")
        ClimateClient.R90 -> ok(p90)
        ClimateClient.TP -> ok("7E01")
        else -> ok("5081")
    }

    @Test fun climateReadsTheCabinThenThePanelInItsSession() {
        val c = ClimateClient(DdtAsset::climate).also { it.configure(true, 5000L, 0, sink) }
        assertSame(ClimateClient.C1, step(c, 0, ::climateEcu))
        assertSame(ClimateClient.OPEN, step(c, 10, ::climateEcu))
        assertSame(ClimateClient.R90, step(c, 20, ::climateEcu))
        assertEquals(300, sig["cabin_temp"])
        assertEquals(300, sig["clim_sun"])
        assertEquals(200, sig["clim_set"])
        assertEquals(0, sig["clim_blower"])
        // between passes: the tester present every 2 s, nothing else
        assertNull(c.due(2000))
        assertSame(ClimateClient.TP, step(c, 2020, ::climateEcu))
        assertNull(c.due(4000))
        // the next pass at 5 s: the session is open, no 10 C0
        assertSame(ClimateClient.C1, step(c, 5020, ::climateEcu))
        assertSame(ClimateClient.R90, step(c, 5030, ::climateEcu))
        assertEquals("live", c.state)
    }

    @Test fun climateWithoutTheSessionReadsTheCabinOnly() {
        val c = ClimateClient(DdtAsset::climate).also { it.session = false; it.configure(true, 5000L, 0, sink) }
        assertSame(ClimateClient.C1, step(c, 0, ::climateEcu))
        assertNull(c.due(4999))
        assertSame(ClimateClient.C1, step(c, 5000, ::climateEcu))
        assertNull(sig["clim_set"])
    }

    @Test fun climateReopensTheSessionAfterNotInSession() {
        val c = ClimateClient(DdtAsset::climate).also { it.configure(true, 5000L, 0, sink) }
        step(c, 0, ::climateEcu); step(c, 10, ::climateEcu)
        assertSame(ClimateClient.R90, step(c, 20) { DiagReply.Negative(0x80) })
        assertSame(ClimateClient.C1, step(c, 5020, ::climateEcu))
        assertSame(ClimateClient.OPEN, step(c, 5030, ::climateEcu))
    }

    /**
     * Owner, 2026-12-22: no read waits for a standing car. The poll clients have no speed at all:
     * the climate keeps its session and reads the cabin every pass (mo-4580, 21.12: 2 answers of 382
     * on the move without it, and the 10 C0 / 10 81 storm of 19:58:34-20:11:15 when it closed it).
     */
    @Test fun theClimateKeepsItsSessionThroughTheDriveWithNoStorm() {
        val c = ClimateClient(DdtAsset::climate).also { it.configure(true, 5000L, 0, sink) }
        val asked = ArrayList<DiagReq>()
        var t = 0L
        while (t < 60_000) { step(c, t, ::climateEcu)?.let { asked += it }; t += 100 }
        assertEquals(1, asked.count { it === ClimateClient.OPEN })
        assertEquals(0, asked.count { it === ClimateClient.CLOSE })
        assertEquals(12, asked.count { it === ClimateClient.C1 })
        assertEquals(12, asked.count { it === ClimateClient.R90 })
        assertEquals(300, sig["cabin_temp"])
    }

    /** The session lost on the way (`7F 21 80`) is opened again in the same pass; a refused `10 C0` is asked again only after its pause. */
    @Test fun aLostClimateSessionIsReopenedAndARefusedOneWaits() {
        val c = ClimateClient(DdtAsset::climate).also { it.configure(true, 5000L, 0, sink) }
        step(c, 0, ::climateEcu); step(c, 10, ::climateEcu); step(c, 20, ::climateEcu)       // C1, OPEN, R90
        assertSame(ClimateClient.C1, step(c, 5020) { DiagReply.Negative(0x80) })
        assertSame(ClimateClient.OPEN, step(c, 5030) { DiagReply.Negative(0x22) })           // refused
        var opens = 0
        var t = 5040L
        while (t < 5030 + ClimateClient.SES_WAIT_MS) { if (step(c, t) { q -> if (q === ClimateClient.OPEN) { opens++; DiagReply.Negative(0x22) } else DiagReply.Negative(0x80) } != null) Unit; t += 100 }
        assertEquals("no 10 C0 inside the pause", 0, opens)
        while (t < 5030 + ClimateClient.SES_WAIT_MS + 6000) { step(c, t) { q -> if (q === ClimateClient.OPEN) { opens++; ok("50C0") } else climateEcu(q) }; t += 100 }
        assertEquals(1, opens)
        assertEquals(300, sig["cabin_temp"])
    }

    /**
     * Owner, 2026-12-22: «на екрані клімату температура то з'являється, то пропадає». The board hides
     * an app's value 30 s after its last SIG_SET, and the app stopped refreshing one 30 s after its
     * last good read: every run of refusals made it go and come (mo-4580, 19.12 boot 2175: nine
     * times in 36 min). An answer, a refusal, a silence, the ECU's "no value", an answer: the last
     * known cabin temperature is refreshed all the way, never cleared, and goes once only after
     * [SigBook.HOLD_MS] with no read at all.
     */
    @Test fun theCabinTemperatureStandsThroughARefusalASilenceAndNoValue() {
        val book = SigBook(holdOf = { n -> SigBook.HOLD_MS.takeIf { n.startsWith("cabin") || n.startsWith("clim") } })
        val c = ClimateClient(DdtAsset::climate).also { it.session = false; it.configure(true, 5000L, 0, book) }
        val noValue = "61C1" + "00".repeat(6) + "FF" + "64" + "00"
        val warmer = "61C1" + "00".repeat(6) + "8E" + "64" + "00"                       // 31.0
        val replies = listOf<(DiagReq) -> DiagReply>({ ok(c1) }, { DiagReply.Negative(0x80) }, { DiagReply.Timeout }, { ok(noValue) },
            { DiagReply.Negative(0x80) }, { DiagReply.Timeout }, { DiagReply.Negative(0x80) }, { ok(warmer) })
        val seen = ArrayList<Int?>()
        var t = 0L
        for (r in replies) {
            book.now = t
            c.due(t)?.let { q -> c.done(q, r(q), t, book) }
            for (s in book.due(t)) if (s.name == "cabin_temp") seen += if (s.clear) null else s.value
            t += 10_000
        }
        assertTrue("never cleared: $seen", seen.none { it == null })
        assertEquals("refreshed every 10 s with the last known, then the new one", listOf(300, 300, 300, 300, 300, 300, 300, 310), seen)
        // no read at all for longer than the hold: it is not refreshed any more (the board shows "--" once), still no clear
        val late = book.due(t + SigBook.HOLD_MS).filter { it.name == "cabin_temp" }
        assertTrue(late.toString(), late.isEmpty())
    }

    @Test fun aRefusedSessionLeavesThePanelOut() {
        val c = ClimateClient(DdtAsset::climate).also { it.configure(true, 5000L, 0, sink) }
        step(c, 0, ::climateEcu)
        assertSame(ClimateClient.OPEN, step(c, 10) { DiagReply.Negative(0x12) })
        assertSame(ClimateClient.C1, step(c, 5010, ::climateEcu))
        assertNull(c.due(5020))
    }

    @Test fun climateBacksOffAfterThreeSilences() {
        val c = ClimateClient(DdtAsset::climate).also { it.session = false; it.configure(true, 2000L, 0, sink) }
        var t = 0L
        repeat(3) { assertSame(ClimateClient.C1, step(c, t) { DiagReply.Timeout }); t += 2000 }
        assertEquals("backoff", c.state)
        assertNull(c.due(t))
        assertSame(ClimateClient.C1, c.due(4000 + PollClient.BACKOFF_MS))
    }

    @Test fun climateOffClosesItsSessionAndClearsItsSignals() {
        val c = ClimateClient(DdtAsset::climate).also { it.configure(true, 5000L, 0, sink) }
        step(c, 0, ::climateEcu); step(c, 10, ::climateEcu); step(c, 20, ::climateEcu)
        c.configure(false, 5000L, 30, sink)
        assertTrue(sig.filterKeys { it in c.signals }.values.all { it == null })
        assertSame(ClimateClient.CLOSE, step(c, 40, ::climateEcu))
        assertNull(c.due(50))
    }

    // ---- the indicators -----------------------------------------------------------------------

    @Test fun indicatorsPassAndTheirSignals() {
        val c = IndicatorsClient(DdtAsset::uch).also { it.configure(true, 30000L, 0, sink) }
        val r14 = ByteArray(22).also { it[0] = 0x61; it[1] = 0x14; it[5] = (0x40 or 0x10).toByte() }
        val ecu = { q: DiagReq ->
            when (q) {
                IndicatorsClient.R14 -> DiagReply.Ok(r14, 0)
                IndicatorsClient.R15 -> ok("6115012C0190")
                else -> ok("50C0")
            }
        }
        val seq = (0..3).map { step(c, it * 10L, ecu) }
        // no 10 81 after the pass: the UCH's session lapses by itself
        assertEquals(listOf(IndicatorsClient.OPEN, IndicatorsClient.R14, IndicatorsClient.R15, null), seq)
        assertEquals(2, sig["ind_fault_l"])   // left lamp out
        assertEquals(1, sig["ind_fault_r"])   // right open
        assertEquals(400, sig["ind_cur_l"])   // bytes 4-5: DDT's sides are crossed (CarReads.uch2115)
        assertEquals(300, sig["ind_cur_r"])
        assertNull(c.due(29_000))
        assertSame(IndicatorsClient.OPEN, c.due(30_030))
    }

    /** No client knows the car's speed: the UCH's indicators and a block's session are asked whenever they are due. */
    @Test fun theUchIsReadWithItsSessionWhateverTheSpeed() {
        val ind = IndicatorsClient(DdtAsset::uch).also { it.configure(true, 30000L, 0, sink) }
        assertSame(IndicatorsClient.OPEN, ind.due(0))
        val u = onCar(Blocks.ALL.first { it.key == "uch" }).also { it.configure(true, 60000L, 0, sink) }
        step(u, 0) { DiagReply.Negative(0x80) }                  // 21 80: not in this session
        assertEquals("10C0", u.due(10)!!.hex)
    }

    @Test fun aRefusedFaultReadStopsTheIndicators() {
        val c = IndicatorsClient(DdtAsset::uch).also { it.configure(true, 30000L, 0, sink) }
        step(c, 0) { ok("50C0") }
        step(c, 10) { DiagReply.Negative(0x11) }
        assertEquals("stopped", c.state)
        assertNull(c.due(1_000_000))
        c.configure(false, 30000L, 0, sink); c.configure(true, 30000L, 0, sink)
        assertSame(IndicatorsClient.OPEN, c.due(0))
    }

    // ---- the engine watch ---------------------------------------------------------------------

    private val engine = DdtAsset.ecu("S3000_A791_Can_1_X84")

    @Test fun engineWatchReadsA0A1A2ThenA6EveryThirdCycleThenTheRestInTurnACycleAnInterval() {
        val c = EngineWatchClient { engine.reads }.also { it.configure(true, 1000L, 0, sink) }
        val asked = ArrayList<String>()
        val a0At = ArrayList<Long>()
        var t = 0L
        while (asked.size < 18) {
            val q = c.due(t)
            if (q == null) { t += 1; continue }
            if (isSes(q)) { c.done(q, sesOk(q), t, sink); continue }
            asked += q.hex
            if (q.hex == "21A0") a0At += t
            t += 40                                                  // the reply 40 ms later
            c.done(q, s3000(q), t, sink)
            // the next read of the cycle comes GAP_MS after the reply, never sooner
            assertTrue(c.due(t + EngineWatchClient.GAP_MS - 1).let { it == null || isSes(it) })
        }
        // the interval counts from a cycle's start to the next's
        assertTrue("$a0At", a0At.zipWithNext { a, b -> b - a }.all { it == 1000L })
        val head = listOf("21A0", "21A1", "21A2")
        // cycles: A0 A1 A2 A6 r | A0 A1 A2 r | A0 A1 A2 r | A0 A1 A2 A6 ...
        assertEquals(head + "21A6", asked.subList(0, 4))
        assertEquals(head, asked.subList(5, 8))
        assertEquals(head, asked.subList(9, 12))
        assertEquals(head + "21A6", asked.subList(13, 17))
        val rest = listOf(asked[4], asked[8], asked[12])
        assertEquals(3, rest.toSet().size)
        assertTrue(rest.none { it in head || it == "21A6" })
        assertTrue(c.live.isNotEmpty())
        assertEquals(40L, c.view(t).replyMs)
    }

    @Test fun engineWatchNeverAsksWhileOneIsOut() {
        val c = EngineWatchClient { engine.reads }.also { it.configure(true, 150L, 0, sink) }
        c.done(EngineSession.OPEN, sesOk(c.due(0)!!), 0, sink)
        assertNull(c.due(EngineWatchClient.GAP_MS - 1))
        val q = c.due(EngineWatchClient.GAP_MS)!!
        // no reply yet: nothing more, however long (the board's timeout answers it)
        for (t in listOf(150L, 1_000L, 10_000L)) assertNull(c.due(t))
        c.done(q, DiagReply.Timeout, 10_000, sink)
        assertNull(c.due(10_000 + EngineWatchClient.GAP_MS - 1))
        assertTrue(c.due(10_000 + EngineWatchClient.GAP_MS) != null)
        // a queue held on a refusal gives it back: it comes again
        c.notAnswered(10_200)
        assertTrue(c.due(10_200) != null)
    }

    @Test fun engineWatchAtTheDefaultShowsItsRate() {
        val c = EngineWatchClient { engine.reads }.also { it.configure(true, PollConfig().interval(PollConfig.ENGINE_WATCH)!!, 0, sink) }
        var t = 0L
        while (t < 10_000) {
            val q = c.due(t)
            if (q == null) { t += 10; continue }
            if (isSes(q)) { c.done(q, sesOk(q), t, sink); continue }
            t += 50
            c.done(q, s3000(q), t, sink)
        }
        val v = c.view(t)
        assertEquals(50L, v.replyMs)
        // a cycle each 250 ms: A0, A1, A2 (60 ms each: 50 reply + 10 gap) and one owed read in its spare time = 16 a second
        assertEquals(16.0, v.reqPerS!!, 0.5)
        assertEquals(250L, PollConfig().interval(PollConfig.ENGINE_WATCH))   // the default: A0/A1/A2 at 4 Hz
    }

    @Test fun engineBatteryByItsDdtName() {
        val a0 = DdtAsset.req(engine, "21A0")
        val reply = byteArrayOf(0x61, 0xA0.toByte()) + ByteArray(40).also { it[0] = 0xC8.toByte() }
        val item = a0.items.first { EngineWatchClient.fold(it.name) == EngineWatchClient.BATTERY }
        val want = Math.round(DdtDecode.number(DdtDecode.raw(reply, item)!!, item.data) * 100).toInt()
        assertEquals(want, EngineWatchClient.battery(a0, reply))
        val c = EngineWatchClient { engine.reads }.also { it.configure(true, 1000L, 0, sink) }
        step(c, 0) { DiagReply.Ok(reply, 0x7E8) }
        assertEquals(want, sig["eng_batt"])
        assertTrue(want in 1..2000)
    }

    /**
     * The boost from `21 A0`: this car's own reply (`../MeganeCAN/notes/dt4all log`, 2026-06-14,
     * warm idle): boost 998 mbar, atmosphere 1047 - 3.7 x 13 = 999 mbar -> 0.00 bar. Then the same
     * reply with 1600 mbar of boost -> 0.60 bar. The engine watch sets the board's `boost`.
     */
    @Test fun boostOverTheAtmosphereFromThisCarsOwn21A0() {
        val a0 = DdtAsset.req(engine, "21A0")
        val idle = DdtAsset.bytes("61A0B3BE650D7A0D02EB02F00000003C705F00031C0000000000")
        assertEquals(0, EngineWatchClient.boost(a0, idle))
        val loaded = idle.copyOf().also { it[15] = 0x65; it[16] = 0x26 }   // (1600 - 103) / 0.0578125 = 0x6526
        assertEquals(60, EngineWatchClient.boost(a0, loaded))
        val c = EngineWatchClient { listOf(a0) }.also { it.configure(true, 1000L, 0, sink) }
        step(c, 0) { DiagReply.Ok(loaded, 0x7E8) }
        assertEquals(60, sig["boost"])
    }

    /** The A/C pressure: byte 21 x 0.2 bar of the same reply (0x1C = 5.6), the app's alone: the board is never sent it. */
    @Test fun theAcPressureFrom21A0() {
        val a0 = DdtAsset.req(engine, "21A0")
        val idle = DdtAsset.bytes("61A0B3BE650D7A0D02EB02F00000003C705F00031C0000000000")
        fun with(raw: Int) = idle.copyOf().also { it[20] = raw.toByte() }
        assertEquals(5.6, EngineWatchClient.acPressure(a0, idle)!!, 1e-9)
        assertNull(EngineWatchClient.acPressure(a0, idle.copyOf(20)))                    // a short reply: no byte 21
        val c = EngineWatchClient { listOf(a0) }.also { it.configure(true, 1000L, 0, sink) }
        assertNull(c.acPressure(0))
        fun read(at: Long, raw: Int): Double? { assertEquals("21A0", step(c, at) { DiagReply.Ok(with(raw), 0x7E8) }?.hex); return c.acPressure(at) }
        assertNull("the first read may be a stray", read(0, 225))
        assertNull(read(1100, 17))
        assertEquals(3.4, read(2200, 17)!!, 1e-9)                                        // three: the stray is out
        assertEquals(3.4, read(3300, 0)!!, 1e-9)                                         // nor does a later one show
        assertEquals(3.4, read(4400, 27)!!, 1e-9)
        assertEquals(5.4, read(5500, 27)!!, 1e-9)                                        // the compressor on: it follows
        assertTrue("ac_press" !in sig)
        assertEquals(5.4, c.acPressure(15_400)!!, 1e-9)
        assertNull("no read for 10 s: no value", c.acPressure(15_600))
        assertNull("after a pause three again", read(20_000, 0))
        assertNull(read(21_100, 17))
        assertEquals(3.4, read(22_200, 17)!!, 1e-9)
        c.reset(22_200)
        assertNull(c.acPressure(22_200))
    }

    /**
     * The start window (owner 2026-12-15: every value, as often as it goes, around the start): from
     * the ignition (rpm 0) to 60 s after the engine runs, `21 A0/A1/A2` (and A6 when owed) on a
     * 50 ms cycle; after it a cycle every interval (250 ms): A0, A1, A2 and A6 or one of the rest
     * in its spare time. With the ECU answering in 40 ms: ~17 reads a second in the window, 16
     * after (each of the three 4/s).
     */
    @Test fun theStartWindowReadsTheThreeAsOftenAsItGoes() {
        var rpm: Double? = 0.0
        val c = EngineWatchClient { engine.reads }.also { it.rpm = { rpm }; it.configure(true, 250L, 0, sink) }
        fun second(from: Long): List<String> {
            val asked = ArrayList<String>()
            var t = from
            while (t < from + 1000) {
                val q = c.due(t)
                if (q == null) { t += 5; continue }
                if (isSes(q)) { c.done(q, sesOk(q), t, sink); continue }
                t += 40                                                   // the ECU's reply
                c.done(q, s3000(q), t, sink)
                asked += q.hex
            }
            return asked
        }
        val ign = second(0)                                               // ignition on, engine off
        assertTrue("$ign", ign.size >= 10)
        assertEquals(setOf("21A0", "21A1", "21A2", "21A6"), ign.toSet())
        rpm = 800.0
        val run = second(1_000)                                           // started: still the window
        assertTrue("$run", run.size >= 10)
        assertEquals(setOf("21A0", "21A1", "21A2", "21A6"), run.toSet())
        val after = second(62_000)                                        // 61 s after the start
        assertTrue("$after", after.size in 15..17)
        assertTrue("$after", EngineWatchClient.HEAD.all { h -> after.count { it == h } == 4 })
        assertTrue("$after", after.any { it !in EngineWatchClient.HEAD })
        rpm = null                                                        // no feed: the interval
        assertTrue(second(70_000).size in 15..17)
    }

    /**
     * Owner 2026-12-17: `21 A0/A1/A2` at 4 Hz or more each at the default 250 ms cycle, on a
     * virtual clock, while the S3000 and the link answer within 50 ms; never two requests out, never
     * a request sooner than GAP_MS after the reply before it (never faster than the ECU answers);
     * A6 and the rest still come round in the spare time. Slower (70 ms: the three take 240 of the
     * 250 ms, no spare time), the owed reads still come every LATE_CYCLES cycles and the three keep
     * ~94 % (3.75 Hz).
     */
    @Test fun theThreeAt4HzWithoutOverloadingTheEcu() {
        for (rtt in listOf(5L, 20L, 35L, 50L, 70L)) {
            val c = EngineWatchClient { engine.reads }.also { it.configure(true, PollConfig().interval(PollConfig.ENGINE_WATCH)!!, 0, sink) }
            val asked = HashMap<String, Int>()
            var t = 0L; var lastReply = -1_000L
            val gaps = ArrayList<Long>()
            while (t < 60_000) {
                val q = c.due(t)
                if (q == null) { t += 1; continue }
                assertNull("two requests out", c.due(t))
                if (!isSes(q)) { gaps += t - lastReply; asked.merge(q.hex, 1, Int::plus) }
                t += rtt
                c.done(q, if (isSes(q)) sesOk(q) else s3000(q), t, sink)
                lastReply = t
            }
            assertTrue("rtt $rtt: ${gaps.min()} ms after a reply", gaps.min() >= EngineWatchClient.GAP_MS)
            val per = EngineWatchClient.HEAD.map { (asked[it] ?: 0) / 60.0 }
            if (rtt <= 50) assertTrue("rtt $rtt: $per", per.all { it >= 3.98 })
            else assertTrue("rtt $rtt: $per", per.all { it >= 3.7 })
            // the others still come round: A6 and the file's other reads
            val rest = asked.filterKeys { it !in EngineWatchClient.HEAD }
            assertTrue("rtt $rtt: $rest", (rest["21A6"] ?: 0) > 0 && rest.size >= 10)
        }
    }

    /** A refused engine read stays in the rotation (owner 2026-12-17: no read leaves by itself), said in the log. */
    @Test fun aRefusedEngineReadStaysAndIsLogged() {
        val c = EngineWatchClient { engine.reads }.also { it.configure(true, 1000L, 0, sink) }
        val lines = ArrayList<String>()
        c.onNote = { lines += it }
        assertEquals("21A0", step(c, 0) { DiagReply.Negative(0x12) }!!.hex)
        assertEquals(listOf("engine 21A0: refused (7F 12)"), lines)
        val asked = (1..6).map { i -> step(c, 1000L * i) { q -> DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(40), 0) }!!.hex }
        assertTrue("$asked", "21A0" in asked)                                  // the next cycle asks it again
    }

    // ---- a block --------------------------------------------------------------------------------

    @Test fun aBlockAsksItsIdentOnceThenItsCodesEachInterval() {
        val def = Blocks.ALL.first { it.key == "climate" }
        val c = onCar(def).also { it.configure(true, 60000L, 0, sink) }
        assertEquals("2180", step(c, 0) { ok("6180" + "00".repeat(20)) }!!.hex)
        assertEquals("17FF00", step(c, 10) { ok("5702012340045660") }!!.hex)
        assertEquals(2, sig["dtc_climate"])
        assertEquals(2, c.view(10).dtc)
        assertNull(c.due(59_000))
        assertEquals("17FF00", c.due(60_010)!!.hex)
        assertEquals(0x744, c.due(60_010)!!.tx)
    }

    /** No block leaves by itself (owner, 2026-12-17 and 2026-12-22): a refusal or a silence only makes the next ask later. */
    @Test fun aRefusedOrSilentBlockAsksAgainLaterNeverStops() {
        val c = onCar(Blocks.ALL.first { it.key == "climate" }).also { it.configure(true, 10000L, 0, sink) }
        step(c, 0) { DiagReply.Negative(0x11) }           // 21 80 refused: skipped
        step(c, 0) { DiagReply.Negative(0x11) }           // 17 FF 00 refused: later
        assertEquals("backoff", c.state)
        assertEquals("7F 11", c.lastWhy)
        assertNull(c.due(19_000))                         // the interval doubled
        assertEquals("17FF00", step(c, 20_000) { DiagReply.Timeout }!!.hex)
        assertEquals("10C0", step(c, 20_000) { DiagReply.Timeout }!!.hex)   // silent: once more, in its session
        assertNull(c.due(59_000))                         // doubled again
        var t = 60_000L
        repeat(6) { step(c, t) { DiagReply.Timeout }; t += BlockClient.SLOW_MAX_MS }
        assertEquals("10C0", step(c, t) { ok("50C0") }!!.hex)   // never longer than SLOW_MAX_MS, never "never"
        assertEquals("17FF00", step(c, t) { ok("5700") }!!.hex)
        assertEquals("live", c.state)
        assertEquals("17FF00", c.due(t + 10_000)!!.hex)   // a good read: its own interval again, outside the session first
    }

    /** The climate's and the UCH's codes are on their interval; the engine's stop asks them at once too ([BlockClient.soon]). */
    @Test fun aScheduledBlockIsAskedOnItsIntervalAndAtOnceAfterTheStop() {
        val c = onCar(Blocks.ALL.first { it.key == "climate" }).also { it.idsOk = { false }; it.configure(true, 60000L, 0, sink) }
        assertTrue(!c.byEvent)
        assertEquals("17FF00", step(c, 10) { ok("5700") }!!.hex)
        assertNull(c.due(30_000))
        c.soon(30_000)
        assertEquals("17FF00", c.due(30_000)!!.hex)
        assertEquals(setOf("climate", "uch"), Blocks.ALL.filter { it.scheduled }.map { it.key }.toSet())
    }

    /**
     * The steering, the ABS, the UPC, the roof and the airbag get no `10 C0` from the
     * poller's schedule in the middle of a drive. They are read by event: once when the ignition
     * is on with the engine not running, once after it stops; while the engine runs, never.
     * No speed is looked at: it is a schedule («Діагностика» reads them at any speed).
     */
    @Test fun theOtherBlocksAreReadByEventNeverOnASchedule() {
        for (key in listOf("abs", "dae", "upc", "roof", "airbag")) {
            val c = onCar(Blocks.ALL.first { it.key == key }).also { it.idsOk = { false }; it.configure(true, null, 0, sink) }
            assertTrue(key, c.byEvent)
            assertNull("$key: nothing before an event", c.due(0))
            c.soon(1000)                                             // the ignition, the engine not running
            val asked = ArrayList<String>()
            var t = 1000L
            repeat(6) { step(c, t) { q -> asked += q.hex; when (q.hex) { "10C0" -> ok("50C0"); "17FF00" -> if ("10C0" in asked || key == "roof") ok("5700") else DiagReply.Negative(0x80); "210F" -> ok("610FFFFFFFFF"); "2104" -> ok("6104" + "00".repeat(17)); else -> ok("5200") } }; t += 10 }
            assertEquals(key, if (key == "roof") listOf("17FF00", "210F", "2104") else listOf("17FF00", "10C0", "17FF00"), asked)
            for (later in listOf(60_000L, 600_000L, 3_600_000L)) assertNull("$key: once, then nothing all the drive", c.due(later))
            c.soon(4_000_000)                                        // the engine stopped
            assertNotNull(key, c.due(4_000_000))
            c.rest()                                                 // the engine runs again before it was read
            assertNull(key, c.due(4_000_010))
        }
        assertNull(PollConfig.pace("blk_abs"))                       // no interval to choose
        assertEquals(60_000L, PollConfig.pace("blk_uch")!!.default)
    }

    /** A block read by event that is silent is asked again a few times while the event lasts, then left when the engine runs. */
    @Test fun aSilentBlockReadByEventIsRetriedOnlyUntilTheEngineRuns() {
        val c = onCar(Blocks.ALL.first { it.key == "upc" }).also { it.idsOk = { false }; it.configure(true, null, 0, sink) }
        c.soon(0)
        assertEquals("17FF00", step(c, 0) { DiagReply.Timeout }!!.hex)
        assertEquals("10C0", step(c, 0) { DiagReply.Timeout }!!.hex)
        assertNull(c.due(BlockClient.EVENT_RETRY_MS))
        assertEquals("10C0", step(c, 2 * BlockClient.EVENT_RETRY_MS) { DiagReply.Timeout }!!.hex)
        assertEquals("backoff", c.state)
        c.rest()
        assertNull(c.due(10_000_000))
    }

    /**
     * A block as mo-4580's CAN ring has it on 2026-12-22: a read is answered only while its `10 C0`
     * session is open, and that lapses by itself (the UCH answered `17 FF 00` 5.4 s after the
     * last `10 C0`, boot 2190 21:08:40, and not 7.2 s after it, 20:57:44); outside it: silence.
     */
    private inner class SilentOutside(val codes: String, val opens: Boolean = true) {
        var openedAt = -1_000_000L
        val asked = ArrayList<String>()
        fun reply(q: DiagReq, now: Long): DiagReply {
            asked += q.hex
            if (q.hex == "10C0" && opens) { openedAt = now; return ok("50C0") }
            if (q.hex == "17FF00" && now - openedAt < 5_500) return ok(codes)
            if (q.hex == "21AA" && now - openedAt < 5_500) return ok("61AA1A00")   // the lock's signs, as the port gives them
            return DiagReply.Timeout
        }
    }

    /** The steering and the UPC: silent to a plain `17 FF 00` (22:13:50, 22:13:53, the engine running), answering after `10 C0` (21:05:45). */
    @Test fun aBlockSilentWithNoSessionIsReadInsideOne() {
        for ((key, codes, n) in listOf(Triple("dae", "5700", 0), Triple("upc", "5701920F47", 1))) {
            val c = onCar(Blocks.ALL.first { it.key == key }).also { it.idsOk = { false }; it.configure(true, null, 0, sink); it.soon(0) }
            val ecu = SilentOutside(codes)
            var t = 0L
            while (true) { step(c, t) { ecu.reply(it, t) } ?: break; t += 20 }
            assertEquals(key, listOf("17FF00", "10C0", "17FF00"), ecu.asked)
            assertEquals(key, "live", c.state)
            assertEquals(key, n, sig["dtc_$key"])
            assertEquals(key, 1, c.reads)
            // the session is left to lapse; one silence is no proof, so the next event tries outside it once more
            ecu.asked.clear(); t = 1_000_000; c.soon(t)
            while (true) { step(c, t) { ecu.reply(it, t) } ?: break; t += 20 }
            assertEquals(key, listOf("17FF00", "10C0", "17FF00"), ecu.asked)
        }
    }

    /** The UCH's codes on their interval: silent whenever the indicators' session had lapsed, now read each time. */
    @Test fun theUchsCodesAreReadEachIntervalNotOnlyInAnothersSession() {
        val c = onCar(Blocks.ALL.first { it.key == "uch" }).also { it.idsOk = { false }; it.configure(true, 60_000L, 0, sink) }
        val ecu = SilentOutside("5700").also { it.openedAt = 0 }
        for (t in 0L..620_000L step 50) step(c, t) { ecu.reply(it, t) }
        assertEquals(11, c.reads)
        // the first in another's session; then silent outside it at the 2nd, 3rd, 5th and 9th pass, straight in it between
        assertEquals(10, ecu.asked.count { it == "10C0" })
        assertEquals(11 + 4, ecu.asked.count { it == "17FF00" })
        assertEquals(1, ecu.asked.count { it == "21AA" })   // no 9500: once a link session
    }

    /** One stray silence gives a block one session, not a session each pass to the end of the link. */
    @Test fun aStraySilenceIsForgottenWhenTheBlockAnswersOutsideASession() {
        for (key in listOf("uch", "climate")) {
            val c = onCar(Blocks.ALL.first { it.key == key }).also { it.idsOk = { false }; it.configure(true, 60_000L, 0, sink) }
            val asked = ArrayList<String>()
            for (pass in 0L..9L) {
                var stray = pass == 3L
                while (true) step(c, pass * 60_000) { q ->
                    if (q.hex == "21AA") return@step ok("61AA1A00")
                    asked += q.hex
                    if (stray) { stray = false; DiagReply.Timeout } else if (q.hex == "10C0") ok("50C0") else ok("5700")
                } ?: break
            }
            assertEquals(key, listOf("17FF00", "17FF00", "17FF00", "17FF00", "10C0", "17FF00") + List(6) { "17FF00" }, asked)
        }
    }

    /** A block that wanted its session for long, then answers outside it: at most [BlockClient.SES_MAX] passes later the session is gone. */
    @Test fun aLongKeptSessionIsGivenUpWhenTheBlockAnswersWithoutIt() {
        val c = onCar(Blocks.ALL.first { it.key == "uch" }).also { it.idsOk = { false }; it.configure(true, 60_000L, 0, sink) }
        val ecu = SilentOutside("5700")
        var free = -1L
        val opens = ArrayList<Long>()
        for (pass in 0L..99L) while (true) step(c, pass * 60_000) { q ->
            if (q.hex == "10C0") opens += pass
            if (pass >= 40 && q.hex == "17FF00") { if (free < 0) free = pass; ok("5700") } else ecu.reply(q, pass * 60_000)
        } ?: break
        assertEquals((0L..39L).toList(), opens.filter { it < 40 })
        assertTrue("$opens", opens.last() < 40 + BlockClient.SES_MAX)
        assertEquals(100, c.reads)
    }

    /** A block with no session in its DDT file gets none for its silence either. */
    @Test fun aSilentBlockWithNoKnownSessionIsNotGivenOne() {
        for (key in listOf("escl", "fpa", "gearbox", "cluster", "lpg")) {
            val c = onCar(Blocks.ALL.first { it.key == key }).also { it.idsOk = { false }; it.configure(true, null, 0, sink); it.soon(0) }
            val asked = ArrayList<String>()
            for (t in 0L..300_000L step 1000) step(c, t) { asked += it.hex; DiagReply.Timeout }
            assertEquals(key, setOf("17FF00"), asked.toSet())
        }
    }

    /**
     * A block silent to `10 C0` too (the steering with the ignition off, boot 2190 21:10:37) costs
     * one request more in all, then one a pass; the blocks beside it are asked just what they were.
     */
    @Test fun aBlockSilentInItsSessionTooNeitherFloodsTheBusNorHoldsTheOthers() {
        fun run(withSilent: Boolean): Triple<List<String>, List<Long>, Long> {
            fun block(key: String) = onCar(Blocks.ALL.first { it.key == key }).also { it.idsOk = { false } }
            val climate = block("climate").also { it.configure(true, 10_000L, 0, sink) }
            val roof = block("roof").also { it.configure(true, null, 0, sink); it.soon(0) }
            val dae = block("dae").also { if (withSilent) { it.configure(true, null, 0, sink); it.soon(0) } }
            val s = PollScheduler(listOf(dae, climate, roof))
            val others = ArrayList<String>(); val silentAt = ArrayList<Long>()
            var t = 0L
            while (t < 1_800_000) {
                val p = s.next(t)
                if (p == null) { t += 50; continue }
                val r = when {
                    p.client === dae -> { silentAt += t; t += 1_000; DiagReply.Timeout }
                    p.req.hex == "17FF00" -> { t += 20; ok("5700") }
                    else -> { t += 20; ok("61" + p.req.hex.substring(2) + "00".repeat(17)) }
                }
                if (p.client !== dae) others += "%03X %s".format(p.req.tx, p.req.hex)
                s.done(r, t, sink)
            }
            return Triple(others, silentAt, climate.reads)
        }
        val (alone, _, readsAlone) = run(false)
        val (beside, silentAt, readsBeside) = run(true)
        assertEquals(alone.filter { it.startsWith("74B") }, beside.filter { it.startsWith("74B") })
        assertEquals(setOf("744 17FF00"), beside.filter { it.startsWith("744") }.toSet())
        assertTrue("$readsAlone alone, $readsBeside beside", readsAlone - readsBeside <= 1)
        // 0 s twice (17FF00, 10C0), then 30, 60, 120, 240 s apart and 240 s from then on
        assertEquals(listOf(1_000L), silentAt.zipWithNext { a, b -> b - a }.filter { it < 30_000 })
        assertTrue("$silentAt", silentAt.size <= 12)
    }

    /**
     * DDT `Esp_X84_Bosch8.0_F05_Vdiag_0A` «*ReadFreezeFrame» `12 00 04 00 00` (FFN byte 2, FirstDTC
     * bytes 4-5): asked once for each new code, in the pass that found it.
     */
    @Test fun aNewCodeOfTheAbsIsFollowedByItsFreezeFrameOnce() {
        val c = onCar(Blocks.ALL.first { it.key == "abs" }).also { it.idsOk = { false }; it.configure(true, 60000L, 0, sink); it.soon(0) }
        val frames = ArrayList<String>()
        c.onFreeze = { code, hex -> frames += "$code=$hex" }
        assertEquals("17FF00", step(c, 0) { ok("5702501340504160") }!!.hex)
        assertEquals("1200045013", step(c, 10) { ok("5200045013AA") }!!.hex)
        assertEquals("1200045041", step(c, 20) { DiagReply.Negative(0x12) }!!.hex)
        assertEquals(listOf("5013=5200045013AA", "5041=7F 12"), frames)
        assertNull(c.due(30))
        c.soon(60_020)                                        // the next event
        assertEquals("17FF00", step(c, 60_020) { ok("5703501340504160505560") }!!.hex)
        assertEquals("1200045055", c.due(60_030)!!.hex)       // the new one alone
    }

    /**
     * mo-4580, 2026-12-15 18:20:21 UTC (boot 2151): the ABS answered `7F 80` (not in this session)
     * to `21 80` and `17 FF 00`.
     */
    @Test fun theAbsSaysNotInThisSessionAndGetsItsOwn() {
        val c = onCar(Blocks.ALL.first { it.key == "abs" }).also { it.configure(true, 60000L, 0, sink); it.soon(0) }
        val asked = ArrayList<String>()
        // it opens the session and asks again (DDT: its `10 C0` is the plain «Start Diagnostic Session»)
        repeat(4) { i -> step(c, i * 10L) { q -> asked += q.hex; if (q.hex == "10C0") ok("50C0") else if (asked.size <= 1) DiagReply.Negative(0x80) else ok("5700") } }
        assertEquals(listOf("2180", "10C0", "2180", "17FF00"), asked)
        assertEquals("live", c.state)
        // a block whose DDT file is not known gets none: it only asks later
        for (k in listOf("escl", "fpa", "gearbox", "cluster", "lpg"))
            assertTrue(k, !Blocks.ALL.first { it.key == k }.session)
        for (k in listOf("abs", "dae", "uch", "upc", "airbag", "climate", "roof"))
            assertTrue(k, Blocks.ALL.first { it.key == k }.session)
        assertTrue(!Blocks.ENGINE.session)
        val lock = onCar(Blocks.ALL.first { it.key == "escl" }).also { it.idsOk = { false }; it.configure(true, 60000L, 0, sink); it.soon(0) }
        step(lock, 0) { DiagReply.Negative(0x80) }
        assertEquals("backoff", lock.state)
        assertEquals("7F 80", lock.lastWhy)
        assertEquals("17FF00", lock.due(1_000_000)!!.hex)
    }

    /** The UCH as a block: `7F 80` -> `10 C0`, the read again, no `10 81`. */
    @Test fun theUchBlockReadsInItsSessionWithoutClosingIt() {
        val c = onCar(Blocks.ALL.first { it.key == "uch" }).also { it.configure(true, 60000L, 0, sink) }
        var ses = false
        val uch: (DiagReq) -> DiagReply = { q ->
            when (q.hex) {
                "10C0" -> { ses = true; ok("50C0") }
                "2180" -> if (ses) ok("6180" + "00".repeat(20)) else DiagReply.Negative(0x80)
                "17FF00" -> if (ses) ok("5701" + "503140") else DiagReply.Negative(0x80)
                "21AA" -> if (ses) ok("61AA1A00") else DiagReply.Negative(0x80)
                else -> DiagReply.Timeout
            }
        }
        val asked = ArrayList<String>()
        var t = 0L
        repeat(6) { step(c, t, uch)?.let { asked += it.hex }; t += 10 }
        assertEquals(listOf("2180", "10C0", "2180", "17FF00", "21AA"), asked)
        assertEquals(1, sig["dtc_uch"])
        assertEquals("5031 (40)", c.codesText())
        asked.clear(); ses = false; t = 60_100
        repeat(4) { step(c, t, uch)?.let { asked += it.hex }; t += 10 }
        assertEquals(listOf("17FF00", "10C0", "17FF00"), asked)
    }

    /**
     * mo-4580, 2026-12-15 (boot 2151): Check Injection on; the board's stop-frame `17 FF 00` to
     * 0x7E0 at 17:59:55.9 UTC got no reply, and no app read asked the engine's codes at all. The
     * engine's codes are on by default, first in the queue, never stopped by a silent ECU.
     */
    @Test fun theEngineCodesAreOnByDefaultAndKeepAskingThroughSilence() {
        assertTrue(PollConfig().isOn(PollConfig.ENGINE_CODES))
        assertEquals(5_000L, PollConfig().interval(PollConfig.ENGINE_CODES))   // a code's moment within 5 s (owner, 2026-12-22)
        val c = onCar(Blocks.ENGINE).also { it.configure(true, 30_000L, 0, sink) }
        var t = 0L
        repeat(6) { assertEquals("17FF00", step(c, t) { DiagReply.Timeout }!!.hex); t += 30_000 }
        assertEquals("backoff", c.state)
        assertEquals(0x7E0, c.due(t)!!.tx)
        // then it answers: two codes (Renault KWP: code, status)
        assertEquals("17FF00", step(c, t) { ok("5702" + "023520" + "030060") }!!.hex)
        assertEquals(2, sig["eng_dtc_n"])
        assertEquals("0235 (20), 0300 (60)", c.codesText())
        assertEquals(2, c.dtcNow)
        assertEquals("live", c.state)
    }

    /**
     * This engine's own `17 FF 00` reply (`../MeganeCAN/notes/dt4all log`, line 12, 2026-06-14):
     * six entries, named by the car file (RenScan's scan: pyren's S3000 10088); 2502 is not in it.
     */
    @Test fun theEngineCodesOfThisCarByTheCarFilesNames() {
        assertEquals("DF004 ЦЕПЬ ДАТЧИКА ДАВЛЕНИЯ ТУРБОНАДДУВА", car[0x7E0]!!.names["0235"])
        val c = BlockClient(Blocks.ENGINE) { car[0x7E0] }.also { it.configure(true, 30_000L, 0, sink) }
        step(c, 0) { ok("57060638DE25022E0235C50243DF0243610243 62".replace(" ", "")) }
        assertEquals(4, sig["eng_dtc_n"])                       // six records, four codes
        assertEquals(2, c.dtcNow)                               // 2502 (2E) and 0243 (61, 62) are there now
        val t = c.codesText()
        assertTrue(t, t.startsWith("0638 DF079 "))
        assertTrue(t, ", 2502 (2E), 0235 DF004 " in t)
        assertTrue(t, "0243 DF054 " in t && t.endsWith("(DF 61 62)"))
    }

    /**
     * mo-4580, 2026-12-20 15:04 (Companion 2.0.10): «INJECTION: fault codes 4» with no lamp. `0638`
     * three times, each record only stored (DDT S3000_A791 StatusDTC: DE air chain, C1 springs check,
     * CA limp-home; bit 0x20 «présente» clear), and `2502` 6E present and stored: two codes, one now.
     * At the stop the ECU said `0638 EA` (limp-home present and stored) for a second: then two now.
     */
    @Test fun theCodesAreCountedOnceAndThoseThereNowApart() {
        val c = BlockClient(Blocks.ENGINE) { car[0x7E0] }.also { it.configure(true, 30_000L, 0, sink) }
        step(c, 0) { ok("57040638DE25026E0638C10638CA") }
        assertEquals(2, c.dtc)
        assertEquals(2, sig["eng_dtc_n"])
        assertEquals(1, c.dtcNow)
        assertEquals(2, c.view(0).dtc)
        assertEquals(1, c.view(0).dtcNow)
        assertTrue(c.codesText(), c.codesText().startsWith("0638 DF079 ") && c.codesText().contains("(DE C1 CA)"))
        assertEquals(listOf(0xDE, 0x6E, 0xC1, 0xCA), c.current()!!.list.map { it.status })
        step(c, 30_000) { ok("57040638DE25026E0638C10638EA") }
        assertEquals(2, c.dtcNow)
        assertEquals(0, c.dtcNowLong)                                // there now for 30 s only
        step(c, 160_000) { ok("57040638DE25026E0638C10638EA") }
        assertEquals(2, c.dtcNowLong)                                // both there since 30 s: two minutes on
        step(c, 190_000) { ok("57040638DE25024E0638C10638EA") }
        assertEquals(1, c.dtcNowLong)                                // 2502 went: it starts over
        assertEquals(1, c.view(190_000).dtcNowLong)
        step(c, 220_000) { ok("5700") }
        assertEquals(0, c.dtc)
        assertEquals(0, c.dtcNow)
    }

    /** No scan, a block the car does not have, a block with no list of codes (the UCH: pyren's FAILFLAG): nothing is asked. */
    @Test fun aBlockIsPolledOnlyWhenTheCarFileHasItWithCodesToAsk() {
        val notScanned = BlockClient(Blocks.ENGINE).also { it.configure(true, 30_000L, 0, sink) }
        assertNull(notScanned.due(0)); assertTrue(!notScanned.present)
        val roof = BlockClient(Blocks.ALL.first { it.key == "roof" }) { car[0x74B] }.also { it.configure(true, 60_000L, 0, sink) }
        assertNull(roof.due(0)); assertTrue(!roof.present)
        // the UCH's scan names no faults request (pyren's FAILFLAG): its DDT file's `17FF00` is asked
        val uch = BlockClient(Blocks.ALL.first { it.key == "uch" }) { car[0x745]!!.copy(flags = null) }.also { it.idsOk = { false }; it.configure(true, 60_000L, 0, sink) }
        assertEquals("FAILFLAG", car[0x745]!!.std)
        assertTrue(uch.present); assertEquals("17FF00", uch.due(0)!!.hex)
        val abs = BlockClient(Blocks.ALL.first { it.key == "abs" }) { car[0x740] }.also { it.configure(true, 60_000L, 0, sink); it.soon(0) }
        assertTrue(abs.present)
        assertEquals("2180", abs.due(0)!!.hex)
    }

    /** A block the scan found after the poller started is asked from then on; a new scan without it stops it. */
    @Test fun theCarFileIsReadEachTimeNotOnce() {
        var block: CarFile.Block? = null
        val c = BlockClient(Blocks.ENGINE) { block }.also { it.configure(true, 30_000L, 0, sink) }
        assertNull(c.due(0))
        block = car[0x7E0]
        assertEquals("17FF00", c.due(10)!!.hex)
        block = null
        assertNull(c.due(20))
    }

    /** A UDS block: `19 02 AF`, four bytes a code, the count is the entries'. */
    @Test fun aUdsBlockIsAskedWith1902AndItsCodesCounted() {
        val def = Blocks.ALL.first { it.key == "airbag" }
        val c = BlockClient(def) { CarFile.Block(def.tx, "1", "X", "UDS", "AIRBAG", "1902AF", "GB", mapOf("9A12" to "DF031 Squib")) }
            .also { it.configure(true, 60_000L, 0, sink); it.soon(0) }
        step(c, 0) { ok("6180" + "00".repeat(20)) }
        assertEquals("1902AF", step(c, 10) { ok("5902FF" + "9A1213C9" + "010200 08".replace(" ", "")) }!!.hex)
        assertEquals(2, sig["dtc_airbag"])
        assertEquals("9A12 DF031 Squib (C9), 0102 (08)", c.codesText())
        assertEquals(1, c.dtcNow)                               // UDS: testFailed (bit 0) on 9A12 alone
    }

    /** The engine's codes never open a session of their own: only through the shared one (EngineSessionTest). */
    @Test fun theEngineCodesWithoutTheSharedSessionOpenNone() {
        val c = onCar(Blocks.ENGINE).also { it.configure(true, 30_000L, 0, sink) }
        assertEquals("17FF00", step(c, 0) { DiagReply.Negative(0x80) }!!.hex)
        assertEquals("backoff", c.state)
        assertEquals("17FF00", c.due(1_000_000)!!.hex)          // again later, never a 10 C0 of its own
    }

    // ---- the DDT watch --------------------------------------------------------------------------

    private fun row(name: String, ms: Int) = WatchRow.Row("744", "21C1", ms, 9, 0, 8, false, 5, 1, -400, name, "C", 1)

    @Test fun watchRowsEachAtTheirPaceAndTheirValues() {
        val rows = listOf(row("ddt_a", 1000), row("ddt_b", 3000))
        val c = DdtWatchClient { rows }.also { it.configure(true, null, 0, sink) }
        var asked = 0
        var t = 0L
        while (t <= 6000) {
            c.due(t)?.let { q -> c.done(q, ok("61C1" + "00".repeat(6) + "8C00"), t, sink); asked++ }
            t += 100
        }
        assertEquals(300, sig["ddt_a"])
        assertEquals(300, sig["ddt_b"])
        // a: 0..6 s every second; b: every 3 s
        assertEquals(9, asked)
    }

    @Test fun aRefusedRowIsParked() {
        val rows = listOf(row("ddt_a", 1000))
        val c = DdtWatchClient { rows }.also { it.configure(true, null, 0, sink) }
        step(c, 0) { DiagReply.Refused(7, "obd_addr") }
        assertEquals("parked", c.rowState("ddt_a"))
        assertNull(c.due(10_000))
        assertEquals("stopped", c.state)
    }

    @Test fun aParkedValueTakenAwayAndTakenAgainIsReadAgain() {
        var rows = listOf(row("ddt_a", 1000))
        val c = DdtWatchClient { rows }.also { it.configure(true, null, 0, sink) }
        step(c, 0) { DiagReply.Refused(7, "obd_addr") }
        assertEquals("parked", c.rowState("ddt_a"))
        rows = emptyList()                                  // «Не читати»
        assertNull(c.due(2_000))
        assertEquals("idle", c.rowState("ddt_a"))
        rows = listOf(row("ddt_a", 1000))                   // «Читати постійно» again
        val q = c.due(3_000)!!
        assertEquals("idle", c.state)
        c.done(q, ok("61C1" + "00".repeat(6) + "8C00"), 3_000, sink)
        assertEquals("live", c.rowState("ddt_a"))
        assertEquals("live", c.state)
        assertEquals(300, sig["ddt_a"])
    }

    @Test fun watchCutIsTheBoardsCut() {
        // byte 9, 8 bits, x0.5 - 40 as x10: 0x8C -> 300
        assertEquals(300, WatchRow.cut(DdtDecode.parseHex("61C10000000000008C")!!, row("x", 1000)))
        // signed 12 bits across two bytes, MSB-first from bit 4 of byte 3
        val r = WatchRow.Row("7E0", "21A0", 1000, 3, 4, 12, true, 1, 1, 0, "y", "", 0)
        assertEquals(-1, WatchRow.cut(DdtDecode.parseHex("61A00FFF")!!, r))
        assertNull(WatchRow.cut(DdtDecode.parseHex("61A00F")!!, r))
    }
}
