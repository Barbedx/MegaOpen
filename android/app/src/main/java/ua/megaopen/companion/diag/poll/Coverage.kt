package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.diag.DiagReply
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What a drive's polling really recorded (owner, 2026-12-22: "do not tell me after the drive that a
 * block was not read"): for each source its requests, its answers, their real rate, and the longest
 * time without an answer with why. The poller counts every request here ([asked]) and says why a
 * source is not asked ([idle]); [report] is the drive's table: shown in «Фонове читання», written to
 * the log (`coverage:` lines, read by the diagnostic page) and into the drive's page. Times are
 * the wall clock. Pure: CoverageTest.
 */
class Coverage {
    class Row(val id: String, val ecu: String) {
        var on = false
        var asked = 0L
        var ok = 0L
        var failed = 0L
        var firstOk = 0L
        var lastOk = 0L
        /** The longest time between two answers (or from the last to the drive's end), when it began, and why. */
        var gapMs = 0L
        var gapAt = 0L
        var gapWhy = ""
        var why = ""
            internal set
        internal var whyFail = false

        /** Answers a second between the first and the last. */
        val perS: Double get() = if (ok < 2 || lastOk <= firstOk) 0.0 else (ok - 1) * 1000.0 / (lastOk - firstOk)
    }

    data class Report(val fromMs: Long, val toMs: Long, val startSeen: Boolean, val rows: List<Row>) {
        /** The log's lines: the drive, then a source each. */
        fun lines(): List<String> = listOf("coverage: drive ${hms(fromMs)}-${hms(toMs)}, the engine's start " + (if (startSeen) "recorded" else "not recorded (it ran when the reads began)")) +
            rows.map { r ->
                "coverage: ${r.id} ${r.ecu} " + when {
                    !r.on && r.asked == 0L -> "off"
                    r.ok == 0L -> "no answer, ${r.asked} asked" + (if (r.why.isEmpty()) "" else " (${r.why})")
                    else -> "${r.ok} answers of ${r.asked}, " + String.format(Locale.ROOT, "%.2f", r.perS) + "/s, longest gap " +
                        String.format(Locale.ROOT, "%.1f", r.gapMs / 1000.0) + " s at ${hms(r.gapAt)}" + (if (r.gapWhy.isEmpty()) "" else " (${r.gapWhy})")
                }
            }
    }

    private val rows = LinkedHashMap<String, Row>()

    /** The table as a file's text and back ([parse]): «Фонове читання» shows the last drive's after a restart too. */
    fun json(r: Report): String = org.json.JSONObject().put("from", r.fromMs).put("to", r.toMs).put("start", r.startSeen)
        .put("rows", org.json.JSONArray().also { a ->
            for (x in r.rows) a.put(org.json.JSONObject().put("id", x.id).put("ecu", x.ecu).put("on", x.on).put("asked", x.asked).put("ok", x.ok)
                .put("first", x.firstOk).put("last", x.lastOk).put("gap", x.gapMs).put("gapAt", x.gapAt).put("gapWhy", x.gapWhy).put("why", x.why))
        }).toString()

    fun parse(text: String?): Report? = runCatching {
        val j = org.json.JSONObject(text ?: return null)
        val a = j.getJSONArray("rows")
        Report(j.getLong("from"), j.getLong("to"), j.getBoolean("start"), (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Row(o.getString("id"), o.getString("ecu")).apply {
                on = o.getBoolean("on"); asked = o.getLong("asked"); ok = o.getLong("ok"); failed = asked - ok
                firstOk = o.getLong("first"); lastOk = o.getLong("last"); gapMs = o.getLong("gap"); gapAt = o.getLong("gapAt")
                gapWhy = o.getString("gapWhy"); why = o.getString("why")
            }
        })
    }.getOrNull()
    private var fromMs = 0L
    /** The last request's time: the drive's end in [report] (the parking after it is no gap). */
    private var lastAt = 0L
    /** A request was counted since [start]: there is a table to tell. */
    val any: Boolean @Synchronized get() = rows.values.any { it.asked > 0 }
    /** The engine was seen not running before it ran: the start is in the record. */
    var startSeen = false

    /** A new drive at [atMs]: every count from zero. */
    @Synchronized
    fun start(atMs: Long) { rows.clear(); fromMs = atMs; lastAt = 0L; startSeen = false }

    /**
     * The counts of a table kept on disk ([json]), taken up again: the app was killed or the head unit
     * slept in the middle of a drive, and the drive's table must not be lost.
     */
    @Synchronized
    fun restore(r: Report) {
        rows.clear()
        for (x in r.rows) rows[x.id] = x
        fromMs = r.fromMs; lastAt = r.toMs; startSeen = r.startSeen
    }

    private fun row(id: String, ecu: String) = rows.getOrPut(id) { Row(id, ecu) }

    /** The sources there are and which are switched on (a source never asked still has its row). */
    @Synchronized
    fun sources(list: List<Triple<String, String, Boolean>>) { for ((id, ecu, on) in list) row(id, ecu).on = on }

    /** [id]'s request answered [r] at [atMs]. */
    @Synchronized
    fun asked(id: String, ecu: String, r: DiagReply, atMs: Long) {
        if (fromMs == 0L) fromMs = atMs
        lastAt = maxOf(lastAt, atMs)
        val x = row(id, ecu)
        x.asked++
        if (r is DiagReply.Ok) {
            x.ok++
            if (x.firstOk == 0L) x.firstOk = atMs else gap(x, x.lastOk, atMs)
            x.lastOk = atMs
            x.why = ""; x.whyFail = false
        } else {
            x.failed++
            x.why = PollClient.whyOf(r); x.whyFail = true
        }
    }

