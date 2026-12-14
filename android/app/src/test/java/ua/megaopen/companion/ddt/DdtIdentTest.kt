package ua.megaopen.companion.ddt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which DDT file a `21 80` reply picks (DdtIdent), against the checked-in subset's autoidents. */
class DdtIdentTest {
    /** A `61 80` reply with these ids at DDT4all's places (byte 8, 9-11, 17-18, 19-20). */
    private fun reply(diag: Int, supplier: String, soft: String, version: String): ByteArray {
        val b = ByteArray(26)
        b[0] = 0x61; b[1] = 0x80.toByte()
        b[7] = diag.toByte()
        for (i in 0 until 3) b[8 + i] = supplier[i].code.toByte()
        val s = DdtDecode.parseHex(soft)!!; val v = DdtDecode.parseHex(version)!!
        s.copyInto(b, 16); v.copyInto(b, 18)
        return b
    }

    private val heads by lazy { DdtAsset.store.heads() }

    @Test fun parsesTheIds() {
        assertEquals(Ddt.Ident("68", "042", "0011", "0201"), DdtIdent.parse(reply(68, "042", "0011", "0201")))
        assertNull(DdtIdent.parse(ByteArray(10)))
        assertNull(DdtIdent.parse(reply(68, "042", "0011", "0201").also { it[1] = 0x81.toByte() }))
    }

    @Test fun exactMatch() {
        val p = DdtIdent.pick(heads, "744", DdtIdent.parse(reply(68, "042", "0010", "0200")), "fallback")
        assertEquals(DdtIdent.How.Exact, p.how)
        assertEquals("Climatisation_regulee_Redesign_P0_X84_SERIE", p.file)
        val e = DdtIdent.pick(heads, "7E0", DdtIdent.parse(reply(68, "213", "00A7", "9100")), "fallback")
        assertEquals(DdtIdent.How.Exact, e.how)
        assertEquals("S3000_A791_Can_1_X84", e.file)
    }

    @Test fun closeMatchTakesTheNearestVersion() {
        // a climate version no file lists: same diag / supplier / soft, version 0201 is the nearest
        val p = DdtIdent.pick(heads, "744", DdtIdent.parse(reply(68, "042", "0011", "0205")), "fallback")
        assertEquals(DdtIdent.How.Close, p.how)
        assertEquals("Climatisation_regulee_Redesign_P0_X84_SERIE", p.file)
    }

    @Test fun unknownFallsBackToTheCarsFile() {
        val slot = DdtIdent.CAR.first { it.id == "climate" }
        val p = DdtIdent.pick(heads, slot.tx, DdtIdent.parse(reply(1, "XYZ", "FFFF", "FFFF")), slot.file)
        assertEquals(DdtIdent.How.Default, p.how)
        assertEquals(slot.file, p.file)
        assertEquals(DdtIdent.How.Default, DdtIdent.pick(heads, slot.tx, null, slot.file).how)
    }

    @Test fun anotherAddressNeverMatches() {
        // the climate's ids asked at the engine's address: not that file
        val p = DdtIdent.pick(heads, "7E0", DdtIdent.parse(reply(68, "042", "0010", "0200")), "S3000_A791_Can_1_X84")
        assertEquals(DdtIdent.How.Default, p.how)
    }

    @Test fun everyCarSlotHasItsFile() {
        for (s in DdtIdent.CAR) {
            val h = heads.firstOrNull { it.file == s.file }
            assertEquals(s.file, s.tx, h?.tx)
            assertEquals(s.file, s.rx, h?.rx)
        }
    }
}
