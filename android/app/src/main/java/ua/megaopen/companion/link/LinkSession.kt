package ua.megaopen.companion.link

import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import ua.megaopen.companion.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.withLock as locked

/**
 * A byte pipe to the board: the USB vendor interface ([UsbLink]) or the BLE
 * characteristics ([BleLink]). Both carry the same Frames; bytes may arrive
 * cut anywhere, the session's parser puts them together.
 */
interface Pipe {
    /** Start handing the board's bytes to [rx]; [gone] once when the pipe dies under us. */
    fun start(rx: (ByteArray, Int) -> Unit, gone: (String) -> Unit)

    /** All of [b], blocking; false when it could not be written. One writer at a time (the session's lock). */
    fun write(b: ByteArray): Boolean

    /** Idempotent. */
    fun close()
}

/** What a link did, for Diagnostics; kept across its sessions. */
data class LinkStats(
    val rxFrames: Long = 0, val txFrames: Long = 0, val bad: Long = 0,
    val requests: Long = 0, val failures: Long = 0, val netRequests: Long = 0,
    val lastError: String = "",
)

/**
 * One transport to the board and its current [LinkSession]: what [UsbLink] and
 * [BleLink] have in common. The rest of the app sees requests, events and stats.
 */
abstract class Link {
    protected val _stats = MutableStateFlow(LinkStats())
    val stats: StateFlow<LinkStats> = _stats
    protected val _events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 32)
    /** The board's EVENT frames: `{"t":"alert",...}`. */
    val events: SharedFlow<JSONObject> = _events

    @Volatile protected var session: LinkSession? = null

    protected val _mo = MutableStateFlow<MoUp?>(null)
    /** The session that is up and the board's HELLO_ACK as protocol 3 reads it; a new value for each new session. */
    val mo: StateFlow<MoUp?> = _mo

    protected val _foreign = MutableStateFlow<Pair<Any, Mo.Hello>?>(null)
    /**
     * The last main image whose HELLO_ACK was refused for its protocol (its session as the token),
     * null once a session comes up: the board flashed with a release whose protocol this app does
     * not speak yet. The update's confirm step reads it ([ua.megaopen.companion.update.BoardFlash]).
     */
    val foreign: StateFlow<Pair<Any, Mo.Hello>?> = _foreign

    val up: Boolean get() = session?.up == true
    /** The board's HELLO while up. */
    val hello: JSONObject? get() = session?.takeIf { it.up }?.hello

    /** One protocol-3 request on the session that is up ([LinkSession.call]). */
    suspend fun call(type: Int, payload: ByteArray, timeoutMs: Long, take: (Frames.Frame) -> Boolean) =
        (session?.takeIf { it.up } ?: throw IOException("no link")).call(type, payload, timeoutMs, take)

    /** [LinkSession.begin] on the session that is up: written when it returns, in the caller's order. */
    suspend fun begin(type: Int, payload: ByteArray, timeoutMs: Long, take: (Frames.Frame) -> Boolean): LinkSession.Pending =
        (session?.takeIf { it.up } ?: throw IOException("no link")).begin(type, payload, timeoutMs, take)

    suspend fun request(method: String, path: String, headers: Map<String, String> = emptyMap(),
                        body: ByteArray? = null, timeoutMs: Long = Frames.Times.REQUEST_MS): HttpWire.Response =
        (session?.takeIf { it.up } ?: throw IOException("no link")).request(method, path, headers, body, timeoutMs)

    /** One BEAT frame (blocking write); false with no session. */
    fun beat(p: ByteArray): Boolean = session?.takeIf { it.up }?.beat(p) ?: false
}

/** CAN_FRAMES batches the session holds for a slow reader: ~5 s at 20 ms batches. */
private const val CAN_BUFFER = 256

/** ELM_OUT frames the session holds for a slow client: an ELM reply is a frame or two. */
private const val ELM_BUFFER = 64

/**
 * A session that is up: its board's HELLO_ACK ([hello]) and the run before's last words
 * (LAST_WORDS frames after it, §3 of mo-protocol-2.0.md: "" when the board has none; it
 * completes once all have come, or fails with the session).
 */
class MoUp(val session: LinkSession, val hello: Mo.Hello, val lastWords: Deferred<String>)

/**
 * The link's conversation over one [Pipe] (docs/design/usb-link.md): HELLO,
 * a PING a second, HTTP to the board's web server on keep-alive channels,
 * the board's events, and the board's own GitHub requests carried out here
 * ("net"). One session per connection: a new pipe is a new session.
 *
 * Writes are serialised by one lock (each frame whole); requests suspend on a
 * deferred per channel; frames come in on the pipe's own thread.
 */
