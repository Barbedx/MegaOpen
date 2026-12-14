package ua.megaopen.companion.ddt

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset.bytes
import ua.megaopen.companion.ddt.DdtAsset.ecu
import ua.megaopen.companion.ddt.DdtAsset.req

/** «Взяти в спостереження»: a DDT item as the board's watch row (src/diag/DdtWatch.h, src/cfg/CarFile.cpp). */
class WatchRowTest {
    private fun ok(b: WatchRow.Built): WatchRow.Row = (b as? WatchRow.Built.Ok)?.row ?: error("refused: $b")
    private fun why(b: WatchRow.Built): WatchRow.Why = (b as? WatchRow.Built.No)?.why ?: error("built: $b")

    /** The board's cut (DdtWatch.cpp `cut`): MSB-first bits from byte 1, raw · mul / div + add in 64 bits. */
    private fun cut(reply: ByteArray, r: WatchRow.Row): Long {
        val first = (r.byte - 1) * 8 + r.bit
        var raw = 0L
        for (k in 0 until r.len) {
            val b = first + k
            raw = raw shl 1 or ((reply[b shr 3].toLong() shr (7 - (b and 7))) and 1)
        }
        var v = raw
        if (r.signed && (raw shr (r.len - 1)) and 1L == 1L) v -= 1L shl r.len
        return v * r.mul / r.div + r.add
    }

    private val climate by lazy { ecu("Climatisation_regulee_Redesign_P0_X84_SERIE") }

    private fun item(e: Ddt.Ecu, request: String, name: String) = req(e, request).items.first { it.name == name }

    @Test fun cabinTemperature() {
        val r = req(climate, "21C1")
        val row = ok(WatchRow.build("744", r, item(climate, "21C1", "Température intérieure")))
        assertEquals("744", row.tx); assertEquals("21C1", row.req)
        assertEquals(9, row.byte); assertEquals(0, row.bit); assertEquals(8, row.len)
        assertEquals(2, row.dec); assertEquals("°C", row.unit)
        assertEquals("ddt_temperature_interie", row.name)
        // 0x54: 2.00 °C as 200 at 2 decimals
        assertEquals(200L, cut(bytes("61 C1 01 31 02 82 03 64 54 14 00 B0"), row))
    }

    @Test fun s3000BatteryAndCoolantScale() {
        val e = ecu("S3000_A791_Can_1_X84")
        val reply = bytes("61A08ECE5E3CA00D000002F00000003C703F0003180000000000")
        val batt = ok(WatchRow.build("7E0", req(e, "21A0"), item(e, "21A0", "Tension batterie mesurée")))
        assertEquals(1256L, cut(reply, batt))                         // 12.565 V: the board divides toward zero, 12.56
        val water = ok(WatchRow.build("7E0", req(e, "21A0"), item(e, "21A0", "Température eau mesurée")))
        assertEquals(8875L, cut(reply, water))
        val gate = ok(WatchRow.build("7E0", req(e, "21A0"), item(e, "21A0", "Consigne RCO commande wastegate")))
        assertEquals(117L, cut(reply, gate))                          // 3 · 100 / 256 = 1.17 %
        val rpm = ok(WatchRow.build("7E0", req(e, "21A0"), item(e, "21A0", "Régime consigne régulation ralenti")))
        assertEquals(16, rpm.len); assertEquals(0, rpm.dec); assertEquals(752L, cut(reply, rpm))
    }

    @Test fun littleEndianFlagIsTheBoardsMsbFirstBit() {
        val e = ecu("UCH_84_J84_05_00")
        val row = ok(WatchRow.build("745", req(e, "2114"), item(e, "2114", "PP_1 lampe HS à gauche")))
        // DDT: byte 6, LSB-first bit 4 (mask 0x10); the board: MSB-first bit 3
        assertEquals(6, row.byte); assertEquals(3, row.bit); assertEquals(1, row.len)
        val reply = ByteArray(22).also { it[0] = 0x61; it[1] = 0x14; it[5] = 0x10 }
        assertEquals(1L, cut(reply, row))
        reply[5] = 0x80.toByte()
        assertEquals(0L, cut(reply, row))
    }

