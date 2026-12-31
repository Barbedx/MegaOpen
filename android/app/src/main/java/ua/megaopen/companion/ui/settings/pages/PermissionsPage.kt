package ua.megaopen.companion.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.perm.rememberPermissionRequest
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow

/**
 * Settings › Permissions (architecture §4.6, mockup «Дозволи»): the seven, each its state in
 * colour and word, and for one not granted the button to the system's dialog or screen
 * ([rememberPermissionRequest]). The only screen in the app with these buttons; MainActivity
 * reads the state again in onResume, on the way back.
 */
@Composable
fun PermissionsPage(graph: AppGraph) {
    val st by graph.permissions.status.collectAsStateWithLifecycle()
    val ask = rememberPermissionRequest(graph.permissions)
    LaunchedEffect(Unit) { graph.permissions.refresh() }

    SettingsColumn {
        for (k in Permissions.Kind.entries) {
            val why = stringResource(k.why)
            when {
                st.has(k) -> StatusRow(stringResource(k.title), RowState.Ok, stringResource(R.string.set_perm_ok) + " · " + why)
                k in st.unavailable -> StatusRow(stringResource(k.title), RowState.Idle, stringResource(R.string.set_perm_unavailable) + " · " + why)
                else -> StatusRow(stringResource(k.title), RowState.Warn, stringResource(R.string.set_perm_missing) + " · " + why,
                    action = stringResource(R.string.set_perm_allow)) { ask(k) }
            }
        }
        PageNote(stringResource(R.string.set_perm_note))
    }
}
