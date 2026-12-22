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
data class Attention(
    val kind: Kind, val dest: Dest,
    /** [Kind.Faults]: the block's name, its different codes, its request id ("7E0": «Діагностика» opens on it), of the codes those there now. */
    val what: String = "", val count: Int = 0, val block: String = "", val now: Int = 0,
    /** [Kind.Faults]: a fault for real (red): the lamp is on, or a code has been there now for two minutes. */
    val red: Boolean = false,
) {
    /** [Kind.Faults] with codes there now but no lamp, none for two minutes yet: said in yellow, «present, no lamp». */
    val noLamp get() = kind == Kind.Faults && now > 0 && !red
    /** [Kind.Faults] with no fault there now: only stored codes (no lamp, said quietly). */
    val storedOnly get() = kind == Kind.Faults && now == 0

    /** By importance: the first that holds wins. */
    enum class Kind { NoCloudToken, NoBoard, Faults, NoOverlay, NoMediaAccess, NoMic, JournalPending, CarNotScanned, UpdateReady }
}

/**
 * The most important problem, or null. Pure (AttentionTest).
 *  - [Attention.Kind.NoCloudToken]: «Хмара» has no GitHub token, so neither the board's nor the app's
 *    logs leave the head unit (owner, 2026-12-15) → settings/cloud; first, as nothing else is seen without it;
 *  - [Attention.Kind.NoBoard]: no board up on USB (never while Starting) → service/link (the USB devices the head unit sees);
 *  - [Attention.Kind.Faults]: the poller read fault codes in a block ([faults]: the first block with
 *    any, the engine before the rest) → service/diagnostics, opened on that block (the roof → service/background);
 *  - [Attention.Kind.NoOverlay]: no «over other apps» while the door window or the alert
 *    window is on → settings/permissions;
 *  - [Attention.Kind.NoMediaAccess]: no notification access (now playing) → settings/permissions;
 *  - [Attention.Kind.NoMic]: no microphone while music [playing] (the beat) → settings/permissions;
 *  - [Attention.Kind.JournalPending]: the car journal found a refuel, a top-up or a service to confirm → service/journal;
 *  - [Attention.Kind.CarNotScanned]: the board is up and «Діагностика» has not scanned the car yet, so the
 *    poller reads no block's fault codes (renscan-in-companion.md §3) → service/diagnostics;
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
    cloudToken: Boolean = true,
    carScanned: Boolean = true,
    faults: BlockFaults? = null,
): Attention? {
    fun missing(k: Permissions.Kind) = !perms.has(k) && k !in perms.unavailable
    val link = Dest.Service(ServicePage.Link)
    val permissions = Dest.Settings(SettingsPage.Permissions)
    return when {
        !cloudToken -> Attention(Attention.Kind.NoCloudToken, Dest.Settings(SettingsPage.Cloud))
        state is BoardConnection.State.Waiting -> Attention(Attention.Kind.NoBoard, link)
        // RenScan's base has no roof block: its codes are in «Фонове читання»
        faults != null && faults.tx.equals("74B", true) -> Attention(Attention.Kind.Faults, Dest.Service(ServicePage.Background), faults.title, faults.count,
            now = faults.now, red = faults.long > 0)
        faults != null -> Attention(Attention.Kind.Faults, Dest.Service(ServicePage.Diagnostics), faults.title, faults.count, faults.tx, faults.now,
            red = faults.lamp || faults.long > 0)
        missing(Permissions.Kind.Overlay) && (settings.window || settings.car.doorWhen != "off") ->
            Attention(Attention.Kind.NoOverlay, permissions)
        missing(Permissions.Kind.MediaAccess) -> Attention(Attention.Kind.NoMediaAccess, permissions)
        missing(Permissions.Kind.Mic) && playing -> Attention(Attention.Kind.NoMic, permissions)
        journalPending -> Attention(Attention.Kind.JournalPending, Dest.Service(ServicePage.Journal))
        !carScanned -> Attention(Attention.Kind.CarNotScanned, Dest.Service(ServicePage.Diagnostics))
        update.ready -> Attention(Attention.Kind.UpdateReady, Dest.Settings(SettingsPage.Updates))
        else -> null
    }
}

/**
 * A block with fault codes, as the poller read them: its name (the car file's), how many different
 * codes, its request id, and of them how many are there now (the rest only stored).
 */
data class BlockFaults(val title: String, val count: Int, val tx: String, val now: Int = 0,
                       /** Of [now], there now for two minutes or more (Sources.Source.dtcNowLong). */
                       val long: Int = 0,
                       /** The block's lamp is on (the engine: 0x551's MIL on or blinking). */
                       val lamp: Boolean = false)

/** How long a board problem must last before the line shows it. */
const val BOARD_GRACE_MS = 3_000L
