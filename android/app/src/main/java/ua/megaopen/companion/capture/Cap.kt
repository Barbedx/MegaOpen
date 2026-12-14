package ua.megaopen.companion.capture

/**
 * The board's capture format (`src/capture/CapFormat.h`, `tools/can_dump.py`), the app's side:
 * the v2 segments the CAN ring sends (§8 of mo-protocol-2.0.md) decoded into records, and v1
 * files written for the live stream (§7), which `tools/can_dump.py` reads as the board's own.
 * Pure: unit-tested in CapTest on the format's golden segment (`can_dump.py` GOLDEN_V2).
 */
object Cap {
    const val HEADER_SIZE = 64
    const val REC_SIZE = 18
    const val HEADER2_SIZE = 80
    private const val SEG_IDS = 255
    private const val IDX_ESC = 0xFF
    private const val F_FULL = 0x08
    private const val DT_ESC = 15

    const val FRAME = 0
    const val KEYFRAME = 1
    const val MARKER = 2
    const val STATS = 3
    const val GAP = 4
    const val BITRATE = 5
    const val MODE = 6

    const val MODE_CHANGE = 0
    const val MODE_FULL = 1

    private val MAGIC1 = "MOCAP1".toByteArray(Charsets.US_ASCII)
    private val MAGIC2 = "MOCAP2".toByteArray(Charsets.US_ASCII)

    fun idWord(id: Long, ext: Boolean, bus: Int): Long =
        (id and 0x1FFFFFFFL) or ((bus.toLong() and 3) shl 29) or (if (ext) 0x80000000L else 0L)

    /** A file's or a segment's header; [t0], [segLen], [seq], [records] are v2's only. */
    data class Header(
        val version: Int = 1, val headerLen: Int = HEADER_SIZE, val session: Long = 0, val part: Int = 0,
        val mode: Int = MODE_CHANGE, val bitrate0: Long = 0, val bitrate1: Long = 0, val boot: Long = 0,
        val wallSec: Long = 0, val wallAtMs: Long = 0, val keyframeMs: Int = 5000, val statsMs: Int = 1000,
        val build: String = "", val t0: Long = 0, val segLen: Long = 0, val seq: Long = 0, val records: Long = 0,
    ) {
        /** Wall clock (unix ms) of uptime [tMs], null when the board had no clock. */
        fun wallMs(tMs: Long): Long? = if (wallSec == 0L) null else wallSec * 1000 + (tMs - wallAtMs)
    }

    /** One record as v1 holds it: uptime [t] ms, id word [w], [len], [kind], [data] (8 bytes). */
    class Rec(val t: Long, val w: Long, val len: Int, val kind: Int, val data: ByteArray) {
        /** GAP: frames lost ([w] 0: the board's queue dropped them; 1: whole segments its RAM ring overwrote). */
        val count: Long get() = u32(data, 0)

        override fun equals(other: Any?): Boolean = other is Rec && t == other.t && w == other.w && len == other.len &&
            kind == other.kind && data.copyOf(minOf(len, 8)).contentEquals(other.data.copyOf(minOf(other.len, 8)))
        override fun hashCode(): Int = (t * 31 + w).toInt()
        override fun toString(): String = "Rec(t=$t w=%08x len=$len kind=$kind ${data.joinToString(" ") { "%02x".format(it) }})".format(w)
    }

    /** One v2 segment: its header, its whole records; [whole] false when it was cut short; [span] bytes read. */
    class Segment(val header: Header, val recs: List<Rec>, val whole: Boolean, val span: Int)

    fun header(b: ByteArray, off: Int = 0): Header? {
        if (b.size - off < HEADER_SIZE) return null
        val m = b.copyOfRange(off, off + 6)
        val v = when {
            m.contentEquals(MAGIC1) -> 1
            m.contentEquals(MAGIC2) -> 2
            else -> return null
        }
        val recSize = b[off + 15].toInt() and 0xFF
        if (v == 1 && recSize != REC_SIZE) return null
        val hlen = u16(b, off + 6)
        if (v == 2 && (recSize != 0 || hlen < HEADER2_SIZE || b.size - off < HEADER2_SIZE)) return null
        val build = b.copyOfRange(off + 40, off + 64).let { s -> String(s, 0, s.indexOf(0).let { if (it < 0) s.size else it }, Charsets.US_ASCII) }
        return Header(
            version = v, headerLen = hlen, session = u32(b, off + 8), part = u16(b, off + 12),
            mode = b[off + 14].toInt() and 0xFF, bitrate0 = u32(b, off + 16), bitrate1 = u32(b, off + 20),
            boot = u32(b, off + 24), wallSec = u32(b, off + 28), wallAtMs = u32(b, off + 32),
            keyframeMs = u16(b, off + 36), statsMs = u16(b, off + 38), build = build,
            t0 = if (v == 2) u32(b, off + 64) else 0, segLen = if (v == 2) u32(b, off + 68) else 0,
            seq = if (v == 2) u32(b, off + 72) else 0, records = if (v == 2) u32(b, off + 76) else 0,
        )
    }

