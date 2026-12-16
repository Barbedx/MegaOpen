package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.diag.DiagReply
import java.io.File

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
        File("src/test/resources/ring-2155-replies.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { l ->
            val (tx, q, hex) = l.split(' ')
            val req = files[tx]?.requests?.firstOrNull { it.bytes == q } ?: return@mapNotNull null
            Triple(tx, req, DdtAsset.bytes(hex))
        }
    }

    @Test fun theCarsRepliesEachMakeLinesWithEveryValueBackAndNoneOver400() {
        assertTrue("${ring.size}", ring.size >= 12)
        for ((tx, q, reply) in ring) {
            val values = DdtDecode.decode(reply, q)
            val shown = values.filter { !it.missing }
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

    /** The identities (2180 part numbers, 2181 the VIN, 2184 traceability): not read in any rotation, never written. */
    @Test fun theIdentitiesAreNeitherReadNorWritten() {
        assertTrue(ParamLog("engine").lines("2181", listOf(), 0).isEmpty())
        for (f in files.values) {
            val r = ReadRotation({ f.requests }, emptySet(), "x")
            val seen = (1..200).mapNotNull { r.next()?.bytes }.toSet()
            assertTrue(seen.none { it in ParamLog.PRIVATE })
        }
        val asked = rotation(120_000).first.keys
        assertTrue("$asked", asked.none { it in ParamLog.PRIVATE })
    }

    /**
     * The engine watch's rotation on a virtual clock (deterministic): every read of the file but
     * the identities comes round and is logged; run 20 times, the same counts every time.
     */
    @Test fun everyEngineReadComesRoundTheSameEveryRun() {
        val want = engine.reads.filter { it.bytes.length == 4 && it.bytes.startsWith("21") && it.bytes !in ParamLog.PRIVATE }.map { it.bytes }.toSet()
        assertEquals(16, want.size)                                       // 18 reads less 2180, 2181
        val first = rotation(180_000)
        repeat(20) { assertEquals(first, rotation(180_000)) }
        val (asked, logged) = first
        assertEquals(want, asked.keys)
        assertEquals(want, logged.keys)
        assertEquals(197, asked["21A0"])                                  // 1.09/s on this clock
        val rest = asked.filterKeys { it !in setOf("21A0", "21A1", "21A2", "21A6") }
        assertTrue("$rest", rest.values.all { it in 15..18 })              // each of the 12 others ~every 11 s
    }

    /** The engine watch for [ms] on the virtual clock: requests and logged lines by request. */
    private fun rotation(ms: Long): Pair<Map<String, Int>, Map<String, Int>> {
        val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.configure(true, 150L, 0, SigSink { _, _ -> }) }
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
                else -> { asked.merge(q.hex, 1, Int::plus); DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(70) { (t / 1000 + it).toByte() }, 0x7E8) }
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
        println("ParamLog: engine full set $engineFull B; idle ${idlePerHour / 1024} kB/h, worst ${worstPerHour / 1024} kB/h")
    }
}
