package ua.megaopen.companion.diag

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.Mo
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

/** The board's ELM engine as the pipe sees it (mo-protocol-2.0.md §11); a fake in the tests. */
interface ElmChannel {
    /** ELM_OPEN: true when the board took it (`RESULT ok`). */
    suspend fun open(): Boolean
    /** ELM_IN with [n] bytes of [b] at [off] (at most [Mo.ELM_IN_MAX]); false: not written. */
    fun input(b: ByteArray, off: Int, n: Int): Boolean
    /** The engine's text (ELM_OUT), frame by frame. */
    val out: Flow<ByteArray>
    /** Returns when the link this channel rides is gone. */
    suspend fun gone()
    /** ELM_CLOSE. */
    suspend fun close()
}

/** The ELM channel on one link session. [sessions]: the session that is up now (the channel ends when it is another). */
class MoElmChannel(private val s: LinkSession, private val sessions: Flow<LinkSession?>) : ElmChannel {
    override suspend fun open(): Boolean = result(Frames.ELM_OPEN)
    override fun input(b: ByteArray, off: Int, n: Int): Boolean = s.post(Frames.ELM_IN, b, off, n)
    override val out: Flow<ByteArray> = s.elm
    override suspend fun gone() { sessions.first { it !== s || s.closed } }
    override suspend fun close() { result(Frames.ELM_CLOSE) }

    private suspend fun result(type: Int): Boolean = try {
        var ok = false
        s.call(type, ByteArray(0), RESULT_MS) { f -> if (f.type == Frames.RESULT) { ok = Mo.result(f.payload)?.ok == true; true } else false }
        ok
    } catch (e: IOException) {
        false
    }

    companion object {
        const val RESULT_MS = 3_000L
    }
}

/**
 * «OBD-міст» (docs/design/obd-adapter.md §2 B, mo-protocol-2.0.md §11): the board as an ELM327
 * for the head unit's apps (Car Scanner, pyren in Termux, RenScan). A TCP server on
 * 127.0.0.1:[PORT] only takes one client at a time and pipes its bytes, as they come, to the
 * board's ELM engine over the link (ELM_OPEN, ELM_IN, ELM_CLOSE), and the engine's text
 * (ELM_OUT) back. The board assembles the lines and does all the ELM; this only carries bytes.
 * A second client gets `BUS BUSY` and is let go; no link: the client is let go. The link going
 * away closes the client (the app reconnects). With [arbiter] the client is the app's tester
 * while it is on: it and the «Діагностика» tab exclude each other (`BUS BUSY` while the tab
 * works), and the poller leaves the ECU of its `AT SH` header alone.
 *
 * [run] lives in CompanionService and follows the setting; cancelling it closes every socket.
 */
