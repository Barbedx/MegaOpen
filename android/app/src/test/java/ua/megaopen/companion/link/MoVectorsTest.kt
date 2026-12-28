package ua.megaopen.companion.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The MO link's shared vectors (test/fixtures/mo/vectors.txt, mo-protocol-2.0.md §18), read in
 * place: the app builds every app-to-board frame byte for byte and reads every board-to-app
 * one. The board's test/test_movectors does the same the other way round.
 */
class MoVectorsTest {
    /** test/fixtures/mo at the repository's root; the unit tests run in android/app. */
    private val vec: Map<String, ByteArray> by lazy {
        File("../../test/fixtures/mo/vectors.txt").readLines()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .associate { line ->
                val parts = line.split(' ').filter { it.isNotEmpty() }
                parts[0] to parts.drop(1).map { it.toInt(16).toByte() }.toByteArray()
            }
    }

    private fun v(name: String): ByteArray = vec[name] ?: throw AssertionError("no vector $name")

    private fun same(name: String, type: Int, chan: Int, p: ByteArray) =
        assertArrayEquals(name, v(name), Frames.encode(type, Frames.FIN, chan, p))

    private fun frame(name: String, type: Int, chan: Int): ByteArray {
        val b = v(name)
        val got = ArrayList<Frames.Frame>()
        val parser = Frames.Parser()
        parser.feed(b, b.size) { got += it }
        assertEquals(name, 1, got.size)
        assertEquals(0L, parser.bad)
        val f = got[0]
        assertEquals(name, type, f.type)
        assertEquals(name, chan, f.chan)
        assertTrue(name, f.fin)
        return f.payload
    }

    private fun hex(s: String): ByteArray = s.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    // ---- app -> board ------------------------------------------------------------------------

    @Test fun appSendsReboot() = same("reboot_recovery", Frames.REBOOT, 1, Mo.reboot(Mo.TO_RECOVERY))

    @Test fun appSendsOta() {
        same("ota_begin", Frames.OTA_BEGIN, 2, Mo.otaBegin(0x123456, ByteArray(32) { it.toByte() }))
        same("ota_chunk", Frames.OTA_CHUNK, 3, Mo.otaChunk(0x1000, hex("de ad be ef")))
    }

    @Test fun appSendsCan() {
        same("can_start", Frames.CAN_START, 4, Mo.canStart(Mo.BUS_CAN_A or Mo.BUS_PANEL, Mo.CAN_WITH_TX, 20))
        same("can_stop", Frames.CAN_STOP, 5, ByteArray(0))
    }

    @Test fun appSendsRings() {
        same("ring_stat", Frames.RING_STAT, 6, Mo.ringStat(Mo.RING_LOG))
        same("ring_pull", Frames.RING_PULL, 7, Mo.ringPull(Mo.RING_CAN, 7, 0x2000, 0))
        same("ring_ack", Frames.RING_ACK, 8, Mo.ringAck(Mo.RING_LOG, 9))
    }

    @Test fun appSendsBlackbox() {
        same("bb_list", Frames.BB_LIST, 9, ByteArray(0))
        same("bb_pull", Frames.BB_PULL, 10, Mo.bbPull(1, 42, 64, 1016))
        same("bb_ack", Frames.BB_ACK, 11, Mo.bbAck(1, 42))
        same("bb_save", Frames.BB_SAVE, 12, ByteArray(0))
    }

    @Test fun appSendsDiag() {
        same("diag_req", Frames.DIAG_REQ, 13, Mo.diagReq(0x7E0, hex("21 81")))
        same("diag_req_func", Frames.DIAG_REQ, 14, Mo.diagReq(0x7DF, hex("01 0c"), rx = 0x7E8, timeoutMs = 2500))
    }

    @Test fun appSendsElm() {
        same("elm_open", Frames.ELM_OPEN, 15, ByteArray(0))
        same("elm_in", Frames.ELM_IN, 16, "ATZ\r".toByteArray(Charsets.US_ASCII))
        same("elm_close", Frames.ELM_CLOSE, 17, ByteArray(0))
    }

    @Test fun appSendsSigSet() {
        same("sig_set", Frames.SIG_SET, 7, Mo.sigSet(listOf(Mo.Sig("cabin_temp", value = 215))))
        same("sig_set_two", Frames.SIG_SET, 18,
            Mo.sigSet(listOf(Mo.Sig("cabin_temp", value = -55), Mo.Sig("eng_dtc_n", clear = true))))
    }

    @Test fun appSendsLeds() {
        same("leds_blink", Frames.LEDS, 19, Mo.leds(Mo.LEDS_RIGHT, Mo.LED_BLINK, 4000, 0xFF8000))
        same("leds_per_led", Frames.LEDS, 20, Mo.leds(Mo.LEDS_LEFT, Mo.LED_PER_LED, 1000, 0x010203, 0x040506))
        same("leds_hand_back", Frames.LEDS, 21, Mo.leds(Mo.LEDS_RIGHT or Mo.LEDS_LEFT, Mo.LED_HAND_BACK, 0))
        same("fog_start", Frames.FOG_TEST, 22, byteArrayOf(Mo.FOG_START.toByte()))
    }

