package ua.megaopen.companion.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.diag.ElmPipe
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow
import ua.megaopen.companion.ui.ToggleRow

/**
 * Settings › Connection (architecture §3.8): the board is on the head unit's USB, the only
 * way since 2.0 (docs/design/megaopen-2.0.md §14, decision 3), so nothing to choose here;
 * autostart and the OBD bridge. The link's details are Service › Link.
 */
@Composable
fun ConnectionPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    SettingsColumn {
        Heading(stringResource(R.string.conn_title), first = true)
        PageNote(stringResource(R.string.conn_note))
        ToggleRow(stringResource(R.string.conn_autostart), s.autostart, stringResource(R.string.conn_autostart_note)) { v ->
            graph.save { setAutostart(v) }
        }
        ObdBridge(graph)
    }
}

// «OBD-міст» (diag/ElmPipe): the switch and the pipe's state.
@Composable
private fun ObdBridge(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val st by graph.obd.status.collectAsStateWithLifecycle()
    Heading(stringResource(R.string.obd_title))
    ToggleRow(stringResource(R.string.obd_on), s.obdOn, stringResource(R.string.obd_on_note)) { v -> graph.save { setObdOn(v) } }
    ToggleRow(stringResource(R.string.read_ids), s.readIds, stringResource(R.string.read_ids_note)) { v -> graph.save { setReadIds(v) } }
    if (!s.obdOn) return
    val (state, word) = when (st.state) {
        ElmPipe.State.Off -> RowState.Idle to R.string.obd_state_off
        ElmPipe.State.Listening -> RowState.Idle to R.string.obd_state_listening
        ElmPipe.State.Client -> RowState.Ok to R.string.obd_state_client
        ElmPipe.State.Failed -> RowState.Bad to R.string.obd_state_failed
    }
    val parts = listOfNotNull(stringResource(word), stringResource(R.string.obd_counts, st.commands),
        st.lastError.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.obd_error, it) })
    StatusRow(stringResource(R.string.obd_state), state, parts.joinToString(" · "))
}
