package ua.megaopen.companion.car.gfx

import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.megaopen.companion.cloud.Cloud
import ua.megaopen.companion.cloud.Outbox
import java.io.ByteArrayOutputStream

/**
 * «Тест графіки» to the cloud: the report and pictures (one per preset or both per effect, JPEG, [JpegFit])
 * go into the app's [Outbox] as `gfx/<stamp>/<name>` in the board's folder
 * (`<repo>/mo-XXXX/gfx/<stamp>/…`); the Outbox takes them to GitHub with the app's token when
 * «Хмара» › «Тест графіки» is on and the network is there. [state] names the last run handed over;
 * how far its files got is the Outbox's ([Outbox.pending], [Cloud.state]).
 */
class GfxUpload(
    private val scope: CoroutineScope,
    private val outbox: Outbox,
    private val cloud: Cloud,
    private val say: (String) -> Unit,
) {
    /** The last run handed to the Outbox: its [stamp] and how many [files]. */
    data class State(val stamp: String = "", val files: Int = 0)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** Encode as we go so a test never holds a whole run of full-size pictures. */
    suspend fun encode(name: String, bmp: Bitmap): ByteArray? = withContext(Dispatchers.Default) {
        val jpg = JpegFit.fit(bmp.width, bmp.height) { w, h, q -> jpeg(bmp, w, h, q) }
        if (jpg == null) note("gfx test: upload: $name does not fit ${JpegFit.MAX_BYTES} B: not sent")
        jpg
    }

    /**
     * A run, finished or stopped: [report] (its JSON text) and [pictures] (name → JPEG) go
     * to the Outbox. Returns at once; the work is in the app's scope.
     */
    fun add(stamp: String, report: String, pictures: List<Pair<String, ByteArray>>) {
        scope.launch {
            val files = withContext(Dispatchers.Default) {
                val out = ArrayList<Pair<String, ByteArray>>()
                val json = report.toByteArray(Charsets.UTF_8)
                if (json.size <= JpegFit.MAX_BYTES) out += Queue.path(stamp, REPORT) to json
                else note("gfx test: upload: the report is ${json.size} B, over ${JpegFit.MAX_BYTES}: not sent")
                for ((name, jpg) in pictures) out += Queue.path(stamp, name) to jpg
                out
            }
            val device = cloud.config.device
            for ((path, bytes) in files) outbox.add(Cloud.Cat.Gfx, device, path, bytes)
            _state.value = State(stamp, files.size)
            note("gfx test: upload: $stamp, ${files.size} file(s) (${files.sumOf { it.second.size }} B) to the cloud's queue")
        }
    }

    internal fun note(line: String) {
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

    /** The files' names. Pure. */
    object Queue {
        /** The path of [name] of the run [stamp] in the board's folder ([A-Za-z0-9_.-] only). */
        fun path(stamp: String, name: String): String = "gfx/${safe(stamp)}/${safe(name)}"
        private fun safe(s: String): String =
            s.map { if (it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' || it == '.') it else '_' }
                .joinToString("").trimStart('.').ifEmpty { "_" }
        fun stampOf(path: String): String = path.split('/').getOrElse(1) { "" }
    }

    /** A picture small enough for one file: JPEG, at most [MAX_BYTES]. Pure but for the encoder. */
    object JpegFit {
        /** A picture of the test: its base64 stays under 64 kB. */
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
    }
}
