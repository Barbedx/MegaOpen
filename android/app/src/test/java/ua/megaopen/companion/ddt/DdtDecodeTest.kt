package ua.megaopen.companion.ddt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset.bytes
import ua.megaopen.companion.ddt.DdtAsset.ecu
import ua.megaopen.companion.ddt.DdtAsset.req

/** Real replies from the owner's car decoded with the checked-in DDT subset. */
class DdtDecodeTest {
    private fun shown(e: Ddt.Ecu, request: String, reply: String): Map<String, DdtDecode.Value> =
        DdtDecode.decode(bytes(reply), req(e, request)).associateBy { it.item.name }

    private fun text(v: DdtDecode.Value?) = requireNotNull(v).let { (it.text + " " + it.unit).trim() }

    @Test fun climate21C1() {
        val v = shown(ecu("Climatisation_regulee_Redesign_P0_X84_SERIE"), "21C1", "61 C1 01 31 02 82 03 64 54 14 00 B0")
        assertEquals("2.00 °C", text(v["Température intérieure"]))      // byte 9 0x54 · 0.5 − 40
        assertEquals("9 °C", text(v["Température extérieure"]))         // byte 4 0x31 − 40
        assertEquals("90 °C", text(v["Température d'eau"]))             // byte 6 0x82 − 40
        assertEquals("13.73 V", text(v["Tension +Batt"]))                // byte 12 0xB0 · 0.078
        assertEquals("60 W/m²", text(v["Sonde d'ensoleillement"]))     // byte 10 0x14 · 3
        // byte 13 is past the 12-byte reply
        assertTrue(v.getValue("Id Producteur Clim").missing)
    }

    @Test fun s3000Frame01() {
        val v = shown(ecu("S3000_A791_Can_1_X84"), "21A0", "61A08ECE5E3CA00D000002F00000003C703F0003180000000000")
        // the DDT file's own scaling (as src/diag/S3000Table.inc): ignition on, engine off
        assertEquals("12.57 V", text(v["Tension batterie mesurée"]))                 // 0x8E · 0.03215 + 8
        assertEquals("88.75 °C", text(v["Température eau mesurée"]))                 // 0xCE · 0.625 − 40
        assertEquals("18.75 °C", text(v["Température air mesurée"]))                 // 0x5E · 0.625 − 40
        assertEquals("1000.06 mb", text(v["Pression collecteur absolue mesurée"]))    // 0x3CA0 · 0.0578 + 103: atmospheric
        assertEquals("0 tr/min", text(v["Régime moteur"]))
        assertEquals("752 tr/min", text(v["Régime consigne régulation ralenti"]))
        assertEquals("0 km/h", text(v["Vitesse véhicule"]))
        assertEquals("0.00 °V", text(v["Avance allumage"]))                          // 0x3F · 0.375 − 23.625
        assertEquals("1.17 %", text(v["Consigne RCO commande wastegate"]))           // 3 · 100 / 256
        assertEquals("4.80 bar", text(v["Pression climatisation"]))
    }

    @Test fun uch2114LeftLampOut() {
        val reply = ByteArray(22).also { it[0] = 0x61; it[1] = 0x14; it[5] = 0x10 }
        val v = DdtDecode.decode(reply, req(ecu("UCH_84_J84_05_00"), "2114")).associateBy { it.item.name }
        // little-endian one-bit flags: bit 4 of byte 6 = mask 0x10 (src/diag/ClimDiag.cpp decode2114)
        assertEquals(1L, v.getValue("PP_1 lampe HS à gauche").raw)
        assertEquals(0L, v.getValue("PP_1 lampe HS à droite").raw)
        assertEquals(0L, v.getValue("PP_CO ou CC clignos gauches").raw)
        assertEquals(0L, v.getValue("PP_CO ou CC clignos droits").raw)
        // the same byte with 0x80: the right one (bit 7)
        reply[5] = 0x80.toByte()
        val w = DdtDecode.decode(reply, req(ecu("UCH_84_J84_05_00"), "2114")).associateBy { it.item.name }
        assertEquals(1L, w.getValue("PP_1 lampe HS à droite").raw)
        assertEquals(0L, w.getValue("PP_1 lampe HS à gauche").raw)
    }