    // ---- board -> app ------------------------------------------------------------------------

    @Test fun appReadsTheFogTest() {
        assertEquals(Mo.FogStat(Mo.FOG_RUNNING, 0, 10, 0, 0, 3, 12345, 765, 77, 76, 75, 1), Mo.fogStat(frame("fog_stat", Frames.FOG_STAT, 22)))
    }

    @Test fun appReadsResults() {
        assertEquals(Mo.Result(Frames.REBOOT, Mo.OK, 0), Mo.result(frame("result_reboot_ok", Frames.RESULT, 1)))
        assertEquals(Mo.Result(Frames.OTA_CHUNK, Mo.OTA_OFFSET, 4096),
            Mo.result(frame("result_ota_offset", Frames.RESULT, 3)))
        assertEquals(Mo.Result(Frames.SIG_SET, Mo.SIG_UNKNOWN, 2),
            Mo.result(frame("result_sig_unknown", Frames.RESULT, 18)))
    }

    @Test fun appReadsCanFrames() {
        val b = Mo.canFrames(5, frame("can_frames", Frames.CAN_FRAMES, 5))!!
        assertEquals(1_000_000_000_123L, b.baseUs)
        assertEquals(2L, b.dropped)
        assertEquals(3, b.recs.size)
        val (a, x, r) = b.recs
        assertEquals(1_000_000_000_123L, a.tUs)
        assertEquals(0x181L, a.id); assertEquals(0, a.bus); assertFalse(a.ext); assertEquals(8, a.len)
        assertFalse(a.tx); assertFalse(a.rtr)
        assertArrayEquals(hex("01 02 03 04 05 06 07 08"), a.data)
        assertEquals(1_000_000_001_623L, x.tUs)
        assertEquals(0x18DAF110L, x.id); assertEquals(0, x.bus); assertTrue(x.ext); assertEquals(3, x.len)
        assertTrue(x.tx); assertFalse(x.rtr)
        assertArrayEquals(hex("aa bb cc 00 00 00 00 00"), x.data)
        assertEquals(1_000_000_070_123L, r.tUs)
        assertEquals(0x3CFL, r.id); assertEquals(1, r.bus); assertFalse(r.ext); assertEquals(0, r.len)
        assertFalse(r.tx); assertTrue(r.rtr)
        val e = Mo.canFrames(6, frame("can_frames_empty", Frames.CAN_FRAMES, 6))!!
        assertEquals(5_000_000L, e.baseUs)
        assertEquals(0L, e.dropped)
        assertTrue(e.recs.isEmpty())
    }

    @Test fun appReadsRingReplies() {
        assertEquals(Mo.RingInfo(0, true, 3, 10, 1234, 2, 500, 5), Mo.ringInfo(frame("ring_info", Frames.RING_INFO, 6)))
        val d = Mo.ringData(frame("ring_data", Frames.RING_DATA, 7))!!
        assertEquals(Mo.RING_LOG, d.ring)
        assertTrue(d.closed)
        assertEquals(7L, d.seg)
        assertEquals(0x2000L, d.offset)
        assertArrayEquals("MOLG".toByteArray(), d.bytes)
    }

    @Test fun appReadsBlackbox() {
        val s = Mo.bbInfo(frame("bb_info", Frames.BB_INFO, 9))!!
        assertEquals(2, s.size)
        assertEquals(Mo.BbSlot(0, Mo.BB_DUMPED, 1, 42, 17, 1765700000, 123456, 4194304, 0xDEADBEEFL), s[0])
        assertEquals("eng181", s[0].eventName)
        assertEquals(Mo.BbSlot(1, 0, 0, 0, 0, 0, 0, 0, 0), s[1])
        val d = Mo.bbData(frame("bb_data", Frames.BB_DATA, 10))!!
        assertEquals(1, d.slot)
        assertEquals(64L, d.offset)
        assertArrayEquals(hex("01 02 03"), d.bytes)
    }

    @Test fun appReadsDiagResp() {
        val ok = Mo.DiagAsm().take(frame("diag_resp_ok", Frames.DIAG_RESP, 13), fin = true)
        assertNotNull(ok)
        assertEquals(Mo.DIAG_OK, ok!!.status)
        assertEquals(0, ok.code)
        assertEquals(0x7E8L, ok.respId)
        assertArrayEquals(hex("61 81 aa bb"), ok.bytes)
        val no = Mo.DiagAsm().take(frame("diag_resp_refused", Frames.DIAG_RESP, 14), fin = true)!!
        assertEquals(Mo.DIAG_REFUSED, no.status)
        assertEquals(Mo.OBD_OFF, no.code)
        assertEquals("obd_off", Mo.obdName(no.code))
        assertEquals(0, no.bytes.size)
    }

    @Test fun appReadsKnob() {
        assertEquals(listOf(Mo.KnobEv(Mo.KNOB_RIGHT, Mo.KNOB_TURN, -3, 5, 100000),
            Mo.KnobEv(Mo.KNOB_LEFT, Mo.KNOB_HOLD, 0, 0, 0x01020304)),
            Mo.knobs(frame("knob", Frames.KNOB, 0)))
    }
}
