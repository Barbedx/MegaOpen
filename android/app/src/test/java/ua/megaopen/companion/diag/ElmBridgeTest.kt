package ua.megaopen.companion.diag

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.link.HttpWire
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** The ELM bridge: the line splitter, and the server on a real localhost socket over a fake board. */
class ElmBridgeTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun done() = scope.cancel()

    private fun lines(vararg packets: String): List<List<String>> {
        val l = ElmLines()
        return packets.map { l.feed(it.toByteArray(Charsets.ISO_8859_1)) }
    }

    @Test fun splitsOnCr() = assertEquals(listOf(listOf("ATZ")), lines("ATZ\r"))

    @Test fun ignoresLf() = assertEquals(listOf(listOf("AT E0")), lines("AT E0\r\n"))

    @Test fun twoInOnePacket() = assertEquals(listOf(listOf("ATZ", "ATE0")), lines("ATZ\rATE0\r"))

    @Test fun oneOverTwoPackets() = assertEquals(listOf(emptyList(), listOf("010C")), lines("01", "0C\r"))

    @Test fun capsALine() {
        val got = lines("A".repeat(300) + "\rATI\r").single()
        assertEquals(listOf("A".repeat(ElmBridge.MAX_LINE), "ATI"), got)
    }

    /**
     * A board as the firmware's contract: a command's POST answers `202 {"id"}`, its id's GET
     * answers `202 {"state":"wait"}` [waits] times and then `200 "<cmd>\r\r>"` once (after it
     * `404 obd_gone`); [answer] overrides the POST's reply, [poll] a GET's.
     */
    private class FakeBoard(
        val waits: Int = 2,
        val poll: (cmd: String) -> HttpWire.Response? = { null },
        val answer: (JSONObject) -> HttpWire.Response? = { null },
    ) : ElmBridge.Board {
        val bodies: MutableList<JSONObject> = Collections.synchronizedList(ArrayList())
        val gets: MutableList<String> = Collections.synchronizedList(ArrayList())
        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()
        private val nextId = AtomicInteger(1)
        private val pending = Collections.synchronizedMap(HashMap<Int, Pair<String, AtomicInteger>>())

        override suspend fun call(method: String, path: String, body: String?): HttpWire.Response {
            delay(5)
            if (method == "POST") {
                assertEquals(ElmBridge.PATH, path)
                val j = JSONObject(body!!)
                bodies += j
                answer(j)?.let { return it }
                if (j.optBoolean("close")) return json(200, """{"ok":true}""")
                val n = inFlight.incrementAndGet()
                maxInFlight.accumulateAndGet(n) { a, b -> maxOf(a, b) }
                val id = nextId.getAndIncrement()
                pending[id] = j.getString("cmd") to AtomicInteger(waits)
                return json(202, """{"id":$id}""")
            }
            assertEquals("GET", method)
            assertEquals(null, body)
            gets += path
            val id = Regex("""^/api/obd/elm\?id=(\d+)$""").find(path)!!.groupValues[1].toInt()
            val (cmd, left) = pending[id] ?: return HttpWire.Response(404, emptyMap(), "obd_gone".toByteArray())
            poll(cmd)?.let { if (it.code != 202) { pending -= id; inFlight.decrementAndGet() }; return it }
            if (left.getAndDecrement() > 0) return json(202, """{"state":"wait"}""")
            pending -= id
            inFlight.decrementAndGet()
            return HttpWire.Response(200, mapOf("content-type" to "text/plain"), "$cmd\r\r>".toByteArray())
        }

        private fun json(code: Int, t: String) = HttpWire.Response(code, mapOf("content-type" to "application/json"), t.toByteArray())
    }

    private fun start(board: ElmBridge.Board, giveUpMs: Long = ElmBridge.GIVE_UP_MS): ElmBridge = runBlocking {
        val b = ElmBridge(board, giveUpMs = giveUpMs)
        scope.launch { b.serve(any = false, port = 0) }
        withTimeout(5_000) { b.status.first { it.state == ElmBridge.State.Listening } }
        b
    }

    private fun connect(b: ElmBridge) = Socket(InetAddress.getLoopbackAddress(), b.boundPort).apply { soTimeout = 5_000 }

    /** Read until [prompts] '>' have come. */
    private fun readPrompts(s: Socket, prompts: Int): String {
        val out = ByteArrayOutputStream()
        var seen = 0
        while (seen < prompts) {
            val c = s.getInputStream().read()
            if (c < 0) break
            out.write(c)
            if (c == '>'.code) seen++
        }
        return out.toString("ISO-8859-1")
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError(what)
            Thread.sleep(10)
        }
    }

    @Test fun commandsGoOneAtATimeInOrder() {
        val board = FakeBoard()
        val b = start(board)
        connect(b).use { s ->
            s.getOutputStream().write("ATZ\rATE0\r\n010C\r".toByteArray())
            assertEquals("ATZ\r\r>ATE0\r\r>010C\r\r>", readPrompts(s, 3))
        }
        assertEquals(listOf("ATZ", "ATE0", "010C"), board.bodies.filter { it.has("cmd") }.map { it.getString("cmd") })
        assertEquals(1, board.maxInFlight.get())
        assertEquals(3L, b.status.value.commands)
        // each command polled its own id: two waits, then the text
        assertEquals(listOf(1, 1, 1, 2, 2, 2, 3, 3, 3), board.gets.map { it.substringAfter("id=").toInt() })
    }

    @Test fun pollsTheBoardsTextVerbatim() {
        val text = "SEARCHING...\r7E8 06 41 00 BE 3F A8 13\r\r>"
        val raw = start(object : ElmBridge.Board {
            override suspend fun call(method: String, path: String, body: String?) = when {
                method == "POST" && JSONObject(body!!).has("cmd") -> HttpWire.Response(202, emptyMap(), """{"id":7}""".toByteArray())
                method == "POST" -> HttpWire.Response(200, emptyMap(), """{"ok":true}""".toByteArray())
                else -> HttpWire.Response(200, mapOf("content-type" to "text/plain"), text.toByteArray())
            }
        })
        connect(raw).use { s ->
            s.getOutputStream().write("0100\r".toByteArray())
            assertEquals(text, readPrompts(s, 1))
        }
    }

    @Test fun goneIsCanError() {
        val b = start(FakeBoard(poll = { HttpWire.Response(404, mapOf("content-type" to "text/plain"), "obd_gone".toByteArray()) }))
        connect(b).use { s ->
            s.getOutputStream().write("0100\r".toByteArray())
            assertEquals("CAN ERROR\r\r>", readPrompts(s, 1))
        }
        assertEquals("obd_gone", b.status.value.lastError)
    }

    @Test fun givesUpOnAnEndlessWait() {
        val board = FakeBoard(waits = Int.MAX_VALUE)
        val b = start(board, giveUpMs = 400)
        val t0 = System.currentTimeMillis()
        connect(b).use { s ->
            s.getOutputStream().write("0100\r".toByteArray())
            assertEquals("CAN ERROR\r\r>", readPrompts(s, 1))
        }
        val took = System.currentTimeMillis() - t0
        assertTrue("took $took ms", took in 400..3_000)
        assertEquals("obd_timeout", b.status.value.lastError)
        assertTrue("polled ${board.gets.size}", board.gets.size >= 4)
    }

    @Test fun pollSchedule() {
        assertEquals(20L, ElmBridge.pollDelay(0))
        assertEquals(50L, ElmBridge.pollDelay(25))
        assertEquals(50L, ElmBridge.pollDelay(999))
        assertEquals(200L, ElmBridge.pollDelay(1_000))
    }

    @Test fun aCommandSplitOverTwoWrites() {
        val b = start(FakeBoard())
        connect(b).use { s ->
            s.getOutputStream().write("AT".toByteArray()); s.getOutputStream().flush()
            Thread.sleep(50)
            s.getOutputStream().write("I\r".toByteArray())
            assertEquals("ATI\r\r>", readPrompts(s, 1))
        }
    }

    @Test fun aRefusedSubmitIsCanError() {
        val b = start(FakeBoard { HttpWire.Response(409, mapOf("content-type" to "text/plain"), "obd_busy".toByteArray()) })
        connect(b).use { s ->
            s.getOutputStream().write("0100\r".toByteArray())
            assertEquals("CAN ERROR\r\r>", readPrompts(s, 1))
        }
        assertEquals("obd_busy", b.status.value.lastError)
    }

    @Test fun aRefusedPollIsCanError() {
        val b = start(FakeBoard(poll = { HttpWire.Response(503, mapOf("content-type" to "text/plain"), "obd_quiet".toByteArray()) }))
        connect(b).use { s ->
            s.getOutputStream().write("0100\r".toByteArray())
            assertEquals("CAN ERROR\r\r>", readPrompts(s, 1))
        }
        assertEquals("obd_quiet", b.status.value.lastError)
    }

    @Test fun noLinkIsCanError() {
        val b = start(FakeBoard { throw IOException("no link") })
        connect(b).use { s ->
            s.getOutputStream().write("ATZ\r".toByteArray())
            assertEquals("CAN ERROR\r\r>", readPrompts(s, 1))
        }
        assertEquals("no_link", b.status.value.lastError)
    }

    @Test fun aSecondClientIsBusy() {
        val b = start(FakeBoard())
        connect(b).use { first ->
            first.getOutputStream().write("ATZ\r".toByteArray())
            readPrompts(first, 1)
            waitFor("client") { b.status.value.state == ElmBridge.State.Client }
            connect(b).use { second -> assertEquals("BUS BUSY\r\r>", readPrompts(second, 1)) }
            // the first still works
            first.getOutputStream().write("ATI\r".toByteArray())
            assertEquals("ATI\r\r>", readPrompts(first, 1))
        }
    }

    @Test fun closeIsSentOnDisconnect() {
        val board = FakeBoard()
        val b = start(board)
        connect(b).use { s ->
            s.getOutputStream().write("ATZ\r".toByteArray())
            readPrompts(s, 1)
        }
        waitFor("close") { synchronized(board.bodies) { board.bodies.any { it.optBoolean("close") } } }
        val (cmd, close) = synchronized(board.bodies) { board.bodies.first { it.has("cmd") } to board.bodies.first { it.optBoolean("close") } }
        assertEquals(cmd.getString("sid"), close.getString("sid"))
        assertTrue(close.getString("sid").isNotEmpty())
        waitFor("listening again") { b.status.value.state == ElmBridge.State.Listening }
        // a new client gets a new session
        connect(b).use { s ->
            s.getOutputStream().write("ATZ\r".toByteArray())
            assertEquals("ATZ\r\r>", readPrompts(s, 1))
        }
    }

    @Test fun errorCodes() {
        fun r(code: Int, body: String) = ElmBridge.errorCode(HttpWire.Response(code, emptyMap(), body.toByteArray()))
        assertEquals("obd_off", r(403, """{"ok":false,"error":"obd_off"}"""))
        assertEquals("obd_bus", r(503, "obd_bus\n"))
        assertEquals("http_500", r(500, "<html>oops</html>"))
    }
}
