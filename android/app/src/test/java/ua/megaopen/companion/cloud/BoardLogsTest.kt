package ua.megaopen.companion.cloud

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.Mo
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32

/** The board's logs to the Outbox on a made-up board: last words, the log ring with its acks, a gap, the blackbox. */
class BoardLogsTest {
    @get:Rule val tmp = TemporaryFolder()

    private class W {
        val o = ByteArrayOutputStream()
        fun u8(v: Int) = apply { o.write(v) }
        fun u16(v: Int) = apply { u8(v and 0xFF); u8(v shr 8 and 0xFF) }
        fun u32(v: Long) = apply { u16((v and 0xFFFF).toInt()); u16((v shr 16 and 0xFFFF).toInt()) }
        fun b(d: ByteArray) = apply { o.write(d) }
        fun done(): ByteArray = o.toByteArray()
    }

    /** A board with a log ring of [segs] (the last one growing) starting at [oldest], and one blackbox dump. */
    private class Board(var oldest: Long, val segs: MutableMap<Long, ByteArray>, var newestClosed: Boolean = false) : BoardLogs.Call {
        val acks = ArrayList<String>()
        val bbData: ByteArray
        val bbSlot: Mo.BbSlot
        var bbDumped = true
        /** BB_PULL answers with no bytes: the slot "has nothing" (an IOException in the app). */
        var bbEmpty = false

        init {
            val data = ByteArray(1000) { (it * 3).toByte() }
            val crc = CRC32().apply { update(data) }.value
            bbData = "MOBB1".toByteArray() + ByteArray(59) + data
            bbSlot = Mo.BbSlot(2, Mo.BB_DUMPED, 4, 3, 4, 0, 1234, data.size.toLong(), crc)
        }

        val newest get() = segs.keys.max()

        private fun frame(type: Int, p: ByteArray, fin: Boolean = true) = Frames.Frame(type, if (fin) Frames.FIN else 0, 1, p)
        private fun result(type: Int, code: Int) = frame(Frames.RESULT, W().u8(type).u8(code).u16(0).u32(0).done())

        override suspend fun call(type: Int, payload: ByteArray, timeoutMs: Long, take: (Frames.Frame) -> Boolean) {
            val p = payload
            fun u32(at: Int) = (0 until 4).fold(0L) { a, i -> a or ((p[at + i].toLong() and 0xFF) shl (8 * i)) }
            val out = ArrayList<Frames.Frame>()
            when (type) {
                Frames.RING_STAT -> out += frame(Frames.RING_INFO, W().u8(p[0].toInt()).u8(0).u16(0).u32(oldest).u32(newest)
                    .u32(segs[newest]!!.size.toLong()).u32(0).u32(0).u32(0).done())
                Frames.RING_PULL -> {
                    val seg = u32(4)
                    val off = u32(8).toInt()
                    val s = segs[seg]
                    if (s == null || seg < oldest) out += result(type, Mo.GONE)
                    else {
                        val closed = seg < newest || newestClosed
                        val rest = s.copyOfRange(off, s.size)
                        // in two frames
                        val half = rest.size / 2
                        for ((i, part) in listOf(rest.copyOfRange(0, half), rest.copyOfRange(half, rest.size)).withIndex())
                            out += frame(Frames.RING_DATA, W().u8(p[0].toInt()).u8(if (closed) 1 else 0).u16(0).u32(seg).u32((off + if (i == 0) 0 else half).toLong())
                                .b(part).done(), fin = i == 1)
                    }
                }
                Frames.RING_ACK -> { acks += "ring ${p[0]} ${u32(4)}"; out += result(type, Mo.OK) }
                Frames.BB_LIST -> {
                    val w = W().u8(1).u8(0).u16(0)
                    val s = bbSlot
                    w.u8(s.slot).u8(if (bbDumped) Mo.BB_DUMPED else Mo.BB_TAKEN).u8(s.event).u8(0).u32(s.seq).u32(s.boot).u32(s.wall)
                        .u32(s.upMs).u32(s.dataLen).u32(s.crc32)
                    out += frame(Frames.BB_INFO, w.done())
                }
                Frames.BB_PULL -> if (bbEmpty) {
                    out += frame(Frames.BB_DATA, W().u8(bbSlot.slot).u8(0).u16(0).u32(u32(8)).done())
                } else {
                    val off = u32(8).toInt()
                    val max = u32(12).toInt()
                    val end = if (max == 0) bbData.size else minOf(bbData.size, off + max)
                    var at = off
                    while (at < end) {
                        val n = minOf(300, end - at)
                        out += frame(Frames.BB_DATA, W().u8(bbSlot.slot).u8(0).u16(0).u32(at.toLong()).b(bbData.copyOfRange(at, at + n)).done(),
                            fin = at + n >= end)
                        at += n
                    }
                }
                Frames.BB_ACK -> { acks += "bb ${p[0]} ${u32(4)}"; bbDumped = false; out += result(type, Mo.OK) }
                else -> out += result(type, Mo.NO_CAP)
            }
            for (f in out) if (take(f)) return
            error("no end for type $type")
        }
    }

