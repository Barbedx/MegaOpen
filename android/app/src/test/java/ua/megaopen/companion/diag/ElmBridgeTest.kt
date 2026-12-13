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

    /** A board that answers each command with "<cmd>\r\r>" after a little while, or as [answer] says. */
    private class FakeBoard(val answer: (JSONObject) -> HttpWire.Response? = { null }) : ElmBridge.Board {
        val bodies: MutableList<JSONObject> = Collections.synchronizedList(ArrayList())
        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()

        override suspend fun post(body: String): HttpWire.Response {
            val j = JSONObject(body)
            bodies += j
            val n = inFlight.incrementAndGet()
            maxInFlight.accumulateAndGet(n) { a, b -> maxOf(a, b) }
            try {
                delay(30)
                answer(j)?.let { return it }
                return HttpWire.Response(200, mapOf("content-type" to "text/plain"),
                    (j.optString("cmd") + "\r\r>").toByteArray())
            } finally {
                inFlight.decrementAndGet()
            }
        }
    }

    private fun start(board: ElmBridge.Board): ElmBridge = runBlocking {
        val b = ElmBridge(board)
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

    @Test fun non200IsCanError() {
        val b = start(FakeBoard { HttpWire.Response(409, emptyMap(), """{"error":"obd_busy"}""".toByteArray()) })
        connect(b).use { s ->
            s.getOutputStream().write("0100\r".toByteArray())
            assertEquals("CAN ERROR\r\r>", readPrompts(s, 1))
        }
        assertEquals("obd_busy", b.status.value.lastError)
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
