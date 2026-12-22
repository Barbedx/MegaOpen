package ua.megaopen.companion.latest

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ua.megaopen.companion.alerts.Alert
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.cloud.Cloud
import ua.megaopen.companion.cloud.Outbox
import ua.megaopen.companion.diag.poll.MisfireWatch
import ua.megaopen.companion.gps.GpsTrack
import ua.megaopen.companion.link.MoUp
import java.io.File

/**
 * The board's page in the logs repository (#449, docs/design/latest-page.md): `LATEST.md`
 * and the drive's files in the board's folder, through the [Outbox] (category Logs: the same
 * token and switch as the logs, the private repository only).
 *
 * Every [Trip.SAMPLE_MS] the key values ([NAMES], one small `/api/live`) feed the drive
 * ([TripWatch]) and its journal ([EventWatch], [EngineJournal]: the poller's misfires, the ECU's
 * lamp); the engine's codes and lamp (`/api/diag`) every [DIAG_MS] while
 * driving. Sent: during a drive every [PUBLISH_MS] (`LATEST.md`, the two maps,
 * `charts.svg`: four commits), at its end the same plus its own `README.md`, and once a
 * session when the board comes with no drive. A file still waiting in the Outbox is replaced
 * by the newer copy, so no network costs nothing but the newest.
 */
