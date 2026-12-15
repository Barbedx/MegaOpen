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
 * events the graph feeds in) goes to `filesDir/hu-log/<run>/log-NNN.txt` first, then through the
 * [Outbox] (category Logs, the same token and switch as the board's logs) to
 * `<repo>/<device>/<day>/<run>/log-NNN.txt`, [device] being this head unit's own folder
 * `hu-XXXXXX` ([deviceOf]), never a board's.
 *
 * A copy goes at [flushSoon] (the start, a USB event; a few seconds later, so the lines that
 * follow go with it), every [PERIOD_MS] while the log grew, and when a part reaches [PART_MAX].
 * With no network the copy waits in the Outbox's files; the lines after the last copy wait in
 * this run's files and are handed over at the next start, so a killed process loses none.
 * Tokens and passwords are cut out of every line ([scrub]).
 */
class HuLog(private val dir: File, private val outbox: Outbox, val device: String,
            private val now: () -> Long = System::currentTimeMillis) {
    private val lines = Channel<String>(QUEUE, BufferOverflow.DROP_OLDEST)
    private val kicks = Channel<Long>(Channel.CONFLATED)
    private val lock = Mutex()
    private val runAt = now()
    /** This run's folder: local and on GitHub (under the day). */
    val run: String = runName(runAt)
    private var part = 0
    private var size = 0L
    /** The part's length at its last copy to the Outbox; -1: never copied. */
    private var sent = -1L

    /** Queue one line (any thread, never blocks). */
    fun line(text: String) { lines.trySend(text) }

    /** A copy to GitHub in [afterMs] (later kicks within it go with the same copy). */
    fun flushSoon(afterMs: Long = SOON_MS) { kicks.trySend(afterMs) }

    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            handOverOldRuns()
            for (l in lines) write(l)
        }
        scope.launch {
            while (true) {
                val after = withTimeoutOrNull(PERIOD_MS) { kicks.receive() }
                if (after != null) delay(after)
                flush()
            }
        }
    }

    /** One line into this run's part, a new part past [PART_MAX] (the full one goes to the Outbox). */
    suspend fun write(text: String) = lock.withLock {
        val l = stamp(now()) + " " + scrub(text).replace('\n', ' ').take(LINE_MAX) + "\n"
        withContext(Dispatchers.IO) {
            if (size >= PART_MAX) {
                copy()
                part++
                size = 0
                sent = -1
            }
            val f = partFile(run, part)
            f.parentFile?.mkdirs()
            f.appendText(l)
            size += l.toByteArray().size
        }
    }

    /** This part to the Outbox now if it grew since its last copy. */
    suspend fun flush() = lock.withLock { withContext(Dispatchers.IO) { copy() } }

    private suspend fun copy() {
        val f = partFile(run, part)
        if (!f.exists() || f.length() == sent) return
        val b = f.readBytes()
        outbox.add(Cloud.Cat.Logs, device, remote(run, runAt, part), b)
        sent = b.size.toLong()
    }

    /** What the runs before this one left (killed between two copies): every part to the Outbox whole, then gone here. */
    suspend fun handOverOldRuns() {
        val old = withContext(Dispatchers.IO) { dir.listFiles()?.filter { it.isDirectory && it.name != run }.orEmpty() }
        for (r in old.sortedBy { it.name }) {
            val at = runTime(r.name)
            val parts = withContext(Dispatchers.IO) { r.listFiles()?.filter { it.isFile && it.name.endsWith(".txt") }.orEmpty() }
            for (p in parts.sortedBy { it.name }) {
                val n = p.name.removePrefix("log-").removeSuffix(".txt").toIntOrNull() ?: continue
                outbox.add(Cloud.Cat.Logs, device, remote(r.name, at, n), withContext(Dispatchers.IO) { p.readBytes() })
            }
            withContext(Dispatchers.IO) { r.deleteRecursively() }
        }
    }

    /**
     * The app is dying of [e]: written straight into this run's part, no queue, no lock (the
     * process ends next). The next start hands it over with the rest ([handOverOldRuns]).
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
        /** A part is cut here: GitHub takes it whole on every copy. */
        const val PART_MAX = 256L * 1024
        const val LINE_MAX = 400
        const val PERIOD_MS = 3 * 60_000L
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

        /** Where a part goes under the device's folder: `<day>/<run>/log-NNN.txt`. */
        fun remote(run: String, runAt: Long, n: Int) = fmt("yyyy-MM-dd").format(Date(runAt)) + "/$run/" + partName(n)

        /** A line's time: the local date and time with its offset, to the millisecond. */
        fun stamp(ms: Long): String = fmt("yyyy-MM-dd HH:mm:ss.SSSZ").format(Date(ms))

        private val SECRETS = listOf(
            Regex("""\bgh[pousr]_[A-Za-z0-9]{16,}"""),
            Regex("""\bgithub_pat_[A-Za-z0-9_]{16,}"""),
            Regex("""(?i)\b(bearer)(\s+)[^\s,;]+"""),
            Regex("""(?i)\b(token|authorization|pass|password|passwd|psk|secret|api_?key)(\s*[:=]\s*)[^\s,;]+"""),
        )

        /** A line with anything that looks like a token or a password cut out. Pure. */
        fun scrub(s: String): String = SECRETS.fold(s) { acc, r ->
            r.replace(acc) { m -> if (m.groupValues.size > 2) m.groupValues[1] + m.groupValues[2] + "***" else "***" }
        }
    }
}
