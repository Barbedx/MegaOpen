package ua.megaopen.companion.car.gfx

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.board.BoardConnection
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * «Тест графіки» to the cloud: the report and a few pictures (one per preset, JPEG, [JpegFit])
 * go to the board's `PUT /api/cloud/upload?path=gfx/<stamp>/<name>` (the body: the file in
 * base64), and the board puts them on GitHub with its own token, in its folder, as it does its
 * logs (`<repo>/mo-XXXX/gfx/<stamp>/…`, src/net/Cloud.h `UP_*`). The app never talks to GitHub.
 *
 * The files wait in `filesDir/gfx-upload/<path>`, their list in SharedPreferences `gfx_upload`
 * ([Queue]); a file leaves the list when the board takes it (202). Without a board, with the
 * board's «logs» switch off or no token, the list waits: a new way in to the board, a new run, or
 * [RETRY_MS] tries again. [state] says how far it got, or why it waits.
 */
class GfxUpload(
    ctx: Context,
    private val scope: CoroutineScope,
    private val connection: BoardConnection,
    private val say: (String) -> Unit,
) {
    /** Why the list waits (null: it does not, or it is being sent). */
    enum class Why { NoBoard, LogsOff, NoToken, BoardBusy, OldBoard, Error }

    /** [sent] of the last run's files so far, [pending] still waiting, [why], [code] the board's HTTP status for [Why.Error]. */
    data class State(val stamp: String = "", val sent: Int = 0, val pending: Int = 0, val why: Why? = null, val code: Int = 0)

    private val dir = File(ctx.applicationContext.filesDir, "gfx-upload")
    private val prefs = ctx.applicationContext.getSharedPreferences("gfx_upload", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    private val _state = MutableStateFlow(
        State(prefs.getString("stamp", "") ?: "", prefs.getInt("sent", 0), Queue.decode(prefs.getString("pending", "") ?: "").size))
    val state: StateFlow<State> = _state

    fun start() {
        scope.launch {
            connection.board.collectLatest { b ->
                if (b == null) {
                    if (_state.value.pending > 0) _state.value = _state.value.copy(why = Why.NoBoard)
                    return@collectLatest
                }
                while (true) {
                    val waitMs = drain(b)
                    withTimeoutOrNull(waitMs) { kicks.receive() }
                }
            }
        }
    }

    /**
     * A finished run: [report] (its JSON text) and [pictures] (name → bitmap, one per preset)
     * go on the list, written in the app's files first; the board gets them at once if it is
     * there. Returns at once; the work is in the app's scope.
     */
    fun add(stamp: String, report: String, pictures: List<Pair<String, Bitmap>>) {
        scope.launch {
            val files = withContext(Dispatchers.Default) {
                val out = ArrayList<Pair<String, ByteArray>>()
                val json = report.toByteArray(Charsets.UTF_8)
                if (json.size <= JpegFit.MAX_BYTES) out += Queue.path(stamp, REPORT) to json
                else note("gfx test: upload: the report is ${json.size} B, over ${JpegFit.MAX_BYTES}: not sent")
                for ((name, bmp) in pictures) {
                    val jpg = JpegFit.fit(bmp.width, bmp.height) { w, h, q -> jpeg(bmp, w, h, q) }
                    if (jpg != null) out += Queue.path(stamp, name) to jpg
                    else note("gfx test: upload: $name does not fit ${JpegFit.MAX_BYTES} B: not sent")
                }
                out
            }
            lock.withLock {
                withContext(Dispatchers.IO) {
                    for ((path, bytes) in files) File(dir, path).apply { parentFile?.mkdirs() }.writeBytes(bytes)
                }
                val (kept, dropped) = Queue.add(pending(), files.map { it.first }, Queue.MAX)
                withContext(Dispatchers.IO) { for (p in dropped) File(dir, p).delete() }
                keep(kept)
                prefs.edit { putString("stamp", stamp); putInt("sent", 0) }
                _state.value = State(stamp, 0, kept.size, if (connection.board.value == null) Why.NoBoard else null)
                note("gfx test: upload: $stamp queued ${files.size} file(s) (${files.sumOf { it.second.size }} B)" +
                    (if (dropped.isEmpty()) "" else ", ${dropped.size} older dropped") + ", ${kept.size} waiting")
            }
            kicks.trySend(Unit)
        }
    }

    /** Sends the list to [b] until it is empty or the board says wait; the wait before the next try. */
    private suspend fun drain(b: Board): Long = lock.withLock { drainLocked(b) }

    private suspend fun drainLocked(b: Board): Long {
        while (true) {
            val list = pending()
            if (list.isEmpty()) { _state.value = _state.value.copy(pending = 0, why = null, code = 0); return IDLE_MS }
            val path = list.first()
            val file = File(dir, path)
            val bytes = withContext(Dispatchers.IO) { if (file.isFile) file.readBytes() else null }
            if (bytes == null) { done(path, sent = false); continue }
            val (code, text) = try {
                val body = Base64.encode(bytes, Base64.NO_WRAP)
                val r = b.request("PUT", "/api/cloud/upload?path=$path",
                    mapOf("X-MegaOpen" to "1", "Content-Type" to "text/plain"), body, UPLOAD_MS)
                r.code to r.text().trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                -1 to (e.message ?: e.javaClass.simpleName)
            }
            when (val o = Queue.outcome(code, text)) {
                Queue.Outcome.Done -> {
                    done(path, sent = true)
                    note("gfx test: upload $path: ${bytes.size} B taken by the board")
                }
                Queue.Outcome.Drop -> {
                    done(path, sent = false)
                    note("gfx test: upload $path: the board refused it ($code $text): dropped")
                }
                is Queue.Outcome.Wait -> {
                    // one line per reason, not one a minute while it lasts
                    if (o.why != _state.value.why || code != _state.value.code)
                        note("gfx test: upload $path: waiting, ${o.why} ($code ${text.take(40)}), ${list.size} file(s)")
                    _state.value = _state.value.copy(pending = list.size, why = o.why, code = code)
                    return RETRY_MS
                }
            }
        }
    }

    private suspend fun done(path: String, sent: Boolean) {
        withContext(Dispatchers.IO) {
            File(dir, path).delete()
            File(dir, path).parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete()
        }
        val rest = pending().filter { it != path }
        keep(rest)
        val stamp = _state.value.stamp
        val n = _state.value.sent + if (sent && Queue.stampOf(path) == stamp) 1 else 0
        prefs.edit { putInt("sent", n) }
        _state.value = _state.value.copy(sent = n, pending = rest.size, why = null, code = 0)
    }

    private fun pending(): List<String> = Queue.decode(prefs.getString("pending", "") ?: "")
    private fun keep(l: List<String>) = prefs.edit { putString("pending", Queue.encode(l)) }

    private fun note(line: String) {
        Log.i(TAG, line)
        say(line)
    }

    private fun jpeg(bmp: Bitmap, w: Int, h: Int, q: Int): ByteArray {
        val s = if (w == bmp.width && h == bmp.height) bmp else Bitmap.createScaledBitmap(bmp, w, h, true)
        val out = ByteArrayOutputStream()
        s.compress(Bitmap.CompressFormat.JPEG, q, out)
        if (s !== bmp) s.recycle()
        return out.toByteArray()
    }

    /** The list and the board's answers. Pure. */
    object Queue {
        /** Files waiting at most: about three runs; the oldest go first. */
        const val MAX = 15

        fun decode(s: String): List<String> = s.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        fun encode(l: List<String>): String = l.joinToString("\n")

        /** The board's path for [name] of the run [stamp] (src/net/Cloud.h `upPathCheck`: [A-Za-z0-9_.-] only). */
        fun path(stamp: String, name: String): String = "gfx/${safe(stamp)}/${safe(name)}"
        private fun safe(s: String): String =
            s.map { if (it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' || it == '.') it else '_' }
                .joinToString("").trimStart('.').ifEmpty { "_" }
        fun stampOf(path: String): String = path.split('/').getOrElse(1) { "" }

        /** [list] + [new] (a path already there is not doubled), the oldest dropped past [max]: (kept, dropped). */
        fun add(list: List<String>, new: List<String>, max: Int): Pair<List<String>, List<String>> {
            val all = list + new.filter { it !in list }
            val cut = (all.size - max).coerceAtLeast(0)
            return all.drop(cut) to all.take(cut)
        }

        sealed interface Outcome {
            data object Done : Outcome
            /** The board will never take this file (a bad path or size): off the list. */
            data object Drop : Outcome
            data class Wait(val why: Why) : Outcome
        }

        /** The board's answer to one PUT: [code] -1 when there was none. */
        fun outcome(code: Int, text: String): Outcome = when {
            code == 202 -> Outcome.Done
            code == 409 && text == "cl_up_off" -> Outcome.Wait(Why.LogsOff)
            code == 409 && text == "cl_up_token" -> Outcome.Wait(Why.NoToken)
            code == 503 -> Outcome.Wait(Why.BoardBusy)
            code == 404 -> Outcome.Wait(Why.OldBoard)            // a firmware without the route
            code == 400 && text.startsWith("cl_up_") -> Outcome.Drop
            code == 413 -> Outcome.Drop
            code < 0 -> Outcome.Wait(Why.NoBoard)                // the link went away mid-request
            else -> Outcome.Wait(Why.Error)
        }
    }

    /** A picture small enough for the board: JPEG, at most [MAX_BYTES]. Pure but for the encoder. */
    object JpegFit {
        /** The board's `Cloud::UP_FILE_MAX`: its base64 is the web server's 64 kB body cap. */
        const val MAX_BYTES = 48 * 1024

        /** Width and quality, tried in turn until a picture fits. */
        val LADDER = listOf(640 to 75, 640 to 60, 480 to 60, 480 to 45, 360 to 40)

        /** [w]×[h] scaled to [maxW] wide, the aspect kept, never up, at least 1×1. */
        fun size(w: Int, h: Int, maxW: Int): Pair<Int, Int> {
            if (w <= 0 || h <= 0) return 1 to 1
            if (w <= maxW) return w to h
            return maxW to (h.toLong() * maxW / w).toInt().coerceAtLeast(1)
        }

        /** The first step of [LADDER] whose [encode] (width, height, quality) is at most [max] bytes; null when none. */
        fun fit(w: Int, h: Int, max: Int = MAX_BYTES, encode: (Int, Int, Int) -> ByteArray): ByteArray? {
            val tried = HashSet<Triple<Int, Int, Int>>()
            for ((maxW, q) in LADDER) {
                val s = size(w, h, maxW)
                if (!tried.add(Triple(s.first, s.second, q))) continue   // a small picture: the same step again
                val b = encode(s.first, s.second, q)
                if (b.size <= max) return b
            }
            return null
        }
    }

    companion object {
        private const val TAG = "MegaOpen"
        const val REPORT = "gfx-report.json"
        /** One file over BLE: 64 kB at a few kB/s. */
        const val UPLOAD_MS = 90_000L
        /** The board said wait: try again after this, or at the next run or way in. */
        const val RETRY_MS = 60_000L
        /** Nothing to send: only a new run (a kick) or a new way in starts a pass. */
        const val IDLE_MS = 3_600_000L
    }
}
