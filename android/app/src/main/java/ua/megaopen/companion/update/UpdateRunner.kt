package ua.megaopen.companion.update

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.link.HttpWire
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.settings.Settings

/**
 * The update off the screen (architecture §4.4): runs in AppGraph.scope, so leaving the
 * Updates page stops nothing, and coming back shows the step it is at. The logic of the
 * old More screen's updates section: one press updates both from one release, the board first
 * (over the link, or its own address when this device reaches it), then, once the board
 * answers with the release's tag, this app. Without the app the board updates itself from
 * GitHub over WiFi (src/net/GhOta.*).
 *
 * The constructor is the contract (AppGraph builds it): [permissions] for the install
 * check ([Permissions.Kind.Install]). Everything the runner touches outside goes through
 * [Ops], so the tests run it on a made-up board and GitHub (UpdateRunnerTest).
 */
class UpdateRunner internal constructor(private val scope: CoroutineScope, private val ops: Ops) {

    @Suppress("UNUSED_PARAMETER")
    constructor(
        app: Application,
        scope: CoroutineScope,
        settings: Settings,
        connection: BoardConnection,
        updater: Updater,
        permissions: Permissions,
    ) : this(scope, RealOps(settings, connection, updater, permissions))

    /** What the runner needs from the world; [RealOps] in the app, a made-up one in the tests. */
    internal interface Ops {
        /** The board the app reaches now, or null. */
        fun board(): Board?
        suspend fun boardIs(board: Board): Updater.BoardIs
        /** The settings' «test versions (rc)». */
        fun pre(): Boolean
        /** What this app is ([Releases.mine]). */
        fun appMine(): List<Int>?
        /** This app's tag as the page shows it ("" when unknown). */
        fun appTag(): String
        suspend fun plan(pre: Boolean, appMine: List<Int>?, board: Updater.BoardIs?): Releases.Plan?
        /** Android lets this app install packages (read afresh). */
        fun canInstall(): Boolean
        suspend fun firmwareBytes(f: Releases.Firmware, progress: (Int) -> Unit): ByteArray
        suspend fun direct(board: Board): Board = BoardFlash.direct(board)
        suspend fun flash(send: Board, now: () -> Board?, f: Releases.Firmware, data: ByteArray, onBoardPct: (Int) -> Unit): BoardFlash.Result =
            BoardFlash.flash(send, now, f, data, onBoardPct)
        suspend fun setPendingTag(tag: String)
        suspend fun install(r: Releases.Release, progress: (Int) -> Unit)
    }

    private class RealOps(
        private val settings: Settings,
        private val connection: BoardConnection,
        private val updater: Updater,
        private val permissions: Permissions,
    ) : Ops {
        override fun board() = connection.board.value
        override suspend fun boardIs(board: Board) = updater.boardIs(board)
        override fun pre() = settings.values.value.pre
        override fun appMine() = Releases.mine(BuildConfig.VERSION_NAME, settings.values.value.installedTag, BuildConfig.RELEASE_TAG)
        override fun appTag() = settings.values.value.installedTag.ifEmpty { BuildConfig.RELEASE_TAG }
        override suspend fun plan(pre: Boolean, appMine: List<Int>?, board: Updater.BoardIs?) = updater.plan(pre, appMine, board)
        override fun canInstall(): Boolean {
            permissions.refresh()
            return permissions.status.value.has(Permissions.Kind.Install)
        }
        override suspend fun firmwareBytes(f: Releases.Firmware, progress: (Int) -> Unit) = updater.firmwareBytes(f, progress)
        override suspend fun setPendingTag(tag: String) { settings.setPendingTag(tag) }
        override suspend fun install(r: Releases.Release, progress: (Int) -> Unit) { updater.install(r, progress) }
    }

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    private var job: Job? = null
    private val busy get() = job?.isActive == true

    /** Idle / UpToDate / Failed / RolledBack / Late / Done → Checking → UpToDate | Available | Failed. Ignored while Checking or Running. */
    fun check() {
        if (busy) return
        _state.value = UpdateState.Checking
        job = scope.launch {
            _state.value = try {
                val bi = ops.board()?.let { ops.boardIs(it) }
                val p = ops.plan(ops.pre(), ops.appMine(), bi)
                if (p == null || p.nothing) UpdateState.UpToDate(ops.appTag(), bi?.tag)
                else UpdateState.Available(p, bi?.tag)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UpdateState.Failed(null, text(e))
            }
        }
    }

