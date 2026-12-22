package ua.megaopen.companion.ddt

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ua.megaopen.companion.ddt.DdtAsset.bytes

/** «Читати постійно»: what the tab asks for as a row of the app's watch, and the rows' file. */
class WatchRowTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ask(more: String = "", tx: String = "744", req: String = "21C1", code: String = "PR001") = JSONObject(
        """{"tx":"$tx","req":"$req","byte":9,"bit":0,"len":8,"signed":false,"mul":5,"div":1,"add":-400,"dec":1,
            "code":"$code","label":"Температура в салоні","unit":"°C"$more}""")
    private fun ok(b: WatchRow.Built): WatchRow.Row = (b as? WatchRow.Built.Ok)?.row ?: error("refused: $b")
    private fun why(b: WatchRow.Built): WatchRow.Why = (b as? WatchRow.Built.No)?.why ?: error("built: $b")

    @Test fun theTabsValueBecomesARowAndCutsItsReply() {
        val row = ok(WatchRow.from(ask()))
        assertEquals(WatchRow.Row("744", "21C1", 1000, 9, 0, 8, false, 5, 1, -400, "rs_744_pr001", "°C", 1, "Температура в салоні"), row)
        // 0x8C = 140: 140 · 0.5 - 40 = 30.0
        val v = WatchRow.cut(bytes("61 C1 00 00 00 00 00 00 8C"), row)!!
        assertEquals(300, v)
        assertEquals("30.0 °C", WatchRow.text(v, row))
        assertEquals("7", WatchRow.text(7, row.copy(dec = 0, unit = "")))
        assertNull(WatchRow.cut(bytes("61 C1 00"), row))
    }

    @Test fun aStateIsShownByItsText() {
        val row = ok(WatchRow.from(ask(""","texts":{"2":"ВІДКРИТО","3":"ЗАКРИТО","x":"?"}""").put("mul", -1).put("add", 3).put("dec", 0).put("len", 1)))
        assertEquals(mapOf(2 to "ВІДКРИТО", 3 to "ЗАКРИТО"), row.texts)
        assertEquals("ВІДКРИТО", WatchRow.text(2, row))
        assertEquals("7 °C", WatchRow.text(7, row))
        assertEquals(row, WatchRow.row(row.json()))
    }

    @Test fun onlyReadsAreEverTaken() {
        for (req in listOf("14FF00", "3B8101", "2E010101", "10C0", "3101", "17FF00", "1902AF"))
            assertEquals(req, WatchRow.Why.NotRead, why(WatchRow.from(ask(req = req))))
        assertEquals("220101", ok(WatchRow.from(ask(req = "22 01 01"))).req)
    }

    @Test fun aDescriptionThatIsNotARowIsRefused() {
        assertEquals(WatchRow.Why.Bad, why(WatchRow.from(ask(tx = "18DA10F1"))))
        assertEquals(WatchRow.Why.Bad, why(WatchRow.from(ask(req = "21"))))
        assertEquals(WatchRow.Why.Bad, why(WatchRow.from(ask(req = "2101020304050607"))))
        assertEquals(WatchRow.Why.Bad, why(WatchRow.from(ask(code = ""))))
        fun with(k: String, v: Any) = WatchRow.from(ask().put(k, v))
        assertEquals(WatchRow.Why.Bad, why(with("byte", 1)))        // the SID is not a value
        assertEquals(WatchRow.Why.Bad, why(with("bit", 8)))
        assertEquals(WatchRow.Why.Bad, why(with("len", 33)))
        assertEquals(WatchRow.Why.Bad, why(with("div", 0)))
        assertEquals(WatchRow.Why.Bad, why(with("mul", 5_000_000_000L)))
        assertEquals(WatchRow.Why.Bad, why(with("dec", 4)))
    }

    @Test fun namesAreTheBlocksAndTheDealersNumberAndUnique() {
        assertEquals("rs_7e0_pr035", WatchRow.name("7E0", "PR035"))
        assertEquals("rs_7e0_et_012", WatchRow.name("7E0", "ET 012"))
        assertEquals("rs_7e0_pr035_2", WatchRow.name("7E0", "PR035", listOf("rs_7e0_pr035")))
        assertTrue(WatchRow.name("7E0", "A".repeat(40))!!.length <= WatchRow.NAME_LEN)
        assertNull(WatchRow.name("7E0", "°"))
    }

    @Test fun unitsFitSevenBytes() {
        assertEquals("°C", WatchRow.unit("°C"))
        assertEquals("tr/min", WatchRow.unit(" tr/min "))
        assertEquals("об/х", WatchRow.unit("об/хв"))               // 2+2+1+2 bytes; the next letter would be 9
        assertTrue(WatchRow.unit("кілометрів").toByteArray().size <= WatchRow.UNIT_LEN)
    }

    @Test fun theFileKeepsSixRowsOnceEachAndTheirPace() {
        val f = java.io.File(tmp.root, "watch.json")
        val store = WatchStore(f)
        val row = ok(WatchRow.from(ask()))
        assertNull(store.add(row))
        assertEquals(WatchRow.Why.Already, store.add(row.copy(name = "other")))
        for (i in 2..6) assertNull(store.add(ok(WatchRow.from(ask(code = "PR00$i").put("byte", 9 + i), store.rows().map { it.name }))))
        assertEquals(WatchRow.Why.Full, store.add(ok(WatchRow.from(ask(code = "PR099").put("byte", 30)))))
        assertTrue(store.setMs("rs_744_pr001", 5000))
        assertTrue(store.remove("rs_744_pr002"))
        val again = WatchStore(f).rows()
        assertEquals(5, again.size)
        assertEquals(5000, again.first().ms)
        assertEquals("Температура в салоні", again.first().label)
    }

    @Test fun aRowOfBeforeTheLabelIsStillRead() {
        val f = tmp.newFile("old.json")
        f.writeText("""{"rows":[{"tx":"7E0","req":"21A0","ms":1000,"byte":3,"bit":0,"len":16,"signed":false,"mul":1,"div":100,"add":0,"name":"ddt_batt","unit":"V","dec":2}]}""")
        assertEquals("", WatchStore(f).rows().single().label)
    }
}
