package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.KeySecrets

/**
 * The rotations' reads (the engine's, the climate's, the UCH's) and what the app says about them:
 * the identities only with the block's switch, the key's secrets never, a refusal a line when new.
 * The values themselves are not written (#458): they are in the board's CAN ring.
 */
class ReadNotesTest {
    private val files = mapOf(
        "7E0" to DdtAsset.ecu("S3000_A791_Can_1_X84"),
        "744" to DdtAsset.ecu("Climatisation_regulee_Redesign_P0_X84_SERIE"),
        "745" to DdtAsset.ecu("UCH_84_J84_05_00"),
    )
    private val engine = files.getValue("7E0")

    @Test fun theIdentitiesAreOffByDefaultAndFollowTheBlocksSwitch() {
        for (f in files.values) {
            val off = ReadRotation({ f.requests }, emptySet(), "x")
            val on = ReadRotation({ f.requests }, emptySet(), "x") { true }
            assertTrue((1..200).mapNotNull { off.next()?.bytes }.none { it in ReadNotes.PRIVATE })
            assertTrue((1..200).mapNotNull { on.next()?.bytes }.any { it in ReadNotes.PRIVATE })
        }
        val askedOff = rotation(120_000)
        assertTrue("$askedOff", askedOff.keys.none { it in ReadNotes.PRIVATE })
        val askedOn = rotation(120_000, readIds = true)
        assertTrue("$askedOn", askedOn.keys.containsAll(listOf("2180", "2181")))
    }

    /**
     * A refused read stays in the rotation, but its line is written when new, then at most every
     * 5 min (with the count), again at once after an answer or another word (review 2026-12-17:
     * a `refused` line every ~150 ms).
     */
    @Test fun aRefusalIsALineWhenNewThenEvery5Minutes() {
        val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.configure(true, 150L, 0, SigSink { _, _ -> }) }
        val lines = ArrayList<String>()
        w.onNote = { lines += it }
        val asked = HashMap<String, Int>()
        var t = 0L
        while (t < 11 * 60_000L) {
            val q = w.due(t)
            if (q == null) { t += 5; continue }
            t += 35
            val r = when {
                q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                q.hex == "21A1" -> { asked.merge(q.hex, 1, Int::plus); DiagReply.Negative(0x12) }
                else -> DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(70), 0x7E8)
            }
            w.done(q, r, t, SigSink { _, _ -> })
        }
        val refused = lines.filter { it.startsWith("engine 21A1: refused") }
        assertTrue("asked ${asked["21A1"]}", asked.getValue("21A1") > 600)                 // still asked every cycle (~1.2/s)
        assertEquals("$refused", 3, refused.size)                                          // 0, 5, 10 min
        assertTrue(refused[1], refused[1].contains("more since the last line"))
        val log = ReadNotes(noteMs = 1000)
        assertEquals(1, log.note("21b0", "x 21B0: refused (7F 12)", 0).size)
        assertTrue(log.note("21B0", "x 21B0: refused (7F 12)", 10).isEmpty())             // any case: the same read
        assertEquals(1, log.note("21B0", "x 21B0: no answer", 20).size)                   // another word: at once
        log.answered("21b0")
        assertEquals(1, log.note("21B0", "x 21B0: no answer", 40).size)                   // answered since: new again
        val rot = ReadRotation({ files.getValue("744").requests }, emptySet(), "climate")
        val q = rot.next()!!
        assertEquals(1, (0 until 100).sumOf { rot.done(q, DiagReply.Timeout, it * 150L).size })
    }

    /** A file's or a caller's request in lower case is the same request: the switches hold (review 2026-12-17). */
    @Test fun lowerCaseRequestsAreMatchedLikeUpperCase() {
        fun lower(rs: List<Ddt.Request>) = rs.map { it.copy(bytes = it.bytes.lowercase()) }
        val uch = lower(files.getValue("745").requests)
        for (ids in listOf(false, true)) {
            val r = ReadRotation({ uch }, setOf("2114", "2115"), "uch") { ids }
            val asked = (1..300).mapNotNull { r.next()?.bytes?.uppercase() }
            assertTrue(asked.none { it in KeySecrets.READS || it in setOf("2114", "2115") })
            assertEquals(ids, asked.any { ReadNotes.isPrivate(it) })
        }
        // the engine watch: no 2180/2181 asked, A0/A1/A2 still head the cycle
        val low = lower(engine.reads)
        val w = EngineWatchClient(EngineSession()) { low }.also { it.configure(true, 150L, 0, SigSink { _, _ -> }) }
        val asked = ArrayList<String>()
        var t = 0L
        while (t < 60_000L) {
            val q = w.due(t) ?: run { t += 5; null } ?: continue
            t += 35
            val r = when {
                q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                else -> { asked += q.hex; DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(70), 0x7E8) }
            }
            w.done(q, r, t, SigSink { _, _ -> })
        }
        assertTrue(asked.none { ReadNotes.isPrivate(it) })
        assertEquals(listOf("21A0", "21A1", "21A2"), asked.take(3))
        assertTrue(asked.contains("21A6"))
    }

    /**
     * The engine watch's rotation on a virtual clock (deterministic): every read of the file but
     * the identities comes round; run 20 times, the same counts every time.
     */
    @Test fun everyEngineReadComesRoundTheSameEveryRun() {
        val want = engine.reads.filter { it.bytes.length == 4 && it.bytes.startsWith("21") && it.bytes !in ReadNotes.PRIVATE }.map { it.bytes }.toSet()
        assertEquals(16, want.size)                                       // 18 less 2180, 2181: the identities are off by default
        val first = rotation(180_000)
        repeat(20) { i -> val again = rotation(180_000); assertEquals("run ${i + 2}", first, again) }
        val asked = first
        assertEquals(want, asked.keys)
        // invariants: A0 every cycle (4/s at the default 250 ms, #458), A6 a third of it, the others round robin
        val a0 = asked.getValue("21A0")
        assertTrue("A0 $a0 in 180 s", a0 / 180.0 in 3.95..4.01)
        for (r in listOf("21A1", "21A2")) assertTrue("$r ${asked[r]} vs A0 $a0", kotlin.math.abs(asked.getValue(r) - a0) <= 1)   // a cycle cut at the end
        assertTrue("A6 ${asked["21A6"]}", kotlin.math.abs(asked.getValue("21A6") * 3 - a0) <= 3)
        val rest = asked.filterKeys { it !in setOf("21A0", "21A1", "21A2", "21A6") }
        assertTrue("$rest", rest.values.max() - rest.values.min() <= 1)    // each in turn
        assertTrue("$rest", kotlin.math.abs(rest.values.sum() - a0) <= 1)  // one of them a cycle
    }

    /** The engine watch for [ms] on the virtual clock: requests by request. */
    private fun rotation(ms: Long, readIds: Boolean = false): Map<String, Int> {
        val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.readIds = { readIds }; it.configure(true, 250L, 0, SigSink { _, _ -> }) }
        val asked = sortedMapOf<String, Int>()
        var t = 0L
        while (t < ms) {
            val q = w.due(t)
            if (q == null) { t += 5; continue }
            t += 35
            val r = when {
                q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                // values that move, but no misfire flag in 21 A6 (else it is read every cycle)
                else -> { asked.merge(q.hex, 1, Int::plus); DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(70) { if (q.hex == "21A6") 0 else (t / 1000 + it).toByte() }, 0x7E8) }
            }
            w.done(q, r, t, SigSink { _, _ -> })
        }
        return asked
    }
}