    private fun hello(boot: Long, caps: List<String> = listOf("ring", "bb")) = Mo.hello(JSONObject()
        .put("proto", 3).put("fw", "2.0.0").put("build", "b1").put("name", "MegaOpen-8428").put("boot", boot)
        .put("reset", "panic").put("image", "main").put("caps", JSONArray(caps)))

    private fun logSeg(text: String) = "MOLG".toByteArray() + ByteArray(12) + text.toByteArray()

    @Test fun lastWordsRingAndBlackboxGoToTheOutboxAndAreAcked() = runTest {
        val store = MapStore(tok = "t")
        val cloud = Cloud(store, FakeGitHub())
        val root = tmp.newFolder("out")
        val outbox = Outbox(root, backgroundScope, cloud, {})
        val logs = BoardLogs(tmp.newFolder("rings"), cloud, outbox, {})
        val b = Board(0, mutableMapOf(0L to logSeg("line one\nline two\n"), 1L to logSeg("growing\n")))

        logs.run(b, hello(5), CompletableDeferred("E [wdt] boom\n"), loop = false)

        fun f(rel: String) = File(root, rel)
        assertEquals("mo-8428", cloud.config.device)
        assertTrue(f("logs/mo-8428/boot-00005/before.txt").readText().endsWith("E [wdt] boom\n"))
        assertTrue(f("logs/mo-8428/boot-00005/before.txt").readText().contains("reset panic"))
        assertEquals("line one\nline two\n", f("logs/mo-8428/boot-00005/log-000000.txt").readText())
        // the newest, still growing: a copy, not acked
        assertEquals("growing\n", f("logs/mo-8428/boot-00005/log-000001.txt").readText())
        assertEquals(b.bbData.toList(), f("bb/mo-8428/bb/000003-app-boot00004.bin").readBytes().toList())
        assertEquals(listOf("bb 2 3", "ring 1 0"), b.acks)
        assertEquals("5:1:24", store.notes["ring:mo-8428:1"])
        assertEquals("5", store.notes["lw:mo-8428"])

        // the newest grew and closed: the rest is pulled from where it was, the whole segment kept, acked
        b.segs[1] = logSeg("growing\nmore\n")
        b.segs[2] = logSeg("")
        b.acks.clear()
        logs.run(b, hello(5), CompletableDeferred("E [wdt] boom\n"), loop = false)
        assertEquals("growing\nmore\n", f("logs/mo-8428/boot-00005/log-000001.txt").readText())
        assertEquals(listOf("ring 1 1"), b.acks)          // the blackbox was taken already; the last words not again
        assertEquals("5:2:16", store.notes["ring:mo-8428:1"])
    }

    @Test fun aRingThatWentPastAndANewBootAreGaps() = runTest {
        val store = MapStore(tok = "t")
        val cloud = Cloud(store, FakeGitHub())
        val root = tmp.newFolder("out")
        val logs = BoardLogs(tmp.newFolder("rings"), cloud, Outbox(root, backgroundScope, cloud, {}), {})
        store.notes["ring:mo-8428:1"] = "5:1:0"
        val b = Board(4, mutableMapOf(4L to logSeg("a\n"), 5L to logSeg("b\n")))
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        assertTrue(File(root, "logs/mo-8428/boot-00005/log-gap-000001.txt").readText().contains("1..3"))
        assertEquals("a\n", File(root, "logs/mo-8428/boot-00005/log-000004.txt").readText())
        assertFalse(File(root, "logs/mo-8428/boot-00005/before.txt").exists())     // no last words

        // the board restarted: what the old boot had not given is a gap; the new boot starts at 0
        val c = Board(0, mutableMapOf(0L to logSeg("new\n")))
        logs.run(c, hello(6, listOf("ring")), CompletableDeferred(""), loop = false)
        assertTrue(File(root, "logs/mo-8428/boot-00005/log-end.txt").readText().contains("boot 6"))
        assertEquals("new\n", File(root, "logs/mo-8428/boot-00006/log-000000.txt").readText())
    }

