package ua.megaopen.companion.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** The live CAN stream's payloads (mo-protocol-2.0.md §7). */
class MoCanTest {
    private class W {
        val o = ByteArrayOutputStream()
        fun u8(v: Int) = apply { o.write(v) }
        fun u16(v: Int) = apply { u8(v and 0xFF); u8(v shr 8 and 0xFF) }
        fun u32(v: Long) = apply { u16((v and 0xFFFF).toInt()); u16((v shr 16 and 0xFFFF).toInt()) }
        fun b(d: ByteArray) = apply { o.write(d) }
        fun done(): ByteArray = o.toByteArray()
    }

    @Test fun canStartIsBusesFlagsAndBatch() {
        assertArrayEquals(byteArrayOf(1, 0, 0, 0), Mo.canStart(Mo.BUS_CAN_A))
        assertArrayEquals(byteArrayOf(3, 1, 20, 0), Mo.canStart(Mo.BUS_CAN_A or Mo.BUS_PANEL, Mo.CAN_WITH_TX, 20))
        assertTrue(runCatching { Mo.canStart(0) }.isFailure)
        assertTrue(runCatching { Mo.canStart(1, 0, 4) }.isFailure)
    }

    @Test fun canFramesDecodeEveryRecord() {
        val base = 0x1_0000_0010L        // past 32 bits: a board up for more than 71 minutes
        val p = W().u32(base and 0xFFFFFFFFL).u32(base ushr 32).u32(7).u16(2).u16(0)
            .u32(0).u32(0x5C5).u8(3).u8(0).b(byteArrayOf(1, 2, 3, 0, 0, 0, 0, 0))
            .u32(1500).u32(0x18DAF110L or (1L shl 29) or (1L shl 31)).u8(8).u8(3).b(ByteArray(8) { (it + 0xA0).toByte() })
            .done()
        val b = Mo.canFrames(42, p)!!
        assertEquals(42, b.seq)
        assertEquals(base, b.baseUs)
        assertEquals(7L, b.dropped)
        assertEquals(2, b.recs.size)
        val (a, c) = b.recs
        assertEquals(base, a.tUs)
        assertEquals(0x5C5L, a.id)
        assertEquals(0, a.bus)
        assertFalse(a.ext || a.tx || a.rtr)
        assertEquals(3, a.len)
        assertArrayEquals(byteArrayOf(1, 2, 3, 0, 0, 0, 0, 0), a.data)
        assertEquals(base + 1500, c.tUs)
        assertEquals(0x18DAF110L, c.id)
        assertEquals(1, c.bus)
        assertTrue(c.ext && c.tx && c.rtr)
        assertEquals(0xA7.toByte(), c.data[7])
    }

    @Test fun anEmptyBatchAndShortOnes() {
        val empty = W().u32(5).u32(0).u32(0).u16(0).u16(0).done()
        assertEquals(0, Mo.canFrames(0, empty)!!.recs.size)
        assertNull(Mo.canFrames(0, empty.copyOf(15)))
        // count says 1, no record
        assertNull(Mo.canFrames(0, W().u32(5).u32(0).u32(0).u16(1).u16(0).done()))
        assertNull(Mo.canFrames(0, W().u32(5).u32(0).u32(0).u16(57).u16(0).b(ByteArray(18 * 57)).done()))
    }
}
