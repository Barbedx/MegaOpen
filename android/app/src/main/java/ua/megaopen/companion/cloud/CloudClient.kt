package ua.megaopen.companion.cloud

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.board.Board
import java.util.WeakHashMap

/**
 * Settings › Cloud's talk with the board (docs/design/cloud-sync.md §2.2, §2.4): `/api/cloud`
 * and its devices through whichever way to the board is up ([board]: USB, Bluetooth or WiFi,
 * BoardConnection decides). The board keeps the token and does the syncing; the app only shows
 * its answer and sends the owner's changes. Everything runs in [scope] (AppGraph.scope): leaving
 * the page never cancels a change half way; [open]/[close] only start and stop the reading.
 */
class CloudClient(
    private val scope: CoroutineScope,
    private val board: StateFlow<Board?>,
    private val now: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val _state = MutableStateFlow<CloudScreen>(CloudScreen.NoBoard)
    val state: StateFlow<CloudScreen> = _state

    private var poll: Job? = null
    private val sends = Mutex()
    /** When the list of devices was last asked for afresh (now()), 0: never. */
    private var devicesAskedMs = 0L

    /** The page is shown: read the board now and every few seconds, the device list once afresh. */
    fun open() {
        if (poll?.isActive == true) return
        poll = scope.launch {
            board.collectLatest { b ->
                if (b == null) {
                    _state.value = CloudScreen.NoBoard
                    return@collectLatest
                }
                if (_state.value !is CloudScreen.Ready) _state.value = CloudScreen.Loading
                read(b)
                if (devicesStale()) devices(b, refresh = true) else devices(b, refresh = false)
                while (true) {
                    val r = _state.value as? CloudScreen.Ready
                    val quick = r != null && (r.view.conn.busy || r.devices.loading ||
                        r.view.cats.any { it.state == "sending" })
                    delay(if (quick) QUICK_MS else POLL_MS)
                    read(b)
                    if ((_state.value as? CloudScreen.Ready)?.devices?.loading == true) devices(b, refresh = false)
                }
            }
        }
    }

    /** The page is gone: stop reading (a change already sent still finishes). */
    fun close() {
        poll?.cancel()
        poll = null
    }

    /** Read `/api/cloud` once now. */
    fun refresh() {
        scope.launch { board.value?.let { read(it) } }
    }

    // ---- the owner's changes: POST, then read the answer again --------------------------

    /** One category's switch(es): on, autoPull (car), limitMB (can). */
    fun setCat(id: String, change: CatChange) {
        patch { v -> v.copy(cats = v.cats.map { c ->
            if (c.id != id) c else c.copy(on = change.on ?: c.on, autoPull = change.autoPull ?: c.autoPull,
                limitMB = change.limitMB ?: c.limitMB)
        }) }
        send(PATH, CloudRequests.set(cats = mapOf(id to change)))
    }

    /** The board's name for people; "" goes back to the folder's id. */
    fun rename(name: String) = send(PATH, CloudRequests.set(name = name.trim()))

    fun setRepo(repo: String) = send(PATH, CloudRequests.set(repo = repo.trim()))

    /** A new token; never kept here, never shown again. */
    fun setToken(token: String) = send(PATH, CloudRequests.set(token = token.trim()))

    /** «Синхронізувати зараз»: everything that is on. */
    fun sync() = send(ACT, CloudRequests.act(null, "sync"))

    /** One category's act: check, pull or push (only those in its `acts`). */
    fun act(cat: String, what: String) = send(ACT, CloudRequests.act(cat, what))

    /** «оновити» the device list: the board reads the repository's root again. */
    fun refreshDevices() {
        scope.launch { board.value?.let { devices(it, refresh = true) } }
    }

    private fun send(path: String, body: JSONObject) {
        scope.launch {
            val b = board.value
            if (b == null) {
                _state.value = CloudScreen.NoBoard
                return@launch
            }
            sends.withLock {
                setReady { it.copy(sending = true, error = "") }
                val err = try {
                    val r = b.postJson(path, body)
                    if (r.code == 200) "" else r.text().trim().takeIf { it.isNotEmpty() && it.length <= 40 && !it.contains(' ') }
                        ?: "http_${r.code}"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    E_LINK
                }
                setReady { it.copy(sending = false, error = err) }
                read(b)
            }
        }
    }

    private suspend fun read(b: Board) {
        try {
            val r = b.request("GET", PATH)
            if (r.code != 200) {
                if (_state.value !is CloudScreen.Ready) _state.value = CloudScreen.Failed(r.code)
                return
            }
            val v = CloudView.parse(r.text())
            val cur = _state.value as? CloudScreen.Ready
            _state.value = cur?.copy(view = v, atMs = now()) ?: CloudScreen.Ready(v, CloudDevices.NONE, now())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // One lost answer keeps what was shown; with nothing shown yet, say so.
            if (_state.value !is CloudScreen.Ready) _state.value = CloudScreen.Failed(0)
        }
    }

    private suspend fun devices(b: Board, refresh: Boolean) {
        try {
            if (refresh) devicesAskedMs = now().coerceAtLeast(1)
            val r = b.request("GET", if (refresh) "$DEVICES?refresh=1" else DEVICES)
            if (r.code != 200) return
            val d = CloudDevices.parse(r.text())
            setReady { it.copy(devices = d) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // the list is only for showing: the next pass asks again
        }
    }

    private fun devicesStale(): Boolean {
        val r = _state.value as? CloudScreen.Ready
        val agoS = r?.devices?.agoS
        return devicesAskedMs == 0L || agoS == null || agoS > DEVICES_STALE_S
    }

    private inline fun setReady(f: (CloudScreen.Ready) -> CloudScreen.Ready) {
        (_state.value as? CloudScreen.Ready)?.let { _state.value = f(it) }
    }

    /** Show a switch where the owner put it at once; the board's next answer has the last word. */
    private inline fun patch(f: (CloudView) -> CloudView) = setReady { it.copy(view = f(it.view)) }

    companion object {
        const val PATH = "/api/cloud"
        const val ACT = "/api/cloud/act"
        const val DEVICES = "/api/cloud/devices"
        /** The app's own error code: the board did not answer the change (strings: cl_e_link). */
        const val E_LINK = "link"
        const val POLL_MS = 5_000L
        /** While something is moving (sending, the list loading). */
        const val QUICK_MS = 1_500L
        /** The list is read afresh when the page opens and it is older than this (Cloud.h devices()). */
        const val DEVICES_STALE_S = 60L

        private val clients = WeakHashMap<AppGraph, CloudClient>()

        /**
         * The one client of [graph]. CONTRACT REQUEST: an `AppGraph.cloud` (App.kt is frozen for
         * this package); until then it lives beside the graph here.
         */
        fun of(graph: AppGraph): CloudClient = synchronized(clients) {
            clients.getOrPut(graph) { CloudClient(graph.scope, graph.connection.board) }
        }
    }
}
