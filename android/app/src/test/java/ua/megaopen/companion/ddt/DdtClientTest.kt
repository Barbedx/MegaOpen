package ua.megaopen.companion.ddt

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ua.megaopen.companion.diag.BoardCall
import ua.megaopen.companion.diag.DiagPort
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq
import ua.megaopen.companion.diag.ObdReq
import ua.megaopen.companion.link.HttpWire

/** The «Діагностика» page's board work (DdtClient) against a fake board, the real DDT subset and a temp watch file. */
class DdtClientTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A board: each diagnostic request answered from [ecu] (request hex -> the reply), at once; `/api/obd` takes a POST. */
    private class Fake(val ecu: (String) -> DiagReply) : BoardCall, DiagPort {
        val sent = ArrayList<String>()
        val posts = ArrayList<Pair<String, JSONObject>>()
        override suspend fun request(r: DiagReq): DiagReply { sent += r.hex; return ecu(r.hex) }
        override suspend fun call(method: String, path: String, body: String?): HttpWire.Response {
            posts += path to JSONObject(body!!)
            return HttpWire.Response(200, emptyMap(), """{"ok":true}""".toByteArray())
        }
    }

    private class Switch(override var on: Boolean = false) : DdtClient.WatchSwitch {
        override fun setOn(): Boolean { on = true; return true }
    }

    private fun ok(hex: String): DiagReply = DiagReply.Ok(DdtDecode.parseHex(hex)!!, 0)

    private val sw = Switch()
    private val watch by lazy { WatchStore(tmp.newFile("watch.json")) }
    private fun client(f: Fake) = DdtClient(f, ObdReq(f), DdtAsset.store, watch, sw)

    private val climate = DdtIdent.CAR.first { it.id == "climate" }

    /** A `61 80` reply for these ids (DdtIdentTest's layout). */
    private fun ident(diag: Int, supplier: String, soft: String, version: String): String {
        val b = ByteArray(26)
        b[0] = 0x61; b[1] = 0x80.toByte(); b[7] = diag.toByte()
        for (i in 0 until 3) b[8 + i] = supplier[i].code.toByte()
        DdtDecode.parseHex(soft)!!.copyInto(b, 16); DdtDecode.parseHex(version)!!.copyInto(b, 18)
        return DdtDecode.hex(b, "")
    }

    @Test fun identifiesAndReads() = runBlocking {
        val f = Fake({ req ->
            when (req) {
                "2180" -> ok(ident(68, "042", "0011", "0201"))
                "21C1" -> ok("61C10131028203645414 00B0".replace(" ", ""))
                else -> DiagReply.Negative(0x12)
            }
        })
        val c = client(f)
        val id = c.identify(climate) as DdtClient.Got.Ok
        assertEquals(DdtIdent.How.Exact, id.v.pick.how)
        assertEquals(climate.file, id.v.ecu!!.head.file)
        val req = id.v.ecu!!.requests.first { it.bytes == "21C1" }
        val got = c.read(id.v.ecu!!, req) as DdtClient.Got.Ok
        val v = got.v.values.associateBy { it.item.name }
        assertEquals("2.00", v.getValue("Température intérieure").text)
        assertEquals(listOf("2180", "21C1"), f.sent)
    }

    @Test fun anUnknownEcuUsesTheCarsFile() = runBlocking {
        val c = client(Fake({ ok(ident(1, "ZZZ", "0001", "0001")) }))
        val id = c.identify(climate) as DdtClient.Got.Ok
        assertEquals(DdtIdent.How.Default, id.v.pick.how)
        assertEquals(climate.file, id.v.ecu!!.head.file)
    }

    @Test fun refusalComesBack() = runBlocking {
        val got = client(Fake({ DiagReply.Refused(11, "obd_off") })).identify(climate)
        assertEquals(DdtClient.Got.Fail(ObdReq.Result.Refused(DdtClient.OBD_OFF)), got)
    }

    @Test fun sessionFirstWhenTheFileAsks() = runBlocking {
        val uch = DdtAsset.ecu("UCH_84_J84_05_00")
        val req = uch.requests.first { it.bytes == "2114" }
        assertTrue(req.session)
        val reply = ByteArray(22).also { it[0] = 0x61; it[1] = 0x14; it[5] = 0x10 }
        val f = Fake({ r -> if (r == "10C0") ok("50C0") else ok(DdtDecode.hex(reply, "")) })
        val got = client(f).read(uch, req) as DdtClient.Got.Ok
        assertTrue(got.session)
        assertEquals(listOf("10C0", "2114"), f.sent)
        assertEquals(1L, got.v.values.first { it.item.name == "PP_1 lampe HS à gauche" }.raw)
    }

    @Test fun codesWithNames() = runBlocking {
        val e = client(Fake({ ok("57029101219106 40".replace(" ", "")) }))
        val ecu = DdtAsset.ecu(climate.file)
        val got = e.codes(ecu) as DdtClient.Got.Ok
        assertEquals(listOf("Capteur température intérieure", "Moteur de recyclage"), got.v.dtcs!!.map { it.name })
    }

    @Test fun takeAppendsToTheAppsWatch() {
        watch.save(JSONObject("""{"rows":[
            {"tx":"7E0","req":"21A0","ms":1000,"byte":3,"bit":0,"len":8,"signed":false,"mul":643,"div":200,"add":800,
             "name":"ddt_tension_batterie_m","unit":"V","dec":2}]}"""))
        sw.on = true
        val ecu = DdtAsset.ecu(climate.file)
        val req = ecu.requests.first { it.bytes == "21C1" }
        val f = Fake({ ok("") })
        val t = client(f).take("744", req, req.items.first { it.name == "Température intérieure" })
        assertTrue(t.toString(), t is DdtClient.Take.Ok && t.watchOn)
        assertEquals(listOf("ddt_tension_batterie_m", "ddt_temperature_interie"), watch.rows().map { it.name })
        // kept in the file: a new store reads the same rows
        assertEquals(2, WatchStore(java.io.File(tmp.root, "watch.json")).rows().size)
        // the same item again: already there
        assertEquals(DdtClient.Take.No(WatchRow.Why.Already), client(f).take("744", req, req.items.first { it.name == "Température intérieure" }))
        assertTrue(f.sent.isEmpty())
    }

    @Test fun takeRefusedByTheItem() {
        val ecu = DdtAsset.ecu(climate.file)
        val req = ecu.requests.first { it.bytes == "21C1" }
        val ascii = Ddt.Item("VIN", 3, 0, false, Ddt.Data(bits = 136, kind = Ddt.Kind.Ascii))
        assertEquals(DdtClient.Take.No(WatchRow.Why.Text), client(Fake({ ok("") })).take("744", req, ascii))
    }

    @Test fun switches() = runBlocking {
        val f = Fake({ ok("") })
        val c = client(f)
        assertNull(c.watchOn())
        assertTrue(sw.on)
        assertNull(c.adapterOn())
        assertEquals(DdtClient.OBD to """{"on":true}""", f.posts[0].first to f.posts[0].second.toString())
    }
}
