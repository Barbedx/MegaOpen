package ua.megaopen.companion.update

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.Mo
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.settings.Settings

/**
 * The update off the screen (architecture §4.4): runs in AppGraph.scope, so leaving the
 * Updates page stops nothing, and coming back shows the step it is at. One press updates both
 * from one release, the board first, then, once the new main image answers with the release's
 * version, this app. The board is updated only by this app, over the link and through its
 * recovery image (BoardFlash, mo-protocol-2.0.md §5-6); it has no GitHub client of its own.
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
        /** The board on the link now (its HELLO), or null. */
        fun board(): Mo.Hello?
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
        suspend fun flash(f: Releases.Firmware, data: ByteArray, phase: (BoardFlash.Phase) -> Unit, pct: (Int) -> Unit,
                          log: (String) -> Unit): BoardFlash.Result
        /** The board's HELLO as sessions come and go (null: none up). */
        fun hellos(): Flow<Mo.Hello?> = flowOf(board())
        /** `REBOOT [to]` and its RESULT. */
        suspend fun reboot(to: Int): Mo.Result
        suspend fun setPendingTag(tag: String)
        suspend fun install(r: Releases.Release, progress: (Int) -> Unit)
    }

    private class RealOps(
        private val settings: Settings,
        private val connection: BoardConnection,
        private val updater: Updater,
        private val permissions: Permissions,
    ) : Ops {
        private val port = BoardFlash.LinkPort(connection.usb)
        override fun hellos(): Flow<Mo.Hello?> =
            connection.usb.mo.map { it?.hello }.distinctUntilChanged()
        override suspend fun reboot(to: Int) = port.result(Frames.REBOOT, Mo.reboot(to), BoardFlash.Times.ASK_MS)
        override fun board() = port.current()?.second
        override fun pre() = settings.values.value.pre
        override fun appMine() = Releases.mine(BuildConfig.VERSION_NAME, settings.values.value.installedTag, BuildConfig.RELEASE_TAG)
        override fun appTag() = Releases.tagOf(BuildConfig.VERSION_NAME, settings.values.value.installedTag, BuildConfig.RELEASE_TAG)
        override suspend fun plan(pre: Boolean, appMine: List<Int>?, board: Updater.BoardIs?) = updater.plan(pre, appMine, board)
        override fun canInstall(): Boolean {
            permissions.refresh()
            return permissions.status.value.has(Permissions.Kind.Install)
        }
        override suspend fun firmwareBytes(f: Releases.Firmware, progress: (Int) -> Unit) = updater.firmwareBytes(f, progress)
        override suspend fun flash(f: Releases.Firmware, data: ByteArray, phase: (BoardFlash.Phase) -> Unit, pct: (Int) -> Unit,
                                   log: (String) -> Unit) =
            BoardFlash.flash(port, data, f.version, f.tag, phase, pct, log)
        override suspend fun setPendingTag(tag: String) { settings.setPendingTag(tag) }
        override suspend fun install(r: Releases.Release, progress: (Int) -> Unit) { updater.install(r, progress) }
    }

    /** The app's log ([startAuto]): the board flash's retries go there. */
    private var say: (String) -> Unit = {}

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    private var job: Job? = null
    private val busy get() = job?.isActive == true

    /** The board in its recovery image (§17.3): why, whether its main slot is valid, «start main» going or refused. */
    data class Recovery(val why: String, val mainValid: Boolean, val starting: Boolean = false, val error: String = "")

    private val _recovery = MutableStateFlow<Recovery?>(null)
    /** Null while the board runs its main image or is not there. */
    val recovery: StateFlow<Recovery?> = _recovery

    init {
        scope.launch {
            ops.hellos().collect { h -> _recovery.value = h?.takeIf { it.recovery }?.let { Recovery(it.why, it.mainValid) } }
        }
    }

    /** «Start the main image»: `REBOOT 2` to a board in recovery (not during an update). */
    fun startMain() {
        val r = _recovery.value ?: return
        if (busy || r.starting || !r.mainValid) return
        _recovery.value = r.copy(starting = true, error = "")
        scope.launch {
            val err = try {
                val x = ops.reboot(Mo.TO_MAIN)
                if (x.ok) "" else x.name
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                text(e)
            }
            // ok: the board restarts and its next HELLO (main) clears [recovery]
            _recovery.value?.let { _recovery.value = it.copy(starting = false, error = err) }
        }
    }

    private val _offer = MutableStateFlow<Releases.Plan?>(null)
    /**
     * An update the runner's own check found ([startAuto]), to be asked about once on any screen
     * («Є 2.0.x, оновити?»); [take] or [later] answers it. Null: nothing to ask.
     */
    val offer: StateFlow<Releases.Plan?> = _offer

    /**
     * The check of its own (owner, 2026-12-15: the app must find its update without a press and
     * without a board): [AUTO_FIRST_MS] after the start (the network comes up), then every
     * [AUTO_MS]; a check that failed (no network) again after [AUTO_RETRY_MS]. [say]: the app's log.
     */
    fun startAuto(say: (String) -> Unit = {}) {
        this.say = say
        scope.launch {
            delay(AUTO_FIRST_MS)
            while (true) delay(if (autoCheck(say)) AUTO_MS else AUTO_RETRY_MS)
        }
    }

    /** One check of its own; false when it failed. Leaves alone what the owner is looking at (a run, its result). */
    internal suspend fun autoCheck(say: (String) -> Unit = {}): Boolean {
        val was = _state.value
        if (busy || !(was is UpdateState.Idle || was is UpdateState.UpToDate || was is UpdateState.Failed || was is UpdateState.Available)) return true
        check()
        job?.join()
        return when (val r = _state.value) {
            is UpdateState.Available -> {
                _offer.value = r.plan
                say("update: ${r.plan.tag} found by the app's own check (app ${r.plan.app?.tag ?: "-"}, board ${r.plan.board?.tag ?: "-"}): asked")
                true
            }
            is UpdateState.UpToDate -> { say("update: own check: up to date (${r.appTag.ifEmpty { "this build" }})"); true }
            is UpdateState.Failed -> {
                _state.value = was          // a check nobody asked for leaves no failure on the page
                say("update: own check failed: ${r.message}")
                false
            }
            else -> true
        }
    }

    /** «Оновити» on the offer: the same run as the page's button. */
    fun take() { _offer.value = null; start() }

    /** «Пізніше»: asked again at the next own check (a day later). */
    fun later() { _offer.value = null }

    /** Idle / UpToDate / Failed / NotTaken / Late / Done → Checking → UpToDate | Available | Failed. Ignored while Checking or Running. */
    fun check() {
        if (busy) return
        _state.value = UpdateState.Checking
        job = scope.launch {
            _state.value = try {
                val bi = ops.board()?.let { Updater.boardIs(it) }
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

    /** Available (or NeedsInstallPermission once granted) → Running → Done | Failed | NotTaken | Late; or NeedsInstallPermission. */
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
                    ops.board() ?: throw NoBoard()
                    val data = ops.firmwareBytes(f) { v -> if (step == Step.BoardDownload) at(Step.BoardDownload, v.coerceIn(0, 100)) }
                    val res = ops.flash(f, data, { p ->
                        when (p) {
                            BoardFlash.Phase.Recovery -> go(Step.BoardRecovery)
                            BoardFlash.Phase.Write -> go(Step.BoardWrite, 0)
                            BoardFlash.Phase.Reboot -> go(Step.BoardReboot)
                            BoardFlash.Phase.Confirm -> go(Step.BoardConfirm)
                        }
                    }, { p -> if (step == Step.BoardWrite) at(Step.BoardWrite, p.coerceIn(0, 100)) }, say)
                    when (res) {
                        is BoardFlash.Result.Ok -> {}
                        is BoardFlash.Result.OtherVersion -> {
                            _state.value = UpdateState.NotTaken(f.tag, res.fw, recovery = false)
                            return@launch
                        }
                        is BoardFlash.Result.StayedInRecovery -> {
                            _state.value = UpdateState.NotTaken(f.tag, "", recovery = true)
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

    companion object {
        /** [UpdateState.Failed.message] when the plan has a board image and no board is reached: the page says it in words. */
        const val NO_BOARD = "no board"
        /** The own check: this long after the start, then once a day, a failed one again sooner. */
        const val AUTO_FIRST_MS = 30_000L
        const val AUTO_MS = 24 * 3_600_000L
        const val AUTO_RETRY_MS = 30 * 60_000L

        private fun text(e: Exception) = e.message ?: e.javaClass.simpleName
    }
}
