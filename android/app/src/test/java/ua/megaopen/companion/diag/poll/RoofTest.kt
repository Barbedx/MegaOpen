package ua.megaopen.companion.diag.poll

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.ddt.DdtIdent
import ua.megaopen.companion.diag.CarFile
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.LinkStats
import ua.megaopen.companion.link.Pipe
import java.util.concurrent.atomic.AtomicLong

/** The roof's block by `UCT_E84_SERIE_3`: what is asked, in what order, and how the replies are cut. */
class RoofTest {
    private val file = DdtAsset.ecu(DdtIdent.ROOF)
    private val uk = RoofText(true)
    private val sink = SigSink { _, _ -> }

    /** The block as this car's scan has it (mo-4580, 2026-12-16: 10037, `UCT_E84PSP_0004_04_A`), one of its names. */
    private val block = CarFile.Block(0x74B, "10037", "UCT_E84PSP_0004_04_A", "STD_A", "БЛОК КЕРУВАННЯ ЛЮКОМ", "17FF00", "UK",
        mapOf("90A1" to "DF024 ВИМИКАЧ ЗАБЛОКОВАНОГО ДАХУ"))

    private fun ok(hex: String) = DiagReply.Ok(DdtAsset.bytes(hex), 0x76B)

    /** `61 04`, 19 bytes: the mode at byte 16, the global error at 15, the cycles at 18-19. */
    private fun general(error: String, mode: String, cycles: String) = "6104" + "00".repeat(12) + error + mode + "00" + cycles

    private fun client(more: () -> Unit = {}) = BlockClient(Blocks.ALL.first { it.key == "roof" }) { block }.also { c ->
        c.idsOk = { false }
        c.inSession = { q -> CarReads.request(file.reads, q)!!.session }
        c.onMore = more
        c.configure(true, null, 0, sink); c.soon(0)
    }

    /** Every request of [c] from [t] on, answered by [ecu], until it asks nothing. */
    private fun run(c: BlockClient, ecu: (DiagReq) -> DiagReply): List<String> {
        val asked = ArrayList<String>()
        for (i in 0 until 20) { val q = c.due(i * 10L) ?: break; asked += q.hex; c.done(q, ecu(q), i * 10L, sink) }
        return asked
    }

    private fun read(c: BlockClient) = Roof.read(1000, emptyList(), c.more, c.missed, file.reads)

    @Test fun theFileIsTheRoofsAndSaysWhichReadsWantASession() {
        assertEquals("74B" to "76B", file.head.tx to file.head.rx)
        // this car's ident, mo-4580 boot 2155: 61 80 .. 04 "330" .. 0005 0004
        assertTrue(file.head.ids.any { it.diag == "4" && it.supplier == "330" && it.soft == "0005" })
        assertFalse(file.dtcRequest!!.session)
        assertFalse(DdtAsset.req(file, Roof.CONDITIONS).session)
        assertTrue(DdtAsset.req(file, Roof.GENERAL).session)
    }

    @Test fun aPassIsTheCodesTheConditionsThenTheSessionAndTheGeneralRead() {
        var passes = 0
        val c = client { passes++ }
        val asked = run(c) { q -> when (q.hex) { "17FF00" -> ok("5700"); "210F" -> ok("610F1F0F7F03"); "10C0" -> ok("50C0"); else -> ok(general("00", "04", "0123")) } }
        assertEquals(listOf("17FF00", "210F", "10C0", "2104"), asked)
        assertEquals(1, passes)
        assertTrue(c.whole)
        assertNull(c.due(3_600_000))                                      // once an event
        val r = read(c)
        assertEquals(emptyList<String>(), r.unmet)
        assertEquals(4, r.mode); assertEquals(false, r.error); assertEquals(0x123, r.cycles)
    }

    /** Bits as DDT counts them here (big-endian: 0 = the MSB): byte 5 bit 5 «Trunklid closed» = 0x04, byte 6 bit 6 «Rollo closed» = 0x02. */
    @Test fun theConditionsNotMetByTheirBits() {
        fun of(hex: String) = Roof.read(0, emptyList(), mapOf(Roof.CONDITIONS to DdtAsset.bytes(hex)), emptyMap(), file.reads).unmet
        assertEquals(18, of("610F00000000")!!.size)
        assertEquals(emptyList<String>(), of("610FFFFFFFFF"))
        assertEquals(listOf("Precond 3: Trunklid closed"), of("610FFFFFFBFF"))
        assertEquals(listOf("Precond 4: Rollo closed"), of("610FFFFFFFFD"))
        assertEquals(listOf("Precond 1: Operating voltage"), of("610FFEFFFFFF"))
        assertNull(of("610FFFFF"))                                         // a short reply is not "all met"
    }