    /** Available (or NeedsInstallPermission once granted) → Running → Done | Failed | RolledBack | Late; or NeedsInstallPermission. */
    fun start() {
        if (busy) return
        val plan = when (val s = _state.value) {
            is UpdateState.Available -> s.plan
            is UpdateState.NeedsInstallPermission -> s.plan
            else -> return
        }
        if (plan.nothing) return
        // Asked before anything starts: a board updated and the app left behind is what this avoids.
        if (plan.app != null && !ops.canInstall()) {
            _state.value = UpdateState.NeedsInstallPermission(plan)
            return
        }
        val steps = stepsOf(plan)
        var step = steps.first()
        fun at(s: Step, pct: Int?) { _state.value = UpdateState.Running(plan.tag, steps, s, pct) }
        fun go(s: Step, pct: Int? = null) { step = s; at(s, pct) }
        go(step, 0)
        job = scope.launch {
            try {
                val f = plan.board
                if (f != null) {
                    val b = ops.board() ?: throw NoBoard()
                    val data = ops.firmwareBytes(f) { v -> if (step == Step.BoardDownload) at(Step.BoardDownload, v.coerceIn(0, 100)) }
                    go(Step.BoardSend)
                    // The board's requests tell the steps: its percent while it writes, the end
                    // of the upload (it reboots then), its first answer after: from there «confirm» lasts
                    // until flash returns Ok, i.e. the board runs the new tag and has confirmed it
                    // (BoardFlash.confirmed, `ota.trial` false); the app installs only after that.
                    var uploaded = false
                    val watch = { r: Board ->
                        Watched(r) { path, answered ->
                            when {
                                path == "/ota/upload" -> { uploaded = true; go(Step.BoardReboot) }
                                uploaded && answered && step == Step.BoardReboot -> go(Step.BoardConfirm)
                            }
                        }
                    }
                    val send = watch(ops.direct(b))
                    val res = ops.flash(send, { ops.board()?.let(watch) }, f, data) { p ->
                        if (!uploaded) go(Step.BoardWrite, p.coerceIn(0, 100))
                    }
                    when (res) {
                        is BoardFlash.Result.Ok -> {}
                        is BoardFlash.Result.RolledBack -> {
                            _state.value = UpdateState.RolledBack(res.runningTag, f.tag, res.why)
                            return@launch
                        }
                        is BoardFlash.Result.Late -> {
                            _state.value = UpdateState.Late(f.tag)
                            return@launch
                        }
                    }
                }
                val r = plan.app
                if (r != null) {
                    go(Step.AppDownload, 0)
                    ops.setPendingTag(r.tag)
                    ops.install(r) { v ->
                        if (v >= 100) { if (step != Step.AppInstall) go(Step.AppInstall) }
                        else if (step == Step.AppDownload) at(Step.AppDownload, v.coerceAtLeast(0))
                    }
                }
                _state.value = UpdateState.Done(plan.tag, appPending = r != null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NoBoard) {
                _state.value = UpdateState.Failed(Step.BoardDownload, NO_BOARD)
            } catch (e: Exception) {
                _state.value = UpdateState.Failed(step, text(e))
            }
        }
    }

    /** Back to Idle from any state but Running (a check going on is dropped). */
    fun dismiss() {
        if (_state.value is UpdateState.Running) return
        job?.cancel()
        job = null
        _state.value = UpdateState.Idle
    }

    private class NoBoard : Exception(NO_BOARD)

    /**
     * [board] as it is, telling [seen] about each request: its path and whether the board
     * answered at all (a reboot is requests that fail). What it answered is not looked at.
     */
    private class Watched(private val board: Board, private val seen: (String, Boolean) -> Unit) : Board {
        override val via get() = board.via
        override val label get() = board.label
        override val fw get() = board.fw
        override suspend fun request(method: String, path: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Long): HttpWire.Response {
            val r = try {
                board.request(method, path, headers, body, timeoutMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                seen(path.substringBefore('?'), false)
                throw e
            }
            seen(path.substringBefore('?'), true)
            return r
        }
    }

    companion object {
        /** [UpdateState.Failed.message] when the plan has a board image and no board is reached: the page says it in words. */
        const val NO_BOARD = "no board"

        private fun text(e: Exception) = e.message ?: e.javaClass.simpleName
    }
}
