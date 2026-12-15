package ua.megaopen.companion.ui.overview

import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.settings.Settings
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.ServicePage
import ua.megaopen.companion.ui.shell.SettingsPage
import ua.megaopen.companion.update.UpdateState
import ua.megaopen.companion.update.ready

/**
 * The overview's action line (architecture §4.5): the one problem that matters most now,
 * and where a tap leads. AppGraph.attention holds it (null: nothing wrong).
 */
data class Attention(val kind: Kind, val dest: Dest) {
    /** By importance: the first that holds wins. */
    enum class Kind { NoBoard, BoardLost, NoOverlay, NoMediaAccess, NoMic, JournalPending, UpdateReady }
}

/**
 * The most important problem, or null. Pure (AttentionTest).
 *  - [Attention.Kind.NoBoard]: searching, not found, or the one allowed way is not up
 *    (never while Starting) → settings/connection;
 *  - [Attention.Kind.BoardLost]: the WiFi board stopped answering → settings/connection;
 *  - [Attention.Kind.NoOverlay]: no «over other apps» while the door window or the alert
 *    window is on → settings/permissions;
 *  - [Attention.Kind.NoMediaAccess]: no notification access (now playing) → settings/permissions;
 *  - [Attention.Kind.NoMic]: no microphone while music [playing] (the beat) → settings/permissions;
 *  - [Attention.Kind.JournalPending]: the car journal found a refuel, a top-up or a service to confirm → service/journal;
 *  - [Attention.Kind.UpdateReady]: an update to install → settings/updates.
 * A kind in [Permissions.Status.unavailable] is never raised.
 *
 * AppGraph holds a board problem back for [BOARD_GRACE_MS] (a connection being made is not a problem).
 */
fun attention(
    state: BoardConnection.State,
    perms: Permissions.Status,
    settings: Settings.Values,
    update: UpdateState,
    playing: Boolean,
    journalPending: Boolean = false,
): Attention? {
    fun missing(k: Permissions.Kind) = !perms.has(k) && k !in perms.unavailable
    val connection = Dest.Settings(SettingsPage.Connection)
    val permissions = Dest.Settings(SettingsPage.Permissions)
    return when {
        state is BoardConnection.State.Searching || state is BoardConnection.State.NotFound ||
            state is BoardConnection.State.Waiting -> Attention(Attention.Kind.NoBoard, connection)
        state is BoardConnection.State.Lost -> Attention(Attention.Kind.BoardLost, connection)
        missing(Permissions.Kind.Overlay) && (settings.window || settings.car.doorWhen != "off") ->
            Attention(Attention.Kind.NoOverlay, permissions)
        missing(Permissions.Kind.MediaAccess) -> Attention(Attention.Kind.NoMediaAccess, permissions)
        missing(Permissions.Kind.Mic) && playing -> Attention(Attention.Kind.NoMic, permissions)
        journalPending -> Attention(Attention.Kind.JournalPending, Dest.Service(ServicePage.Journal))
        update.ready -> Attention(Attention.Kind.UpdateReady, Dest.Settings(SettingsPage.Updates))
        else -> null
    }
}

/** How long a board problem must last before the line shows it. */
const val BOARD_GRACE_MS = 3_000L
