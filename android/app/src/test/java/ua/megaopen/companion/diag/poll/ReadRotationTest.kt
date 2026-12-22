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
        val c = ClimateClient(DdtAsset::climate).also { it.session = false; it.configure(true, 5_000L, 0, sink) }
        val lines = ArrayList<String>()
        c.rotation = ReadRotation({ clim.reads }, setOf("21C1", "2190"), "climate") { false }   // the identities off: see ReadNotesTest
        c.onNote = { lines += it }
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
        assertTrue("$lines", lines.isEmpty())                                           // answered: no line, the values are in the ring
    }

    @Test fun theUchReadsOneMoreInsideThePassSessionOnlyStanding() {
        val ind = IndicatorsClient(DdtAsset::uch).also { it.standing = { true }; it.configure(true, 30_000L, 0, sink) }
        ind.rotation = ReadRotation({ uch.reads }, setOf("2114", "2115"), "uch") { false }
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
        assertTrue(asked.none { it == "1081" || it in ReadNotes.PRIVATE })
        val moving = IndicatorsClient(DdtAsset::uch).also { it.standing = { false }; it.configure(true, 30_000L, 0, sink) }
        moving.rotation = ReadRotation({ uch.reads }, setOf("2114", "2115"), "uch")
        assertEquals(null, moving.due(0))                                                 // driving: no session, no reads
    }

    /**
     * The UCH's pass with its extra read: only after a positive 21 15 (the pass's session alive);
     * a timeout or a 7F 80 to 21 15 ends the pass with no extra; an extra answered 7F 80 stays in
     * the rotation (asked in the next pass's session) and ends the pass.
     */
    @Test fun theUchExtraOnlyWhileItsSessionLives() {
        fun pass(r15: (DiagReq) -> DiagReply, extra: (DiagReq) -> DiagReply = { ok(it) }): List<String> {
            val ind = IndicatorsClient(DdtAsset::uch).also { it.standing = { true }; it.configure(true, 30_000L, 0, sink) }
            ind.rotation = ReadRotation({ uch.reads }, setOf("2114", "2115"), "uch") { false }
            val asked = ArrayList<String>()
            var t = 0L
            while (t < 29_000) {
                val q = ind.due(t) ?: break
                asked += q.hex; t += 30
                ind.done(q, when (q.hex) { "2115" -> r15(q); "10C0", "2114" -> ok(q); else -> extra(q) }, t, sink)
            }
            return asked
        }
        assertEquals(4, pass({ ok(it) }).size)                                           // 10 C0, 21 14, 21 15, the extra
        assertEquals(listOf("10C0", "2114", "2115"), pass({ DiagReply.Timeout }))
        assertEquals(listOf("10C0", "2114", "2115"), pass({ DiagReply.Negative(0x80) }))
        // the extra says 7F 80: the pass ends, the read stays (two reads in turn: it comes again two passes on)
        val ind = IndicatorsClient(DdtAsset::uch).also { it.standing = { true }; it.configure(true, 30_000L, 0, sink) }
        ind.rotation = ReadRotation({ uch.reads.filter { it.bytes in setOf("2103", "210A") } }, setOf("2114", "2115"), "uch")
        val asked = ArrayList<String>()
        var t = 0L
        var first: String? = null
        while (t < 200_000) {
            val q = ind.due(t)
            if (q == null) { t += 100; continue }
            asked += q.hex; t += 30
            val isExtra = q.hex !in setOf("10C0", "2114", "2115")
            if (isExtra && first == null) first = q.hex
            ind.done(q, if (isExtra && q.hex == first) DiagReply.Negative(0x80) else ok(q), t, sink)
        }
        assertTrue("$asked", asked.count { it == first } >= 2)                            // asked again, never dropped
    }

    /**
     * Nothing leaves the rotation by itself (owner 2026-12-17: the owner switches a block off):
     * a refusal or a silence is a line in the log (when new, then every 5 min: ReadNotes.note), and
     * the read comes round again.
     */
    @Test fun aRefusalOrASilenceIsALineAndTheReadStays() {
        val r = ReadRotation({ clim.reads }, setOf("21C1"), "climate")
        val q = r.next()!!
        assertEquals(listOf("climate ${q.bytes}: refused (7F 12)"), r.done(q, DiagReply.Negative(0x12), 0))
        assertEquals(listOf("climate ${q.bytes}: no answer"), r.done(q, DiagReply.Timeout, 1))
        repeat(5) { assertTrue(r.done(q, DiagReply.Timeout, 2L + it).isEmpty()) }
        assertEquals(listOf("climate ${q.bytes}: no answer (5 more since the last line)"), r.done(q, DiagReply.Timeout, 1 + ReadNotes.NOTE_MS))
        assertTrue((1..20).mapNotNull { r.next()?.bytes }.contains(q.bytes))
    }

    /**
     * An extra read that never answers costs its pass one slot (the board's timeout), no more: the
     * climate's 21 C1 keeps its interval + one timeout; the UCH's 21 14 its 30 s + one. Virtual clock.
     */
    @Test fun aSilentExtraReadTakesOneSlotAPassNoMore() {
        val timeout = 1_000L
        val c = ClimateClient(DdtAsset::climate).also { it.session = false; it.configure(true, 5_000L, 0, sink) }
        c.rotation = ReadRotation({ clim.reads }, setOf("21C1", "2190"), "climate")
        val c1 = ArrayList<Long>(); var extras = 0
        var t = 0L
        while (t < 120_000) {
            val q = c.due(t)
            if (q == null) { t += 10; continue }
            if (q.hex == "21C1") { c1 += t; t += 30; c.done(q, ok(q), t, sink) } else { extras++; t += timeout; c.done(q, DiagReply.Timeout, t, sink) }
        }
        assertEquals(c1.size, extras)                                                      // one extra a pass
        c1.zipWithNext { a, b -> b - a }.forEach { assertTrue("C1 gap $it", it <= 5_000 + timeout + 30 + 20) }
        val ind = IndicatorsClient(DdtAsset::uch).also { it.standing = { true }; it.configure(true, 30_000L, 0, sink) }
        ind.rotation = ReadRotation({ uch.reads }, setOf("2114", "2115"), "uch")
        val r14 = ArrayList<Long>(); var uchExtras = 0
        t = 0
        while (t < 300_000) {
            val q = ind.due(t)
            if (q == null) { t += 10; continue }
            val extra = q.hex !in setOf("10C0", "2114", "2115")
            if (q.hex == "2114") r14 += t
            if (extra) { uchExtras++; t += timeout; ind.done(q, DiagReply.Timeout, t, sink) } else { t += 30; ind.done(q, ok(q), t, sink) }
        }
        assertEquals(r14.size, uchExtras)
        r14.zipWithNext { a, b -> b - a }.forEach { assertTrue("21 14 gap $it", it <= 30_000 + timeout + 3 * 30 + 20) }
    }

    /** The price: one more climate read a pass (every 5 s) and one more UCH read a pass (30 s) take at most a slot each from the engine. */
    @Test fun theRotationsCostTheEngineLittle() {
        fun a0(withRest: Boolean): Int {
            val w = EngineWatchClient(EngineSession()) { engine.reads }.also { it.configure(true, 150L, 0, sink) }
            val c = ClimateClient(DdtAsset::climate).also { it.session = false; it.configure(true, 5_000L, 0, sink) }
            val ind = IndicatorsClient(DdtAsset::uch).also { it.standing = { true }; it.configure(true, 30_000L, 0, sink) }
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
        // each extra read can take at most one engine slot: in 5 min ~60 climate passes and ~10 UCH ones
        assertTrue("A0 $without -> $with in 5 min", without - with <= 60 + 10)
        assertTrue("A0 $without -> $with in 5 min", with >= 0.8 * without)
        println("rotations' price: A0 $without -> $with in 5 min (${"%.1f".format(100.0 * (without - with) / without)} %)")
    }
}
