package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtAsset

/** The climate's and the UCH's replies cut by the packaged DDT files' own items. */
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

    /** Left to right, crossed against DDT's names; the car's replies with the side 0x60D blinked. */
    @Test fun theIndicatorCurrents() {
        assertEquals(0x0304 to 0x0102, CarReads.uch2115(DdtAsset.bytes("611501020304"), i15))
        // right: boot 2190, 1797969616.343; boot 2155, 1797433454.207
        assertEquals(0 to 0x029F, CarReads.uch2115(DdtAsset.bytes("6115029F000003FE016E029700000000"), i15))
        assertEquals(0 to 0x0289, CarReads.uch2115(DdtAsset.bytes("61150289000003FE016C02C100000000"), i15))
        // left: boot 2192, 1797973317.982; boot 2188, 1797966653.035
        assertEquals(0x035E to 0, CarReads.uch2115(DdtAsset.bytes("61150000035E03FE017402B700000000"), i15))
        assertEquals(0x021F to 0, CarReads.uch2115(DdtAsset.bytes("61150000021F03FE016F02B400000000"), i15))
        assertNull(CarReads.uch2115(DdtAsset.bytes("61150102"), i15))
    }
}
