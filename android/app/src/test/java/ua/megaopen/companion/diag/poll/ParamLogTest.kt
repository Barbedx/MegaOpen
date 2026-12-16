package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.diag.DiagReply

/**
 * Every parameter in the rotations to the app's own log (#452): the engine's, the climate's and
 * the UCH's reads, decoded, one line per request (parts of at most 400), escaped, the identities
 * never. On the car's own replies (boot 2155's ring, `ring-2155-replies.txt`).
 */
class ParamLogTest {
    private val files = mapOf(
        "7E0" to DdtAsset.ecu("S3000_A791_Can_1_X84"),
        "744" to DdtAsset.ecu("Climatisation_regulee_Redesign_P0_X84_SERIE"),
        "745" to DdtAsset.ecu("UCH_84_J84_05_00"),
    )
    private val engine = files.getValue("7E0")

    /** (tx, the file's request, the reply) of every 21 xx the ring holds that its file knows. */
    private val ring: List<Triple<String, Ddt.Request, ByteArray>> by lazy {
        requireNotNull(javaClass.classLoader?.getResource("ring-2155-replies.txt")) { "the fixture is not on the test classpath" }.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { l ->
            val (tx, q, hex) = l.split(' ')
            val req = files[tx]?.requests?.firstOrNull { it.bytes == q } ?: return@mapNotNull null
            Triple(tx, req, DdtAsset.bytes(hex))
        }
    }

    @Test fun theCarsRepliesEachMakeLinesWithEveryValueBackAndNoneOver400() {
        assertTrue("${ring.size}", ring.size >= 12)
        for ((tx, q, reply) in ring) {
            val values = DdtDecode.decode(reply, q)
            val shown = values.filter { !it.missing && !ParamLog.isIdentity(it.item.name) }   // the identities off by default
            val lines = ParamLog(tx).lines(q.bytes, values, 0)
            assertTrue("$tx ${q.bytes}", lines.isNotEmpty())
            assertTrue("$tx ${q.bytes}: ${lines.maxOf { it.length }}", lines.all { it.length <= ParamLog.LINE_MAX })
            val back = lines.flatMap { ParamLog.pairs(it) }
            assertEquals("$tx ${q.bytes}", shown.map { it.item.name }, back.map { it.first })
            assertEquals("$tx ${q.bytes}", shown.map { it.text + if (it.unit.isNotEmpty()) " " + it.unit else "" }, back.map { it.second })
        }
    }

    @Test fun separatorsInNamesAndValuesAreEscaped() {
        for (s in listOf("a; b", "x=y", "back\\slash", "a;=;b\\"))
            assertEquals(s, ParamLog.pairs("e 21A0: " + ParamLog.esc(s) + "=" + ParamLog.esc(s)).single().let { (k, v) -> assertEquals(s, k); v })
    }

    @Test fun aFullLineThenOnlyWhatChangedAtMostEvery10s() {
        val (_, q, reply) = ring.first { it.second.bytes == "21A0" }
        val log = ParamLog()
        val first = log.lines("21A0", DdtDecode.decode(reply, q), 0)
        assertTrue("$first", first.all { it.startsWith("engine 21A0 (all) ") } && first.size == 2)   // 14 values: two parts of <= 400
        assertEquals(q.items.count { true }, first.flatMap { ParamLog.pairs(it) }.size + DdtDecode.decode(reply, q).count { it.missing })
        assertTrue(log.lines("21A0", DdtDecode.decode(reply, q), 5_000).isEmpty())       // too soon
        assertTrue(log.lines("21A0", DdtDecode.decode(reply, q), 12_000).isEmpty())      // nothing changed
        val revved = reply.copyOf().also { it[2] = 0xC0.toByte() }
        val next = log.lines("21A0", DdtDecode.decode(revved, q), 24_000).single()
        assertTrue(next, next.startsWith("engine 21A0: ") && ParamLog.pairs(next).size < q.items.size)
        assertTrue(log.lines("21A0", DdtDecode.decode(revved, q), 24_000 + ParamLog.FULL_MS).first().contains("(all)"))
    }

