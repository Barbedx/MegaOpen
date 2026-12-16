package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.diag.DiagReply

/** Task #452: the misfires by cylinder from `21 A6`, with the engine's state, counted for the trip and the minute. */
class MisfireWatchTest {
    private val engine = DdtAsset.ecu("S3000_A791_Can_1_X84")
    private val a6 = DdtAsset.req(engine, "21A6")
    private val a0 = DdtAsset.req(engine, "21A0")

    /** mo-4580, 2026-12-16 16:10:00 (boot 2155, RenScan's read): warm idle, no misfire flag. */
    private val a6Real = DdtAsset.bytes("61A6A2000200A2000100FFEE06EB06E600001810A90C5A13000000000000470029000000000000")
    private val a0Real = DdtAsset.bytes("61A0B4BE500CBA0B030002F00000003D305C0303110000000000")

    /** [a6Real] with the cylinder flags of byte 4 (DDT bit offset from the MSB: cylinder 1 = 0x80). */
    private fun a6With(vararg cyl: Int): ByteArray = a6Real.copyOf().also { b ->
        var x = b[3].toInt() and 0x0F
        for (c in cyl) x = x or (0x80 shr (c - 1))
        b[3] = x.toByte()
    }

    @Test fun theCarsOwnReplyHasNoMisfireAndItsEngineState() {
        val w = MisfireWatch()
        val ctx = MisfireWatch.ctxOf(DdtDecode.decode(a0Real, a0).associateBy { it.item.name })
        assertEquals(MisfireWatch.Ctx(rpm = ctx.rpm, mapMb = ctx.mapMb, coolantC = ctx.coolantC), ctx)
        assertTrue("$ctx", ctx.rpm!! in 700..800)                          // idle
        assertTrue("$ctx", ctx.mapMb!! in 250..350)                       // ~300 mbar
        assertTrue("$ctx", ctx.coolantC!! in 70..85)                      // warm
        assertTrue(w.take(DdtDecode.decode(a6Real, a6), 0, ctx).isEmpty())
        assertEquals(listOf(0, 0, 0, 0), w.counts)
        // the four flags are the DDT's «Détection Misfire cylindre 1..4», byte 4
        val names = DdtDecode.decode(a6Real, a6).mapNotNull { MisfireWatch.cylinderOf(it.item.name) }
        assertEquals(listOf(1, 2, 3, 4), names.sorted())
    }

    @Test fun aRisingFlagIsOneDetectionWithTheTripAndMinuteCounts() {
        val w = MisfireWatch()
        val ctx = MisfireWatch.Ctx(760, 300, 78)
        fun at(ms: Long, vararg cyl: Int) = w.take(DdtDecode.decode(a6With(*cyl), a6), ms, ctx)
        assertEquals(listOf(1), at(0, 1).map { it.cyl })
        assertTrue(at(200, 1).isEmpty())                                  // still up: the same detection
        assertTrue(at(400).isEmpty())                                     // down
        val e = at(10_000, 1).single()                                    // up again: the second
        assertEquals(2, e.nTrip)
        assertEquals(2, e.perMin)
        assertEquals("misfire: cylinder 1 (2 this trip, 2 in the last minute) at 760 rpm, MAP 300 mb, coolant 78 C", e.text())
        at(10_200)
        val both = at(70_500, 1, 3)                                       // a minute on: the first has left the minute
        assertEquals(listOf(1, 3), both.map { it.cyl })
        assertEquals(3, both[0].nTrip)
        assertEquals(1, both[1].nTrip)
        assertEquals(2, both[1].perMin)                                   // 70.5 s twice; 10.0 s is out of the minute
        assertEquals(listOf(3, 0, 1, 0), w.counts)
        assertEquals("1: 3, 2: 0, 3: 1, 4: 0", w.summary())
        w.reset()
        assertEquals(listOf(0, 0, 0, 0), w.counts)
    }

    /** The engine watch reads 21 A6 every turn and hands each detection on, with the last 21 A0's state. */
    @Test fun theEngineWatchReadsTheMisfireFrameEachTurn() {
        val s = EngineSession()
        val w = EngineWatchClient(s) { engine.reads }.also { it.configure(true, 150L, 0, SigSink { _, _ -> }) }
        val events = ArrayList<MisfireWatch.Event>()
        w.onMisfire = { events += it }
        var t = 0L
        var a6Count = 0
        while (t < 10_000) {
            val q = w.due(t)
            if (q == null) { t += 10; continue }
            t += 40
            val r = when {
                q === EngineSession.OPEN -> DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x7E8)
                q === EngineSession.TP -> DiagReply.Ok(byteArrayOf(0x7E, 0x01), 0x7E8)
                q.hex == "21A0" -> DiagReply.Ok(a0Real, 0x7E8)
                q.hex == "21A6" -> { a6Count++; DiagReply.Ok(if (a6Count % 4 == 2) a6With(1) else a6Real, 0x7E8) }
                else -> DiagReply.Ok(byteArrayOf(0x61, q.bytes[1]) + ByteArray(40), 0x7E8)
            }
            w.done(q, r, t, SigSink { _, _ -> })
        }
        assertTrue("$a6Count", a6Count >= 10)                             // every turn: 4 reads of 5
        assertEquals(a6Count / 4 + if (a6Count % 4 >= 2) 1 else 0, events.size)
        assertTrue(events.all { it.cyl == 1 && it.ctx.rpm in 700..800 })
    }
}