    private class Short : Exception()

    private class Id(val w: Long, var len: Int = 0, var data: ByteArray = ByteArray(8))

    /**
     * One v2 segment at [b] from [off], as `can_dump.py read_segment`: a segment cut short gives
     * its records up to the last whole one (never a wrong one). Null when it is not a v2 segment.
     */
    fun segment(b: ByteArray, off: Int = 0): Segment? {
        val h = header(b, off) ?: return null
        if (h.version != 2) return null
        val avail = b.size - off
        val end = off + (if (h.segLen in 1..avail.toLong()) h.segLen.toInt() else avail)
        var whole = h.segLen != 0L && h.segLen <= avail
        var q = off + h.headerLen
        val recs = ArrayList<Rec>()
        if (q >= end) return Segment(h, recs, false, q - off)
        val n = b[q].toInt() and 0xFF
        if (q + 1 + 4 * n > end) return Segment(h, recs, false, q - off)
        q++
        val ids = ArrayList<Id>(SEG_IDS)
        repeat(n) { ids += Id(u32(b, q)); q += 4 }
        var t = h.t0
        var statsMs = 0L
        var at = q
        fun need(k: Int) { if (q + k > end) throw Short() }
        fun varint(): Long {
            var v = 0L
            var s = 0
            while (true) {
                if (q >= end || s >= 35) throw Short()
                val x = b[q++].toInt() and 0xFF
                v = v or ((x and 0x7F).toLong() shl s)
                if (x and 0x80 == 0) return v
                s += 7
            }
        }
        try {
            while (q < end) {
                val b0 = b[q++].toInt() and 0xFF
                val kind = b0 and 7
                val full = b0 and F_FULL != 0
                var z = (b0 shr 4).toLong()
                if (z == DT_ESC.toLong()) z = varint()
                val rt = (t + ((z shr 1) xor -(z and 1))) and 0xFFFFFFFFL
                when (kind) {
                    FRAME, KEYFRAME, STATS -> {
                        need(1)
                        var idx: Int?
                        val w: Long
                        val esc: Boolean
                        if ((b[q].toInt() and 0xFF) == IDX_ESC) {
                            need(5)
                            w = u32(b, q + 1)
                            q += 5
                            idx = ids.indexOfFirst { it.w == w }.takeIf { it >= 0 }
                            esc = idx == null
                        } else {
                            idx = b[q++].toInt() and 0xFF
                            if (idx >= ids.size) throw Short()
                            w = ids[idx].w
                            esc = false
                        }
                        if (kind == STATS) {
                            val cnt = varint()
                            val ch = varint()
                            var ms = statsMs
                            if (full) ms = varint()
                            if (esc && ids.size < SEG_IDS) ids += Id(w)
                            statsMs = ms
                            val d = ByteArray(8)
                            put32(d, 0, cnt); put16(d, 4, ms.toInt()); put16(d, 6, ch.toInt())
                            recs += Rec(rt, w, 8, STATS, d)
                        } else {
                            need(1)
                            val len: Int
                            val data: ByteArray
                            if (full) {
                                len = b[q++].toInt() and 0xFF
                                if (len > 8) throw Short()
                                need(len)
                                data = b.copyOfRange(q, q + len).copyOf(8)
                                q += len
                            } else {
                                val mask = b[q++].toInt() and 0xFF
                                need(Integer.bitCount(mask))
                                val base = idx?.let { ids[it] }
                                len = base?.len ?: 0
                                data = base?.data?.copyOf() ?: ByteArray(8)
                                for (i in 0 until 8) if (mask shr i and 1 != 0) data[i] = b[q++]
                            }
                            if (esc && ids.size < SEG_IDS) { ids += Id(w); idx = ids.size - 1 }
                            if (idx != null) { ids[idx].len = len; ids[idx].data = data }
                            recs += Rec(rt, w, len, kind, data)
                        }
                    }
                    MARKER -> {
                        val no = varint()
                        need(3)
                        val total = b[q].toInt() and 0xFF
                        val piece = b[q + 1].toInt() and 0xFF
                        val len = b[q + 2].toInt() and 0xFF
                        q += 3
                        if (len > 8) throw Short()
                        need(len)
                        recs += Rec(rt, (no and 0xFFFF) or (total.toLong() shl 16) or (piece.toLong() shl 24), len, MARKER,
                            b.copyOfRange(q, q + len).copyOf(8))
                        q += len
                    }
                    GAP, BITRATE -> {
                        var bus = 0
                        if (kind == BITRATE) { need(1); bus = b[q++].toInt() and 0xFF }
                        val v = varint()
                        val w = if (kind == GAP) (if (full) 1L else 0L) else ((bus.toLong() and 3) shl 29)
                        val d = ByteArray(8)
                        put32(d, 0, v)
                        recs += Rec(rt, w, 4, kind, d)
                    }
                    MODE -> {
                        need(1)
                        recs += Rec(rt, 0, 1, MODE, byteArrayOf(b[q++], 0, 0, 0, 0, 0, 0, 0))
                    }
                    else -> throw Short()
                }
                t = rt
                at = q
            }
        } catch (e: Short) {
            whole = false
        }
        return Segment(h, recs, whole, at - off)
    }