    @Test fun refusals() {
        val r = Ddt.Request("x", "2101", false, emptyList())
        fun b(d: Ddt.Data, little: Boolean = false, bit: Int = 0) = WatchRow.build("7E0", r, Ddt.Item("x", 3, bit, little, d))
        assertEquals(WatchRow.Why.Text, why(b(Ddt.Data(bits = 32, kind = Ddt.Kind.Ascii))))
        assertEquals(WatchRow.Why.Wide, why(b(Ddt.Data(bits = 40, kind = Ddt.Kind.Hex))))
        assertEquals(WatchRow.Why.LittleEndian, why(b(Ddt.Data(bits = 16, kind = Ddt.Kind.Number), little = true)))
        // an offset that is no whole number at 3 decimals: not linear in the board's integers
        assertEquals(WatchRow.Why.Scale, why(b(Ddt.Data(bits = 8, kind = Ddt.Kind.Number, offset = 0.00012))))
        val long = Ddt.Request("x", "2101020304050607", false, emptyList())
        assertEquals(WatchRow.Why.Request, why(WatchRow.build("7E0", long, Ddt.Item("x", 3, 0, false, Ddt.Data(8, Ddt.Kind.Number)))))
        // an enum is its raw value, scale 1
        val en = ok(b(Ddt.Data(bits = 2, kind = Ddt.Kind.Enum, enum = mapOf(1L to "on"))))
        assertEquals(WatchRow.Scale(1, 1, 0, 0), WatchRow.Scale(en.mul, en.div, en.add, en.dec))
    }

    @Test fun scaleIsExact() {
        val s = WatchRow.scale(Ddt.Data(bits = 8, kind = Ddt.Kind.Number, step = 0.078, dec = 2))!!
        assertEquals(WatchRow.Scale(39, 5, 0, 2), s)                  // 7.8 = 39/5
        val c = WatchRow.scale(Ddt.Data(bits = 8, kind = Ddt.Kind.Number, step = 0.5, offset = -40.0))!!
        assertEquals(WatchRow.Scale(5, 1, -400, 1), c)
        val i = WatchRow.scale(Ddt.Data(bits = 8, kind = Ddt.Kind.Number, offset = -40.0))!!
        assertEquals(WatchRow.Scale(1, 1, -40, 0), i)
    }

    @Test fun names() {
        assertEquals("ddt_temperature_interie", WatchRow.name("Température intérieure"))
        assertEquals("ddt_tension_batt", WatchRow.name("Tension +Batt"))
        assertEquals("ddt_pp_1_lampe_hs_a_gau", WatchRow.name("PP_1 lampe HS à gauche"))
        assertEquals("ddt_regime_moteur_2", WatchRow.name("Régime moteur", listOf("ddt_regime_moteur")))
        for (n in listOf("Température d'eau", "N° calibration", "Œil", "!!!", "Ré-gime   moteur (tr/min)")) {
            val got = WatchRow.name(n)!!
            assertTrue(got, Regex("[a-z0-9_]{1,23}").matches(got))
        }
        val taken = listOf("ddt_x") + (2..99).map { "ddt_x_$it" }
        assertNull(WatchRow.name("x", taken))
    }

    @Test fun unitFitsSevenBytes() {
        assertEquals("°C", WatchRow.unit(Ddt.Data(8, Ddt.Kind.Number, unit = "°C")))
        assertEquals("tr/min", WatchRow.unit(Ddt.Data(8, Ddt.Kind.Number, unit = "tr/min")))
        // "W/m²°°" is 9 bytes: cut before the character that does not fit
        assertEquals("W/m²°", WatchRow.unit(Ddt.Data(8, Ddt.Kind.Number, unit = "W/m²°°")))
        assertEquals("", WatchRow.unit(Ddt.Data(8, Ddt.Kind.Enum, unit = "x")))
    }

    @Test fun appendKeepsTheBoardsRowsAndCapsAtSix() {
        val board = JSONObject("""{"on":true,"state":"live","rows":[
            {"tx":"744","req":"21C1","ms":1000,"byte":9,"bit":0,"len":8,"signed":false,"mul":5,"div":1,"add":-400,
             "name":"ddt_cabin","unit":"°C","dec":1,"state":"live","value":20,"agoMs":300}]}""")
        val cur = WatchRow.rowsOf(board)
        assertEquals(1, cur.size)
        assertTrue(!cur[0].has("state") && !cur[0].has("value") && !cur[0].has("agoMs"))
        val e = ecu("S3000_A791_Can_1_X84")
        val row = ok(WatchRow.build("7E0", req(e, "21A0"), item(e, "21A0", "Régime moteur"), cur.map { it.getString("name") }))
        val (body, no) = WatchRow.append(cur, row)
        assertNull(no)
        val rows = body!!.getJSONArray("rows")
        assertEquals(2, rows.length())
        assertEquals("ddt_cabin", rows.getJSONObject(0).getString("name"))
        assertEquals("ddt_regime_moteur", rows.getJSONObject(1).getString("name"))
        // the same bits once more
        val again = cur + row.json()
        assertEquals(WatchRow.Why.Already, WatchRow.append(again, row.copy(name = "ddt_other")).second)
        // six already
        val six = (1..6).map { JSONObject().put("tx", "7E0").put("req", "21A$it").put("byte", 3).put("bit", 0).put("len", 8).put("name", "ddt_$it") }
        assertEquals(WatchRow.Why.Full, WatchRow.append(six, row).second)
    }
}
