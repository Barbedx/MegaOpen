package ua.megaopen.companion.cloud

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Files on their way to GitHub, kept in the app's storage first (`filesDir/cloud-out/<cat>/<device>/<rel>`):
 * what the board hands over (its rings, its blackbox, its last words) is written here and only
 * then acked to the board, so a car with no network loses nothing the app took. The tree is the
 * queue: oldest file first, one at a time through [Cloud.put]; a file leaves when GitHub took it
 * or will never take it. A file added again under the same name replaces the waiting one (the
 * newest log segment, read again as it grows). Past [capBytes] the oldest go, counted in [lost].
 */
class Outbox(private val root: File, private val scope: CoroutineScope, private val cloud: Cloud,
             private val say: (String) -> Unit, private val capBytes: Long = CAP_BYTES) {
    /** One category's queue: files and bytes waiting. */
    data class Pending(val files: Int = 0, val bytes: Long = 0)

    private val lock = Mutex()
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    private val _pending = MutableStateFlow<Map<Cloud.Cat, Pending>>(emptyMap())
    val pending: StateFlow<Map<Cloud.Cat, Pending>> = _pending
    private val _lost = MutableStateFlow(0L)
    /** Bytes dropped for room since the app started. */
    val lost: StateFlow<Long> = _lost

    fun start() {
        scope.launch(Dispatchers.IO) { count() }
        scope.launch {
            // a switch, the token or the folder changed: the files that waited for it go now
            cloud.state.map { it.config }.distinctUntilChanged().drop(1).collect { kick() }
        }
        scope.launch {
            while (true) {
                val wait = drain()
                withTimeoutOrNull(wait) { kicks.receive() }
            }
        }
    }

    fun kick() { kicks.trySend(Unit) }

    /**
     * Keep [bytes] for `<device>/<rel>` on GitHub (atomically: a crash leaves the old file or the
     * new one). The board's folder goes with the file: a file of one board never lands in another's.
     * [device] "" (the app's own files before any board was met): the folder of the board met by
     * the time it is sent.
     */
    suspend fun add(cat: Cloud.Cat, device: String, rel: String, bytes: ByteArray) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                val f = file(cat, "${device.ifEmpty { ANY }}/$rel")
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
                trim()
                count()
            }
        }
        kick()
    }

    private fun file(cat: Cloud.Cat, rel: String) = File(File(root, cat.id), safe(rel))

    private fun all(): List<Item> = Cloud.Cat.entries.flatMap { c ->
        val d = File(root, c.id)
        d.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }
            .map { Item(c, it.relativeTo(d).invariantSeparatorsPath, it.length(), it.lastModified()) }.toList()
    }

    private fun count() {
        _pending.value = all().groupBy { it.cat }.mapValues { (_, l) -> Pending(l.size, l.sumOf { it.size }) }
    }

    private fun trim() {
        for (it in over(all(), capBytes)) {
            file(it.cat, it.rel).delete()
            _lost.value += it.size
            say("cloud: ${it.cat.id}/${it.rel} (${it.size} B) dropped for room, not sent")
        }
    }

    /** Sends the oldest files until none is left or GitHub says wait; the wait before the next pass. */
    private suspend fun drain(): Long {
        while (true) {
            // positions (the GPS rows, the maps, the car's page) only into a repository GitHub says is private
            val anyPos = lock.withLock { withContext(Dispatchers.IO) { all().any { positions(it.rel) && cloud.gate(it.cat, folder(it)) == null } } }
            val checked = cloud.config.repo
            val private = if (anyPos) cloud.repoPrivate() else true
            if (anyPos) tellPrivacy(private)
            val (item, bytes) = lock.withLock {
                withContext(Dispatchers.IO) {
                    var ready = all().filter { cloud.gate(it.cat, folder(it)) == null }
                    if (private != true) {
                        val pos = ready.filter { positions(it.rel) }
                        // public: never; GitHub did not say: they wait for the next pass
                        // dropped only on GitHub's own "public" for the repository still set (not one changed meanwhile)
                        if (private == false && pos.isNotEmpty() && cloud.config.repo == checked) {
                            for (p in pos) file(p.cat, p.rel).delete()
                            count()
                            say("cloud: dropped ${pos.size} file(s) with positions (${pos.joinToString(", ") { it.rel.substringAfterLast('/') }.take(160)}): " +
                                "${cloud.config.repo} is public, they go only to a private one")
                        }
                        ready = ready - pos.toSet()
                    }
                    val it = oldest(ready) ?: return@withContext null
                    it to file(it.cat, it.rel).readBytes()
                }
            } ?: return IDLE_MS
            when (val o = cloud.put(item.cat, item.rel.substringAfter('/'), bytes, folder(item))) {
                is GitHub.Outcome.Done, is GitHub.Outcome.Drop -> {
                    lock.withLock {
                        withContext(Dispatchers.IO) {
                            // replaced meanwhile (a newer copy of a growing segment): that one goes next
                            val f = file(item.cat, item.rel)
                            if (f.lastModified() == item.mtime && f.length() == item.size) f.delete()
                            count()
                        }
                    }
                    if (o is GitHub.Outcome.Drop) say("cloud: ${item.cat.id}/${item.rel} refused by GitHub (${o.code} ${o.why}): dropped")
                }
                is GitHub.Outcome.Wait -> return if (o.why == Cloud.Why.Offline) OFFLINE_MS else RETRY_MS
            }
        }
    }

    private fun folder(it: Item) = if (it.device == ANY) cloud.config.device else it.device

    @Volatile private var privacySaid: Boolean? = true

    /** One line a change: the positions held (GitHub did not say) or dropped (a public repository). */
    private fun tellPrivacy(private: Boolean?) {
        if (private == privacySaid) return
        privacySaid = private
        say(when (private) {
            true -> "cloud: ${cloud.config.repo} is private: GPS rows, maps and the car's page go"
            false -> "cloud: ${cloud.config.repo} is public: GPS rows, maps and the car's page are not sent (dropped)"
            null -> "cloud: could not check that ${cloud.config.repo} is private: GPS rows, maps and the car's page wait"
        })
    }

    /** A file in the queue: [rel] is `<device>/<path>`. */
    data class Item(val cat: Cloud.Cat, val rel: String, val size: Long, val mtime: Long) {
        val device: String get() = rel.substringBefore('/', "")
    }

    companion object {
        const val CAP_BYTES = 256L * 1024 * 1024
        /** The folder of a file added before any board was met. */
        const val ANY = "_any"
        const val IDLE_MS = 10 * 60_000L
        const val RETRY_MS = 5 * 60_000L
        const val OFFLINE_MS = 60_000L

        /**
         * A file that tells where the car was (`<device>/<path>`): the GPS rows (gps/GpsTrack), the
         * drive's maps and the car's pages (latest/). Sent only to a private repository. Pure.
         */
        fun positions(rel: String): Boolean {
            val name = rel.substringAfterLast('/')
            return POSITIONS.matches(name) || name.endsWith(".geojson") || name == "LATEST.md" ||
                ("/trips/" in "/$rel" && name == "README.md")
        }
        private val POSITIONS = Regex("""gps-\d+\.csv""")

        /** The one to send first: the oldest, by time then name (segments of one second keep their order). Pure. */
        fun oldest(items: List<Item>): Item? = items.minWithOrNull(compareBy<Item>({ it.mtime }, { it.rel }))

        /** The ones to drop so the rest fit [cap]: oldest first. Pure. */
        fun over(items: List<Item>, cap: Long): List<Item> {
            var total = items.sumOf { it.size }
            val out = ArrayList<Item>()
            for (it in items.sortedWith(compareBy<Item>({ it.mtime }, { it.rel }))) {
                if (total <= cap) break
                out += it
                total -= it.size
            }
            return out
        }

        /** A path kept to [A-Za-z0-9_.-/], no "..", no leading "/". Pure. */
        fun safe(rel: String): String =
            rel.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("/") { seg ->
                seg.map { if (it.isLetterOrDigit() && it.code < 128 || it in "_.-") it else '_' }.joinToString("")
            }.ifEmpty { "_" }
    }
}
