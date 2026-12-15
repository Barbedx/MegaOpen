package ua.megaopen.companion.link

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Protocol 3's payloads (docs/design/mo-protocol-2.0.md): the contract's §18 vectors first, then each layout. */
class MoTest {
    private fun hex(s: String): ByteArray = s.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    private fun parse(b: ByteArray): Frames.Frame {
        val got = ArrayList<Frames.Frame>()
        Frames.Parser().feed(b, b.size) { got += it }
        assertEquals(1, got.size)
        return got[0]
    }

    @Test fun theContractsRebootVector() {
        assertArrayEquals(hex("4d 4f 03 01 01 00 01 00 01 ac e1"),
            Frames.encode(Frames.REBOOT, Frames.FIN, 1, Mo.reboot(Mo.TO_RECOVERY)))
    }

    @Test fun theContractsResultVector() {
        val b = hex("4d 4f 8f 01 01 00 08 00 03 00 00 00 00 00 00 00 51 a1")
        val f = parse(b)
        assertEquals(Frames.RESULT, f.type)
        assertEquals(1, f.chan)
        assertTrue(f.fin)
        assertEquals(Mo.Result(Frames.REBOOT, Mo.OK, 0), Mo.result(f.payload))
        assertArrayEquals(b, Frames.encode(Frames.RESULT, Frames.FIN, 1, f.payload))
    }

    @Test fun theContractsSigSetVector() {
        val b = hex("4d 4f 74 01 07 00 10 00 0a 63 61 62 69 6e 5f 74 65 6d 70 00 d7 00 00 00 aa 11")
        assertArrayEquals(b, Frames.encode(Frames.SIG_SET, Frames.FIN, 7, Mo.sigSet(listOf(Mo.Sig("cabin_temp", value = 215)))))
    }

    @Test fun resultArgAndNames() {
        val r = Mo.result(hex("51 07 00 00 00 10 00 00"))!!
        assertEquals(Frames.OTA_CHUNK, r.type)
        assertEquals("ota_offset", r.name)
        assertEquals(4096L, r.arg)
        assertFalse(r.ok)
        assertNull(Mo.result(hex("51 07 00 00 00 10 00")))
        assertEquals("no_slot", Mo.codeName(15))
        assertEquals("code_99", Mo.codeName(99))
        // a u32 past Int's range stays positive
        assertEquals(0xFFFFFFFFL, Mo.result(hex("52 00 00 00 ff ff ff ff"))!!.arg)
    }

    @Test fun otaBeginAndChunk() {
        val sha = ByteArray(32) { it.toByte() }
        val b = Mo.otaBegin(0x00123456, sha)
        assertEquals(36, b.size)
        assertArrayEquals(hex("56 34 12 00"), b.copyOfRange(0, 4))
        assertArrayEquals(sha, b.copyOfRange(4, 36))

        val data = ByteArray(3000) { (it * 7).toByte() }
        val c = Mo.otaChunk(2040, data, 2040, 960)
        assertEquals(964, c.size)
        assertArrayEquals(hex("f8 07 00 00"), c.copyOfRange(0, 4))
        assertArrayEquals(data.copyOfRange(2040, 3000), c.copyOfRange(4, 964))
        // a chunk and its frame fit 1024
        assertEquals(1024, Mo.otaChunk(0, ByteArray(Mo.OTA_CHUNK_MAX)).size)
    }

    @Test(expected = IllegalArgumentException::class) fun aChunkOverTheMaxIsRefused() {
        Mo.otaChunk(0, ByteArray(Mo.OTA_CHUNK_MAX + 1))
    }

    @Test fun ringRequests() {
        assertArrayEquals(hex("01"), Mo.ringStat(Mo.RING_LOG))
        assertArrayEquals(hex("01 00 00 00 05 00 00 00 00 02 00 00 00 00 00 00"), Mo.ringPull(Mo.RING_LOG, 5, 512))
        assertArrayEquals(hex("00 00 00 00 ff ff ff ff"), Mo.ringAck(Mo.RING_CAN, 0xFFFFFFFFL))
        assertArrayEquals(hex("02 00 00 00 09 00 00 00 40 00 00 00 00 04 00 00"), Mo.bbPull(2, 9, 64, 1024))
        assertArrayEquals(hex("02 00 00 00 09 00 00 00"), Mo.bbAck(2, 9))
    }

