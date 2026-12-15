package ua.megaopen.companion.diag.poll

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import ua.megaopen.companion.canview.Sources
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.WatchRow
import ua.megaopen.companion.diag.DiagPort
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.Mo
import java.io.File
import java.io.IOException

/**
 * The app's poller (decision 5 of megaopen-2.0.md; what the board's CarDiag polled before 2.0):
 * the clients in a [PollScheduler], one request at a time through the app's [DiagPort], and the
 * values pushed to the board with SIG_SET ([SigBook]: on change and every 10 s, at most 10
 * frames a second). [config] is kept in [file]; «Моніторинг» reads [sources] and calls [set].
 * Runs in CompanionService while a session is up; a new session starts every client over.
 */
class Poller(
    private val port: DiagPort,
    private val file: File,
    engineReads: () -> List<Ddt.Request>,
    watchRows: () -> List<WatchRow.Row>,
    /** The engine file's `17 FF 00` (its codes' names), null: codes by number only. */
    engineDtcReq: () -> Ddt.Request? = { null },
    /** The engine's fault texts when the file has none (pyren's, [EngineDtcNames]). */
    engineDtcNames: EngineDtcNames = EngineDtcNames(emptyMap()),
    /** The car stands (a fresh speed under 1 km/h): the only time a client opens a session. */
    standing: () -> Boolean = { false },
    /** The engine's rpm now (fresh from the board), null: not known; the engine watch's start window. */
    rpm: () -> Double? = { null },
    private val say: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** The ECU (null: a client of several) is a tester's now: its client is passed over (DiagArbiter.skip). */
    skip: (Int?) -> Boolean = { false },
) {
    private val climate = ClimateClient()
    val engine = EngineWatchClient(engineReads)
    val watch = DdtWatchClient(watchRows)
    /** The engine's codes, first in the queue: a 150 ms engine watch never starves them. */
    val engineCodes = BlockClient(Blocks.ENGINE, engineDtcReq, engineDtcNames::name)
    private val sched = PollScheduler(
        listOf(engineCodes, engine, IndicatorsClient(), climate) + Blocks.ALL.map { BlockClient(it) } + watch,
        skip = { skip(it.ecu) },
    )
    val book = SigBook()

    init {
        sched.clients.forEach { it.standing = standing }
        engine.rpm = rpm
    }

    private val _config = MutableStateFlow(PollConfig())
    val config: StateFlow<PollConfig> = _config

    init {
        val text = runCatching { file.readText() }.getOrNull()
        _config.value = PollConfig.parse(text)
        // The seconds' file, once: written back in ms (PollConfig.oldFormat).
        if (PollConfig.oldFormat(text)) save(_config.value)
    }

    private val _sources = MutableStateFlow<List<Sources.Source>>(emptyList())
    /** Each source's row for «Моніторинг», refreshed after every request and once a second. */
    val sources: StateFlow<List<Sources.Source>> = _sources

    /** Switch [id] / set its interval; false: the poller has no such id or the interval is out of range. */
    fun set(id: String, on: Boolean?, intervalMs: Long?): Boolean {
        var c = _config.value
        if (on != null) c = c.withOn(id, on) ?: return false
        if (intervalMs != null) c = c.withInterval(id, intervalMs) ?: return false
        save(c)
        return true
    }

    fun setClimSession(on: Boolean) = save(_config.value.copy(climSession = on))

    private fun save(c: PollConfig) {
        _config.value = c
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(c.json().toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }.onFailure { say("poll: config not saved: ${it.message}") }
    }

    private var applied: PollConfig? = null

    private fun apply(now: Long) {
        val c = _config.value
        if (c === applied) return
        applied = c
        book.now = now
        climate.session = c.climSession
        for (cl in sched.clients) cl.configure(c.isOn(cl.id), c.interval(cl.id), now, book)
    }

    private fun publish(now: Long) {
        _sources.value = sched.clients.map { it.view(now) }
    }

    /** Poll while [sessions] has one up; cancel to stop. */
    suspend fun run(sessions: Flow<LinkSession?>) {
        sessions.distinctUntilChanged().collectLatest { s ->
            val now = clock()
            sched.reset(now)
            applied = null
            apply(now)
            publish(now)
            if (s == null) return@collectLatest
            book.resend()
            coroutineScope {
                launch { pushLoop(s) }
                pollLoop()
            }
        }
    }

    private suspend fun pollLoop() {
        var shownAt = 0L
        val stateOf = HashMap<String, String>()
        val codesOf = HashMap<String, String>()
        while (true) {
            var now = clock()
            apply(now)
            val p = sched.next(now)
            if (p == null) {
                if (now - shownAt >= 1000) { publish(now); shownAt = now }
                delay(IDLE_MS)
                continue
            }
            val r = port.request(p.req)
            now = clock()
            book.now = now
            sched.done(r, now, book)
            val c = p.client
            if (stateOf.put(c.id, c.state) != c.state && c.state != "live") say("poll: ${c.id} ${c.state} ${c.lastWhy}".trimEnd())
            if (c is BlockClient && c.dtc != null) {
                val t = c.codesText()
                if (codesOf.put(c.id, t) != t) say("poll: ${c.id} codes ${c.dtc}" + if (t.isEmpty()) "" else ": $t")
            }
            publish(now)
            shownAt = now
        }
    }

    private suspend fun pushLoop(s: LinkSession) {
        while (true) {
            delay(PUSH_MS)
            val batch = book.due(clock())
            if (batch.isEmpty()) continue
            try {
                var res: Mo.Result? = null
                s.call(Frames.SIG_SET, Mo.sigSet(batch), SIG_TIMEOUT_MS) { f ->
                    if (f.type == Frames.RESULT) { res = Mo.result(f.payload); true } else false
                }
                val r = res
                if (r != null && !r.ok) {
                    book.refused(batch, r.arg, r.code)
                    say("poll: SIG_SET ${r.name}: " + batch.filterIndexed { i, _ -> r.arg shr i and 1L != 0L }.joinToString { it.name })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                book.failed(batch)
            } catch (e: IllegalArgumentException) {
                say("poll: SIG_SET not built: ${e.message}")
            }
        }
    }

    companion object {
        const val IDLE_MS = 50L
        const val PUSH_MS = 100L
        const val SIG_TIMEOUT_MS = 3_000L
    }
}
