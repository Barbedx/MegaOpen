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

    /** The engine's stop and the key going off are each a drive's end, once (the open CAN segment goes then). */
    @Test fun theDrivesEndIsTheEnginesStopOrTheKeyOnce() {
        var runs = false
        var off = false
        val root = tmp.newFolder("end")
        val cloud = Cloud(MapStore(tok = "t"), FakeGitHub())
        val logs = BoardLogs(root, cloud, Outbox(root, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job()), cloud, {}), {}, keyOff = { off }, engineRuns = { runs })
        assertFalse(logs.driveEnd())
        runs = true
        assertFalse(logs.driveEnd())
        runs = false
        assertTrue(logs.driveEnd())
        assertFalse(logs.driveEnd())
        off = true
        assertTrue(logs.driveEnd())
        assertFalse(logs.driveEnd())
    }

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
                        val max = u32(12).toInt()
                        val rest = s.copyOfRange(off, if (max == 0) s.size else minOf(s.size, off + max))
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

    /** A CAN segment as the board holds it: an 80-byte MOCAP2 header whose segLen (68) is its size now. */
    private fun canSeg(body: String): ByteArray {
        val b = "MOCAP2".toByteArray() + ByteArray(74) + body.toByteArray()
        val n = b.size
        for (i in 0 until 4) b[68 + i] = (n shr (8 * i)).toByte()
        return b
    }

    private fun segLen(b: ByteArray) = (0 until 4).fold(0) { a, i -> a or ((b[68 + i].toInt() and 0xFF) shl (8 * i)) }

    /**
     * mo-4580 boot 2151: 69 of 70 pushed CAN segments said segLen 13001 of 65515 bytes. The newest
     * segment's first bytes came while it grew; once closed, its header is taken again.
     */
    @Test fun aCanSegmentPulledWhileItGrewGetsItsClosedHeader() = runTest {
        val store = MapStore(tok = "t", dev = "mo-8428").also { it.on += Cloud.Cat.Can }
        val cloud = Cloud(store, FakeGitHub())
        val root = tmp.newFolder("out")
        val outbox = Outbox(root, backgroundScope, cloud, {})
        val logs = BoardLogs(tmp.newFolder("rings"), cloud, outbox, {})
        store.notes["ring:mo-8428:${Mo.RING_CAN}"] = "5:4:0"
        val b = Board(4, mutableMapOf(4L to canSeg("old"), 5L to canSeg("first")))
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        b.segs[5] = canSeg("first, then more").also { b.segs[6] = canSeg("next") }
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        val f = File(root, "can/mo-8428/boot-00005/can-000005.bin")
        assertTrue(f.exists())
        val got = f.readBytes()
        assertEquals(got.size, segLen(got))
        assertEquals("first, then more", String(got, 80, got.size - 80))
    }

    /**
     * mo-4580 boots 2171, 2175, 2177: the bus slept, the newest segment never closed, and the board
     * lost its power 5 min later with the engine's stop in it. A segment that stood still for a
     * pass goes as it is, once; grown and closed, the whole one replaces it.
     */
    @Test fun theOpenCanSegmentGoesOnceTheBusIsQuiet() = runTest {
        val store = MapStore(tok = "t", dev = "mo-8428").also { it.on += Cloud.Cat.Can }
        val cloud = Cloud(store, FakeGitHub())
        val root = tmp.newFolder("out")
        val logs = BoardLogs(tmp.newFolder("rings"), cloud, Outbox(root, backgroundScope, cloud, {}), {})
        store.notes["ring:mo-8428:${Mo.RING_CAN}"] = "5:5:0"
        val b = Board(5, mutableMapOf(5L to canSeg("driving")))
        suspend fun pass() = logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        val f = File(root, "can/mo-8428/boot-00005/can-000005.bin")
        pass()
        assertTrue(!f.exists())                                  // it grew in this pass: the bus lives
        b.segs[5] = canSeg("driving, then the stop")
        pass()
        assertTrue(!f.exists())
        pass()
        assertEquals("driving, then the stop", f.readBytes().let { String(it, 80, it.size - 80) })
        assertEquals(f.length().toInt(), segLen(f.readBytes()))
        assertTrue(b.acks.none { it == "ring ${Mo.RING_CAN} 5" })   // still the board's: not acked
        f.delete(); pass()
        assertTrue(!f.exists())                                  // once for a length
        b.segs[5] = canSeg("driving, then the stop, then awake"); b.segs[6] = canSeg("next")
        pass()
        assertEquals("driving, then the stop, then awake", f.readBytes().let { String(it, 80, it.size - 80) })
        assertTrue("ring ${Mo.RING_CAN} 5" in b.acks)
    }

    /**
     * Form #514: with the key off the open segment goes though it still grows (the bus talks ~2 min
     * after locking, the head unit cuts the board's power ~4 min after it, in the board's own dump:
     * 20.12 16:35), every [BoardLogs.KEYOFF_TAIL_MS]; with the key on, only once it stands still.
     */
    @Test fun withTheKeyOffTheOpenCanSegmentGoesWhileItGrows() = runTest {
        val store = MapStore(tok = "t", dev = "mo-8428").also { it.on += Cloud.Cat.Can }
        val cloud = Cloud(store, FakeGitHub())
        val root = tmp.newFolder("out")
        var off = false
        val logs = BoardLogs(tmp.newFolder("rings"), cloud, Outbox(root, backgroundScope, cloud, {}), {}, keyOff = { off })
        store.notes["ring:mo-8428:${Mo.RING_CAN}"] = "5:5:0"
        val b = Board(5, mutableMapOf(5L to canSeg("a")))
        var t = 0L
        suspend fun pass(body: String) { b.segs[5] = canSeg(body); logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false, now = { t }) }
        val f = File(root, "can/mo-8428/boot-00005/can-000005.bin")
        pass("ab"); pass("abc")
        assertTrue(!f.exists())                                  // key on, growing: nothing
        off = true; t = 10_000
        pass("abcd")
        assertEquals("abcd", f.readBytes().let { String(it, 80, it.size - 80) })
        f.delete(); t = 20_000; pass("abcde")
        assertTrue(!f.exists())                                  // 10 s on: not yet
        t = 30_000; pass("abcdef")
        assertEquals("abcdef", f.readBytes().let { String(it, 80, it.size - 80) })
        assertTrue(b.acks.none { it == "ring ${Mo.RING_CAN} 5" })   // still the board's
    }

    /**
     * mo-4580 boot 2151: the app took CAN segments 0..156 for its own record while the cloud's CAN
     * was off (acked), then the cloud came on and only 157..226 reached GitHub. Now what the record
     * still keeps of the boot goes once the cloud's CAN is on, once.
     */
    @Test fun theCloudsCanSwitchedOnLateGetsTheBootsStart() = runTest {
        val store = MapStore(tok = "t", dev = "mo-8428").also { it.on -= Cloud.Cat.Can }
        val cloud = Cloud(store, FakeGitHub())
        val root = tmp.newFolder("out")
        val local = LinkedHashMap<Long, ByteArray>()
        val said = ArrayList<String>()
        val sink = object : BoardLogs.CanSink {
            override fun wanted() = true
            override suspend fun segment(device: String, h: Mo.Hello, seg: Long, bytes: ByteArray) { local[seg] = bytes }
            override suspend fun gap(device: String, h: Mo.Hello, g: RingPlan.Gap) {}
            override suspend fun kept(device: String, boot: Long): Map<Long, suspend () -> ByteArray?> =
                local.mapValues { (_, v) -> suspend { v } }
        }
        val logs = BoardLogs(tmp.newFolder("rings"), cloud, Outbox(root, backgroundScope, cloud, {}), { said += it }, sink)
        store.notes["ring:mo-8428:${Mo.RING_CAN}"] = "5:0:0"
        val b = Board(0, mutableMapOf(0L to canSeg("s0"), 1L to canSeg("s1"), 2L to canSeg("grow")))
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        assertEquals(setOf(0L, 1L), local.keys)
        assertFalse(File(root, "can/mo-8428/boot-00005/can-000000.bin").exists())   // the cloud's CAN off
        cloud.setOn(Cloud.Cat.Can, true)
        b.segs[3] = canSeg("s3")
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        for (s in 0..2) assertTrue("seg $s", File(root, "can/mo-8428/boot-00005/can-00000$s.bin").exists())
        assertEquals(1, said.count { "before the cloud's CAN was on" in it })
        logs.run(b, hello(5, listOf("ring")), CompletableDeferred(""), loop = false)
        assertEquals(1, said.count { "before the cloud's CAN was on" in it })            // once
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
