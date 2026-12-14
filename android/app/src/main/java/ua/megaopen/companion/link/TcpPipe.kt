package ua.megaopen.companion.link

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * The bench's way in (debug builds only, docs/design/bench-avd.md): the board's
 * USB vendor interface as raw bytes on a TCP socket, carried by the PC's
 * tools/link_bridge.py; the emulator reaches the PC's loopback at 10.0.2.2.
 * [UsbLink] uses it in place of the USB device when a [Target] is set, so the
 * session, the protocol and the rest of the app are the head unit's own.
 */
class TcpPipe(private val input: InputStream, private val output: OutputStream,
              private val closer: () -> Unit) : Pipe {
    @Volatile private var open = true

    override fun start(rx: (ByteArray, Int) -> Unit, gone: (String) -> Unit) {
        thread(name = "tcp-link-rx", isDaemon = true) {
            val buf = ByteArray(16384)
            val why = try {
                while (open) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0 && open) rx(buf, n)
                }
                GONE
            } catch (e: IOException) {
                "$GONE: ${e.message ?: e.javaClass.simpleName}"
            }
            if (open) gone(why)
        }
    }

    override fun write(b: ByteArray): Boolean {
        if (!open) return false
        return try {
            output.write(b)
            output.flush()
            true
        } catch (e: IOException) {
            false
        }
    }

    override fun close() {
        if (!open) return
        open = false
        try { closer() } catch (_: Exception) {}
    }

    /** Where the bridge listens: `host:port`. */
    data class Target(val host: String, val port: Int) {
        override fun toString() = "$host:$port"

        companion object {
            /** The AVD's name for the PC's 127.0.0.1. */
            const val HOST_LOOPBACK = "10.0.2.2"
            const val DEFAULT_PORT = 7780

            /**
             * `host:port`, `host`, `:port` or a bare port; blank, "off" or "0": none.
             * The host defaults to [HOST_LOOPBACK], the port to [DEFAULT_PORT]. Null also for garbage.
             */
            fun parse(s: String?): Target? {
                val t = s?.trim().orEmpty()
                if (t.isEmpty() || t == "off" || t == "0") return null
                val host: String
                val port: String
                if (t.all { it.isDigit() }) { host = ""; port = t }
                else {
                    val i = t.lastIndexOf(':')
                    if (i < 0) { host = t; port = "" } else { host = t.substring(0, i); port = t.substring(i + 1) }
                }
                if (host.any { it.isWhitespace() || it == ':' || it == '/' }) return null
                val p = if (port.isEmpty()) DEFAULT_PORT else port.toIntOrNull() ?: return null
                if (p !in 1..65535) return null
                return Target(host.ifEmpty { HOST_LOOPBACK }, p)
            }
        }
    }

    companion object {
        /** Why the session ends when the bridge goes (the PC's script stopped, the board left its USB). */
        const val GONE = "bench bridge closed"

        /** A connected pipe, or IOException (nothing listens, the timeout). Blocking: call it off the main thread. */
        fun connect(t: Target, timeoutMs: Int = 2_000): TcpPipe {
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(t.host, t.port), timeoutMs)
            } catch (e: IOException) {
                try { s.close() } catch (_: Exception) {}
                throw e
            }
            return TcpPipe(s.getInputStream(), s.getOutputStream()) { s.close() }
        }
    }
}