class LinkSession(
    private val scope: CoroutineScope,
    private val pipe: Pipe,
    private val stats: MutableStateFlow<LinkStats>,
    private val events: MutableSharedFlow<JSONObject>,
    /** Set to this session while it is up (the [Link]'s [Link.mo]); back to null when it ends. */
    private val mo: MutableStateFlow<MoUp?> = MutableStateFlow(null),
    /** Set when the board's main speaks another protocol ([Link.foreign]); cleared when this session comes up. */
    private val foreign: MutableStateFlow<Pair<Any, Mo.Hello>?> = MutableStateFlow(null),
    /** Called once, with why, when the session ends (either side). */
    private val ended: (String) -> Unit,
) {
    private val writeLock = Any()
    private val done = AtomicBoolean(false)
    private val jobs = ArrayList<Job>()
    private val parser = Frames.Parser()
    @Volatile private var helloWait: CompletableDeferred<JSONObject>? = null
    /** System.nanoTime of the board's last frame, in ms (the watchdog). */
    @Volatile private var lastRx = 0L
    private val nextId = java.util.concurrent.atomic.AtomicInteger(0)

    /** The board's HELLO, once it answered. */
    @Volatile var hello: JSONObject? = null
        private set
    val closed: Boolean get() = done.get()
    val up: Boolean get() = hello != null && !done.get()

    private class Chan(val n: Int) {
        /** The request it serves (1..4095): a frame with another number is a late one of an earlier request. */
        var id = 0
        val buf = ByteArrayOutputStream()
        var waiter: CompletableDeferred<HttpWire.Response>? = null
        /** The board holds a socket for this channel (a request since the last close). */
        var open = false
        var lastUse = 0L
    }
    @Volatile private var chans: Array<Chan> = emptyArray()
    private val free = Channel<Chan>(Channel.UNLIMITED)

    /**
     * Start the pipe, say HELLO, wait for the board's. The board's HELLO, or
     * null when it did not come (the session is closed then, [ended] called).
     */
    suspend fun open(helloTimeoutMs: Long): JSONObject? {
        val h = CompletableDeferred<JSONObject>()
        helloWait = h
        lastRx = System.nanoTime() / 1_000_000
        pipe.start(::feed, ::close)
        // "net": this app carries the board's own GitHub requests (updates, log push).
        val me = JSONObject().put("app", "companion " + BuildConfig.VERSION_NAME).put("net", 1).put("proto", Frames.PROTO)
            .put("time", System.currentTimeMillis())
        if (!withContext(Dispatchers.IO) { send(Frames.HELLO, Frames.FIN, 0, me.toString().toByteArray()) }) {
            close("write")
            return null
        }
        // The session closed meanwhile (the pipe died, the link closed it) fails the wait with
        // an IOException: this attempt ends, its caller (BoardConnection's loop) goes on.
        val j = try {
            withTimeoutOrNull(helloTimeoutMs) { h.await() }
        } catch (e: IOException) {
            return null
        } ?: run { close("no HELLO from the board"); return null }
        // One protocol, no other: the app and the board update together (Settings › Update). The
        // recovery image is frozen: its own protocol, whatever the main's is.
        val p = j.optInt("proto")
        val recovery = j.optString("image") == Mo.IMAGE_RECOVERY
        if (p != (if (recovery) Frames.RECOVERY_PROTO else Frames.PROTO)) {
            if (!recovery) foreign.value = this to Mo.hello(j)
            close("the board speaks link protocol $p, this app ${if (recovery) Frames.RECOVERY_PROTO else Frames.PROTO}: update both")
            return null
        }
        foreign.value = null
        val n = j.optInt("chans", 1).coerceIn(1, 8)
        chans = Array(n) { Chan(it) }
        chans.forEach { free.trySend(it) }
        synchronized(jobs) {
            if (done.get()) return null
            jobs += scope.launch { pingLoop() }
            jobs += scope.launch { idleLoop() }
        }
        hello = j
        val lw = j.optInt("lw")
        if (lw <= 0) lastWords.complete("")
        mo.value = MoUp(this, Mo.hello(j), lastWords)
        if (done.get()) mo.value?.let { if (it.session === this) mo.compareAndSet(it, null) }   // closed meanwhile
        return j
    }

    /** The music's level and bands (Frames.BEAT), no answer; false when not written. */
    fun beat(p: ByteArray): Boolean = up && send(Frames.BEAT, Frames.FIN, 0, p)

    /** End the session: the pipe closes, everything waiting fails. Idempotent. */
    fun close(why: String) {
        if (!done.compareAndSet(false, true)) return
        synchronized(jobs) { jobs.forEach { it.cancel() }; jobs.clear() }
        pipe.close()
        free.close()
        for (ch in chans) synchronized(ch) { ch.waiter?.completeExceptionally(IOException(why)); ch.waiter = null }
        // Not cancel(): a cancelled wait throws CancellationException out of open(), which ends
        // the caller's coroutine (the connection loop stopped for good, BACKLOG 2026-12-14).
        helloWait?.completeExceptionally(IOException(why))
        netJob?.wake { cancel = true }
        for (c in calls.values) c.done.completeExceptionally(IOException(why))
        calls.clear()
        lastWords.completeExceptionally(IOException(why))
        mo.value?.let { if (it.session === this) mo.compareAndSet(it, null) }
        ended(why)
    }

    // ---- frames ---------------------------------------------------------------

    private fun send(type: Int, flags: Int, chan: Int, p: ByteArray = ByteArray(0), off: Int = 0, len: Int = p.size): Boolean {
        if (done.get()) return false
        val f = Frames.encode(type, flags, chan, p, off, len)
        val ok = synchronized(writeLock) { pipe.write(f) }
        if (ok) stats.update { it.copy(txFrames = it.txFrames + 1) }
        return ok
    }

    private fun feed(b: ByteArray, n: Int) {
        parser.feed(b, n) { onFrame(it) }
        if (parser.bad != stats.value.bad) stats.update { it.copy(bad = parser.bad) }
    }

    private suspend fun pingLoop() {
        while (scope.isActive) {
            delay(Frames.Times.PING_MS)
            if (System.nanoTime() / 1_000_000 - lastRx > Frames.Times.DEAD_MS) {
                close("no answer from the board")
                return
            }
            if (!withContext(Dispatchers.IO) { send(Frames.PING, Frames.FIN, 0) }) {
                close("write")
                return
            }
        }
    }

    // Our own idle close at 10 s, before the board's at 15 s: its timeout can
    // then never meet a request we just sent on that channel.
    private suspend fun idleLoop() {
        while (scope.isActive) {
            delay(2000)
            val now = SystemClock.elapsedRealtime()
            for (ch in chans) {
                val close = synchronized(ch) {
                    (ch.open && ch.waiter == null && now - ch.lastUse > Frames.Times.IDLE_MS).also { if (it) ch.open = false }
                }
                if (close) withContext(Dispatchers.IO) { send(Frames.HTTP_CLOSE, Frames.FIN, Frames.httpChan(ch.n, ch.id)) }
            }
        }
    }

    private fun onFrame(f: Frames.Frame) {
        lastRx = System.nanoTime() / 1_000_000
        stats.update { it.copy(rxFrames = it.rxFrames + 1) }
        when (f.type) {
            Frames.HELLO_ACK -> {
                helloWait?.complete(Mo.helloJson(f.payload))
            }
            Frames.HTTP_RESP -> {
                val ch = chans.getOrNull(f.chan and 0xF) ?: return
                synchronized(ch) {
                    if (f.chan ushr 4 != ch.id) return   // a late frame of a request given up on
                    val w = ch.waiter ?: return       // a close of an idle socket
                    ch.buf.write(f.payload)
                    try {
                        val r = HttpWire.parse(ch.buf.toByteArray(), ch.buf.size())
                        if (r != null) { w.complete(r); ch.waiter = null }
                        else if (f.fin && ch.buf.size() > 0) { w.completeExceptionally(IOException("closed")); ch.waiter = null; ch.open = false }
                    } catch (e: IllegalStateException) {
                        w.completeExceptionally(IOException("bad response"))
                        ch.waiter = null
                    }
                }
            }
            Frames.HTTP_FAIL -> chans.getOrNull(f.chan and 0xF)?.let { ch ->
                synchronized(ch) {
                    if (f.chan ushr 4 != ch.id) return
                    ch.open = false
                    ch.waiter?.completeExceptionally(IOException(String(f.payload)))
                    ch.waiter = null
                }
            }
            Frames.LAST_WORDS -> {
                if (lastWords.isCompleted) return
                // `chan` is the frame's index (§3): a frame the parser dropped is a hole, said in the text.
                if (f.chan != lwNext) lwBuf.write("\n[last words: ${f.chan - lwNext} frame(s) lost here]\n".toByteArray())
                lwNext = f.chan + 1
                lwBuf.write(f.payload)
                if (f.fin) lastWords.complete(String(lwBuf.toByteArray(), Charsets.UTF_8))
            }
            Frames.RESULT, Frames.RING_INFO, Frames.RING_DATA, Frames.BB_INFO, Frames.BB_DATA, Frames.DIAG_RESP -> {
                val c = calls[f.chan] ?: return       // a late answer to a request given up on
                try {
                    if (c.take(f)) c.done.complete(Unit)
                } catch (e: Exception) {
                    c.done.completeExceptionally(e)
                }
            }
            Frames.ELM_OUT -> if (!elmOut.tryEmit(f.payload)) elmLost.incrementAndGet()
            Frames.KNOB -> {
                val k = Mo.knobs(f.payload) ?: return
                knobOut.tryEmit(k)
            }
            Frames.CAN_FRAMES -> {
                val batch = Mo.canFrames(f.chan, f.payload) ?: return
                if (!canOut.tryEmit(batch)) canLost.incrementAndGet()
            }
            Frames.EVENT -> {
                val j = try { JSONObject(String(f.payload)) } catch (e: Exception) { return }
                events.tryEmit(j)
            }
            Frames.NET_REQ -> {
                val head = try { JSONObject(String(f.payload)) } catch (e: Exception) { return }
                netBody.reset()
                netHead = head
                netId = f.chan
                if (f.fin) netStart(f.chan, head, null)
            }
            Frames.NET_BODY -> {
                val h = netHead ?: return
                if (f.chan != netId) return
                netBody.write(f.payload)
                if (f.fin) netStart(f.chan, h, netBody.toByteArray())
            }
            Frames.NET_ACK -> {
                val j = netJob ?: return
                if (j.id != f.chan || f.payload.size < 4) return
                val p = f.payload
                val v = (p[0].toLong() and 0xFF) or ((p[1].toLong() and 0xFF) shl 8) or
                    ((p[2].toLong() and 0xFF) shl 16) or ((p[3].toLong() and 0xFF) shl 24)
                j.wake { acked = v }
            }
            Frames.NET_CANCEL -> {
                val j = netJob ?: return
                if (j.id == f.chan) j.wake { cancel = true }
            }
            else -> {}   // PONG; or a board newer than us: ignored
        }
    }

    // ---- protocol 3 requests (docs/design/mo-protocol-2.0.md) ------------------

    private class Call(val take: (Frames.Frame) -> Boolean) {
        val done = CompletableDeferred<Unit>()
    }
    private val canOut = MutableSharedFlow<Mo.CanBatch>(extraBufferCapacity = CAN_BUFFER)
    private val canLost = java.util.concurrent.atomic.AtomicLong(0)
    /** The live CAN stream's batches (CAN_FRAMES, §7 of mo-protocol-2.0.md) while CAN_START holds. */
    val can: SharedFlow<Mo.CanBatch> = canOut
    /** Batches this app could not take (its own queue full, [CAN_BUFFER]): a hole the board's `dropped` does not see. */
    val canAppLost: Long get() = canLost.get()

    private val knobOut = MutableSharedFlow<List<Mo.KnobEv>>(extraBufferCapacity = 32)
    /** The knobs' events (KNOB, §14), a frame's records at a time: the board has already acted on them. */
    val knobs: SharedFlow<List<Mo.KnobEv>> = knobOut

    private val elmOut = MutableSharedFlow<ByteArray>(extraBufferCapacity = ELM_BUFFER)
    private val elmLost = java.util.concurrent.atomic.AtomicLong(0)
    /** The ELM channel's text (ELM_OUT, §11), frame by frame, while an ELM session is open. */
    val elm: SharedFlow<ByteArray> = elmOut
    /** ELM_OUT frames this app could not take (its queue full). */
    val elmAppLost: Long get() = elmLost.get()

    private val calls = ConcurrentHashMap<Int, Call>()
    private val nextChan = AtomicInteger(0)
    private val lastWords = CompletableDeferred<String>()
    private val lwBuf = ByteArrayOutputStream()
    private var lwNext = 0

    /**
     * One request of protocol 3: [payload] as a [type] frame on a fresh `chan` (1..65535,
     * §2), then every reply frame on that chan (RESULT, RING_INFO/DATA, BB_INFO/DATA,
     * DIAG_RESP) to [take] on the pipe's thread, until it returns true. Throws [Mo.TimedOut]
     * after [timeoutMs] without the end, IOException on no link, a failed write or the session's end;
     * an exception from [take] ends the call with it.
     */
    suspend fun call(type: Int, payload: ByteArray, timeoutMs: Long, take: (Frames.Frame) -> Boolean) =
        begin(type, payload, timeoutMs, take).await()

    /**
     * [call] in two halves: the frame is WRITTEN when this returns (so requests begun one after
     * the other from one coroutine reach the board in that order, which concurrent [call]s do
     * not promise: each writes from its own IO thread), and [Pending.await] waits for the end,
     * [timeoutMs] counted from the write. A [Pending] not awaited must be [Pending.cancel]led.
     */
    suspend fun begin(type: Int, payload: ByteArray, timeoutMs: Long, take: (Frames.Frame) -> Boolean): Pending {
        if (!up) throw IOException("no link")
        val chan = nextChan.updateAndGet { it % 65535 + 1 }
        val c = Call(take)
        calls[chan] = c
        try {
            if (!withContext(Dispatchers.IO) { send(type, Frames.FIN, chan, payload) }) throw IOException("write")
        } catch (e: Throwable) {
            calls.remove(chan)
            throw e
        }
        return Waiting(chan, c, System.nanoTime() / 1_000_000 + timeoutMs)
    }

    /** A request [begin] has written; its end is [await]ed (or it is [cancel]led). */
    interface Pending {
        suspend fun await()
        fun cancel()
    }

    private inner class Waiting(private val chan: Int, private val c: Call, private val deadlineMs: Long) : Pending {
        override suspend fun await() {
            try {
                withTimeout(maxOf(1L, deadlineMs - System.nanoTime() / 1_000_000)) { c.done.await() }
            } catch (e: TimeoutCancellationException) {
                throw Mo.TimedOut()
            } finally {
                calls.remove(chan)
            }
        }

        override fun cancel() { calls.remove(chan) }
    }

    /**
     * One protocol-3 frame that has no reply of its own (ELM_IN, §11) on a fresh `chan`, written
     * at once; false when not written (no session, a failed write). A RESULT the board may send
     * for it (`state` before ELM_OPEN) has no call to go to and is dropped.
     */
    fun post(type: Int, payload: ByteArray, off: Int = 0, len: Int = payload.size): Boolean {
        if (!up) return false
        val chan = nextChan.updateAndGet { it % 65535 + 1 }
        return send(type, Frames.FIN, chan, payload, off, len)
    }

    // ---- HTTP to the board ----------------------------------------------------

    /**
     * One request to the board's web server over the link. A GET whose
     * channel failed under it (a cut frame, a socket the board just closed) is
     * sent once more; a change never is.
     */
    suspend fun request(method: String, path: String, headers: Map<String, String> = emptyMap(),
                        body: ByteArray? = null, timeoutMs: Long = Frames.Times.REQUEST_MS): HttpWire.Response {
        try {
            return once(method, path, headers, body, timeoutMs)
        } catch (e: IOException) {
            if (method != "GET" || !up) throw e
            return once(method, path, headers, body, timeoutMs)
        }
    }

    private suspend fun once(method: String, path: String, headers: Map<String, String>,
                             body: ByteArray?, timeoutMs: Long): HttpWire.Response {
        if (!up) throw IOException("no link")
        val ch = withTimeoutOrNull(timeoutMs) { free.receiveCatching() }?.let { it.getOrNull() ?: throw IOException("closed") }
            ?: throw IOException("link busy")
        val d = CompletableDeferred<HttpWire.Response>()
        try {
            val id = nextId.updateAndGet { it % 4095 + 1 }
            synchronized(ch) {
                ch.id = id
                ch.buf.reset()
                ch.waiter = d
                ch.open = true
                ch.lastUse = SystemClock.elapsedRealtime()
            }
            stats.update { it.copy(requests = it.requests + 1) }
            val raw = HttpWire.request(method, path, headers, body)
            val sent = withContext(Dispatchers.IO) {
                var at = 0
                var ok = true
                while (ok && at < raw.size) {
                    val n = minOf(Frames.MAX_PAYLOAD, raw.size - at)
                    ok = send(Frames.HTTP_REQ, if (at + n >= raw.size) Frames.FIN else 0, Frames.httpChan(ch.n, id), raw, at, n)
                    at += n
                }
                ok
            }
            if (!sent) throw IOException("write")
            return withTimeout(timeoutMs) { d.await() }
        } catch (e: TimeoutCancellationException) {
            dropChan(ch)
            countFail("timeout")
            throw IOException("timeout")
        } catch (e: IOException) {
            dropChan(ch)
            countFail(e.message ?: "io")
            throw e
        } finally {
            synchronized(ch) {
                ch.waiter = null
                ch.lastUse = SystemClock.elapsedRealtime()
            }
            free.trySend(ch)
        }
    }

    // A channel that failed: the board drops its socket, the next request opens a new one.
    private suspend fun dropChan(ch: Chan) {
        val id = synchronized(ch) { ch.open = false; ch.id }
        withContext(Dispatchers.IO) { send(Frames.HTTP_CLOSE, Frames.FIN, Frames.httpChan(ch.n, id)) }
    }

    private fun countFail(why: String) = stats.update { it.copy(failures = it.failures + 1, lastError = why) }

    // ---- the board's internet through this app --------------------------------
    // The board composes its GitHub requests (src/net/GhOta.cpp, LogPush.cpp)
    // as over WiFi; here they are carried out on the head unit's network. Only
    // the hosts in BuildConfig.NET_HOSTS (the board's GhRelease::trustedUrl).
    // The body goes out no faster than the board's NET_ACK credit allows,
    // whatever the pipe's speed (USB 100 kB/s, BLE a tenth of that).

    private class NetJob(val id: Int) {
        private val lock = ReentrantLock()
        private val moved = lock.newCondition()
        var acked = 0L
        var cancel = false

        /** Change the credit or cancel, and wake the sender. */
        fun wake(f: NetJob.() -> Unit) = lock.locked { f(); moved.signalAll() }

        /** Wait until `n` more bytes fit the board's credit; false when cancelled. */
        fun room(sent: Long, n: Int): Boolean = lock.locked {
            val until = SystemClock.elapsedRealtime() + 30_000
            while (!cancel && sent + n - acked > Frames.NET_WINDOW) {
                val left = until - SystemClock.elapsedRealtime()
                if (left <= 0) throw IOException("stalled")
                moved.await(left, TimeUnit.MILLISECONDS)
            }
            !cancel
        }

        val cancelled: Boolean get() = lock.locked { cancel }
    }
    @Volatile private var netJob: NetJob? = null
    private var netHead: JSONObject? = null
    private var netId = -1
    private val netBody = ByteArrayOutputStream()

    private fun netStart(id: Int, head: JSONObject, body: ByteArray?) {
        netHead = null
        netJob?.wake { cancel = true }
        val job = NetJob(id)
        netJob = job
        stats.update { it.copy(netRequests = it.netRequests + 1) }
        scope.launch(Dispatchers.IO) { netRun(job, head, body) }
    }

    private fun netFail(job: NetJob, why: String) {
        send(Frames.NET_FAIL, Frames.FIN, job.id, why.take(36).toByteArray())
    }

    private fun netRun(job: NetJob, head: JSONObject, body: ByteArray?) {
        var c: HttpsURLConnection? = null
        try {
            val url = URL(head.getString("url"))
            if (url.protocol != "https" || url.host !in BuildConfig.NET_HOSTS) return netFail(job, "host")
            c = url.openConnection() as HttpsURLConnection
            c.requestMethod = head.optString("m", "GET")
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = true
            // The length the board checks (an image against its release) is the one on the wire.
            c.setRequestProperty("Accept-Encoding", "identity")
            head.optJSONObject("h")?.let { h -> for (k in h.keys()) c.setRequestProperty(k, h.getString(k)) }
            if (body != null && body.isNotEmpty()) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val final = c.url
            if (final.host !in BuildConfig.NET_HOSTS) return netFail(job, "host")
            val len = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            send(Frames.NET_HEAD, Frames.FIN, job.id,
                JSONObject().put("status", code).put("len", len).put("url", final.toString()).toString().toByteArray())
            val input = if (code >= 400) c.errorStream else c.inputStream
            var sent = 0L
            val buf = ByteArray(Frames.MAX_PAYLOAD)
            input?.use { inp ->
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    if (!job.room(sent, n)) return
                    if (!send(Frames.NET_DATA, 0, job.id, buf, 0, n)) return
                    sent += n
                }
            }
            send(Frames.NET_DATA, Frames.FIN, job.id)
        } catch (e: Exception) {
            if (!job.cancelled) netFail(job, (e.javaClass.simpleName + " " + (e.message ?: "")).trim())
        } finally {
            c?.disconnect()
        }
    }

}
