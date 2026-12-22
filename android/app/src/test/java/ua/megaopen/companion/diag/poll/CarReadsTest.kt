package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtAsset

/** The climate's and the UCH's replies cut by the packaged DDT files' own items (#442). */
class CarReadsTest {
    private fun q(reads: List<Ddt.Request>, b: String) = CarReads.request(reads, b)!!
    private val c1 = q(DdtAsset.climate, "21C1")
    private val p90 = q(DdtAsset.climate, "2190")
    private val f14 = q(DdtAsset.uch, "2114")
    private val i15 = q(DdtAsset.uch, "2115")

    @Test fun theCabinAndTheSun() {
        assertEquals(CarReads.Clim(300, 30), CarReads.clim21C1(DdtAsset.bytes("61C1003C006E00508C0A"), c1))
        // 0xFF is the ECU's "no value" (the ignition just on): none, not 87.5 °C
        assertEquals(CarReads.Clim(null, 30), CarReads.clim21C1(DdtAsset.bytes("61C100FF00FF00FFFF0A"), c1))
        assertNull(CarReads.clim21C1(DdtAsset.bytes("61C1"), c1))
        assertNull(CarReads.clim21C1(DdtAsset.bytes("61C0003C006E00508C0A"), c1))
    }

    /** `61 90 0A` was AUTO, 20.0 °C on the car's panel (2026-10-28). */
    @Test fun thePanel() {
        assertEquals(200, CarReads.clim2190(DdtAsset.bytes("61900A0000"), p90)!!.setX10)
        assertEquals(CarReads.Panel(setX10 = 200, recirc = 1, dist = 2, blower = 3, ac = 2, clear = 1), CarReads.clim2190(DdtAsset.bytes("61902A2312"), p90))
        assertNull(CarReads.clim2190(DdtAsset.bytes("61902A"), p90))
    }

    /** Each fault alone, by the bit pyren gives it too (`2114` b6: 0x08, 0x10 left, 0x40, 0x80 right). */
    @Test fun theIndicatorFaultsBySide() {
        fun at(b6: String) = CarReads.uch2114(DdtAsset.bytes("6114000000" + b6 + "00".repeat(28)), f14)
        assertEquals(CarReads.Indicators(0, 0), at("00"))
        assertEquals(CarReads.Indicators(1, 0), at("08"))
        assertEquals(CarReads.Indicators(2, 0), at("10"))
        assertEquals(CarReads.Indicators(0, 1), at("40"))
        assertEquals(CarReads.Indicators(0, 2), at("80"))
        assertEquals(CarReads.Indicators(0, 0), at("03"))   // the switch stuck: not a lamp's fault
        assertNull(CarReads.uch2114(DdtAsset.bytes("6114"), f14))
    }

    @Test fun theIndicatorCurrents() {
        assertEquals(0x0102 to 0x0304, CarReads.uch2115(DdtAsset.bytes("611501020304"), i15))
        assertNull(CarReads.uch2115(DdtAsset.bytes("61150102"), i15))
    }
}
