package ua.megaopen.companion.ddt

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.diag.BoardCall
import ua.megaopen.companion.diag.ObdReq
import ua.megaopen.companion.link.HttpWire

/** The «Діагностика» page's board work (DdtClient) against a fake board and the real DDT subset. */
class DdtClientTest {
    /**
     * A board: `/api/obd/req` answers each request from [ecu] (request hex → the `200` body), at
     * once; `/api/watch` holds [watch] and takes a POST's rows when [watchStatus] is 200.
     */
    private class Fake(
        val ecu: (String) -> String,
        var watch: JSONObject = JSONObject("""{"on":false,"state":"off","rows":[]}"""),
        val watchStatus: Int = 200,
        val watchWhy: String = "",
    ) : BoardCall {
        val sent = ArrayList<String>()
        val posts = ArrayList<Pair<String, JSONObject>>()
        private var last = ""
        override suspend fun call(method: String, path: String, body: String?): HttpWire.Response {
            fun r(code: Int, t: String) = HttpWire.Response(code, emptyMap(), t.toByteArray())
            return when {
                method == "POST" && path == ObdReq.PATH -> {
                    last = JSONObject(body!!).getString("req"); sent += last
                    r(202, """{"id":${sent.size}}""")
                }
                method == "GET" && path.startsWith(ObdReq.PATH) -> r(200, ecu(last))
                method == "GET" && path == WatchRow.PATH -> r(200, watch.toString())
                method == "POST" -> {
                    posts += path to JSONObject(body!!)
                    if (path == WatchRow.PATH && watchStatus == 200) watch = JSONObject(body).put("on", watch.optBoolean("on"))
                    if (path == WatchRow.PATH && watchStatus != 200) r(watchStatus, watchWhy) else r(200, """{"ok":true}""")
                }
                else -> r(404, "nope")
            }
        }
    }

    private fun ok(hex: String) = """{"st":"ok","ms":12,"resp":"$hex"}"""

    private fun client(f: Fake) = DdtClient(f, ObdReq(f), DdtAsset.store)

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
                else -> """{"st":"negative","ms":5,"nrc":"12"}"""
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
        val f = object : BoardCall {
            override suspend fun call(method: String, path: String, body: String?) =
                HttpWire.Response(403, emptyMap(), "obd_off".toByteArray())
        }
        val got = DdtClient(f, ObdReq(f), DdtAsset.store).identify(climate)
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

    @Test fun takeAppendsAndPosts() = runBlocking {
        val f = Fake({ "" }, JSONObject("""{"on":true,"state":"live","rows":[
            {"tx":"7E0","req":"21A0","ms":1000,"byte":3,"bit":0,"len":8,"signed":false,"mul":643,"div":200,"add":800,
             "name":"ddt_tension_batterie_m","unit":"V","dec":2,"state":"live","value":1256,"agoMs":100}]}"""))
        val ecu = DdtAsset.ecu(climate.file)
        val req = ecu.requests.first { it.bytes == "21C1" }
        val t = client(f).take("744", req, req.items.first { it.name == "Température intérieure" })
        assertTrue(t.toString(), t is DdtClient.Take.Ok && t.watchOn)
        val (path, body) = f.posts.single()
        assertEquals(WatchRow.PATH, path)
        val rows = body.getJSONArray("rows")
        assertEquals(2, rows.length())
        assertEquals("ddt_tension_batterie_m", rows.getJSONObject(0).getString("name"))
        assertTrue(!rows.getJSONObject(0).has("value"))
        assertEquals("ddt_temperature_interie", rows.getJSONObject(1).getString("name"))
        // the same item again: already there, nothing posted
        assertEquals(DdtClient.Take.No(WatchRow.Why.Already), client(f).take("744", req, req.items.first { it.name == "Température intérieure" }))
        assertEquals(1, f.posts.size)
    }

    @Test fun takeRefusedByTheBoardOrTheItem() = runBlocking {
        val f = Fake({ "" }, watchStatus = 400, watchWhy = "watch: not_read")
        val ecu = DdtAsset.ecu(climate.file)
        val req = ecu.requests.first { it.bytes == "21C1" }
        assertEquals(DdtClient.Take.Refused("watch: not_read"), client(f).take("744", req, req.items.first { it.name == "Tension +Batt" }))
        val ascii = Ddt.Item("VIN", 3, 0, false, Ddt.Data(bits = 136, kind = Ddt.Kind.Ascii))
        assertEquals(DdtClient.Take.No(WatchRow.Why.Text), client(f).take("744", req, ascii))
    }

    @Test fun switches() = runBlocking {
        val f = Fake({ "" })
        val c = client(f)
        assertNull(c.watchOn())
        assertNull(c.adapterOn())
        assertEquals(DdtClient.SOURCES to """{"id":"ddt_watch","on":true}""", f.posts[0].first to f.posts[0].second.toString())
        assertEquals(DdtClient.OBD to """{"on":true}""", f.posts[1].first to f.posts[1].second.toString())
    }
}
