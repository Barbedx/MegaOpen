package ua.megaopen.companion.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** The diagnostic request's payloads (mo-protocol-2.0.md §10) and the refusal names. */
class MoDiagTest {
    private fun hex(s: String) = s.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    private fun resp(status: Int, code: Int, total: Int, off: Int, respId: Long, b: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        fun u16(v: Int) { o.write(v and 0xFF); o.write(v shr 8 and 0xFF) }
        o.write(status); o.write(code); u16(total); u16(off); u16(0)
        u16((respId and 0xFFFF).toInt()); u16((respId shr 16).toInt())
        o.write(b)
        return o.toByteArray()
    }

    @Test fun diagReqIsTxRxTimeoutLengthAndBytes() {
        assertArrayEquals(hex("44 07 00 00 00 00 00 00 00 00 02 00 21 c1"), Mo.diagReq(0x744, hex("21 c1")))
        assertArrayEquals(hex("e0 07 00 00 e8 07 00 00 d0 07 03 00 17 ff 00"),
            Mo.diagReq(0x7E0, hex("17 ff 00"), rx = 0x7E8, timeoutMs = 2000))
        assertTrue(runCatching { Mo.diagReq(0x744, ByteArray(0)) }.isFailure)
        assertTrue(runCatching { Mo.diagReq(0x744, ByteArray(1013)) }.isFailure)
        assertTrue(runCatching { Mo.diagReq(0x744, hex("21 c1"), timeoutMs = 99) }.isFailure)
        assertTrue(runCatching { Mo.diagReq(0x744, hex("21 c1"), timeoutMs = 5001) }.isFailure)
    }

    @Test fun oneFrameReply() {
        val r = Mo.DiagAsm().take(resp(0, 0, 3, 0, 0x764, hex("61 c1 50")), fin = true)!!
        assertEquals(Mo.DIAG_OK, r.status)
        assertEquals(0x764L, r.respId)
        assertArrayEquals(hex("61 c1 50"), r.bytes)
    }

    @Test fun aReplyInTwoFrames() {
        val a = Mo.DiagAsm()
        val all = ByteArray(1500) { it.toByte() }
        assertNull(a.take(resp(0, 0, 1500, 0, 0x7E8, all.copyOfRange(0, 1012)), fin = false))
        val r = a.take(resp(0, 0, 1500, 1012, 0x7E8, all.copyOfRange(1012, 1500)), fin = true)!!
        assertArrayEquals(all, r.bytes)
    }

    @Test fun refusedAndNegativeCarryTheirCode() {
        val n = Mo.DiagAsm().take(resp(1, 0x12, 3, 0, 0x764, hex("7f 21 12")), true)!!
        assertEquals(Mo.DIAG_NEGATIVE, n.status)
        assertEquals(0x12, n.code)
        val f = Mo.DiagAsm().take(resp(3, Mo.OBD_ADDR, 0, 0, 0, ByteArray(0)), true)!!
        assertEquals(Mo.DIAG_REFUSED, f.status)
        assertEquals("obd_addr", Mo.obdName(f.code))
        assertEquals("obd_off", Mo.obdName(Mo.OBD_OFF))
        assertEquals("obd_99", Mo.obdName(99))
        assertEquals("obd_0", Mo.obdName(0))
    }

    @Test fun framesThatDoNotFitThrow() {
        assertTrue(runCatching { Mo.DiagAsm().take(ByteArray(11), true) }.isFailure)
        // a gap
        assertTrue(runCatching { Mo.DiagAsm().take(resp(0, 0, 10, 2, 0, ByteArray(8)), true) }.isFailure)
        // short of its total
        assertTrue(runCatching { Mo.DiagAsm().take(resp(0, 0, 10, 0, 0, ByteArray(8)), true) }.isFailure)
        // the total changed
        val a = Mo.DiagAsm()
        a.take(resp(0, 0, 10, 0, 0, ByteArray(4)), false)
        assertTrue(runCatching { a.take(resp(0, 0, 12, 4, 0, ByteArray(6)), true) }.isFailure)
    }
}
