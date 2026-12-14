package ua.megaopen.companion.diag

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.link.HttpWire
import java.io.IOException

/** The board's tickets (Ticket) and one DDT read on them (ObdReq), against a fake board. */
class TicketTest {
    private fun resp(code: Int, text: String) = HttpWire.Response(code, emptyMap(), text.toByteArray())

    /**
     * `POST /api/obd/req` answers [submit]; each `GET ?id=7` answers the next of [polls] (the last
     * repeats). Every call is kept in [calls].
     */
    private class Fake(val submit: HttpWire.Response, val polls: List<HttpWire.Response>) : BoardCall {
        val calls = ArrayList<String>()
        val bodies = ArrayList<JSONObject>()
        private var k = 0
        override suspend fun call(method: String, path: String, body: String?): HttpWire.Response {
            calls += "$method $path"
            if (method == "POST") { bodies += JSONObject(body!!); return submit }
            return polls[minOf(k++, polls.size - 1)]
        }
    }

    private val accepted = resp(202, """{"id":7}""")
    private val wait = resp(202, """{"state":"wait"}""")

    @Test fun submitWaitDone() = runBlocking {
        val f = Fake(accepted, listOf(wait, wait, resp(200, """{"st":"ok","ms":42,"rx":"764","resp":"61C10131"}""")))
        val o = Ticket.run(f, "/api/obd/req", """{"tx":"744","req":"21C1"}""", 8_000)
        assertTrue(o is Ticket.Outcome.Done)
        assertEquals(listOf("POST /api/obd/req", "GET /api/obd/req?id=7", "GET /api/obd/req?id=7", "GET /api/obd/req?id=7"), f.calls)
    }

    @Test fun refusalAtSubmit() = runBlocking {
        val o = Ticket.run(Fake(resp(403, "obd_off"), listOf(wait)), "/api/obd/req", "{}", 8_000)
        assertEquals(Ticket.Outcome.Refused("obd_off", 403), o)
    }

    @Test fun refusalWhilePolling() = runBlocking {
        val o = Ticket.run(Fake(accepted, listOf(wait, resp(503, "obd_quiet"))), "/api/obd/req", "{}", 8_000)
        assertEquals(Ticket.Outcome.Refused("obd_quiet", 503), o)
    }

    @Test fun goneTicket() = runBlocking {
        val o = Ticket.run(Fake(accepted, listOf(resp(404, "obd_gone"))), "/api/obd/req", "{}", 8_000)
        assertEquals(Ticket.Outcome.Refused("obd_gone", 404), o)
    }

    @Test fun givesUp() = runBlocking {
        val f = Fake(accepted, listOf(wait))
        val t0 = System.currentTimeMillis()
        val o = Ticket.run(f, "/api/obd/req", "{}", 300)
        assertEquals(Ticket.Outcome.Timeout, o)
        assertTrue(System.currentTimeMillis() - t0 in 300..2_000)
        assertTrue(f.calls.size > 3)
    }

    @Test fun noIdAndNoLink() = runBlocking {
        assertEquals(Ticket.Outcome.BadId, Ticket.run(Fake(resp(202, "{}"), listOf(wait)), "/p", "{}", 1_000))
        val dead = BoardCall { _, _, _ -> throw IOException("no link") }
        assertEquals(Ticket.Outcome.NoLink, Ticket.run(dead, "/p", "{}", 1_000))
    }

    @Test fun pollPace() {
        assertEquals(20L, Ticket.pollDelay(0))
        assertEquals(50L, Ticket.pollDelay(20))
        assertEquals(50L, Ticket.pollDelay(999))
        assertEquals(200L, Ticket.pollDelay(1_000))
    }

    @Test fun errorCodes() {
        assertEquals("obd_busy", Ticket.errorCode(resp(409, "obd_busy\n")))
        assertEquals("obd_addr", Ticket.errorCode(resp(403, """{"error":"obd_addr"}""")))
        assertEquals("http_500", Ticket.errorCode(resp(500, "<html>boom</html>")))
    }

    @Test fun obdReqResults() = runBlocking {
        val f = Fake(accepted, listOf(resp(200, """{"st":"ok","ms":42,"rx":"764","resp":"61C10131"}""")))
        val r = ObdReq(f).send("744", "21c1")
        assertEquals(JSONObject().put("tx", "744").put("req", "21C1").toString(), f.bodies.single().toString())
        assertTrue(r is ObdReq.Result.Ok)
        r as ObdReq.Result.Ok
        assertArrayEquals(byteArrayOf(0x61, 0xC1.toByte(), 0x01, 0x31), r.resp)
        assertEquals("764", r.rx); assertEquals(42, r.ms)
        assertEquals(ObdReq.Result.Negative(0x12, 30), ObdReq.result("""{"st":"negative","ms":30,"nrc":"12"}"""))
        assertEquals(ObdReq.Result.NoAnswer, ObdReq.result("""{"st":"timeout","ms":500}"""))
        assertEquals(ObdReq.Result.Bad, ObdReq.result("""{"st":"bad","ms":5}"""))
        assertEquals(ObdReq.Result.Refused("obd_off"), ObdReq(Fake(resp(403, "obd_off"), listOf(wait))).send("744", "21C1"))
        assertEquals(ObdReq.Result.Lost("obd_timeout"), ObdReq(Fake(accepted, listOf(wait)), giveUpMs = 200).send("744", "21C1"))
    }

    /** A board that answers each request by its bytes: `10C0` → 50 C0, the read → its [reply]. */
    private class ByReq(val reply: (String, Int) -> String) : BoardCall {
        val sent = ArrayList<String>()
        private var last = ""
        override suspend fun call(method: String, path: String, body: String?): HttpWire.Response {
            if (method == "POST") {
                last = JSONObject(body!!).getString("req"); sent += last
                return HttpWire.Response(202, emptyMap(), """{"id":${sent.size}}""".toByteArray())
            }
            return HttpWire.Response(200, emptyMap(), reply(last, sent.count { it == last }).toByteArray())
        }
    }

    @Test fun sessionFirstWhenTheFileSaysSo() = runBlocking {
        val b = ByReq { req, _ -> if (req == "10C0") """{"st":"ok","ms":9,"resp":"50C0"}""" else """{"st":"ok","ms":9,"resp":"6114"}""" }
        val r = ObdReq(b).read("745", "2114", session = true)
        assertEquals(listOf("10C0", "2114"), b.sent)
        assertTrue(r.session && r.result is ObdReq.Result.Ok)
    }

    @Test fun sessionAfterNrc80() = runBlocking {
        val b = ByReq { req, n ->
            when {
                req == "10C0" -> """{"st":"ok","ms":9,"resp":"50C0"}"""
                n == 1 -> """{"st":"negative","ms":9,"nrc":"80"}"""
                else -> """{"st":"ok","ms":9,"resp":"6190"}"""
            }
        }
        val r = ObdReq(b).read("744", "2190", session = false)
        assertEquals(listOf("2190", "10C0", "2190"), b.sent)
        assertTrue(r.session && r.result is ObdReq.Result.Ok)
        // no session asked and none needed: one request
        val plain = ByReq { _, _ -> """{"st":"ok","ms":9,"resp":"61C1"}""" }
        assertTrue(!ObdReq(plain).read("744", "21C1", session = false).session)
        assertEquals(listOf("21C1"), plain.sent)
    }
}
