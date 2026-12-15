package ua.megaopen.companion.canview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HuCompareTest {
    private fun t(cmd: String, data: String) = UartFrame('T', cmd, data.length / 2, 10, data, "")

    @Test fun payloadsKeepTheNewestAndSplitTheSevenDFamily() {
        val m = HuCompare.sentPayloads(listOf(t("24", "4000"), t("24", "0000"), t("7D", "01FF"), t("7D", "03E80300"),
            UartFrame('R', "81", 1, 5, "00", "")))
        assertEquals(0x40, m[0x24]!![0].toInt())           // the newest 0x24 wins
        assertEquals(0xFF, m[0x7D01]!![1].toInt() and 0xFF)
        assertEquals(4, m[0x7D03]!!.size)
        assertNull(m[0x81])                                // not a frame of ours
    }

    @Test fun doorsAgreeWhenTheHeadUnitParsedTheSame() {
        // D0 = 0x40: b6 = front left open
        val sent = mapOf(0x24 to byteArrayOf(0x40, 0x00))
        val hu = mapOf(1 to 1, 2 to 0, 3 to 0, 4 to 0, 5 to 0, 0 to 0)
        val rows = HuCompare.rows(sent) { hu[it] }
        assertTrue(rows.all { it.ok == true })
        assertEquals("on", rows.first { it.label.startsWith("door FL") }.sent)
    }

    @Test fun aDoorTheHeadUnitDoesNotSeeIsMarked() {
        val sent = mapOf(0x24 to byteArrayOf(0x40, 0x00))
        val rows = HuCompare.rows(sent) { if (it == 1) 0 else 0 }       // the HU says FL shut
        assertEquals(false, rows.first { it.label.startsWith("door FL") }.ok)
        assertEquals(true, rows.first { it.label.startsWith("door FR") }.ok)
    }

    @Test fun bonnetIsD1B7AndALenOneFrameHasNoD1() {
        val withBonnet = HuCompare.rows(mapOf(0x24 to byteArrayOf(0, 0x80.toByte()))) { 0 }
        assertEquals(false, withBonnet.first { it.label.startsWith("bonnet") }.ok)   // sent on, HU says off
        val short = HuCompare.rows(mapOf(0x24 to byteArrayOf(0))) { 0 }              // D1 missing: counted as 0
        assertEquals("off", short.first { it.label.startsWith("bonnet") }.sent)
    }

    @Test fun nothingFromTheHeadUnitIsNotAMismatch() {
        val rows = HuCompare.rows(mapOf(0x24 to byteArrayOf(0x40, 0))) { null }
        assertTrue(rows.all { it.ok == null && it.hu == "—" })
    }

    @Test fun lightsAndSpeed() {
        val lights = HuCompare.rows(mapOf(0x7D01 to byteArrayOf(1, 0x40))) { if (it == 135) 1 else 0 }   // b6 dipped
        assertTrue(lights.all { it.ok == true })
        val speed = HuCompare.rows(mapOf(0x7D03 to byteArrayOf(3, 0xB8.toByte(), 0x0B))) { 30 }          // 3000 / 100 = 30 km/h
        assertEquals("30 km/h", speed[0].sent); assertEquals(true, speed[0].ok)
        val off = HuCompare.rows(mapOf(0x7D03 to byteArrayOf(3, 0xB8.toByte(), 0x0B))) { 45 }
        assertEquals(false, off[0].ok)
    }

    @Test fun dashboardKeepsTheLatestOfEachIndex() {
        var d = emptyMap<Int, Int>()
        d = HuCompare.dash(d, intArrayOf(1, 30)); d = HuCompare.dash(d, intArrayOf(20, 12345)); d = HuCompare.dash(d, intArrayOf(1, 31))
        assertEquals(mapOf(1 to 31, 20 to 12345), d)
        assertEquals(d, HuCompare.dash(d, intArrayOf(7)))     // a short update changes nothing
        assertEquals("speed, km/h", HuCompare.dashName(1))
    }
}