    /** `57 02`, then code and status: 0x60 memorized and present, 0x40 only memorized (DDT «Status DTC present» byte 5 bit 2). */
    @Test fun theCodesOfTheFileByName() {
        val req = file.dtcRequest!!
        val present = req.items.first { it.name == "Status DTC present" }
        assertEquals(1L, ua.megaopen.companion.ddt.DdtDecode.raw(DdtAsset.bytes("570190A160"), present))
        assertEquals(0L, ua.megaopen.companion.ddt.DdtDecode.raw(DdtAsset.bytes("570190A140"), present))
        val c = client().also { it.ddtName = { h -> ua.megaopen.companion.ddt.DdtDecode.dtcName(req, h.toInt(16))?.let(uk::code) } }
        val q = c.due(0)!!
        c.done(q, ok("570290A160909140"), 0, sink)
        assertEquals(2, c.dtc); assertEquals(1, c.dtcNow)
        assertEquals("90A1 DF024 Вимикач «дах замкнений» (60), 9091 Датчик Холла «дах відкритий» (40)", c.codesText())
    }

    /** Every code, condition and mode of the file has its Ukrainian words. */
    @Test fun everyTextOfTheFileIsInUkrainian() {
        val codes = file.dtcRequest!!.items.first { it.byte == 3 }.data.enum.values
        assertEquals(66, codes.size)
        val latin = Regex("[A-Za-z]{2,}")
        val known = setOf("EEPROM", "CAN", "UCH", "ABS", "Bus", "Off")
        for (d in codes) {
            val t = uk.code(d)
            assertTrue("$d -> $t", t != d && latin.findAll(t).all { it.value in known })
            assertEquals(d, RoofText(false).code(d))
        }
        assertEquals(codes.size, codes.map(uk::code).distinct().size)
        for (i in DdtAsset.req(file, Roof.CONDITIONS).items) assertTrue(i.name, i.name in RoofText.UNMET)
        val modes = DdtAsset.req(file, Roof.GENERAL).items.first { it.name == "Operating Control Mode" }.data.enum
        assertEquals(RoofText.MODES, (0L until modes.size).map { modes[it] })
        assertEquals("повний", uk.mode(4))
        assertEquals("Час вийшов: закривання кришки багажника P2 (дах закривається) 3", uk.code("Timeout Close trunklid P2 (cl. roof) 3"))
    }

    /** The session refused or a read silent: the rest is still told, nothing is asked again and again. */
    @Test fun aRefusedSessionCostsOnlyTheReadThatWantsIt() {
        var passes = 0
        val c = client { passes++ }
        val asked = run(c) { q -> when (q.hex) { "17FF00" -> ok("5700"); "210F" -> ok("610FFFFFFFFF"); else -> DiagReply.Negative(0x22) } }
        assertEquals(listOf("17FF00", "210F", "10C0"), asked)
        assertEquals(1, passes)
        val r = read(c)
        assertNull(r.cycles); assertEquals(emptyList<String>(), r.unmet)
        assertEquals(mapOf("2104" to "7F 22"), r.missed)
        assertEquals("poll: blk_roof read: cycles without error ?, mode ?, global error ?, conditions not met: none, 2104 not read (7F 22), raw 210F: 610FFFFFFFFF", r.line(uk))
        assertEquals("live", c.state)
    }

    /** A read this block refuses outside a session after all (`7F 21 80`) is asked once more, in one. */
    @Test fun aReadThatWantsASessionGetsItOnce() {
        val asked = run(client()) { q -> when (q.hex) { "17FF00" -> ok("5700"); "10C0" -> ok("50C0"); else -> DiagReply.Negative(0x80) } }
        assertEquals(listOf("17FF00", "210F", "10C0", "210F", "2104", "10C0", "2104"), asked)
    }

    /** This car's block (mo-4580, 2026-12-22 20:12:29, 2.0.15): `17 FF 00` with no session gave `7F 17 80`; the whole pass goes in one. */
    @Test fun theCodesRefusedOutsideASessionAreReadInOne() {
        var passes = 0
        val c = client { passes++ }
        var open = false
        val asked = run(c) { q -> when {
            q.hex == "10C0" -> { open = true; ok("50C0") }
            !open -> DiagReply.Negative(0x80)
            q.hex == "17FF00" -> ok("5700")
            q.hex == "210F" -> ok("610F1F0F7F03")
            else -> ok(general("00", "04", "0123"))
        } }
        assertEquals(listOf("17FF00", "10C0", "17FF00", "210F", "2104"), asked)
        assertEquals(1, passes); assertEquals("live", c.state); assertEquals(0, c.dtc)
        assertEquals(0x123, read(c).cycles)
    }

    /** The log has the whole replies, a cut one too: the car's block is 0004, the file 0000..0002. */
    @Test fun theLogKeepsTheRawReplies() {
        val r = Roof.read(0, emptyList(), linkedMapOf(Roof.CONDITIONS to DdtAsset.bytes("610FFF"), Roof.GENERAL to DdtAsset.bytes("610400AB")), emptyMap(), file.reads)
        assertNull(r.unmet); assertNull(r.cycles)
        assertTrue(r.line(uk), r.line(uk).endsWith(", raw 210F: 610FFF, raw 2104: 610400AB"))
    }