    @Test fun bigEndianBitsAreMsbFirst() {
        val d = Ddt.Data(bits = 3, kind = Ddt.Kind.Number)
        // byte 3 = 0b0110_0000: bits 1..3 (MSB = 0) are 110
        assertEquals(6L, DdtDecode.raw(bytes("61 01 60"), Ddt.Item("x", 3, 1, false, d)))
        // a 12-bit value across bytes 3-4 from bit 4
        val w = Ddt.Data(bits = 12, kind = Ddt.Kind.Number)
        assertEquals(0xABCL, DdtDecode.raw(bytes("61 01 0A BC"), Ddt.Item("y", 3, 4, false, w)))
    }

    @Test fun signedAndEnum() {
        val s = Ddt.Data(bits = 8, kind = Ddt.Kind.Number, signed = true, step = 0.5)
        assertEquals("-1.0", DdtDecode.value(bytes("61 01 FE"), Ddt.Item("s", 3, 0, false, s)).text)
        val e = Ddt.Data(bits = 2, kind = Ddt.Kind.Enum, enum = mapOf(1L to "on"))
        assertEquals("on", DdtDecode.value(bytes("61 01 40"), Ddt.Item("e", 3, 0, false, e)).text)
        // a value the list does not name: the number
        assertEquals("3", DdtDecode.value(bytes("61 01 C0"), Ddt.Item("e", 3, 0, false, e)).text)
    }

    @Test fun shortReplyIsMissing() {
        val d = Ddt.Data(bits = 16, kind = Ddt.Kind.Number)
        assertNull(DdtDecode.raw(bytes("61 01 12"), Ddt.Item("x", 3, 0, false, d)))
        assertTrue(DdtDecode.value(bytes("61 01 12"), Ddt.Item("x", 3, 0, false, d)).missing)
    }

    @Test fun dtcsWithTheirNames() {
        val e = ecu("Climatisation_regulee_Redesign_P0_X84_SERIE")
        val r = e.dtcRequest!!
        // two codes: 9101 (cabin sensor, present, open circuit), 9106 (recirculation motor, stored)
        val got = DdtDecode.dtcs(bytes("57 02 91 01 21 91 06 40"), r)!!
        assertEquals(listOf("9101", "9106"), got.map { it.codeText })
        assertEquals("Capteur température intérieure", got[0].name)
        assertEquals("Moteur de recyclage", got[1].name)
        val st0 = got[0].details.associateBy { it.item.name }
        assertEquals(1L, st0.getValue("Panne présente").raw)
        assertEquals("Circuit ouvert", st0.getValue("Statut panne").text)
        val st1 = got[1].details.associateBy { it.item.name }
        assertEquals(1L, st1.getValue("Panne mémorisée").raw)
        assertEquals(0L, st1.getValue("Panne présente").raw)
        assertEquals(emptyList<DdtDecode.Dtc>(), DdtDecode.dtcs(bytes("57 00"), r))
        assertNull(DdtDecode.dtcs(bytes("61 80"), r))
    }

    @Test fun assetKeepsReadsOnly() {
        val sids = setOf("21", "22", "17", "18", "1A", "12")
        for (h in DdtAsset.store.heads()) assertTrue(h.file, h.tx.isNotEmpty())
        val e = ecu("UCH_84_J84_05_00")
        assertTrue(e.requests.isNotEmpty())
        assertTrue(e.requests.all { it.bytes.take(2) in sids })
    }

    @Test fun theEnginesFileNamesTheCodesPyrenLeavesBare() {
        // #469: 57 02 2502 4E 0638 CA (17.12): 2502 has no name in the car file, DDT has «Alternateur»
        val req = DdtAsset.ecu(DdtIdent.CAR.first { it.id == "engine" }.file).dtcRequest
        org.junit.Assert.assertTrue(DdtDecode.dtcName(req, 0x2502).orEmpty().contains("Alternateur", ignoreCase = true))
        org.junit.Assert.assertNotNull(DdtDecode.dtcName(req, 0x0638))
    }
}