    /** [id] is not asked now and why ("a tester has the block", "the key is off"); a failure's word stands over it. */
    @Synchronized
    fun idle(id: String, ecu: String, why: String) { row(id, ecu).let { if (!it.whyFail) it.why = why } }

    private fun gap(x: Row, from: Long, to: Long) {
        if (to - from > x.gapMs) { x.gapMs = to - from; x.gapAt = from; x.gapWhy = x.why }
    }

    /**
     * The drive's table. Its end is the last request counted, not the clock: with the key off
     * nothing is asked, so the parking is in no source's longest gap. The time from a source's
     * last answer to that end counts as a gap too.
     */
    @Synchronized
    fun report(): Report {
        val end = if (lastAt != 0L) lastAt else fromMs
        for (x in rows.values) if (x.lastOk != 0L && x.on) gap(x, x.lastOk, end)
        return Report(fromMs, end, startSeen, rows.values.toList())
    }

    companion object {
        const val TESTER = "a tester has the block"
        const val KEY_OFF = "the key is off"
        const val EVENT = "read with the ignition on before the start and after the stop only"
        const val UNREAD = "not read: the key went off or the engine started before its turn"
        const val RAN = "the engine already ran when the reads began: next after the stop"
        fun hms(ms: Long): String = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(ms))
    }
}

/**
 * When the blocks read by event are asked (pure: DriveEventsTest): only while the engine stands
 * ([stands]: its speed is known and has been 0 for [STILL_MS]). [Do.Arm] once when it begins to
 * (the ignition before the start, the stop), [Do.Rest] at its first turn, the starter's too. A speed
 * not known holds them ([stands] false) and changes nothing else. A dip is no stop: mo-4580 idled at
 * 342 rpm and once stood 0.1 s with the engine going on (2026-12-22, boot 2190, 20:57:58), and the
 * steering was asked then. A record that begins with the engine running gives no read before the stop.
 */
class DriveEvents {
    /** [Arm]: every block once now; [Rest]: those read by event are left alone. */
    enum class Do { None, Arm, Rest }
    private var zeroAt = -1L
    private var armed = false
    /** The engine is known to stand now: a block read by event may be asked. */
    var stands = false
        private set
    /** It has stood since the board's boot: the blocks had their turn before the start. */
    var stood = false
        private set

    /** The board's boot changed: another drive. */
    fun newBoot() { stood = false; newLink() }

    /** A new link session: the poller's clients started over, an engine that stands arms them again. */
    fun newLink() { zeroAt = -1L; armed = false; stands = false }

    /** The engine's speed now, null: not known. */
    fun step(rpm: Double?, now: Long): Do {
        if (rpm != 0.0) {
            zeroAt = -1L; stands = false
            if (rpm == null || !armed) return Do.None
            armed = false
            return Do.Rest
        }
        if (zeroAt < 0) zeroAt = now
        if (now - zeroAt < STILL_MS) return Do.None
        stands = true; stood = true
        if (armed) return Do.None
        armed = true
        return Do.Arm
    }

    companion object {
        /**
         * The stop's record holds the queue 5 s after the engine's zero anyway ([EngineRecord]), so this second
         * takes nothing from the time after a stop.
         */
        const val STILL_MS = 1_000L
    }
}

/**
 * Whose turn it is among the blocks read by event, and who had none: the time after a stop is short (the
 * stop's record holds the queue for its first 6 s, and the key may go off sooner). Those left from the last
 * event come first at the next, in another drive too ([save]: the text to keep). Pure: EventTurnsTest.
 */
class EventTurns(saved: String?, private val save: (String) -> Unit) {
    /** The blocks still to be read, the next first: not read at this event, or at the last one. */
    @Volatile var waiting: List<String> = saved.orEmpty().split(' ').filter { it.isNotEmpty() }
        private set

    /** An event: every block of [ids] (in their usual order) gets a turn. */
    fun arm(ids: List<String>) = set(waiting.filter { it in ids } + ids.filter { it !in waiting })

    /** [id] was read, or was asked and is silent. */
    fun had(id: String) { if (id in waiting) set(waiting - id) }

    private fun set(l: List<String>) { waiting = l; save(l.joinToString(" ")) }
}

/**
 * The running drive's counts on disk ([Poller] writes them every 30 s and when the key goes off):
 * a killed app or a head unit that slept first loses no table. Written whole beside and renamed;
 * a torn or foreign file is no file. CoverageFileTest.
 */
class CoverageFile(private val file: java.io.File) {
    class Saved(val boot: Long, val ran: Boolean, val report: Coverage.Report)

    fun save(boot: Long, ran: Boolean, c: Coverage) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = java.io.File(file.path + ".tmp")
            tmp.writeText(org.json.JSONObject().put("boot", boot).put("ran", ran).put("report", c.json(c.report())).toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    fun load(): Saved? = runCatching {
        val j = org.json.JSONObject(file.readText())
        Saved(j.getLong("boot"), j.optBoolean("ran"), Coverage().parse(j.getString("report")) ?: return null)
    }.getOrNull()

    fun clear() { runCatching { file.delete() } }
}
