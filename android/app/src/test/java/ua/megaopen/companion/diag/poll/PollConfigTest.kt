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
        assertEquals(5, c.interval(PollConfig.CLIMATE))
        assertEquals(30, c.interval(PollConfig.INDICATORS))
        assertEquals(1, c.interval(PollConfig.ENGINE_WATCH))
        assertEquals(60, c.interval("blk_abs"))
        assertNull(c.interval(PollConfig.DDT_WATCH))
    }

    @Test fun rangesAndUnknownIds() {
        val c = PollConfig()
        assertNull(c.withInterval(PollConfig.CLIMATE, 1))
        assertNull(c.withInterval(PollConfig.CLIMATE, 61))
        assertEquals(60, c.withInterval(PollConfig.CLIMATE, 60)!!.interval(PollConfig.CLIMATE))
        assertNull(c.withInterval("blk_abs", 9))
        assertNull(c.withOn("blk_nope", true))
        assertNull(c.withInterval(PollConfig.DDT_WATCH, 10))
    }

    @Test fun storedAndReadBack() {
        val c = PollConfig().withOn("blk_airbag", true)!!.withOn(PollConfig.CLIMATE, false)!!
            .withInterval(PollConfig.INDICATORS, 120)!!.copy(climSession = false)
        val back = PollConfig.parse(c.json().toString())
        assertEquals(c, back)
        assertEquals(PollConfig(), PollConfig.parse("not json"))
        assertEquals(PollConfig(), PollConfig.parse(null))
        // an id no longer known is dropped; an interval out of range reads as the default
        val odd = PollConfig.parse("""{"on":{"blk_gone":true},"interval":{"climate":999}}""")
        assertTrue(odd.on.isEmpty())
        assertEquals(5, odd.interval(PollConfig.CLIMATE))
    }

    @Test fun theRepliesAsTheBoardDecodedThem() {
        val c = CarReads.clim21C1(byteArrayOf(0x61, 0xC1.toByte(), 0, 0x3C, 0, 0x6E, 0, 0x50, 0x8C.toByte(), 0x0A))!!
        assertEquals(300, c.cabinX10)
        assertEquals(30, c.sunWm2)
        assertEquals(20, c.outsideC)
        assertEquals(70, c.coolantC)
        assertEquals(0, c.evapX10)
        assertNull(CarReads.clim21C1(byteArrayOf(0x61, 0xC1.toByte())))
        val p = CarReads.clim2190(byteArrayOf(0x61, 0x90.toByte(), 0x2A, 0x23, 0x12))!!
        assertEquals(200, p.setX10)
        assertEquals(1, p.recirc)
        assertEquals(2, p.dist)
        assertEquals(3, p.blower)
        assertEquals(2, p.ac)
        assertEquals(1, p.clear)
        assertEquals(3, CarReads.dtcCount(byteArrayOf(0x57, 3)))
        assertNull(CarReads.dtcCount(byteArrayOf(0x7F, 0x17, 0x12)))
        assertEquals(0x0102 to 0x0304, CarReads.uch2115(byteArrayOf(0x61, 0x15, 1, 2, 3, 4)))
    }
}