    /** What the car has not confirmed says so on the screen, each value; the codes do not. */
    @Test fun theValuesNotCheckedOnTheCarSaySo() {
        for ((dir, mark) in listOf("values" to "(not checked on the car yet)", "values-uk" to "(ще не перевірено на машині)")) {
            val xml = java.io.File("src/main/res/$dir/strings_service.xml").readText()
            fun marks(n: String) = Regex("<string name=\"$n\">(.*?)</string>").find(xml)!!.groupValues[1].split(mark).size - 1
            assertEquals(dir, listOf(1, 2, 1), listOf("roof_unmet", "roof_mode", "roof_cycles").map(::marks))
            assertEquals(dir, listOf(0, 0, 0), listOf("roof_no_codes", "roof_code_now", "roof_code_stored").map(::marks))
        }
    }

    /** The engine starts in the middle of a pass: what was read is told, the rest is left. */
    @Test fun theEngineRunningEndsThePass() {
        var passes = 0
        val c = client { passes++ }
        c.done(c.due(0)!!, ok("5700"), 0, sink)
        assertFalse(c.whole)
        c.rest()
        assertEquals(1, passes); assertNull(c.due(10))
        assertEquals(setOf("210F", "2104"), c.missed.keys)
    }

    /** Reads and the plain session, nothing else, whatever the block answers. */
    @Test fun nothingButReadsGoesToTheRoof() {
        val replies = listOf(ok("5701909160"), ok("50C0"), DiagReply.Negative(0x80), DiagReply.Negative(0x11), DiagReply.Timeout, ok(general("01", "00", "0000")))
        val seen = HashSet<String>()
        for (seed in 0 until 300) {
            val c = client()
            val rnd = kotlin.random.Random(seed)
            for (i in 0 until 40) { val t = i * 400_000L; val q = c.due(t) ?: run { c.soon(t); c.due(t) } ?: continue; seen += q.hex; c.done(q, replies[rnd.nextInt(replies.size)], t, sink) }
        }
        assertEquals(setOf("17FF00", "210F", "2104", "10C0"), seen)
    }

    /**
     * The chain App.kt builds, run by the poller's own loop with the ignition on and the engine not
     * running: the roof is asked, and what it said goes to the log.
     */
    @Test fun thePollerReadsTheRoofAtTheIgnitionAndSaysIt() = runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("roof").toFile()
        val t = AtomicLong()
        val said = java.util.Collections.synchronizedList(ArrayList<String>())
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val poller = Poller({ q ->
            if (q.tx == 0x74B) asked += q.hex
            when (q.hex) { "17FF00" -> ok("570190A160"); "210F" -> ok("610F1F0F7F01"); "10C0" -> ok("50C0"); "2104" -> ok(general("00", "03", "0007")); else -> DiagReply.Timeout }
        }, java.io.File(dir, "poll.json"), { emptyList() }, { emptyList() }, carBlocks = { mapOf(0x74B to block) }, rpm = { 0.0 }, say = { said += it },
            clock = { t.addAndGet(50) }, pollOn = { mapOf(PollConfig.CLIMATE to false, PollConfig.ENGINE_WATCH to false) },
            moving = { false }, roofFile = { file }, roofText = uk)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pipe = object : Pipe {
            override fun start(rx: (ByteArray, Int) -> Unit, gone: (String) -> Unit) {}
            override fun write(b: ByteArray) = false
            override fun close() {}
        }
        val session = LinkSession(scope, pipe, MutableStateFlow(LinkStats()), MutableSharedFlow(), ended = {})
        try {
            scope.launch { poller.run(MutableStateFlow(session)) }
            val r = withTimeout(20_000) { poller.roof.first { it != null } }!!
            assertEquals(listOf(Roof.Code("90A1", "DF024 Вимикач «дах замкнений»", true)), r.codes)
            assertEquals(listOf("Precond 4: Runtime Hydraulic Pump OK"), Roof.read(0, emptyList(), mapOf(Roof.CONDITIONS to DdtAsset.bytes("610F1F0F7F02")), emptyMap(), file.reads).unmet)
            assertEquals(listOf("Precond 4: Rollo closed"), r.unmet)
            assertEquals(3, r.mode); assertEquals(7, r.cycles)
            withTimeout(5_000) { while (listOf("codes", "read:").any { w -> said.toList().none { it.startsWith("poll: blk_roof $w") } }) kotlinx.coroutines.delay(20) }
            assertTrue(said.toString(), "poll: blk_roof read: cycles without error 7, mode можна закрити, global error no, conditions not met: шторка багажника не закрита, raw 210F: 610F1F0F7F01, raw 2104: ${general("00", "03", "0007")}" in said)
            assertTrue(said.toString(), "poll: blk_roof codes 1, now 1: 90A1 DF024 Вимикач «дах замкнений» (60)" in said)
            kotlinx.coroutines.delay(300)
            assertEquals(listOf("17FF00", "210F", "10C0", "2104"), asked.toList())
        } finally { scope.cancel(); dir.deleteRecursively() }
    }
}