class LatestPublisher(
    private val dir: File,
    private val board: StateFlow<Board?>,
    private val mo: StateFlow<MoUp?>,
    private val alerts: SharedFlow<Alert>,
    /** The engine's misfire detections (the poller's `21 A6` watch, task #452); read when started. */
    private val misfires: () -> Flow<MisfireWatch.Event>,
    /** The engine's current codes, the app's poller's last read (null: not read); any thread. */
    private val codes: () -> Snap.Codes?,
    /** The other blocks' (Poller.otherCodes), by their source's id. */
    private val otherCodes: () -> Map<String, Snap.Codes>,
    private val outbox: Outbox,
    private val huDevice: String,
    private val huRun: String,
    private val render: Render,
    private val texts: Texts,
    private val say: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    /** Every block's codes as they come and go (the poller's CodeTrack), read when started; [source]: a source's name for a person. */
    private val codeEvents: () -> Flow<ua.megaopen.companion.diag.poll.CodeTrack.Event> = { kotlinx.coroutines.flow.emptyFlow() },
    private val source: (String) -> String = { it },
    /** What the drive's polling recorded (the poller's last table), null before one. */
    private val coverage: () -> ua.megaopen.companion.diag.poll.Coverage.Report? = { null },
    /** A drive ended (the engine stopped): the app's log and GPS go now, before the head unit loses power. */
    private val driveEnded: () -> Unit = {},
) {
    private val lock = Any()
    private val watch = TripWatch()
    private val bodyWatch = BodyWatch()
    private val events = EventWatch(render::label, texts)
    private val engine = EngineJournal(texts)
    private var trip: Trip? = null
    private var lastDiag: Snap.Diag? = null
    /** When the board's last stop-frame was (wall clock), worked out once per new one. */
    private var stopAt: Long? = null
    private var stopKey: Pair<Int, Long>? = null

    /** A GPS row (GpsTrack.onKept, any thread): onto the running drive's route. */
    fun fix(f: GpsTrack.Fix) { synchronized(lock) { trip?.takeIf { !it.ended }?.track?.add(f) } }

    fun start(scope: CoroutineScope) {
        scope.launch {
            misfires().collect { e ->
                synchronized(lock) {
                    val tr = trip?.takeIf { !it.ended } ?: return@synchronized
                    tr.events += engine.misfire(tr, e, tr.boot)
                }
            }
        }
        scope.launch {
            codeEvents().collect { e ->
                synchronized(lock) {
                    val tr = trip?.takeIf { !it.ended } ?: return@synchronized
                    tr.events += events.code(e, source(e.block))
                }
            }
        }
        scope.launch {
            alerts.collect { a ->
                synchronized(lock) {
                    val tr = trip?.takeIf { !it.ended } ?: return@synchronized
                    if (a.sig !in EventWatch.WARN) tr.events += Trip.Event(now(), Trip.Kind.Alert, a.text)
                }
            }
        }
        scope.launch {
            var publishedAt = 0L
            var diagAt = 0L
            var sessionShown: Any? = null
            while (true) {
                delay(Trip.SAMPLE_MS)
                val b = board.value
                mo.value?.hello?.name?.let { Cloud.deviceOf(it) }?.takeIf { it.isNotEmpty() }?.let { lastDevice = it }
                val t = now()
                val v = if (b == null) null else try {
                    live(b.json("/api/live?names=" + NAMES.joinToString(",")))
                } catch (e: Exception) { null }
                when (synchronized(lock) { step(t, v) }) {
                    TripWatch.Step.Start -> { say("latest: drive ${trip?.id} started"); publishedAt = t; diagAt = 0L }
                    TripWatch.Step.End -> { say("latest: drive ${trip?.id} ended"); driveEnded(); publish(b, final = true); continue }
                    TripWatch.Step.None -> {}
                }
                // the lock, a door, the boot or the key changed: the page goes ~10 s later, drive or not (#471:
                // after a drive the last page said "not locked" and Home Assistant warned for nothing)
                if (bodyWatch.step(t, v)) { publish(b, final = false); if (watch.running) publishedAt = t }
                if (b == null) continue
                if (watch.running && t - diagAt >= DIAG_MS) {
                    diagAt = t
                    readDiag(b)?.let { d ->
                        synchronized(lock) {
                            // the codes' lines come from the app's own reads as they change (codeEvents), every block's
                            trip?.let { tr -> tr.events += engine.diag(tr, t, d, tr.boot) }
                        }
                    }
                }
                val session = mo.value?.session
                if (watch.running && t - publishedAt >= PUBLISH_MS) { publishedAt = t; publish(b, final = false) }
                else if (!watch.running && session != null && session !== sessionShown && v != null) {
                    sessionShown = session
                    publish(b, final = false)
                }
            }
        }
    }

    /** One sample into the drive; its start and its end. Under [lock]. */
    private fun step(t: Long, v: Map<String, Double>?): TripWatch.Step {
        val s = watch.step(t, v)
        if (s == TripWatch.Step.Start) {
            trip = Trip(t, mo.value?.hello?.boot ?: 0, huDevice, huRun).also { it.events += Trip.Event(t, Trip.Kind.Start, texts.tripStart()) }
            engine.start()
        }
        val tr = trip ?: return s
        if (v != null && !tr.ended) {
            tr.samples += Trip.Sample(t, v)
            if (tr.samples.size > Trip.SAMPLES_MAX) thin(tr.samples)
            tr.events += events.values(t, v)
        }
        if (s == TripWatch.Step.End) {
            tr.endMs = tr.lastMs()
            tr.events += Trip.Event(tr.endMs, Trip.Kind.End, texts.tripEnd(tr.km(), (tr.endMs - tr.startMs) / 60_000))
        }
        return s
    }

    private suspend fun readDiag(b: Board): Snap.Diag? = try {
        Snap.diag(b.json("/api/diag")).also { d ->
            lastDiag = d
            // a new stop-frame: its wall time from the board's clock (its start, `upMs`, against now)
            val key = d.reads to d.upMs
            if (d.reads > 0 && key != stopKey) {
                stopKey = key
                stopAt = try { now() - (b.json("/api/status").optLong("uptimeMs") - d.upMs).coerceAtLeast(0) } catch (_: Exception) { null }
            }
        }
    } catch (e: Exception) { null }

    /** Reads the whole board once and hands the files to the Outbox. A board gone: the last read stands. */
    private suspend fun publish(b: Board?, final: Boolean) {
        val device = mo.value?.hello?.name?.let { Cloud.deviceOf(it) }?.takeIf { it.isNotEmpty() }?.also { lastDevice = it } ?: lastDevice
        if (device.isEmpty()) { say("latest: no board folder known: page not sent"); return }
        val sigs = if (b == null) emptyList() else try {
            withContext(Dispatchers.Default) { Snap.sigs(b.json("/api/map?live=1&meta=1")) }
        } catch (e: Exception) { say("latest: the board's values not read: ${e.javaClass.simpleName}"); emptyList() }
        val diag = if (b != null) readDiag(b) ?: lastDiag else lastDiag
        val files = synchronized(lock) {
            val tr = trip
            val idx = Index.read(indexFile(device))
            val past = idx.filter { it.id != tr?.id }
            val page = Render.Page(device, now(), sigs.ifEmpty { lastSigs }, diag, tr, past, codes(), stopAt,
                coverage()?.takeIf { c -> tr != null && c.toMs >= tr.startMs }, source, otherCodes())
            if (sigs.isNotEmpty()) lastSigs = sigs
            val out = LinkedHashMap<String, String>()
            out["LATEST.md"] = render.latest(page)
            if (tr != null) {
                if (tr.track.isNotEmpty()) {
                    out["${tr.dir}/${Geo.TRACK}"] = render.geojson(tr)
                    out["${tr.dir}/${Geo.EVENTS}"] = render.geojson(tr, values = false)
                }
                render.svg(tr)?.let { out["${tr.dir}/${Render.CHARTS_FILE}"] = it }
                if (final) {
                    out["${tr.dir}/README.md"] = render.tripPage(page.copy(trips = emptyList()))
                    Index.write(indexFile(device), listOf(tr.summary()) + past)
                }
            }
            out
        }
        for ((rel, text) in files) outbox.add(Cloud.Cat.Logs, device, rel, text.toByteArray())
        say("latest: ${files.size} files to $device (${if (final) "drive ended" else "update"})")
    }

    /**
     * The body's state for Home Assistant (#471): [step] is true once, [DELAY_MS] after the lock, a
     * door, the boot or the key changed (later changes in that time go with it). The first sample
     * only learns; a sample without the board (null) changes nothing. Pure: LatestTest.
     */
    class BodyWatch {
        private var last: List<Double?>? = null
        private var dueAt: Long? = null

        fun step(t: Long, v: Map<String, Double>?): Boolean {
            if (v != null) {
                val now = BODY.map { v[it] }
                val was = last
                last = now
                if (was != null && now != was && dueAt == null) dueAt = t + DELAY_MS
            }
            val due = dueAt ?: return false
            if (t < due) return false
            dueAt = null
            return true
        }

        companion object {
            const val DELAY_MS = 10_000L
            val BODY = listOf(ua.megaopen.companion.car.Sig.LOCKED, ua.megaopen.companion.car.Sig.DOOR_FL, ua.megaopen.companion.car.Sig.DOOR_FR,
                ua.megaopen.companion.car.Sig.DOOR_RL, ua.megaopen.companion.car.Sig.DOOR_RR, ua.megaopen.companion.car.Sig.BOOT,
                ua.megaopen.companion.car.Sig.KEY_ON, ua.megaopen.companion.car.Sig.KEY_ACC)
        }
    }

    @Volatile private var lastSigs: List<Snap.Sig> = emptyList()
    /** The board met last: a drive that ends after its board went still goes to its folder. */
    @Volatile private var lastDevice = ""

    private fun indexFile(device: String) = File(dir, "$device-trips.json")

    /** The earlier drives of a board, newest first, at most [Render.PAST_MAX] (the app's own copy). */
    object Index {
        fun read(f: File): List<Trip.Summary> = try { decode(f.readText()) } catch (_: Exception) { emptyList() }
        fun write(f: File, list: List<Trip.Summary>) {
            f.parentFile?.mkdirs()
            f.writeText(encode(list.take(Render.PAST_MAX)))
        }

        fun encode(list: List<Trip.Summary>): String = JSONArray().apply {
            for (s in list) put(JSONObject().put("id", s.id).put("dir", s.dir).put("start", s.startMs).put("end", s.endMs)
                .put("km", s.km).put("events", s.events))
        }.toString()

        fun decode(text: String): List<Trip.Summary> {
            val a = JSONArray(text)
            return (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Trip.Summary(o.getString("id"), o.getString("dir"), o.getLong("start"), o.getLong("end"), o.optDouble("km", 0.0), o.optInt("events"))
            }
        }
    }

    companion object {
        /** LATEST.md and the drive's files (four commits) during a drive (#467: was 15 min). */
        const val PUBLISH_MS = 5 * 60_000L
        /** The codes and the ECU's lamp while driving: a ~15 s blink is caught within this (task #452). */
        const val DIAG_MS = 4_000L
        /** The drive's values: the charts', the map's and the journal's. */
        val NAMES = (Render.CHARTS.map { it.name } + EventWatch.NAMES + BodyWatch.BODY).distinct()

        /** `/api/live`'s `{"v":{"name":[value|null, age]}}` into name → value. Pure. */
        fun live(j: JSONObject): Map<String, Double> {
            val v = j.optJSONObject("v") ?: return emptyMap()
            val out = HashMap<String, Double>()
            for (k in v.keys()) {
                val row = v.optJSONArray(k) ?: continue
                if (row.isNull(0)) continue
                val x = row.optDouble(0)
                if (!x.isNaN()) out[k] = x
            }
            return out
        }

        /** Every other sample dropped from the older half: a long drive keeps its shape in bounded memory. */
        fun thin(s: MutableList<Trip.Sample>) {
            val half = s.size / 2
            val keep = s.subList(0, half).filterIndexed { i, _ -> i % 2 == 0 }
            val rest = s.subList(half, s.size).toList()
            s.clear(); s.addAll(keep); s.addAll(rest)
        }
    }
}
