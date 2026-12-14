package ua.megaopen.companion.capture

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ua.megaopen.companion.cloud.BoardLogs
import ua.megaopen.companion.cloud.RingPlan
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.Mo
import java.io.File

/** The app's CAN record on a made-up board: the live stream into a v1 file, ring segments kept, the holes found. */
class CanCaptureTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun hello(boot: Long, upMs: Long = 10_000, reset: String = "poweron") = Mo.hello(JSONObject()
        .put("proto", 3).put("fw", "2.0.0").put("build", "b1").put("name", "MegaOpen-8428").put("boot", boot)
        .put("upMs", upMs).put("reset", reset).put("image", "main").put("caps", JSONArray(listOf("can", "ring"))))

    private class Port(val answer: Int = Mo.OK) : BoardLogs.Call {
        val sent = ArrayList<Int>()
        override suspend fun call(type: Int, payload: ByteArray, timeoutMs: Long, take: (Frames.Frame) -> Boolean) {
            sent += type
            if (type == Frames.CAN_START) assertEquals(Mo.BUS_CAN_A, payload[0].toInt())
            take(Frames.Frame(Frames.RESULT, Frames.FIN, 1, byteArrayOf(type.toByte(), answer.toByte(), 0, 0, 0, 0, 0, 0)))
        }
    }

    private fun rec(tUs: Long, id: Long, vararg d: Int) =
        Mo.CanRec(tUs, id, d.size, false, false, d.map { it.toByte() }.toByteArray().copyOf(8))

    @Test fun theLiveStreamGoesIntoAV1FileWithItsLosses() = runTest {
        val dir = tmp.newFolder("cap")
        val c = CanCapture(dir, {})
        val port = Port()
        val batches = flowOf(
            Mo.CanBatch(0, 1_000_000, 0, listOf(rec(1_000_000, 0x5C5, 1, 2), rec(1_002_000, 0x186, 9))),
            Mo.CanBatch(1, 1_020_000, 4, listOf(rec(1_020_000, 0x5C5, 1, 3))),     // the board dropped 4
            Mo.CanBatch(4, 1_080_000, 4, emptyList()),                           // 2 batches never came
        )
        c.live(port, batches, hello(7), bootWall = 1_700_000_000_000) { 123 }

        assertEquals(listOf(Frames.CAN_START, Frames.CAN_STOP), port.sent)
        val f = File(dir, "mo-8428/boot-00007/live-123.cap")
        val h = Cap.header(f.readBytes())!!
        assertEquals(7L, h.boot)
        assertEquals(Cap.MODE_FULL, h.mode)
        assertEquals(1_700_000_001_000L, h.wallMs(1000))
        val r = Cap.recs1(f.readBytes())
        assertEquals(listOf(Cap.FRAME, Cap.FRAME, Cap.GAP, Cap.FRAME), r.map { it.kind })
        assertEquals(listOf(1000L, 1002L, 1020L, 1020L), r.map { it.t })
        assertEquals(0x186L, r[1].w)
        assertEquals(4L, r[2].count)
        assertEquals(3.toByte(), r[3].data[1])

        val v = c.view.value
        assertEquals(3L, v.batches)
        assertEquals(3L, v.frames)
        assertEquals(4L, v.dropped)
        assertEquals(2L, v.missed)
        assertEquals(false, v.streaming)
        // the drop and the missed batches are one hole (60 ms apart)
        assertEquals(1, v.gaps.size)
        assertEquals(CanGaps.Gap("mo-8428", CanGaps.Kind.Live, 7, 1_700_000_001_020, 1_700_000_001_080, frames = 4, batches = 2), v.gaps[0])
    }

    @Test fun aRefusedStartLeavesNoFile() = runTest {
        val dir = tmp.newFolder("cap")
        val c = CanCapture(dir, {})
        val port = Port(Mo.NO_CAP)
        c.live(port, flowOf(), hello(7), 0) { 5 }
        assertEquals("CAN_START: no_cap", c.view.value.error)
        assertTrue(File(dir, "mo-8428/boot-00007").listFiles().isNullOrEmpty())
    }

    @Test fun ringSegmentsAreKeptAndANewBootIsAHoleWithItsTime() = runTest {
        val dir = tmp.newFolder("cap")
        val c = CanCapture(dir, {})
        val golden = CanGapsTest.goldenBytes()
        c.segment("mo-8428", hello(3), 7, golden)
        assertTrue(File(dir, "mo-8428/boot-00003/can-000007.cap2").readBytes().contentEquals(golden))
        assertEquals(1L, c.view.value.segments)
        // the segment's two GAP records, 0 ms apart: one line of the board's losses
        assertEquals(listOf(CanGaps.Kind.BoardDropped), c.view.value.gaps.map { it.kind })
        assertEquals(1203L, c.view.value.gaps[0].frames)

        // overwritten before taken (BoardLogs' hole), and the board's own new-boot note is left to [seen]
        c.gap("mo-8428", hello(3), RingPlan.Gap(3, 8, 11, newBoot = false))
        c.gap("mo-8428", hello(4), RingPlan.Gap(3, 12, null, newBoot = true))
        assertEquals(3L, c.view.value.gaps.last().segments)

        // the board lost power: from the last record (wall unknown in the golden: boot start + 7005 ms) to the new boot's start
        val now = System.currentTimeMillis()
        c.seen("mo-8428", hello(4, upMs = 2_000, reset = "poweron"), now + 60_000)
        val g = c.view.value.gaps.last()
        assertEquals(CanGaps.Kind.Power, g.kind)
        assertEquals(3L, g.boot)
        assertTrue("${g.seconds}", g.seconds in 60L..70L)

        // a new app over the same files: the holes and the mark are still there
        val again = CanCapture(dir, {})
        assertEquals(c.view.value.gaps, again.view.value.gaps)
        again.seen("mo-8428", hello(4), now + 70_000)
        assertEquals(c.view.value.gaps.size, again.view.value.gaps.size)
    }

    @Test fun theSwitchesAreKeptAndBothOffForgetsTheLastData() = runTest {
        val dir = tmp.newFolder("cap")
        val c = CanCapture(dir, {})
        assertEquals(CanCapture.Switches(ring = true, live = false), c.view.value.switches)
        c.seen("mo-1", hello(1), 100_000)
        c.setLive(true)
        assertEquals(CanCapture.Switches(ring = true, live = true), CanCapture(dir, {}).view.value.switches)
        c.setRing(false); c.setLive(false)
        c.seen("mo-1", hello(2), 200_000)       // nothing recorded in between: not a hole
        assertEquals(0, c.view.value.gaps.size)
    }
}
