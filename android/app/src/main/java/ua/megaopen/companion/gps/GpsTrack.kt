package ua.megaopen.companion.gps

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ua.megaopen.companion.cloud.Cloud
import ua.megaopen.companion.cloud.HuLog
import ua.megaopen.companion.cloud.Outbox
import java.io.File
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The head unit's GPS track (owner, 2026-12-16: "on the map, which stretch of road it happened
 * on, and how the car went"), next to the app's own log ([HuLog]) of the same run:
 * `filesDir/hu-gps/<run>/gps-NNN.csv` first, then through the [Outbox] (category Logs) to
 * `<repo>/<device>/<day>/<run>/gps-NNN.csv`. Format: docs/design/gps-track.md.
 *
 * A fix is kept once a second while the car moves and once every [Pace.STILL_MS] while it
 * stands ([Pace.keep]). Pieces go as [HuLog]'s do: every [HuLog.PERIOD_MS] while fixes came, at a drive's end,
 * at [PART_MAX] at once, and what a killed run left at the next start. The track goes nowhere
 * else: no coordinate is ever written into a log line, the board or the screen.
 */
class GpsTrack(private val dir: File, private val outbox: Outbox, val device: String, val run: String) {
    /** One position. [t]: the fix's time on this head unit's clock (unix ms); [gpsT]: the satellites' time of it. */
    data class Fix(
        val t: Long, val lat: Double, val lon: Double,
        val acc: Float? = null, val spd: Float? = null, val brg: Float? = null, val alt: Double? = null,
        val gpsT: Long? = null,
    )

    private val fixes = Channel<Fix>(QUEUE, BufferOverflow.DROP_OLDEST)
    private val lock = Mutex()
    private var part = 0
    private var size = 0L
    private var last: Fix? = null

    /** Kept: fixes written since the start (for the state line). */
    @Volatile var kept = 0L
        private set

    /** Each row as it is kept (latest/LatestPublisher: the drive's map), on the writer's thread. */
    @Volatile var onKept: ((Fix) -> Unit)? = null

    /** One fix from the receiver (any thread, never blocks); [Pace.keep] decides at write time. */
    fun offer(f: Fix) { fixes.trySend(f) }

    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            handOverOldRuns()
            for (f in fixes) write(f)
        }
        scope.launch {
            while (true) {
                delay(HuLog.PERIOD_MS)
                flush()
            }
        }
    }

    /** One fix into the piece when [Pace.keep] takes it; a piece at [PART_MAX] goes to the Outbox. */
    suspend fun write(f: Fix) = lock.withLock {
        if (!Pace.keep(f, last)) return@withLock
        last = f
        onKept?.invoke(f)
        withContext(Dispatchers.IO) {
            val file = partFile(run, part)
            file.parentFile?.mkdirs()
            val l = (if (!file.exists() || file.length() == 0L) HEADER + "\n" else "") + line(f) + "\n"
            file.appendText(l)
            size += l.length
            kept++
            if (size >= PART_MAX) handOver()
        }
    }

    /** The fixes since the last flush to the Outbox, as the next piece; nothing when none came. */
    suspend fun flush() = lock.withLock { withContext(Dispatchers.IO) { handOver() } }

    private suspend fun handOver() {
        val f = partFile(run, part)
        if (!f.exists() || f.length() == 0L) return
        outbox.add(Cloud.Cat.Logs, device, remote(run, part), f.readBytes())
        f.delete()
        part++
        size = 0
    }

    /** What the runs before this one left (killed between two flushes): each piece to the Outbox, then gone here. */
    suspend fun handOverOldRuns() {
        val old = withContext(Dispatchers.IO) { dir.listFiles()?.filter { it.isDirectory && it.name != run }.orEmpty() }
        for (r in old.sortedBy { it.name }) {
            val parts = withContext(Dispatchers.IO) { r.listFiles()?.filter { it.isFile && it.name.endsWith(".csv") }.orEmpty() }
            for (p in parts.sortedBy { it.name }) {
                val n = p.name.removePrefix("gps-").removeSuffix(".csv").toIntOrNull() ?: continue
                if (p.length() > 0) outbox.add(Cloud.Cat.Logs, device, remote(r.name, n), withContext(Dispatchers.IO) { p.readBytes() })
            }
            withContext(Dispatchers.IO) { r.deleteRecursively() }
        }
    }

    private fun partFile(run: String, n: Int) = File(File(dir, run), partName(n))

    /** When a fix is worth a row. Pure. */
    object Pace {
        /** The row rate while moving (a fix comes about once a second; a late one still counts). */
        const val MOVING_MS = 900L
        /** The row rate while standing: the place is the same, a row now and then says the app was on. */
        const val STILL_MS = 15_000L
        /** Moving: the receiver's speed at least this (3.6 km/h)... */
        const val MOVING_MPS = 1.0f
        /** ...or this far from the last row (or the fix's own accuracy, when worse). */
        const val MOVED_M = 10.0

        fun keep(f: Fix, last: Fix?): Boolean {
            if (last == null) return true
            val dt = f.t - last.t
            if (dt < 0) return true        // the clock went back: the new time is the one that counts
            val moving = (f.spd ?: 0f) >= MOVING_MPS ||
                metres(last.lat, last.lon, f.lat, f.lon) >= maxOf(MOVED_M, (f.acc ?: 0f).toDouble())
            return dt >= if (moving) MOVING_MS else STILL_MS
        }

        /** Great-circle distance in metres. Pure. */
        fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = Math.PI / 180
            val a = sin((lat2 - lat1) * r / 2).let { it * it } +
                cos(lat1 * r) * cos(lat2 * r) * sin((lon2 - lon1) * r / 2).let { it * it }
            return 2 * 6_371_000.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
        }
    }

    companion object {
        const val PART_MAX = 256L * 1024
        private const val QUEUE = 256
        /** The first row of every piece (docs/design/gps-track.md). */
        const val HEADER = "t,lat,lon,acc,spd,brg,alt,gdt"

        fun partName(n: Int) = "gps-%03d.csv".format(n)

        /** Where a piece goes under the device's folder: `<day>/<run>/gps-NNN.csv`, next to the run's log. */
        fun remote(run: String, n: Int) = HuLog.remote(run, HuLog.runTime(run), n).substringBeforeLast('/') + "/" + partName(n)

        /**
         * One row: unix ms, degrees to 6 places (~0.1 m), accuracy and speed to 0.1, course and
         * altitude whole; an empty field where the receiver gave none. Pure.
         */
        fun line(f: Fix): String = buildString {
            append(f.t).append(',')
            append(String.format(Locale.ROOT, "%.6f,%.6f", f.lat, f.lon)).append(',')
            f.acc?.let { append(String.format(Locale.ROOT, "%.1f", it)) }; append(',')
            f.spd?.let { append(String.format(Locale.ROOT, "%.1f", it)) }; append(',')
            f.brg?.let { append(Math.round(it) % 360) }; append(',')
            f.alt?.let { append(Math.round(it)) }; append(',')
            f.gpsT?.let { append(it - f.t) }
        }
    }
}
