package ua.megaopen.companion.update

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.settings.Settings

/**
 * The update off the screen (architecture §4.4): runs in AppGraph.scope, so leaving the
 * Updates page stops nothing, and coming back shows the step it is at. The logic moves
 * here from MoreScreen.UpdatesSection (package P03); this is the skeleton: [state] stays
 * [UpdateState.Idle] and the calls do nothing.
 *
 * The constructor is the contract (AppGraph builds it): [app] for the strings and the
 * install, [permissions] for the install check ([Permissions.Kind.Install]).
 */
@Suppress("unused", "UNUSED_PARAMETER")
class UpdateRunner(
    private val app: Application,
    private val scope: CoroutineScope,
    private val settings: Settings,
    private val connection: BoardConnection,
    private val updater: Updater,
    private val permissions: Permissions,
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    /** Idle / UpToDate / Failed / RolledBack / Late / Done → Checking → UpToDate | Available | Failed. Ignored while Checking or Running. */
    fun check() {}

    /** Available (or NeedsInstallPermission once granted) → Running → Done | Failed | RolledBack | Late; or NeedsInstallPermission. */
    fun start() {}

    /** Back to Idle from any state but Running. */
    fun dismiss() {}
}