class ElmPipe(
    private val channel: () -> ElmChannel?,
    private val say: (String) -> Unit = {},
    private val arbiter: DiagArbiter? = null,
) {
    enum class State { Off, Listening, Client, Failed }

    /** For the settings page: the state, ELM_IN frames since the app started, the last error code. */
    data class Status(val state: State = State.Off, val commands: Long = 0, val lastError: String = "")

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    private val current = AtomicReference<Socket?>(null)

    /** The port the server listens on now (the tests bind port 0), 0 when not. */
    @Volatile var boundPort = 0
        private set
    /** The address it listens on (127.0.0.1), null when not. */
    @Volatile var boundAddress: InetAddress? = null
        private set

    /** Serve while [want] says so. */
    suspend fun run(want: Flow<Boolean>) {
        want.distinctUntilChanged().collectLatest { on -> if (on) serve() else setState(State.Off) }
    }

    /** The server until cancelled (or until it cannot bind: [State.Failed]). */
    suspend fun serve(port: Int = PORT) {
        withContext(Dispatchers.IO) {
            val server = ServerSocket()
            try {
                server.reuseAddress = true
                // 127.0.0.1 by name, not getLoopbackAddress(): on Android that is ::1, and a socket
                // bound there takes no IPv4 client (an ELM app set to 127.0.0.1:35000).
                server.bind(InetSocketAddress(LOOPBACK4, port))
            } catch (e: IOException) {
                server.close()
                fail("bind")
                say("obd: no server on $port: ${e.message}")
                _status.update { it.copy(state = State.Failed) }
                return@withContext
            }
            boundPort = server.localPort
            boundAddress = server.inetAddress
            setState(State.Listening)
            say("obd: listening on 127.0.0.1:$port")
            val open = Collections.synchronizedSet(HashSet<Socket>())
            launch {
                while (true) {
                    val s = try { server.accept() } catch (e: IOException) { break }
                    // ELM apps talk to one adapter: a second one, or one that comes while the
                    // «Діагностика» tab is the tester, is told so and let go
                    val mine = current.compareAndSet(null, s)
                    if (!mine || arbiter?.elmOpen() == false) {
                        if (mine) { current.set(null); say("obd: a client while the tab works: BUS BUSY") }
                        runCatching { s.getOutputStream().write(BUS_BUSY); s.getOutputStream().flush() }
                        runCatching { s.close() }
                        continue
                    }
                    open += s
                    launch {
                        try { client(s) } finally { open -= s; arbiter?.elmClose() }
                    }
                }
            }
            try {
                awaitCancellation()
            } finally {
                runCatching { server.close() }
                boundPort = 0
                boundAddress = null
                synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
                setState(State.Off)
            }
        }
    }

    private suspend fun client(s: Socket) {
        val ch = channel()
        try {
            if (ch == null) { fail("no_link"); say("obd: a client, no board"); return }
            if (!ch.open()) { fail("open"); say("obd: the board did not open its ELM"); return }
            s.tcpNoDelay = true
            val out = s.getOutputStream()
            withContext(Dispatchers.IO) {
                // subscribed before the first byte goes to the board: no ELM_OUT is missed
                val writer = launch(start = CoroutineStart.UNDISPATCHED) {
                    ch.out.collect { b ->
                        try { out.write(b); out.flush() } catch (e: IOException) { runCatching { s.close() } }
                    }
                }
                val watch = launch { ch.gone(); fail("link_gone"); runCatching { s.close() } }
                setState(State.Client)
                say("obd: client from ${s.inetAddress?.hostAddress}")
                try {
                    val input = s.getInputStream()
                    val buf = ByteArray(Mo.ELM_IN_MAX)
                    val header = ElmHeader { tx -> arbiter?.elmEcu(tx) }
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        header.feed(buf, 0, n)
                        _status.update { it.copy(commands = it.commands + 1) }
                        if (!ch.input(buf, 0, n)) { fail("write"); break }
                    }
                } catch (e: IOException) {
                    // the client went away (or the server stops)
                } finally {
                    writer.cancel()
                    watch.cancel()
                }
            }
        } finally {
            runCatching { s.close() }
            // ELM_CLOSE first, then the slot: a client that reconnects at once must not get its
            // ELM_OPEN to the board ahead of this one's close (the board would close the new one).
            if (ch != null) withContext(NonCancellable) { withTimeoutOrNull(CLOSE_MS) { runCatching { ch.close() } } }
            current.compareAndSet(s, null)
            say("obd: client gone")
            _status.update { if (it.state == State.Client) it.copy(state = State.Listening) else it }
        }
    }

    /** Let the client go (the tab's «Відключити її»). */
    fun kick() {
        current.get()?.let { runCatching { it.close() } }
    }

    private fun setState(s: State) = _status.update { it.copy(state = s) }
    private fun fail(code: String) = _status.update { it.copy(lastError = code) }

    companion object {
        const val PORT = 35000
        /** The IPv4 loopback, from its bytes (no lookup). */
        val LOOPBACK4: InetAddress = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))
        const val CLOSE_MS = 3_000L
        val BUS_BUSY = "BUS BUSY\r\r>".toByteArray()
    }
}