    /**
     * «Опитування блоків» › identities (Settings.ids, owner 2026-12-17): off by default, 2180 /
     * 2181 (VIN) / 2184 are neither read in the rotations nor written; on, both.
     */
    @Test fun theIdentitiesAreOffByDefaultAndFollowTheBlocksSwitch() {
        val vin = engine.requests.first { it.bytes == "2181" }
        val values = DdtDecode.decode(DdtAsset.bytes("6181" + "00".repeat(20)), vin)
        assertTrue(ParamLog("engine").lines("2181", values, 0).isEmpty())                       // off by default
        assertTrue(ParamLog("engine", readIds = { true }).lines("2181", values, 0).isNotEmpty())
        for (f in files.values) {
            val off = ReadRotation({ f.requests }, emptySet(), "x")
            val on = ReadRotation({ f.requests }, emptySet(), "x") { true }
            assertTrue((1..200).mapNotNull { off.next()?.bytes }.none { it in ParamLog.PRIVATE })
            assertTrue((1..200).mapNotNull { on.next()?.bytes }.any { it in ParamLog.PRIVATE })
        }
        val (askedOff, loggedOff) = rotation(120_000)
        assertTrue("$askedOff", askedOff.keys.none { it in ParamLog.PRIVATE } && loggedOff.keys.none { it in ParamLog.PRIVATE })
        val (askedOn, loggedOn) = rotation(120_000, readIds = true)
        assertTrue("$askedOn", askedOn.keys.containsAll(listOf("2180", "2181")) && loggedOn.keys.contains("2181"))
    }

    /**
     * By content, not only by request: the UCH's badge numbers and key ids in reads that are not
     * identity reads (2108, 2117, 2114's SkId) stay out with the identities off; its key badge's
     * memory (210B, 210C) is never asked nor written, even with them on.
     */
    @Test fun keyAndBadgeDataStayOutByContent() {
        val uch = files.getValue("745")
        for ((req, name) in listOf("2108" to "N°DuDernierBadgeAuthentifié", "2117" to "N°badge_UtiliséEnML", "2114" to "PPINJSkId"))
            assertTrue("$req $name", uch.requests.first { it.bytes == req }.items.any { it.name.contains(name) && ParamLog.isIdentity(it.name) })
        assertTrue(!ParamLog.isIdentity("Régime moteur") && !ParamLog.isIdentity("Température eau mesurée"))
        val q = uch.requests.first { it.bytes == "2108" }
        val values = DdtDecode.decode(byteArrayOf(0x61, 0x08) + ByteArray(40) { 7 }, q)
        val off = ParamLog("uch").lines("2108", values, 0).flatMap { ParamLog.pairs(it) }.map { it.first }
        val on = ParamLog("uch", readIds = { true }).lines("2108", values, 0).flatMap { ParamLog.pairs(it) }.map { it.first }
        assertTrue(off.none { ParamLog.isIdentity(it) } && on.any { ParamLog.isIdentity(it) })
        for (ids in listOf(false, true)) {
            val r = ReadRotation({ uch.requests }, emptySet(), "uch") { ids }
            assertTrue((1..300).mapNotNull { r.next()?.bytes }.none { it in ParamLog.SECRET })
            assertTrue(ParamLog("uch", readIds = { ids }).lines("210C", values, 0).isEmpty())
        }
        // and none of the engine's or the climate's other reads carry such a name
        for (tx in listOf("7E0", "744")) for (r in files.getValue(tx).requests.filter { it.bytes.startsWith("21") && it.bytes !in ParamLog.PRIVATE })
            assertTrue("$tx ${r.bytes}", r.items.none { ParamLog.isIdentity(it.name) })
    }

