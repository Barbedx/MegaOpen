package ua.megaopen.companion.ui.settings.pages

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.map.MapFile
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.toast

/** Settings › «Карта» (`map`; docs/design/street-map.md): the file, the round map over the car, which way is up. */
@Composable
fun MapPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val file by graph.mapFile.state.collectAsStateWithLifecycle()
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) graph.mapFile.import(u) }
    val noPicker = stringResource(R.string.map_no_picker)

    SettingsColumn {
        val f = file
        when (f) {
            is MapFile.State.Ready -> StatusRow(stringResource(R.string.map_region), RowState.Ok, stringResource(R.string.map_ready, mb(f.bytes)),
                stringResource(R.string.map_open)) { nav.go(Dest.CarMap) }
            is MapFile.State.Working -> StatusRow(stringResource(R.string.map_region), RowState.Idle, stringResource(R.string.map_getting, f.pct),
                stringResource(R.string.map_stop)) { graph.mapFile.stop() }
            is MapFile.State.Failed -> StatusRow(stringResource(R.string.map_region), RowState.Bad, stringResource(when (f.fault) {
                MapFile.Fault.NO_ROOM -> R.string.map_f_room
                MapFile.Fault.NETWORK -> R.string.map_f_network
                MapFile.Fault.NOT_PUBLISHED -> R.string.map_f_not_published
                MapFile.Fault.BROKEN -> R.string.map_f_broken
                MapFile.Fault.NOT_A_MAP -> R.string.map_f_not_a_map
            }))
            MapFile.State.None -> StatusRow(stringResource(R.string.map_region), RowState.Idle, stringResource(R.string.map_none))
        }
        if (f !is MapFile.State.Working) {
            if (f !is MapFile.State.Ready) ActionRow(stringResource(R.string.map_download), stringResource(R.string.map_download_go),
                stringResource(R.string.map_download_note, mb(MapFile.SIZE))) { graph.mapFile.download() }
            ActionRow(stringResource(R.string.map_from_file), stringResource(R.string.map_from_file_go), stringResource(R.string.map_from_file_note)) {
                // some head units have no document picker at all
                try { pick.launch(arrayOf("*/*")) } catch (_: android.content.ActivityNotFoundException) { toast(ctx, noPicker) }
            }
            if (f is MapFile.State.Ready) ActionRow(stringResource(R.string.map_delete), stringResource(R.string.map_delete_go)) { graph.mapFile.delete() }
        }
        if (!perms.has(Permissions.Kind.Location)) PermissionLink(stringResource(R.string.map_no_permission))
        ToggleRow(stringResource(R.string.map_mini), s.mapMini, stringResource(R.string.map_mini_note)) { on -> graph.save { setMapMini(on) } }
        ToggleRow(stringResource(R.string.map_north_up), s.mapNorth, stringResource(R.string.map_north_note)) { on -> graph.save { setMapNorth(on) } }
        PageNote(stringResource(R.string.map_privacy))
        PageNote(stringResource(R.string.map_credits))
    }
}

private fun mb(bytes: Long): String = (bytes / 1_000_000).toString()