    @Test fun ringInfoAndData() {
        val i = Mo.ringInfo(hex("01 01 00 00 02 00 00 00 07 00 00 00 10 00 00 00 03 00 00 00 00 00 00 00 05 00 00 00"))!!
        assertEquals(Mo.RingInfo(1, true, 2, 7, 16, 3, 0, 5), i)
        assertNull(Mo.ringInfo(ByteArray(27)))

        val d = Mo.ringData(hex("01 01 00 00 07 00 00 00 00 01 00 00 61 62 63"))!!
        assertEquals(1, d.ring)
        assertTrue(d.closed)
        assertEquals(7L, d.seg)
        assertEquals(256L, d.offset)
        assertEquals("abc", String(d.bytes))
    }

    @Test fun bbInfoAndData() {
        val slot = hex("01 03 02 00 0b 00 00 00 2a 00 00 00 00 00 00 00 10 27 00 00 00 00 10 00 78 56 34 12")
        val l = Mo.bbInfo(hex("01 00 00 00") + slot)!!
        assertEquals(listOf(Mo.BbSlot(1, Mo.BB_DUMPED, 2, 11, 42, 0, 10_000, 0x100000, 0x12345678)), l)
        assertTrue(l[0].dumped)
        assertEquals("eng551", l[0].eventName)
        assertEquals(0x100000L + 64, l[0].pullLen)
        assertNull(Mo.bbInfo(hex("02 00 00 00") + slot))

        val d = Mo.bbData(hex("01 00 00 00 40 00 00 00 4d 4f"))!!
        assertEquals(1, d.slot)
        assertEquals(64L, d.offset)
        assertEquals("MO", String(d.bytes))
    }

    @Test fun helloOfMainAndRecovery() {
        val main = Mo.hello(JSONObject("""{"proto":3,"fw":"2.0.0","build":"abc1234","name":"MegaOpen-8428","boot":77,
            "reset":"task_wdt","image":"main","crashes":1,"caps":["can","ring","bb"],
            "rings":[{"id":0,"name":"can","seg":65536,"size":4194304,"small":false,"oldest":3,"newest":9,"lost":2,"lostFrames":40},
                     {"id":1,"name":"log","seg":16384,"size":524288,"small":false,"oldest":0,"newest":1,"lost":0,"lostFrames":0}],
            "bb":{"slots":3,"dumped":1},"lw":300}"""))
        assertFalse(main.recovery)
        assertEquals(77L, main.boot)
        assertEquals("task_wdt", main.reset)
        assertEquals(setOf("can", "ring", "bb"), main.caps)
        assertEquals(Mo.Ring(0, "can", 65536, 4194304, false, 3, 9, 2, 40), main.ring(0))
        assertEquals(1L, main.ring(1)!!.newest)
        assertEquals(1, main.bbDumped)
        assertEquals(300, main.lastWords)

        val rec = Mo.hello(JSONObject("""{"proto":3,"fw":"2.0.0","image":"recovery","why":"crashes","crashes":3,"main":false,"caps":["ota"],"lw":0}"""))
        assertTrue(rec.recovery)
        assertEquals("crashes", rec.why)
        assertFalse(rec.mainValid)
        assertEquals(emptyList<Mo.Ring>(), rec.rings)
    }

    @Test fun aHelloWithABadNameStillReads() {
        // The board's name as raw bytes that are no UTF-8 (2.0-rc1 sent stack garbage there).
        val head = "{\"proto\":3,\"fw\":\"2.0.0\",\"tag\":\"v2.0.0-rc1\",\"name\":\"".toByteArray()
        val tail = "\",\"image\":\"main\",\"boot\":7,\"caps\":[\"http\"]}".toByteArray()
        val h = Mo.hello(Mo.helloJson(head + byteArrayOf(0xFF.toByte(), 0xC3.toByte(), 0x28, 0x80.toByte()) + tail))
        assertEquals(3, h.proto)
        assertEquals("v2.0.0-rc1", h.tag)
        assertEquals(7L, h.boot)
        assertTrue(h.name.contains('\uFFFD'))
        assertEquals(setOf("http"), h.caps)
        // No JSON at all: an empty hello, never a throw.
        assertEquals(0, Mo.hello(Mo.helloJson(byteArrayOf(0x7B, 0xFF.toByte()))).proto)
    }
}
