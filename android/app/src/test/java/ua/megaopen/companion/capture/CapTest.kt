package ua.megaopen.companion.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The capture format's app side: the board's golden v2 segment (tools/can_dump.py GOLDEN_V2), cut anywhere; v1 written and read. */
class CapTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val golden = hex(
        "4D4F434150325000050000000700000020A10700000000000300000000000000" +
        "000000008813E803676F6C64656E000000000000000000000000000000000000" +
        "E80300009D000000070000000D0000000008FF2301000003010203A0000209F1" +
        "904E00000B001401E80798FF10F1DAB801AA2800020109220109000868692074" +
        "6865726502010901012124030CB009250190A10F0601F3D20F00AC0200")

    private fun le(vararg v: Long, sizes: IntArray): ByteArray {
        val out = ArrayList<Byte>()
        v.forEachIndexed { i, x -> for (k in 0 until sizes[i]) out += (x shr (8 * k)).toByte() }
        return out.toByteArray().copyOf(8)
    }

    /** can_dump.py golden_recs(). */
    private val recs: List<Cap.Rec> = run {
        val w123 = Cap.idWord(0x123, false, 0)
        fun fr(t: Long, w: Long, d: List<Int>, k: Int = Cap.FRAME) = Cap.Rec(t, w, d.size, k, d.map { it.toByte() }.toByteArray().copyOf(8))
        fun st(t: Long, c: Long, ms: Long, ch: Long) = Cap.Rec(t, w123, 8, Cap.STATS, le(c, ms, ch, sizes = intArrayOf(4, 2, 2)))
        fun u32(t: Long, k: Int, w: Long, v: Long, n: Int = 4) = Cap.Rec(t, w, n, k, le(v, sizes = intArrayOf(4)))
        val text = "hi there!".toByteArray()
        val mk = (0 until 2).map { i ->
            val piece = text.copyOfRange(i * 8, minOf(text.size, i * 8 + 8))
            Cap.Rec(6002, 1L or (text.size.toLong() shl 16) or (i.toLong() shl 24), piece.size, Cap.MARKER, piece.copyOf(8))
        }
        listOf(fr(1000, w123, listOf(1, 2, 3)), fr(1005, w123, listOf(1, 9, 3)), fr(6005, w123, listOf(1, 9, 3), Cap.KEYFRAME),
            st(6005, 20, 1000, 1), fr(6000, Cap.idWord(0x18DAF110, true, 1), listOf(0xAA)), fr(6001, w123, listOf(1, 9)),
            mk[0], mk[1], u32(6003, Cap.GAP, 0, 3), u32(6003, Cap.GAP, 1, 1200),
            u32(6004, Cap.BITRATE, 1L shl 29, 250000), u32(6004, Cap.MODE, 0, 1, 1), st(7005, 300, 1000, 0))
    }

    @Test fun theGoldenSegmentDecodesToTheBoardsRecords() {
        val s = Cap.segment(golden)!!
        assertTrue(s.whole)
        assertEquals(2, s.header.version)
        assertEquals(7L, s.header.seq)
        assertEquals(5L, s.header.session)
        assertEquals(3L, s.header.boot)
        assertEquals(500000L, s.header.bitrate0)
        assertEquals("golden", s.header.build)
        assertEquals(golden.size.toLong(), s.header.segLen)
        assertEquals(recs.size.toLong(), s.header.records)
        assertEquals(recs, s.recs)
        assertEquals(golden.size, s.span)
        // two in a row: both
        assertEquals(2, Cap.segments(golden + golden).size)
        assertEquals(recs + recs, Cap.segments(golden + golden).flatMap { it.recs })
    }

    @Test fun cutAnywhereGivesAPrefixNeverAWrongRecord() {
        var last = 0
        for (cut in Cap.HEADER2_SIZE..golden.size) {
            val got = Cap.segment(golden.copyOf(cut))!!.recs
            assertTrue("cut $cut", got.size >= last)
            assertEquals("cut $cut", recs.subList(0, got.size), got)
            if (cut < golden.size) assertFalse(Cap.segment(golden.copyOf(cut))!!.whole)
            last = got.size
        }
        assertEquals(recs.size, last)
    }

    @Test fun notASegment() {
        assertNull(Cap.segment(ByteArray(100)))
        assertNull(Cap.segment(golden.copyOf(40)))
        assertEquals(0, Cap.segments(ByteArray(200)).size)
    }

    @Test fun gapRecordsSayWhatWasLost() {
        val gaps = Cap.segment(golden)!!.recs.filter { it.kind == Cap.GAP }
        assertEquals(listOf(3L, 1200L), gaps.map { it.count })
        assertEquals(listOf(0L, 1L), gaps.map { it.w })
    }

    @Test fun v1WrittenIsV1Read() {
        val h = Cap.Header(mode = Cap.MODE_FULL, boot = 42, wallSec = 1_800_000_000, wallAtMs = 0, build = "b1")
        val r = listOf(Cap.Rec(10, Cap.idWord(0x5C5, false, 0), 3, Cap.FRAME, byteArrayOf(1, 2, 3, 0, 0, 0, 0, 0)),
            Cap.Rec(11, 0, 4, Cap.GAP, byteArrayOf(9, 0, 0, 0, 0, 0, 0, 0)))
        val buf = ByteArray(Cap.REC_SIZE * r.size)
        r.forEachIndexed { i, x -> Cap.encodeRec1(x, buf, i * Cap.REC_SIZE) }
        val file = Cap.encodeHeader1(h) + buf + byteArrayOf(1, 2, 3)        // a cut record at the end
        val back = Cap.header(file)!!
        assertEquals(1, back.version)
        assertEquals(42L, back.boot)
        assertEquals(Cap.MODE_FULL, back.mode)
        assertEquals("b1", back.build)
        assertEquals(1_800_000_000_010L, back.wallMs(10))
        assertEquals(r, Cap.recs1(file))
    }
}
