package ua.megaopen.companion.map

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ua.megaopen.companion.BuildConfig
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * The street map's one file on this head unit (docs/design/street-map.md): Mazowieckie as a
 * PMTiles archive, not in the APK. It comes once, by the button on Settings › «Карта»: from our
 * GitHub release (a broken download goes on where it stopped, the whole is checked by SHA-256), or
 * from a file the user picks (a USB stick). From then on the map asks no network at all.
 */
class MapFile(private val ctx: Context, private val scope: CoroutineScope, private val say: (String) -> Unit) {
    sealed interface State {
        data object None : State
        /** [pct] of the download or the copy; [Fault.STOPPED] part of it is kept. */
        data class Working(val pct: Int) : State
        data class Ready(val file: File, val bytes: Long) : State
        data class Failed(val fault: Fault) : State
    }

    enum class Fault { NO_ROOM, NETWORK, NOT_PUBLISHED, BROKEN, NOT_A_MAP }

    private val dir = File(ctx.noBackupFilesDir, "map")
    private val file = File(dir, "map.pmtiles")
    private val part = File(dir, "map.part")
    private val _state = MutableStateFlow(now())
    val state: StateFlow<State> = _state
    private var job: Job? = null

    private fun now(): State = if (file.exists()) State.Ready(file, file.length()) else State.None

    fun download() = run("download") {
        if (part.length() > SIZE) part.delete()
        room(SIZE - part.length())
        if (part.length() < SIZE) fetch()
        if (sha(part) != SHA256) { part.delete(); throw Bad(Fault.BROKEN) }
    }

    fun import(uri: Uri) = run("file") {
        part.delete()
        val total = ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
        if (total > 0) room(total)
        val inp = ctx.contentResolver.openInputStream(uri) ?: throw Bad(Fault.NOT_A_MAP)
        try {
            inp.use { copy(it, 0, total) }
            if (!isMap(part)) throw Bad(Fault.NOT_A_MAP)
        } catch (e: Exception) { part.delete(); throw e }
    }

    fun stop() { job?.cancel() }

    fun delete() {
        if (job?.isActive == true) return
        part.delete(); file.delete()
        say("map: file deleted")
        _state.value = now()
    }

    private class Bad(val fault: Fault) : IOException(fault.name)

    private fun run(how: String, get: suspend CoroutineScope.() -> Unit) {
        if (job?.isActive == true) return
        _state.value = State.Working(0)
        job = scope.launch(Dispatchers.IO) {
            try {
                dir.mkdirs()
                get()
                // over the old one: a map that is open goes on reading the file it opened
                if (!part.renameTo(file)) throw IOException("rename")
                say("map: $how done, ${file.length() / 1_000_000} MB")
                _state.value = now()
            } catch (e: kotlinx.coroutines.CancellationException) {
                say("map: $how stopped")
                _state.value = now()
            } catch (e: Exception) {
                say("map: $how failed: ${e.javaClass.simpleName} ${e.message ?: ""}".trim())
                _state.value = State.Failed((e as? Bad)?.fault ?: Fault.NETWORK)
            }
        }
    }

    private fun room(bytes: Long) { if (dir.usableSpace < bytes + SPARE) throw Bad(Fault.NO_ROOM) }

    private fun CoroutineScope.fetch() {
        val c = URL(MAP_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "MegaOpen-Companion/" + BuildConfig.VERSION_NAME)
        val from = part.length()
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        try {
            when (c.responseCode) {
                200 -> { part.delete(); copy(c.inputStream, 0, SIZE) }
                206 -> copy(c.inputStream, from, SIZE)
                404 -> throw Bad(Fault.NOT_PUBLISHED)
                else -> throw IOException("GitHub said ${c.responseCode}")
            }
        } finally {
            c.disconnect()
        }
    }

    private fun CoroutineScope.copy(inp: InputStream, from: Long, total: Long) {
        java.io.FileOutputStream(part, from > 0).use { out ->
            val buf = ByteArray(64 * 1024)
            var got = from
            while (true) {
                if (!isActive) throw kotlinx.coroutines.CancellationException()
                val n = inp.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                got += n
                val pct = if (total > 0) (got * 100 / total).toInt().coerceIn(0, 100) else 0
                if ((_state.value as? State.Working)?.pct != pct) _state.value = State.Working(pct)
            }
        }
    }

    private fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { inp ->
            val buf = ByteArray(256 * 1024)
            while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** OpenStreetMap of 2026-12-14; built by tools/map_pack.py. A newer file is a new name, size and hash here. */
        const val NAME = "megaopen-map-mazowieckie-20261214.pmtiles"
        const val MAP_URL = "https://github.com/${BuildConfig.RELEASES_REPO}/releases/download/map-20261214/$NAME"
        const val SIZE = 143122721L
        const val SHA256 = "373bca7c6bd1a167e3f730cfaeafb5ffd94a1516b0966eb97d85b3ecfc3ab9b8"
        private const val SPARE = 50_000_000L

        /** A PMTiles 3 archive of gzipped vector tiles, by its header. */
        fun isMap(f: File): Boolean {
            if (f.length() < 127) return false
            val h = ByteArray(127)
            java.io.DataInputStream(f.inputStream()).use { it.readFully(h) }
            val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            val data = b.getLong(56) + b.getLong(64)
            return String(h, 0, 7, Charsets.US_ASCII) == "PMTiles" && h[7].toInt() == 3 &&
                h[98].toInt() == 2 && h[99].toInt() == 1 && data in 127..f.length()
        }
    }
}
