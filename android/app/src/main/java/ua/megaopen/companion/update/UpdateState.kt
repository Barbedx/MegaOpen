package ua.megaopen.companion.update

/**
 * What the update is doing (architecture §4.4), [UpdateRunner.state]. The Updates page
 * shows all of it; the overview shows only the «update ready» mark ([Available]) and a bar
 * while [Running]. Order of a run: the board first, then the app ([Step]).
 *
 * The runner writes no words: [Failed.message] is the exception's own text, and the page
 * puts it in a sentence; [RolledBack.why] is the board's code word (src/app/OtaTrial.cpp
 * rollbackWhy: hung, crashed, power_cut, low_voltage, no_start, else a reset), the page
 * says it in words (the old More screen did it as rollbackWhyText).
 */
sealed interface UpdateState {
    /** Nothing checked yet in this process (or dismissed). */
    data object Idle : UpdateState

    /** Asking GitHub and the board. */
    data object Checking : UpdateState

    /**
     * Nothing newer for either. [appTag]: the tag this app is ("" when unknown),
     * [boardTag]: the board's (null: no board reached).
     */
    data class UpToDate(val appTag: String, val boardTag: String?) : UpdateState

    /** [plan] has something to install ([Releases.Plan.nothing] is false); [boardNow]: the board's tag now, null without a board. */
    data class Available(val plan: Releases.Plan, val boardNow: String?) : UpdateState

    /**
     * A run of [tag]: [steps] are this run's (see [stepsOf]), [step] the one going now,
     * [percent] 0..100 or null when it cannot be told (a reboot, the board's confirm).
     */
    data class Running(val tag: String, val steps: List<Step>, val step: Step, val percent: Int?) : UpdateState

    /**
     * The plan has an app to install and Android does not let this app install packages:
     * nothing started (the board is not touched either). The page leads to
     * `settings/permissions` (Permissions.Kind.Install); after the grant, [UpdateRunner.start] again.
     */
    data class NeedsInstallPermission(val plan: Releases.Plan) : UpdateState

    /** All done for [tag]; [appPending]: the system's install dialog is up (the app restarts on its own). */
    data class Done(val tag: String, val appPending: Boolean) : UpdateState

    /** Stopped at [step] (null: during the check) with [message] (the exception's text, no board, a bad SHA…). */
    data class Failed(val step: Step?, val message: String) : UpdateState

    /** The board took the image but went back: it runs [runningTag], [wanted] did not stay, [why] its code word. */
    data class RolledBack(val runningTag: String, val wanted: String, val why: String) : UpdateState

    /** The board did not come back with [wanted] in time (BoardFlash.Result.Late): it may still; check again later. */
    data class Late(val wanted: String) : UpdateState
}

/** A run's steps, in the order they go: the board's five, then the app's two. */
enum class Step(val board: Boolean) {
    BoardDownload(true),
    BoardSend(true),
    BoardWrite(true),
    BoardReboot(true),
    BoardConfirm(true),
    AppDownload(false),
    AppInstall(false),
}

/** The steps a run of [plan] goes through: the board's when it has an image, the app's when it has an APK. */
fun stepsOf(plan: Releases.Plan): List<Step> =
    Step.entries.filter { if (it.board) plan.board != null else plan.app != null }

/** There is something to install (the overview's mark). */
val UpdateState.ready: Boolean get() = this is UpdateState.Available || this is UpdateState.NeedsInstallPermission
