package ua.megaopen.companion.cloud

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The app's own log, to GitHub with or without a board (owner, 2026-12-15: in the car the board
 * on USB showed nothing and the app had never sent a line, so nobody could see why). Every line
 * the app says ([ua.megaopen.companion.board.BoardLog.say] and the USB, link, network and cloud
 * events [HuEvents] feeds in) goes to `filesDir/hu-log/<run>/log-NNN.txt` first, then through the
 * [Outbox] (category Logs, the same token and switch as the board's logs) to
 * `<repo>/<device>/<day>/<run>/log-NNN.txt`, [device] being this head unit's own folder
 * `hu-XXXXXX` ([deviceOf]), never a board's.
 *
 * One piece, one file, one commit: a [flush] hands over only the lines since the last one, as
 * the next numbered piece, and the next lines start a new one; nothing already sent is sent
 * again. A flush comes every [PERIOD_MS] while lines came, and sooner ([flushSoon]) at the start,
 * on a USB event and for a crash's lines (handed over at the next start), never twice within
 * [MIN_GAP_MS]; a piece that reaches [PART_MAX] is handed over at once. With no network the
 * pieces wait in the Outbox's files; the lines of a killed run wait in its folder here and are
 * handed over at the next start. Tokens, passwords, SSIDs, addresses and host names are cut
 * out of every line ([scrub]).
 */
class HuLog(private val dir: File, private val outbox: Outbox, val device: String,
            private val now: () -> Long = System::currentTimeMillis) {
    private val lines = Channel<String>(QUEUE, BufferOverflow.DROP_OLDEST)
    private val kicks = Channel<Long>(Channel.CONFLATED)
    private val lock = Mutex()
    private val runAt = now()
    /** This run's folder: local and on GitHub (under the day). */
    val run: String = runName(runAt)
    /** The piece being written; every earlier one went to the Outbox. */
    @Volatile private var part = 0
    private var size = 0L
    private var flushedAt = Long.MIN_VALUE / 2

    /** Queue one line (any thread, never blocks). */
    fun line(text: String) { lines.trySend(text) }

    /** A flush in [afterMs] (later kicks within it go with the same piece). */
    fun flushSoon(afterMs: Long = SOON_MS) { kicks.trySend(afterMs) }

    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            handOverOldRuns()
            for (l in lines) write(l)
        }
        scope.launch {
            while (true) {
                val after = withTimeoutOrNull(PERIOD_MS) { kicks.receive() }
                if (after != null) {
                    delay(after)
                    val wait = flushedAt + MIN_GAP_MS - now()
                    if (wait > 0) delay(wait)
                }
                flush()
            }
        }
    }

    /** One line into the piece; a piece at [PART_MAX] goes to the Outbox and the next one starts. */
    suspend fun write(text: String) = lock.withLock {
        val l = stamp(now()) + " " + scrub(text).replace('\n', ' ').take(LINE_MAX) + "\n"
        withContext(Dispatchers.IO) {
            val f = partFile(run, part)
            f.parentFile?.mkdirs()
            f.appendText(l)
            size += l.toByteArray().size
            if (size >= PART_MAX) handOver()
        }
    }

    /** The lines since the last flush to the Outbox, as the next piece; nothing when none came. */
    suspend fun flush() = lock.withLock { withContext(Dispatchers.IO) { handOver() } }

    private suspend fun handOver() {
        val f = partFile(run, part)
        if (!f.exists() || f.length() == 0L) return
        outbox.add(Cloud.Cat.Logs, device, remote(run, runAt, part), f.readBytes())
        f.delete()
        part++
        size = 0
        flushedAt = now()
    }

    /** What the runs before this one left (killed between two flushes): each piece to the Outbox, then gone here. */
    suspend fun handOverOldRuns() {
        val old = withContext(Dispatchers.IO) { dir.listFiles()?.filter { it.isDirectory && it.name != run }.orEmpty() }
        for (r in old.sortedBy { it.name }) {
            val at = runTime(r.name)
            val parts = withContext(Dispatchers.IO) { r.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") }.orEmpty() }
            for (p in parts.sortedBy { it.name }) {
                val n = p.name.removePrefix("log-").removeSuffix(".txt").toIntOrNull() ?: continue
                if (p.length() > 0) outbox.add(Cloud.Cat.Logs, device, remote(r.name, at, n), withContext(Dispatchers.IO) { p.readBytes() })
            }
            withContext(Dispatchers.IO) { r.deleteRecursively() }
        }
    }

    /**
     * The app is dying of [e]: written straight into this run's piece, no queue, no lock (the
     * process ends next). The next start hands it over first thing ([handOverOldRuns]).
     */
    fun crash(thread: String, e: Throwable) {
        try {
            val f = partFile(run, part)
            f.parentFile?.mkdirs()
            f.appendText(stamp(now()) + " CRASH in $thread: " + scrub(e.stackTraceToString()).lines().take(40).joinToString("\n    ") + "\n")
        } catch (_: Throwable) {
        }
    }

    private fun partFile(run: String, n: Int) = File(File(dir, run), partName(n))

    companion object {
        /** A piece is handed over here even before its flush. */
        const val PART_MAX = 256L * 1024
        const val LINE_MAX = 400
        /**
         * The routine flush while lines come (#467, owner 2026-12-17: "as soon as there is data";
         * 15 min lost a 14 min drive's log). One a minute: the board's CAN ring already takes a
         * commit every ~10 s (360 an hour) and GitHub refuses past 500 content writes an hour, so
         * this log and the GPS track at 60 each stay under it; at 30 s they would not.
         */
        const val PERIOD_MS = 60_000L
        /** No two flushes closer than this, whatever kicks them (a USB port that flaps). */
        const val MIN_GAP_MS = 30_000L
        const val SOON_MS = 8_000L
        private const val QUEUE = 2048

        /** This head unit's folder: `hu-` and 6 hex of the SHA-256 of its ANDROID_ID (the id itself stays here). Pure. */
        fun deviceOf(androidId: String): String {
            val h = MessageDigest.getInstance("SHA-256").digest(androidId.trim().lowercase().toByteArray())
            return "hu-" + h.take(3).joinToString("") { "%02x".format(it) }
        }

        private fun fmt(p: String) = SimpleDateFormat(p, Locale.ROOT).apply { timeZone = TimeZone.getDefault() }

        /** A run's folder name, its start in local time. Pure but for the zone. */
        fun runName(ms: Long): String = "run-" + fmt("yyyyMMdd-HHmmss").format(Date(ms))
        fun runTime(name: String): Long =
            try { fmt("yyyyMMdd-HHmmss").parse(name.removePrefix("run-"))?.time ?: 0L } catch (_: Exception) { 0L }

        fun partName(n: Int) = "log-%03d.txt".format(n)

        /** Where a piece goes under the device's folder: `<day>/<run>/log-NNN.txt`. */
        fun remote(run: String, runAt: Long, n: Int) = fmt("yyyy-MM-dd").format(Date(runAt)) + "/$run/" + partName(n)

        /** A line's time: the local date and time with its offset, to the millisecond. */
        fun stamp(ms: Long): String = fmt("yyyy-MM-dd HH:mm:ss.SSSZ").format(Date(ms))

        /** Addresses kept as they are: loopback and the board's own AP (CLAUDE.md, not anyone's network). */
        private val KEEP_IPS = setOf("127.0.0.1", "192.168.4.1", "0.0.0.0")
        /** GitHub's own hosts say nothing about the owner. */
        private val KEEP_HOSTS = setOf("api.github.com", "github.com", "objects.githubusercontent.com")

        private val SECRETS = listOf(
            Regex("""\bgh[pousr]_[A-Za-z0-9]{16,}"""),
            Regex("""\bgithub_pat_[A-Za-z0-9_]{16,}"""),
            Regex("""(?i)\b(bearer)(\s+)[^\s,;]+"""),
            Regex("""(?i)\b(token|authorization|pass|password|passwd|psk|secret|api_?key)(\s*[:=]\s*)[^\s,;]+"""),
            Regex("""(?i)\b(b?ssid)(\s*[:=]?\s*)("[^"]*"|[^\s,;]+)"""),
        )
        private val URL_HOST = Regex("""(?i)\b(https?|wss?|ftp)://([^/\s:?#]+)""")
        private val HOST_PORT = Regex("""(?i)\b((?:[a-z0-9-]+\.)+[a-z]{2,}):(\d{1,5})\b""")
        private val LOCAL_HOST = Regex("""(?i)\b[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:local|lan|home|internal)\b""")
        private val IPV4 = Regex("""(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\d.])""")
        private val IPV6 = Regex("""(?i)(?<![\w:])(?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}(?![\w:])""")
        private val MAC = Regex("""(?i)\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b""")
        private val EMAIL = Regex("""(?i)\b[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}\b""")

        /**
         * A line with anything that looks like a token, a password, a WiFi name, an address
         * (IP, MAC, e-mail) or a host name cut out. Pure. Package names (`com.syu.ms`) stay:
         * a host is masked where it reads as one (a URL, `host:port`, a local domain).
         */
        fun scrub(s: String): String {
            var t = SECRETS.fold(s) { acc, r ->
                r.replace(acc) { m -> if (m.groupValues.size > 2) m.groupValues[1] + m.groupValues[2] + "***" else "***" }
            }
            t = MAC.replace(t, "xx:xx:xx:xx:xx:xx")
            t = EMAIL.replace(t, "***@***")
            t = URL_HOST.replace(t) { m -> if (m.groupValues[2].lowercase() in KEEP_HOSTS) m.value else m.groupValues[1] + "://<host>" }
            t = HOST_PORT.replace(t) { m -> if (m.groupValues[1].lowercase() in KEEP_HOSTS) m.value else "<host>:" + m.groupValues[2] }
            t = LOCAL_HOST.replace(t, "<host>")
            t = IPV4.replace(t) { m -> if (m.value in KEEP_IPS || m.groupValues.drop(1).any { it.toInt() > 255 }) m.value else "x.x.x.x" }
            // an IPv6 address has "::" or a hex letter; a time (18:49:42) has neither
            t = IPV6.replace(t) { m -> if ("::" in m.value || m.value.any { it in "abcdefABCDEF" }) "x::x" else m.value }
            return t
        }
    }
}
