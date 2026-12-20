package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The poller's config (defaults as the board's 1.23.7) and the replies it decodes. */
class PollConfigTest {
    @Test fun defaults() {
        val c = PollConfig()
        assertTrue(c.isOn(PollConfig.CLIMATE))
        assertTrue(c.isOn(PollConfig.ENGINE_WATCH))
        assertFalse(c.isOn(PollConfig.INDICATORS))
        assertFalse(c.isOn(PollConfig.DDT_WATCH))
        assertFalse(c.isOn("blk_cluster"))
        assertTrue(c.climSession)
        assertEquals(5_000L, c.interval(PollConfig.CLIMATE))
        assertEquals(30_000L, c.interval(PollConfig.INDICATORS))
        assertEquals(250L, c.interval(PollConfig.ENGINE_WATCH))
        assertEquals(60_000L, c.interval("blk_abs"))
        assertNull(c.interval(PollConfig.DDT_WATCH))
    }

    @Test fun rangesAndUnknownIds() {
        val c = PollConfig()
        assertNull(c.withInterval(PollConfig.CLIMATE, 1_000))
        assertNull(c.withInterval(PollConfig.CLIMATE, 61_000))
        assertEquals(60_000L, c.withInterval(PollConfig.CLIMATE, 60_000)!!.interval(PollConfig.CLIMATE))
        assertNull(c.withInterval("blk_abs", 9_000))
        assertNull(c.withOn("blk_nope", true))
        assertNull(c.withInterval(PollConfig.DDT_WATCH, 10_000))
        assertNull(c.withInterval(PollConfig.ENGINE_WATCH, 100))
        assertEquals(150L, c.withInterval(PollConfig.ENGINE_WATCH, 150)!!.interval(PollConfig.ENGINE_WATCH))
    }

    @Test fun theEngineWatchOffersMillisecondsTheOthersSeconds() {
        assertEquals(listOf(150L, 250L, 500L, 1_000L, 2_000L, 5_000L, 10_000L, 20_000L, 30_000L, 60_000L),
            PollConfig.pace(PollConfig.ENGINE_WATCH)!!.offered)
        assertEquals(listOf(2_000L, 5_000L, 10_000L, 20_000L, 30_000L, 60_000L), PollConfig.pace(PollConfig.CLIMATE)!!.offered)
        assertTrue(PollConfig.pace("blk_abs")!!.offered.none { it < 10_000 })
    }

    @Test fun theSecondsFileIsReadOnceAsMilliseconds() {
        val old = """{"on":{"climate":true},"interval":{"climate":10,"engine_watch":2,"blk_abs":600},"climSession":false}"""
        assertTrue(PollConfig.oldFormat(old))
        val c = PollConfig.parse(old)
        assertEquals(10_000L, c.interval(PollConfig.CLIMATE))
        assertEquals(2_000L, c.interval(PollConfig.ENGINE_WATCH))
        assertEquals(600_000L, c.interval("blk_abs"))
        assertFalse(c.climSession)
        // written back: the new key only, and it reads the same
        val text = c.json().toString()
        assertFalse(PollConfig.oldFormat(text))
        assertFalse(org.json.JSONObject(text).has("interval"))
        assertEquals(c, PollConfig.parse(text))
    }

    @Test fun storedAndReadBack() {
        val c = PollConfig().withOn("blk_airbag", true)!!.withOn(PollConfig.CLIMATE, false)!!
            .withInterval(PollConfig.INDICATORS, 120_000)!!.copy(climSession = false)
        val back = PollConfig.parse(c.json().toString())
        assertEquals(c, back)
        assertEquals(PollConfig(), PollConfig.parse("not json"))
        assertEquals(PollConfig(), PollConfig.parse(null))
        // an id no longer known is dropped; an interval out of range reads as the default
        val odd = PollConfig.parse("""{"on":{"blk_gone":true},"intervalMs":{"climate":999999}}""")
        assertTrue(odd.on.isEmpty())
        assertEquals(5_000L, odd.interval(PollConfig.CLIMATE))
    }

    @Test fun theRepliesAsTheBoardDecodedThem() {
        val c = CarReads.clim21C1(byteArrayOf(0x61, 0xC1.toByte(), 0, 0x3C, 0, 0x6E, 0, 0x50, 0x8C.toByte(), 0x0A))!!
        assertEquals(300, c.cabinX10)
        assertEquals(30, c.sunWm2)
        assertEquals(20, c.outsideC)
        assertEquals(70, c.coolantC)
        assertEquals(0, c.evapX10)
        assertNull(CarReads.clim21C1(byteArrayOf(0x61, 0xC1.toByte())))
        // 0xFF is the ECU's "no value" (the ignition just on): none, not 87.5 °C / 215 °C
        val none = CarReads.clim21C1(byteArrayOf(0x61, 0xC1.toByte(), 0, 0xFF.toByte(), 0, 0xFF.toByte(), 0, 0xFF.toByte(), 0xFF.toByte(), 0x0A))!!
        assertNull(none.cabinX10); assertNull(none.outsideC); assertNull(none.coolantC); assertNull(none.evapX10)
        assertEquals(30, none.sunWm2)
        val p = CarReads.clim2190(byteArrayOf(0x61, 0x90.toByte(), 0x2A, 0x23, 0x12))!!
        assertEquals(200, p.setX10)
        assertEquals(1, p.recirc)
        assertEquals(2, p.dist)
        assertEquals(3, p.blower)
        assertEquals(2, p.ac)
        assertEquals(1, p.clear)
        assertEquals(3, CarReads.dtcCount(byteArrayOf(0x57, 3)))
        assertNull(CarReads.dtcCount(byteArrayOf(0x7F, 0x17, 0x12)))
        // DDT S3000_A791 StatusDTC: 0x20 présente, 0x40 mémorisée (with 0x80 the extended A1/C1/E1..); UDS bit 0 testFailed
        assertEquals(listOf(0xDE, 0x6E), CarReads.dtcStatuses(byteArrayOf(0x57, 2, 6, 0x38, 0xDE.toByte(), 0x25, 2, 0x6E)))
        assertEquals(listOf(false, true, false, true, true, false), listOf(0xDE, 0x6E, 0xC1, 0xE1, 0x21, 0x41).map { CarReads.dtcPresent(it, uds = false) })
        assertEquals(listOf(true, false), listOf(0x09, 0x08).map { CarReads.dtcPresent(it, uds = true) })
        assertEquals(0x0102 to 0x0304, CarReads.uch2115(byteArrayOf(0x61, 0x15, 1, 2, 3, 4)))
    }
}
