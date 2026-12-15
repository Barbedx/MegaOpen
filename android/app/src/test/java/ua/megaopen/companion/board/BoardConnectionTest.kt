package ua.megaopen.companion.board

import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.link.BleLink
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.TcpPipe
import ua.megaopen.companion.link.UsbLink
import ua.megaopen.companion.settings.ConnMode
import ua.megaopen.companion.settings.Settings
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The connection loop over the bench's way in (UsbLink.bench, a socket on this JVM): a pipe
 * that dies while the app waits for HELLO ends that attempt only; the loop tries again and
 * comes up when the board answers (BACKLOG 2026-12-14: it used to stop for good).
 */
class BoardConnectionTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())

    /** The bench exists in debug builds only (a release UsbLink keeps `bench` null). */
    @Before fun debugOnly() = assumeTrue(BuildConfig.DEBUG)

    @After fun done() {
        scope.cancel()
        server.close()
    }

    /** The board's side: the first [dropFirst] connections are cut after the app's HELLO, the next one answers. */
    private fun board(dropFirst: Int, accepted: AtomicInteger) = thread(isDaemon = true) {
        while (true) {
            val s = try { server.accept() } catch (e: Exception) { return@thread }
            val n = accepted.incrementAndGet()
            thread(isDaemon = true) { serve(s, cut = n <= dropFirst) }
        }
    }

    private fun serve(s: Socket, cut: Boolean) = s.use {
        val inp = s.getInputStream()
        val out = s.getOutputStream()
        val parser = Frames.Parser()
        val buf = ByteArray(4096)
        while (true) {
            val n = try { inp.read(buf) } catch (e: Exception) { -1 }
            if (n < 0) return
            var hello = false
            parser.feed(buf, n) { f ->
                when (f.type) {
                    Frames.HELLO -> hello = true
                    Frames.PING -> synchronized(out) { out.write(Frames.encode(Frames.PONG, Frames.FIN, f.chan, f.payload)); out.flush() }
                }
            }
            if (!hello) continue
            if (cut) return            // the pipe dies while the app waits for HELLO_ACK
            val ack = JSONObject().put("proto", Frames.PROTO).put("fw", "2.0.0").put("name", "MegaOpen-LOOP")
                .put("chans", 1).put("via", "usb").put("image", "main").put("lw", 0)
            synchronized(out) { out.write(Frames.encode(Frames.HELLO_ACK, Frames.FIN, 0, ack.toString().toByteArray())); out.flush() }
        }
    }

    private fun connection(): BoardConnection {
        val ctx = ContextWrapper(null)
        val usb = UsbLink(ctx, scope)
        usb.bench = TcpPipe.Target("127.0.0.1", server.localPort)
        val settings = MutableStateFlow(Settings.Values(loaded = true, connMode = ConnMode.Usb))
        return BoardConnection(scope, settings, usb, BleLink(ctx, scope))
    }

    @Test fun aPipeDyingDuringHelloEndsOnlyThatAttempt() = runBlocking {
        val accepted = AtomicInteger()
        board(dropFirst = 2, accepted)
        val c = connection()
        c.start()
        val up = withTimeout(20_000) { c.state.first { it is BoardConnection.State.Usb } } as BoardConnection.State.Usb
        assertEquals("MegaOpen-LOOP", up.name)
        assertTrue("connections: ${accepted.get()}", accepted.get() >= 3)
        assertTrue(c.usb.up)
    }

    @Test fun theLinkClosedDuringHelloEndsOnlyThatAttempt() = runBlocking {
        // the board takes the connection and says nothing; the app closes the link while waiting
        val quiet = AtomicInteger()
        thread(isDaemon = true) {
            while (true) {
                val s = try { server.accept() } catch (e: Exception) { return@thread }
                val n = quiet.incrementAndGet()
                thread(isDaemon = true) { if (n == 1) s.use { it.getInputStream().readBytes() } else serve(s, cut = false) }
            }
        }
        val c = connection()
        c.start()
        withTimeout(5_000) { while (quiet.get() < 1) kotlinx.coroutines.delay(20) }
        kotlinx.coroutines.delay(300)          // inside the 3 s HELLO wait
        c.usb.close(UsbLink.UNPLUGGED)
        val up = withTimeout(20_000) { c.state.first { it is BoardConnection.State.Usb } }
        assertTrue(up is BoardConnection.State.Usb)
        assertTrue("connections: ${quiet.get()}", quiet.get() >= 2)
    }
}
