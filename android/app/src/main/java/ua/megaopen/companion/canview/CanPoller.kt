package ua.megaopen.companion.canview

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.car.CarFeed

/**
 * The CAN view's data: the board's own routes polled while the screen is up
 * (GETs only; one POST, the sniffer switch, is the user's button). Nothing
 * here needs new firmware: /api/map (values, ages, bindings; the values from
 * the car feed's own poll when it is fresh, CarFeed.boardLive), /api/can/ids
 * (the frames' last bytes), /api/messages and /api/canbox/last (what is sent
 * to the head unit). The app's side comes from AppGraph.car and .tyres.
 */
class CanPoller(private val graph: AppGraph) {
    data class Snapshot(
        val rows: List<CanData.Row> = emptyList(),
        val sent: List<SentMsg> = emptyList(),
        val uart: List<UartFrame> = emptyList(),
        val uartTotal: Long = 0,
        val appSource: String = "none",
        val frames: Int = 0,          // ids the sniffer holds
        val bindingsLeft: Int = 0,    // CAN signals whose frame id is still being fetched
        val error: String = "",
        val atMs: Long = 0,
    )

    private val _snap = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snap

    private var metas: List<SigMeta> = emptyList()
    private var metasOf: Board? = null
    private val bindings = HashMap<String, Binding?>()
    private var live: Map<String, SigLive> = emptyMap()
    private var raw: Map<Long, RawFrame> = emptyMap()
    private var ages = CanData.AgeTracker()
    private var sent: List<SentMsg> = emptyList()
    private var uart: List<UartFrame> = emptyList()
    private var uartTotal = 0L
    private var error = ""

    /**
     * Polls [board] until cancelled; [paused] is read each round. Everything below runs on the main
     * thread (withContext), so the two loops share the fields without a lock: they only interleave
     * at a suspension. A new board starts from nothing: no value of the old one is shown.
     */
    suspend fun run(board: Board, paused: () -> Boolean) = withContext(Dispatchers.Main.immediate) {
      coroutineScope {
        if (metasOf !== board) reset(board)
        launch { bindingsLoop(board) }
        launch {
            var n = 0
            while (true) {
                if (!paused()) {
                    guard {
                        // The car feed's answer when it is this board's and fresh: one GET less a second.
                        val shared = CarFeed.fresh(graph.car.boardLive.value, board, System.currentTimeMillis())
                        if (shared != null) {
                            if (metas.isEmpty()) metas = CanData.metas(shared.meta)
                            live = CanData.live(metas, shared.live)
                        } else if (metas.isEmpty()) {
                            val j = get(board, "/api/map?live=1&meta=1")
                            metas = CanData.metas(j); live = CanData.live(metas, j)
                        } else live = CanData.live(metas, get(board, "/api/map?live=1"))
                    }
                    guard { raw = CanData.frames(get(board, "/api/can/ids")); ages.update(raw, System.currentTimeMillis()) }
                    if (n % 2 == 0) guard {
                        sent = CanData.sent(get(board, "/api/messages"))
                        val u = get(board, "/api/canbox/last")
                        uart = CanData.uart(u); uartTotal = u.optLong("total")
                    }
                    n++
                    publish()
                }
                delay(1_000)
            }
        }
      }
    }

    /** A GET and its JSON parse on the IO pool: the main thread keeps only the state. */
    private suspend fun get(board: Board, path: String) = withContext(Dispatchers.IO) { board.json(path) }

    private fun reset(board: Board) {
        metas = emptyList(); bindings.clear(); metasOf = board
        live = emptyMap(); raw = emptyMap(); sent = emptyList(); uart = emptyList(); uartTotal = 0; error = ""
        ages = CanData.AgeTracker()
        _snap.value = Snapshot()
    }

    /** One try; a failure is shown, not thrown (a missing route is a board without CAN). */
    private suspend fun guard(f: suspend () -> Unit) {
        try { f(); error = "" } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
    }

    /** Each CAN-read signal's frame id and bytes, once, one request at a time (the board's httpd is small). */
    private suspend fun bindingsLoop(board: Board) {
        while (true) {
            val want = live.filter { it.value.src == "c" && it.key !in bindings }.keys.firstOrNull()
            if (want == null) { delay(2_000); continue }
            try { bindings[want] = CanData.binding(get(board, "/api/map?sig=$want")) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { delay(3_000) }
            delay(60)
        }
    }

    private fun publish() {
        val now = System.currentTimeMillis()
        val frame = graph.car.frames.value
        val values = frame?.values.orEmpty()
        val state = frame?.state
        val tyres = graph.tyres.value
        val rows = metas.mapNotNull { m ->
            val l = live[m.name] ?: return@mapNotNull null
            val b = bindings[m.name]
            val rf = b?.let { raw[it.key] }
            CanData.Row(m.name, m.unit, l.src, l.value, values[m.name], l.ageMs, b, rf,
                b?.let { ages.ageMs(it.key, now) },
                state?.let { CanData.ui(m.name, values, it, tyres) })
        }
        _snap.value = Snapshot(rows, sent, uart, uartTotal, frame?.source ?: "none", raw.size,
            live.count { it.value.src == "c" && it.key !in bindings }, error, now)
    }
}
