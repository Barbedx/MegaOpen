package ua.megaopen.companion.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The bench's pipe (docs/design/bench-avd.md): its target's text, and a session over a real socket. */
class TcpPipeTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun done() = scope.cancel()

    @Test fun targets() {
        val lo = TcpPipe.Target.HOST_LOOPBACK
        val dp = TcpPipe.Target.DEFAULT_PORT
        assertEquals(TcpPipe.Target("10.0.2.2", 7780), TcpPipe.Target.parse("10.0.2.2:7780"))
        assertEquals(TcpPipe.Target("192.168.1.5", 9000), TcpPipe.Target.parse(" 192.168.1.5:9000 "))
        assertEquals(TcpPipe.Target(lo, 9001), TcpPipe.Target.parse("9001"))
        assertEquals(TcpPipe.Target(lo, 9002), TcpPipe.Target.parse(":9002"))
        assertEquals(TcpPipe.Target("pc.local", dp), TcpPipe.Target.parse("pc.local"))
        assertEquals("10.0.2.2:7780", TcpPipe.Target.parse("10.0.2.2:7780").toString())
        for (off in listOf(null, "", "  ", "off", "0")) assertNull(off, TcpPipe.Target.parse(off))
        for (bad in listOf("host:0", "host:70000", "host:x", "a b:1", "http://x:1", "::1:5")) assertNull(bad, TcpPipe.Target.parse(bad))
    }

    @Test fun nothingListening() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        try {
            TcpPipe.connect(TcpPipe.Target("127.0.0.1", port), 1_000)
            throw AssertionError("connected to nothing")
        } catch (e: IOException) {
            // expected
        }
    }

    /** A board on the other end of a socket (as tools/link_bridge.py passes it): HELLO, PING, one HTTP request, then it goes. */
    @Test fun sessionOverASocket() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val boardGone = CountDownLatch(1)
        val board = thread(isDaemon = true) {
            server.accept().use { s ->
                val inp = s.getInputStream()
                val out = s.getOutputStream()
                val parser = Frames.Parser()
                val buf = ByteArray(4096)
                fun reply(t: Int, chan: Int, p: ByteArray) = synchronized(out) {
                    // a frame cut in two writes, as USB reads may cut it, and the USB filler after it
                    val f = Frames.encode(t, Frames.FIN, chan, p)
                    out.write(f, 0, 5); out.flush()
                    out.write(f, 5, f.size - 5); out.write(0); out.flush()
                }
                var served = false
                while (!served) {
                    val n = inp.read(buf)
                    if (n < 0) return@thread
                    parser.feed(buf, n) { f ->
                        when (f.type) {
                            Frames.HELLO -> reply(Frames.HELLO_ACK, 0, JSONObject().put("proto", Frames.PROTO).put("fw", "2.0.0")
                                .put("name", "MegaOpen-FAKE").put("chans", 2).put("via", "usb").put("image", "main").put("lw", 0)
                                .toString().toByteArray())
                            Frames.PING -> reply(Frames.PONG, f.chan, f.payload)
                            Frames.HTTP_REQ -> {
                                val body = "ok".toByteArray()
                                reply(Frames.HTTP_RESP, f.chan, "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body)
                                served = true
                            }
                        }
                    }
                }
            }
            boardGone.countDown()
        }
        val ended = CountDownLatch(1)
        var why = ""
        val pipe = TcpPipe.connect(TcpPipe.Target("127.0.0.1", server.localPort))
        val s = LinkSession(scope, pipe, MutableStateFlow(LinkStats()), MutableSharedFlow(), MutableStateFlow(null)) {
            why = it; ended.countDown()
        }
        val hello = s.open(3_000)
        assertNotNull(hello)
        assertEquals("MegaOpen-FAKE", hello!!.getString("name"))
        assertTrue(s.up)
        val r = s.request("GET", "/api/status")
        assertEquals(200, r.code)
        assertEquals("ok", String(r.body))
        // the board's side goes: the session ends with the pipe's word, not the 5 s watchdog
        assertTrue(boardGone.await(3, TimeUnit.SECONDS))
        assertTrue(ended.await(3, TimeUnit.SECONDS))
        assertTrue(why, why.startsWith(TcpPipe.GONE))
        assertFalse(s.up)
        board.join(1_000)
        server.close()
    }

    /** Our own close: no `gone` from the pipe, writes fail after it. */
    @Test fun ownCloseIsQuiet() {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val peer = thread(isDaemon = true) { server.accept().use { s -> while (s.getInputStream().read() >= 0) {} } }
        val pipe = TcpPipe.connect(TcpPipe.Target("127.0.0.1", server.localPort))
        var gone: String? = null
        pipe.start({ _, _ -> }) { gone = it }
        assertTrue(pipe.write(byteArrayOf(1)))
        pipe.close()
        Thread.sleep(200)
        assertNull(gone)
        assertFalse(pipe.write(byteArrayOf(1)))
        peer.join(1_000)
        server.close()
    }
}
