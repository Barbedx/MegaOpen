package ua.megaopen.companion.ui.service.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.ActionRow

/**
 * Service › Settings snapshot: every Android setting into the board's log, to find what the
 * head unit's own modes write (diag/SettingsSnapshot.kt): press, change the mode, press
 * again. Runs on the app's scope. Copied from the old More screen's snapshot row.
 */
@Composable
fun SnapshotPage(graph: AppGraph) {
    val board by graph.connection.board.collectAsStateWithLifecycle()
    var sent by rememberSaveable { mutableStateOf(false) }

    ServicePageColumn {
        Group(stringResource(R.string.page_snapshot), first = true) {
            Line(stringResource(R.string.diag_snapshot_note))
            if (board == null) Line(stringResource(R.string.svc_no_board), main = true)
            ActionRow(stringResource(R.string.diag_snapshot), stringResource(R.string.svc_snapshot_send), enabled = board != null,
                note = if (sent) stringResource(R.string.diag_snapshot_sent) else null) {
                sent = true
                graph.scope.launch(Dispatchers.IO) { graph.snapshot.full() }
            }
        }
    }
}
