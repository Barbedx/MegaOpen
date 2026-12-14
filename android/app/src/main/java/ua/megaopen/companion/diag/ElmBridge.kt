package ua.megaopen.companion.diag

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import ua.megaopen.companion.link.HttpWire
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * «OBD-міст» (docs/design/obd-adapter.md §2 B): the board as an ELM327 for the head unit's
 * apps (Car Scanner, pyren in Termux, RenScan). A TCP server on [PORT] (127.0.0.1; every
 * address when «доступ з мережі» is on, for a phone on the head unit's hotspot) takes one
 * client at a time; each command line (split on CR, LF ignored, [MAX_LINE] chars kept) goes to
 * the board as `POST /api/obd/elm {"sid","cmd"}` (`202 {"id"}`), then `GET /api/obd/elm?id=N` is
 * polled ([pollDelay]) until its `200` text, which goes back verbatim; strictly one in flight. The
 * board does all the ELM; this only shuttles lines. A client gone: `{"sid","close":true}`. Any
 * other reply, no link, or no answer within [giveUpMs]: [CAN_ERROR] to the client, the code in
 * [status].
 *
 * [run] lives in CompanionService and follows the setting; cancelling it closes every socket.
 */
class ElmBridge(
    private val board: Board,
    private val say: (String) -> Unit = {},
    private val giveUpMs: Long = GIVE_UP_MS,
) {
    /**
     * The board's side, injectable for the tests: one request to [path] ([PATH] or
     * `[PATH]?id=N`); [body] (JSON) for a POST, null for a GET.
     */
    fun interface Board {
        suspend fun call(method: String, path: String, body: String?): HttpWire.Response
    }

    enum class State { Off, Listening, Client, Failed }

    /** For the settings page: the state, commands sent since the app started, the last error code. */
    data class Status(val state: State = State.Off, val commands: Long = 0, val lastError: String = "")

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    private val current = AtomicReference<Socket?>(null)

    /** The port the server listens on now (the tests bind port 0), 0 when not. */
    @Volatile var boundPort = 0
        private set

    /** Serve while [want] says so: null off, false 127.0.0.1 only, true every address. */
    suspend fun run(want: Flow<Boolean?>) {
        want.distinctUntilChanged().collectLatest { any ->
            if (any == null) setState(State.Off) else serve(any)
        }
    }

    /** The server until cancelled (or until it cannot bind: [State.Failed]). */
    suspend fun serve(any: Boolean, port: Int = PORT) {
        withContext(Dispatchers.IO) {
            val server = ServerSocket()
            try {
                server.reuseAddress = true
                server.bind(InetSocketAddress(if (any) InetAddress.getByName("0.0.0.0") else InetAddress.getLoopbackAddress(), port))
            } catch (e: IOException) {
                server.close()
                fail("bind")
                say("obd: no server on $port: ${e.message}")
                _status.update { it.copy(state = State.Failed) }
                return@withContext
            }
            boundPort = server.localPort
            setState(State.Listening)
            say("obd: listening on ${if (any) "*" else "127.0.0.1"}:$port")
            val open = Collections.synchronizedSet(HashSet<Socket>())
            launch {
                while (true) {
                    val s = try { server.accept() } catch (e: IOException) { break }
                    if (!current.compareAndSet(null, s)) {
                        // ELM apps talk to one adapter: a second one is told so and let go
                        runCatching { s.getOutputStream().write(BUS_BUSY); s.getOutputStream().flush() }
                        runCatching { s.close() }
                        continue
                    }
                    open += s
                    launch {
                        try { client(s) } finally { open -= s }
                    }
                }
            }
            try {
                awaitCancellation()
            } finally {
                runCatching { server.close() }
                boundPort = 0
                synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
                setState(State.Off)
            }
        }
    }

    private suspend fun client(s: Socket) {
        val sid = "%08x".format(Random.nextInt())
        setState(State.Client)
        say("obd: client $sid from ${s.inetAddress?.hostAddress}")
        try {
            s.tcpNoDelay = true
            val input = s.getInputStream()
            val out = s.getOutputStream()
            val lines = ElmLines()
            val buf = ByteArray(512)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                for (cmd in lines.feed(buf, n)) {
                    out.write(command(sid, cmd))
                    out.flush()
                }
            }
        } catch (e: IOException) {
            // the client went away (or the server stops): the session ends below
        } finally {
            runCatching { s.close() }
            current.compareAndSet(s, null)
            withContext(NonCancellable) {
                withTimeoutOrNull(CLOSE_MS) {
                    runCatching { board.call("POST", PATH, JSONObject().put("sid", sid).put("close", true).toString()) }
                }
            }
            say("obd: client $sid gone")
            _status.update { if (it.state == State.Client) it.copy(state = State.Listening) else it }
        }
    }

    /** One command to the board (submit, then poll) and its reply, or [CAN_ERROR]. */
    private suspend fun command(sid: String, cmd: String): ByteArray {
        _status.update { it.copy(commands = it.commands + 1) }
        var r = call("POST", PATH, JSONObject().put("sid", sid).put("cmd", cmd).toString()) ?: return CAN_ERROR
        if (r.code != 202) return refused(cmd, r)
        val id = runCatching { JSONObject(r.text()).getLong("id") }.getOrNull()
        if (id == null || id <= 0) {
            fail("bad_id")
            say("obd: $cmd -> 202 without an id")
            return CAN_ERROR
        }
        val t0 = System.currentTimeMillis()
        while (true) {
            val waited = System.currentTimeMillis() - t0
            if (waited >= giveUpMs) {
                fail("obd_timeout")
                say("obd: $cmd -> no answer in $giveUpMs ms")
                return CAN_ERROR
            }
            delay(pollDelay(waited))
            r = call("GET", "$PATH?id=$id", null) ?: return CAN_ERROR
            when (r.code) {
                200 -> return r.body
                202 -> continue
                else -> return refused(cmd, r)
            }
        }
    }

    /** One request; null (and `no_link` in [status]) when it did not get through. */
    private suspend fun call(method: String, path: String, body: String?): HttpWire.Response? =
        try {
            board.call(method, path, body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail("no_link")
            null
        }

    private fun refused(cmd: String, r: HttpWire.Response): ByteArray {
        val code = errorCode(r)
        fail(code)
        say("obd: $cmd -> ${r.code} $code")
        return CAN_ERROR
    }

    private fun setState(s: State) = _status.update { it.copy(state = s) }
    private fun fail(code: String) = _status.update { it.copy(lastError = code) }

    companion object {
        const val PORT = 35000
        const val PATH = "/api/obd/elm"
        /** One HTTP request (a submit or a poll); the board answers at once. */
        const val REQUEST_MS = 5_000L
        /** A command may wait on an ECU's "response pending" for ~10 s on the board: polled this long. */
        const val GIVE_UP_MS = 15_000L
        const val CLOSE_MS = 3_000L
        const val MAX_LINE = 256
        val CAN_ERROR = "CAN ERROR\r\r>".toByteArray()
        val BUS_BUSY = "BUS BUSY\r\r>".toByteArray()

        /** The wait before the next poll, [waited] ms after the submit: 20 ms, 50 ms for a second, then 200 ms. */
        fun pollDelay(waited: Long): Long = when {
            waited < 20 -> 20
            waited < 1_000 -> 50
            else -> 200
        }

        /**
         * The board's error code from a non-200 reply: a JSON body's `error`/`err`/`code`, or a
         * plain body that is one code word (`obd_busy`); else `http_<status>`.
         */
        fun errorCode(r: HttpWire.Response): String {
            val t = r.text().trim()
            val j = runCatching { JSONObject(t) }.getOrNull()
            if (j != null) for (k in listOf("error", "err", "code")) {
                val v = j.optString(k)
                if (v.isNotEmpty()) return v
            }
            return if (Regex("[a-z][a-z0-9_]{0,40}").matches(t)) t else "http_${r.code}"
        }
    }
}

/**
 * An ELM client's bytes as command lines: a line ends at CR, LF is ignored (`AT E0\r\n`), a line
 * keeps its first [max] characters and drops the rest. Bytes are taken as Latin-1.
 */
class ElmLines(private val max: Int = ElmBridge.MAX_LINE) {
    private val sb = StringBuilder()

    fun feed(b: ByteArray, n: Int = b.size): List<String> {
        val out = ArrayList<String>(1)
        for (i in 0 until n) {
            when (val c = (b[i].toInt() and 0xFF).toChar()) {
                '\r' -> { out += sb.toString(); sb.setLength(0) }
                '\n' -> {}
                else -> if (sb.length < max) sb.append(c)
            }
        }
        return out
    }
}