    /** The app's CAN record wants the CAN ring: pulled, handed over and acked with the cloud's CAN off; holes handed too. */
    @Test fun theCanRingGoesToTheAppsRecordWithoutTheCloud() = runTest {
        val store = MapStore(tok = "t")
        val cloud = Cloud(store, FakeGitHub())
        val root = tmp.newFolder("out")
        val got = ArrayList<String>()
        val sink = object : BoardLogs.CanSink {
            override fun wanted() = true
            override suspend fun segment(device: String, h: Mo.Hello, seg: Long, bytes: ByteArray) { got += "seg $device ${h.boot} $seg ${String(bytes)}" }
            override suspend fun gap(device: String, h: Mo.Hello, g: RingPlan.Gap) { got += "gap ${g.from}..${g.until}" }
        }
        val logs = BoardLogs(tmp.newFolder("rings"), cloud, Outbox(root, backgroundScope, cloud, {}), {}, sink)
        store.notes["ring:mo-8428:0"] = "5:1:0"
        val b = Board(3, mutableMapOf(3L to "s3".toByteArray(), 4L to "s4".toByteArray(), 5L to "grow".toByteArray()))
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        assertEquals(listOf("gap 1..3", "seg mo-8428 5 3 s3", "seg mo-8428 5 4 s4"), got)
        assertTrue("ring 0 3" in b.acks && "ring 0 4" in b.acks)
        assertFalse(File(root, "can/mo-8428/boot-00005/can-000003.bin").exists())     // the cloud's CAN is off
    }

    /** The part file, not the note, says where a segment resumes: no doubled bytes, no tail-only copy. */
    @Test fun aSegmentResumesFromWhatTheAppHolds() = runTest {
        val store = MapStore(tok = "t")
        val cloud = Cloud(store, FakeGitHub())
        val root = tmp.newFolder("out")
        val rings = tmp.newFolder("rings")
        val logs = BoardLogs(rings, cloud, Outbox(root, backgroundScope, cloud, {}), {})
        val b = Board(0, mutableMapOf(0L to logSeg("a\n"), 1L to logSeg("growing\n")))
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        assertEquals("5:1:24", store.notes["ring:mo-8428:1"])
        // killed between the append and the note: the note is behind the part
        store.notes["ring:mo-8428:1"] = "5:1:0"
        b.segs[1] = logSeg("growing\nmore\n")
        b.segs[2] = logSeg("")
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        assertEquals("growing\nmore\n", File(root, "logs/mo-8428/boot-00005/log-000001.txt").readText())

        // the part went (a kill after it, before the cursor moved): the whole segment again, not its tail
        b.segs[2] = logSeg("third\n")
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        assertEquals("5:2:22", store.notes["ring:mo-8428:1"])
        File(rings, "mo-8428").walk().filter { it.isFile }.forEach { it.delete() }
        b.segs[2] = logSeg("third\nend\n")
        b.segs[3] = logSeg("")
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        assertEquals("third\nend\n", File(root, "logs/mo-8428/boot-00005/log-000002.txt").readText())
    }

    /** A slot that cannot be read and last words that never end stop neither the rings nor the session. */
    @Test fun aBadSlotAndLostLastWordsDoNotStopTheRings() = runTest {
        val store = MapStore(tok = "t")
        val cloud = Cloud(store, FakeGitHub())
        val root = tmp.newFolder("out")
        val logs = BoardLogs(tmp.newFolder("rings"), cloud, Outbox(root, backgroundScope, cloud, {}), {})
        val b = Board(0, mutableMapOf(0L to logSeg("a\n"), 1L to logSeg("b\n"))).apply { bbEmpty = true }
        logs.run(b, hello(5), CompletableDeferred(), loop = false)      // the FIN of the last words never came
        assertEquals(listOf("ring 1 0"), b.acks)
        assertEquals("a\n", File(root, "logs/mo-8428/boot-00005/log-000000.txt").readText())
        // the slot is not pulled again this session
        b.bbEmpty = false
        b.acks.clear()
        logs.run(b, hello(5), CompletableDeferred(""), loop = false)
        assertFalse(b.acks.any { it.startsWith("bb") })
    }
}
