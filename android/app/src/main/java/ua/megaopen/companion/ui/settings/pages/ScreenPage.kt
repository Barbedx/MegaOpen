package ua.megaopen.companion.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.screen.ScreenLevel
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow
import ua.megaopen.companion.ui.ToggleRow

/** Settings › Screen brightness (screen/ScreenBrightness): the switch, the permission it needs, what it does now. */
@Composable
fun ScreenPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    val now by graph.screen.now.collectAsStateWithLifecycle()
    SettingsColumn {
        ToggleRow(stringResource(R.string.scr_auto), s.screenAuto, stringResource(R.string.scr_auto_note)) { v -> graph.save { setScreenAuto(v) } }
        if (!s.screenAuto) return@SettingsColumn
        if (Permissions.Kind.WriteSettings in perms.missing) { PermissionLink(stringResource(R.string.scr_no_permission)); return@SettingsColumn }
        val (state, word) = when (now.mode) {
            ScreenLevel.Mode.Day -> RowState.Ok to R.string.scr_day
            ScreenLevel.Mode.Dusk -> RowState.Ok to R.string.scr_dusk
            ScreenLevel.Mode.Night -> RowState.Ok to R.string.scr_night
            ScreenLevel.Mode.Hand -> RowState.Idle to R.string.scr_hand
            ScreenLevel.Mode.Unknown -> RowState.Idle to R.string.scr_unknown
            ScreenLevel.Mode.GaveUp -> RowState.Warn to R.string.scr_gave_up
            ScreenLevel.Mode.NoBoard, null -> RowState.Idle to R.string.scr_no_board
        }
        StatusRow(stringResource(R.string.scr_now), state,
            stringResource(word) + if (now.level > 0) " · " + stringResource(R.string.scr_level, ((now.level * 100 + 127) / 255).coerceAtLeast(1)) else "")
        PageNote(stringResource(R.string.scr_hand_note))
    }
}
