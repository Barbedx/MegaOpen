package ua.megaopen.companion.diag

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.util.Collections

/** The ELM pipe: a real localhost socket on one side, a fake board's ELM channel on the other. */
class ElmPipeTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun done() = scope.cancel()

    /** A board's ELM engine: echoes each `\r`-ended line as `<line>\r\r>`, as many frames as it likes. */
    private class FakeChannel(val openOk: Boolean = true) : ElmChannel {
        val opens = java.util.concurrent.atomic.AtomicInteger()
        val closes = java.util.concurrent.atomic.AtomicInteger()
        val frames: MutableList<String> = Collections.synchronizedList(ArrayList())
        val link = CompletableDeferred<Unit>()
        override val out = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
        private val line = StringBuilder()

        override suspend fun open(): Boolean { opens.incrementAndGet(); return openOk }
        override fun input(b: ByteArray, off: Int, n: Int): Boolean {
            val s = String(b, off, n, Charsets.ISO_8859_1)
            frames += s
            for (c in s) if (c == '\r') { out.tryEmit("${line}\r\r>".toByteArray()); line.setLength(0) } else if (c != '\n') line.append(c)
            return true
        }
        override suspend fun gone() = link.await()
        override suspend fun close() { closes.incrementAndGet() }
    }

    private suspend fun start(pipe: ElmPipe): Int {
        scope.launch { pipe.serve(0) }
        return withTimeout(5000) { pipe.status.first { it.state == ElmPipe.State.Listening }; pipe.boundPort }
    }

    private fun Socket.readUntil(n: Int): String {
        val o = ByteArrayOutputStream()
        val buf = ByteArray(256)
        soTimeout = 5000
        while (String(o.toByteArray()).count { it == '>' } < n) {
            val k = getInputStream().read(buf)
            if (k < 0) break
            o.write(buf, 0, k)
        }
        return String(o.toByteArray())
    }

    @Test fun bytesGoThroughAsTheyComeAndTheEnginesTextComesBack() = runBlocking {
        val ch = FakeChannel()
        val pipe = ElmPipe({ ch })
        val port = start(pipe)
        Socket(ElmPipe.LOOPBACK4, port).use { s ->
            val o = s.getOutputStream()
            o.write("AT".toByteArray()); o.flush()
            delay(50)
            o.write("Z\r01".toByteArray()); o.flush()
            delay(50)
            o.write("0C\r\n".toByteArray()); o.flush()
            assertEquals("ATZ\r\r>010C\r\r>", s.readUntil(2))
        }
        // the split is the client's, untouched; the board assembles the lines
        assertEquals("ATZ\r010C\r\n", ch.frames.joinToString(""))
        assertEquals(1, ch.opens.get())
        withTimeout(5000) { while (ch.closes.get() == 0) delay(10) }
        assertEquals(ElmPipe.State.Listening, withTimeout(5000) { pipe.status.first { it.state == ElmPipe.State.Listening } }.state)
    }

    @Test fun aSecondClientIsTurnedAway() = runBlocking {
        val ch = FakeChannel()
        val pipe = ElmPipe({ ch })
        val port = start(pipe)
        Socket(ElmPipe.LOOPBACK4, port).use { first ->
            withTimeout(5000) { pipe.status.first { it.state == ElmPipe.State.Client } }
            Socket(ElmPipe.LOOPBACK4, port).use { second ->
                assertEquals("BUS BUSY\r\r>", second.readUntil(1))
            }
            first.getOutputStream().write("ATI\r".toByteArray())
            assertEquals("ATI\r\r>", first.readUntil(1))
        }
    }

    @Test fun noBoardOrARefusedOpenLetsTheClientGo() = runBlocking {
        for ((pipe, why) in listOf(ElmPipe({ null }) to "no_link", ElmPipe({ FakeChannel(openOk = false) }) to "open")) {
            val port = start(pipe)
            Socket(ElmPipe.LOOPBACK4, port).use { s ->
                s.soTimeout = 5000
                assertEquals(-1, s.getInputStream().read())
            }
            assertEquals(why, withTimeout(5000) { pipe.status.first { it.lastError.isNotEmpty() } }.lastError)
        }
    }

    @Test fun theLinkGoingAwayClosesTheClient() = runBlocking {
        val ch = FakeChannel()
        val pipe = ElmPipe({ ch })
        val port = start(pipe)
        Socket(ElmPipe.LOOPBACK4, port).use { s ->
            withTimeout(5000) { pipe.status.first { it.state == ElmPipe.State.Client } }
            ch.link.complete(Unit)
            s.soTimeout = 5000
            assertEquals(-1, s.getInputStream().read())
        }
        assertEquals("link_gone", withTimeout(5000) { pipe.status.first { it.lastError.isNotEmpty() } }.lastError)
        withTimeout(5000) { while (ch.closes.get() == 0) delay(10) }
    }

    @Test fun listensOnLoopbackOnly() = runBlocking {
        val pipe = ElmPipe({ FakeChannel() })
        start(pipe)
        assertTrue(pipe.boundAddress!!.isLoopbackAddress)
        assertEquals("127.0.0.1", pipe.boundAddress!!.hostAddress)   // IPv4: Android's getLoopbackAddress() is ::1
    }
}
