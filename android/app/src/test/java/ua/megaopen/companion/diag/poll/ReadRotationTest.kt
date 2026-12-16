package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq

/** The climate's and the UCH's other reads, one a pass, no new session; the price to the engine's rate. */
class ReadRotationTest {
    private val clim = DdtAsset.ecu("Climatisation_regulee_Redesign_P0_X84_SERIE")
    private val uch = DdtAsset.ecu("UCH_84_J84_05_00")
    private val engine = DdtAsset.ecu("S3000_A791_Can_1_X84")
    private val sink = SigSink { _, _ -> }

    private fun ok(q: DiagReq) = DiagReply.Ok(byteArrayOf((q.bytes[0] + 0x40).toByte()) + q.bytes.copyOfRange(1, q.bytes.size) + ByteArray(60), 0)

    @Test fun theClimateReadsOneOfItsOtherReadsEachPassAllInTurnNoSession() {
        val c = ClimateClient().also { it.session = false; it.configure(true, 5_000L, 0, sink) }
        val lines = ArrayList<String>()
        c.rotation = ReadRotation({ clim.reads }, setOf("21C1", "2190"), "climate")
        c.onParams = { lines += it }
        val asked = ArrayList<String>()
        var t = 0L
        while (t < 60_000) {
            val q = c.due(t)
            if (q == null) { t += 50; continue }
            asked += q.hex; t += 30
            c.done(q, ok(q), t, sink)
        }
        assertTrue(asked.none { it.startsWith("10") || it.startsWith("3E") })            // no session
        val extras = asked.filter { it != "21C1" }
        assertEquals(setOf("2182", "21C0", "21C2"), extras.toSet())                    // the file's others less the identities
        assertEquals(asked.count { it == "21C1" }, extras.size)                         // one a pass
        assertTrue(lines.any { it.startsWith("climate 21C1") } && lines.any { it.startsWith("climate 21C2") })
    }

    @Test fun theUchReadsOneMoreInsideThePassSessionOnlyStanding() {
        val ind = IndicatorsClient().also { it.standing = { true }; it.configure(true, 30_000L, 0, sink) }
        ind.rotation = ReadRotation({ uch.reads }, setOf("2114", "2115"), "uch")
        val asked = ArrayList<String>()
        var t = 0L
        while (t < 95_000) {
            val q = ind.due(t)
            if (q == null) { t += 50; continue }
            asked += q.hex; t += 30
            ind.done(q, ok(q), t, sink)
        }
        // each pass: 10 C0, 21 14, 21 15, one other; never a second 10 C0 for it, never 10 81
        assertEquals(4, asked.count { it == "10C0" })
        assertEquals(asked.count { it == "10C0" } * 4, asked.size)
        assertTrue(asked.none { it == "1081" || it in ParamLog.PRIVATE })
        val moving = IndicatorsClient().also { it.standing = { false }; it.configure(true, 30_000L, 0, sink) }
        moving.rotation = ReadRotation({ uch.reads }, setOf("2114", "2115"), "uch")
        assertEquals(null, moving.due(0))                                                 // driving: no session, no reads
    }

    @Test fun aRefusedReadLeavesTheRotation() {
        val r = ReadRotation({ clim.reads }, setOf("21C1"), "climate")
        val q = r.next()!!
        r.done(q, DiagReply.Negative(0x12), 0)
        assertTrue((1..20).mapNotNull { r.next()?.bytes }.none { it == q.bytes })
    }

    /** The price: one more climate read a pass (every 5 s) and one more UCH read a pass (30 s) cost the engine's A0 < 2 %. */
    @Test fun theRotationsCostTheEngineLittle() {
        fun a0(withRest: Boolean): Int {
            val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
            val c = ClimateClient().also { it.session = false; it.configure(true, 5_000L, 0, sink) }
            val ind = IndicatorsClient().also { it.standing = { true }; it.configure(true, 30_000L, 0, sink) }
            if (withRest) {
                c.rotation = ReadRotation({ clim.reads }, setOf("21C1", "2190"), "climate")
                ind.rotation = ReadRotation({ uch.reads }, setOf("2114", "2115"), "uch")
            }
            val s = PollScheduler(listOf(w, ind, c))
            var t = 0L; var n = 0
            while (t < 300_000) {
                val p = s.next(t)
                if (p == null) { t += 5; continue }
                if (p.req.hex == "21A0") n++
                t += 35
                val r = when {
                    p.req === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0)
                    p.req === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0)
                    else -> ok(p.req)
                }
                s.done(r, t, sink)
            }
            return n
        }
        val without = a0(false); val with = a0(true)
        assertTrue("A0 $without -> $with in 5 min", with >= 0.98 * without)
        println("rotations' price: A0 $without -> $with in 5 min (${"%.1f".format(100.0 * (without - with) / without)} %)")
    }
}
