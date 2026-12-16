package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.diag.DiagReply

/** Every engine parameter in the rotation, to the app's own log: a full line, then what changed, at most every 10 s. */
class ParamLogTest {
    private val engine = DdtAsset.ecu("S3000_A791_Can_1_X84")
    private val a0 = DdtAsset.req(engine, "21A0")
    /** mo-4580, 2026-12-16 16:10 (boot 2155): warm idle. */
    private val a0Real = DdtAsset.bytes("61A0B4BE500CBA0B030002F00000003D305C0303110000000000")

    @Test fun aFullLineThenOnlyWhatChangedAtMostEvery10s() {
        val log = ParamLog()
        val first = log.line("21A0", DdtDecode.decode(a0Real, a0), 0)!!
        assertTrue(first, first.startsWith("engine 21A0 (all): "))
        assertTrue(first, first.contains("gime moteur="))                         // «Régime moteur»
        assertEquals(a0.items.size, first.split("; ").size)
        assertNull(log.line("21A0", DdtDecode.decode(a0Real, a0), 5_000))       // too soon
        assertNull(log.line("21A0", DdtDecode.decode(a0Real, a0), 12_000))      // nothing changed
        val revved = a0Real.copyOf().also { it[2] = 0xC0.toByte() }             // one value moved
        val next = log.line("21A0", DdtDecode.decode(revved, a0), 24_000)!!
        assertTrue(next, next.startsWith("engine 21A0: ") && next.split("; ").size < a0.items.size)
        val full = log.line("21A0", DdtDecode.decode(revved, a0), 24_000 + ParamLog.FULL_MS)!!
        assertTrue(full.startsWith("engine 21A0 (all): "))
        log.reset()
        assertTrue(log.line("21A0", DdtDecode.decode(revved, a0), 24_001 + ParamLog.FULL_MS)!!.contains("(all)"))
    }

    /**
     * The rotation reads every 21 xx of the engine's file (18), all within three minutes at the
     * 150 ms floor, and each goes to the log; the logging adds no request (A0 as before).
     */
    @Test fun everyEngineReadComesRoundAndIsLogged() {
        val reads = engine.reads.filter { it.bytes.length == 4 && it.bytes.startsWith("21") }
        assertEquals(18, reads.size)                                         // 2180-2182, 21A0-21AA, 21AF, 21C1, 21C7, 21D1
        val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.configure(true, 150L, 0, SigSink { _, _ -> }) }
        val logged = LinkedHashMap<String, Int>()
        w.onParams = { l -> logged.merge(l.substringAfter("engine ").substringBefore(' ').substringBefore(':'), 1, Int::plus) }
        val asked = HashMap<String, Int>()
        var t = 0L
        while (t < 180_000) {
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
        assertEquals(reads.map { it.bytes }.toSet(), asked.keys)
        assertEquals(reads.map { it.bytes }.toSet(), logged.keys)
        // A0 every cycle: ~1.25/s with A6 every third cycle and one of the rest (the cost of 21 A6 alone)
        assertTrue("A0 ${asked["21A0"]!! / 180.0}/s", asked["21A0"]!! / 180.0 in 1.0..1.4)
        // each of the rest every ~11-14 s, each logged at most every 10 s
        for (r in reads.map { it.bytes } - setOf("21A0", "21A1", "21A2", "21A6"))
            assertTrue("$r ${asked[r]}", asked[r]!! in 10..18)
        assertTrue(logged.values.all { it <= 18 + 1 })
    }
}