    /**
     * The engine watch's rotation on a virtual clock (deterministic): every read of the file but
     * the identities comes round and is logged; run 20 times, the same counts every time.
     */
    @Test fun everyEngineReadComesRoundTheSameEveryRun() {
        val want = engine.reads.filter { it.bytes.length == 4 && it.bytes.startsWith("21") && it.bytes !in ParamLog.PRIVATE }.map { it.bytes }.toSet()
        assertEquals(16, want.size)                                       // 18 less 2180, 2181: the identities are off by default
        val first = rotation(180_000)
        repeat(20) { i -> val again = rotation(180_000); assertEquals("run ${i + 2}: asked ${first.first} vs ${again.first}; logged ${first.second} vs ${again.second}", first, again) }
        val (asked, logged) = first
        assertEquals(want, asked.keys)
        assertEquals(want, logged.keys)
        // invariants: A0 every cycle (0.8-1.4/s at the 150 ms floor), A6 a third of it, the others round robin
        val a0 = asked.getValue("21A0")
        assertTrue("A0 $a0 in 180 s", a0 / 180.0 in 0.8..1.4)
        for (r in listOf("21A1", "21A2")) assertTrue("$r ${asked[r]} vs A0 $a0", kotlin.math.abs(asked.getValue(r) - a0) <= 1)   // a cycle cut at the end
        assertTrue("A6 ${asked["21A6"]}", kotlin.math.abs(asked.getValue("21A6") * 3 - a0) <= 3)
        val rest = asked.filterKeys { it !in setOf("21A0", "21A1", "21A2", "21A6") }
        assertTrue("$rest", rest.values.max() - rest.values.min() <= 1)    // each in turn
        assertTrue("$rest", kotlin.math.abs(rest.values.sum() - a0) <= 1)  // one of them a cycle
    }

    /** The engine watch for [ms] on the virtual clock: requests and logged lines by request. */
    private fun rotation(ms: Long, readIds: Boolean = false): Pair<Map<String, Int>, Map<String, Int>> {
        val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.readIds = { readIds }; it.configure(true, 150L, 0, SigSink { _, _ -> }) }
        val logged = sortedMapOf<String, Int>()
        w.onParams = { l -> logged.merge(l.substringAfter("engine ").substringBefore(' ').substringBefore(':'), 1, Int::plus) }
        val asked = sortedMapOf<String, Int>()
        var t = 0L
        while (t < ms) {
            val q = w.due(t)
            if (q == null) { t += 5; continue }
            t += 35
            val r = when {
                q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                // values that move (so the log has changes), but no misfire flag in 21 A6 (else it is read every cycle)
                else -> { asked.merge(q.hex, 1, Int::plus); DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(70) { if (q.hex == "21A6") 0 else (t / 1000 + it).toByte() }, 0x7E8) }
            }
            w.done(q, r, t, SigSink { _, _ -> })
        }
        return asked to logged
    }

    /**
     * What ParamLog adds to HuLog in an hour of driving, from the car's own replies: idle (nothing
     * changes: a full line of each request every 5 min) and the worst case (every value of every
     * request changes at each read: a line of each every 10 s). HuLog takes 256 kB a piece, the
     * Outbox 256 MB.
     */
    @Test fun anHoursVolumeFitsHuLog() {
        val engineFull = ring.filter { it.first == "7E0" }.sumOf { (_, q, r) -> ParamLog().lines(q.bytes, DdtDecode.decode(r, q), 0).sumOf { it.length + 16 } }
        val idlePerHour = engineFull * (60 / 5)
        val worstPerHour = engineFull * 360                               // every request each 10 s
        assertTrue("idle ${idlePerHour / 1024} kB/h", idlePerHour < 300 * 1024)
        assertTrue("worst ${worstPerHour / 1024} kB/h", worstPerHour < 6 * 1024 * 1024)
        assertFalse(idlePerHour == 0)
        // HuLog hands a piece over every 15 min or at 256 kB: idle, a quarter of an hour is far under a piece
        assertTrue(idlePerHour / 4 < ua.megaopen.companion.cloud.HuLog.PART_MAX)
        println("ParamLog: engine full set $engineFull B; idle ${idlePerHour / 1024} kB/h, worst ${worstPerHour / 1024} kB/h")
    }
}