    /** Segments back to back (a ring's pull, a file); stops at one cut short. */
    fun segments(b: ByteArray): List<Segment> {
        val out = ArrayList<Segment>()
        var off = 0
        while (off + HEADER2_SIZE <= b.size) {
            val s = segment(b, off) ?: break
            out += s
            if (!s.whole) break
            off += s.header.segLen.toInt()
        }
        return out
    }

    // ---- v1, written ---------------------------------------------------------------------

    fun encodeHeader1(h: Header): ByteArray {
        val o = ByteArray(HEADER_SIZE)
        System.arraycopy(MAGIC1, 0, o, 0, 6)
        put16(o, 6, HEADER_SIZE); put32(o, 8, h.session); put16(o, 12, h.part)
        o[14] = h.mode.toByte(); o[15] = REC_SIZE.toByte()
        put32(o, 16, h.bitrate0); put32(o, 20, h.bitrate1); put32(o, 24, h.boot)
        put32(o, 28, h.wallSec); put32(o, 32, h.wallAtMs); put16(o, 36, h.keyframeMs); put16(o, 38, h.statsMs)
        val build = h.build.toByteArray(Charsets.US_ASCII)
        System.arraycopy(build, 0, o, 40, minOf(build.size, 23))
        return o
    }

    fun encodeRec1(r: Rec, out: ByteArray, at: Int) {
        put32(out, at, r.t); put32(out, at + 4, r.w)
        out[at + 8] = r.len.toByte(); out[at + 9] = r.kind.toByte()
        System.arraycopy(r.data, 0, out, at + 10, minOf(8, r.data.size))
    }

    /** A v1 file's records (a reader for the tests and the app's own look back); a cut last record is left out. */
    fun recs1(b: ByteArray): List<Rec> {
        val h = header(b) ?: return emptyList()
        if (h.version != 1) return emptyList()
        return (0 until (b.size - h.headerLen) / REC_SIZE).map {
            val at = h.headerLen + it * REC_SIZE
            Rec(u32(b, at), u32(b, at + 4), b[at + 8].toInt() and 0xFF, b[at + 9].toInt() and 0xFF, b.copyOfRange(at + 10, at + 18))
        }
    }

    // ---- little-endian -------------------------------------------------------------------

    fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    fun u32(b: ByteArray, at: Int): Long = u16(b, at).toLong() or (u16(b, at + 2).toLong() shl 16)
    private fun put16(b: ByteArray, at: Int, v: Int) { b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte() }
    private fun put32(b: ByteArray, at: Int, v: Long) { put16(b, at, v.toInt()); put16(b, at + 2, (v shr 16).toInt()) }
}
