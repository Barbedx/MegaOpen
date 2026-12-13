package ua.megaopen.companion.ui.settings.pages

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.board.Discovery
import ua.megaopen.companion.diag.ElmBridge
import ua.megaopen.companion.link.BleLink
import ua.megaopen.companion.link.BlePermissions
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.settings.ConnMode
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.bleText
import ua.megaopen.companion.ui.rememberClock
import ua.megaopen.companion.ui.toast

/**
 * Settings › Connection (architecture §3.8): the way to the board, the board on Bluetooth
 * (chosen once in a picker), the WiFi address, autostart. Copied from the old More screen's
 * ConnectionSection, BleBoardRow and BlePicker; the permission buttons are the Permissions
 * page's now (a link here when Bluetooth is not allowed).
 */
@Composable
fun ConnectionPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    SettingsColumn {
        Heading(stringResource(R.string.conn_title), first = true)
        RadioRows(stringResource(R.string.conn_mode), listOf(
            ConnMode.Auto to stringResource(R.string.conn_mode_auto),
            ConnMode.Usb to stringResource(R.string.conn_mode_usb),
            ConnMode.Ble to stringResource(R.string.conn_mode_ble),
            ConnMode.Wifi to stringResource(R.string.conn_mode_wifi),
        ), s.connMode) { m -> graph.save { setConnMode(m) } }
        ToggleRow(stringResource(R.string.conn_autostart), s.autostart, stringResource(R.string.conn_autostart_note)) { v ->
            graph.save { setAutostart(v) }
        }
        if (s.connMode.ble) BleBoard(graph)
        if (s.connMode.wifi) WifiHost(graph)
        ObdBridge(graph)
    }
}

// «OBD-міст» (diag/ElmBridge): the switch, the network option and the bridge's state.
@Composable
private fun ObdBridge(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val st by graph.obd.status.collectAsStateWithLifecycle()
    Heading(stringResource(R.string.obd_title))
    ToggleRow(stringResource(R.string.obd_on), s.obdOn, stringResource(R.string.obd_on_note)) { v -> graph.save { setObdOn(v) } }
    if (!s.obdOn) return
    ToggleRow(stringResource(R.string.obd_any), s.obdAny, stringResource(R.string.obd_any_note)) { v -> graph.save { setObdAny(v) } }
    val (state, word) = when (st.state) {
        ElmBridge.State.Off -> RowState.Idle to R.string.obd_state_off
        ElmBridge.State.Listening -> RowState.Idle to R.string.obd_state_listening
        ElmBridge.State.Client -> RowState.Ok to R.string.obd_state_client
        ElmBridge.State.Failed -> RowState.Bad to R.string.obd_state_failed
    }
    val parts = listOfNotNull(stringResource(word), stringResource(R.string.obd_counts, st.commands),
        st.lastError.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.obd_error, it) })
    StatusRow(stringResource(R.string.obd_state), state, parts.joinToString(" · "))
}

// The board on Bluetooth: chosen once (a picker over the paired devices and a scan), then
// connected to by its address.
@Composable
private fun BleBoard(graph: AppGraph) {
    val ctx = LocalContext.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val ble by graph.ble.state.collectAsStateWithLifecycle()
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    val allowed = perms.has(Permissions.Kind.Bluetooth)

    Heading(stringResource(R.string.conn_ble))
    ActionRow(
        label = if (s.bleAddress.isEmpty()) stringResource(R.string.conn_ble_none)
                else stringResource(R.string.conn_ble_chosen, s.bleName.ifEmpty { s.bleAddress }, s.bleAddress),
        action = stringResource(R.string.conn_ble_pick),
        note = stringResource(R.string.set_ble_state) + ": " + bleText(ctx, ble, rememberClock()),
        enabled = allowed,
    ) {
        if (BlePermissions.adapter(ctx)?.isEnabled != true) toast(ctx, ctx.getString(R.string.conn_ble_off)) else picking = true
    }
    if (!allowed || ble is BleLink.State.NoPermission) PermissionLink(stringResource(R.string.set_ble_not_allowed))
    if (s.bleAddress.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End) {
            OutlinedButton(onClick = { graph.save { setBleBoard("", "") } }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.conn_ble_forget), fontSize = Dimens.Label)
            }
        }
    }
    PageNote(stringResource(R.string.ble_hint))
    if (picking) BlePicker(graph) { picking = false }
}

@Composable
private fun WifiHost(graph: AppGraph) {
    val ctx = LocalContext.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    // typed here, written on each change: the field keeps its own text so a slow write never eats a key
    var host by remember(s.loaded) { mutableStateOf(s.host) }
    val finding by finder.collectAsStateWithLifecycle()

    Heading(stringResource(R.string.conn_host))
    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).padding(vertical = Dimens.Gap),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = ButtonGap) {
        OutlinedTextField(value = host, onValueChange = { host = it; graph.save { setHost(it) } },
            placeholder = { Text(stringResource(R.string.conn_host_auto), fontSize = Dimens.Body) },
            singleLine = true, modifier = Modifier.weight(1f))
        OutlinedButton(enabled = !finding, modifier = Modifier.heightIn(min = 48.dp), onClick = {
            // a network search: in the app's scope, never the screen's (architecture §4.1)
            val app = ctx.applicationContext
            finder.value = true
            graph.scope.launch {
                val h = try { Discovery(app).find() } finally { finder.value = false }
                toast(app, if (h != null) app.getString(R.string.conn_found, h) else app.getString(R.string.conn_not_found))
            }
        }) { Text(stringResource(if (finding) R.string.conn_finding else R.string.conn_find), fontSize = Dimens.Label) }
    }
    PageNote(stringResource(R.string.conn_note))
}

/** A WiFi search is running (one at a time, across leaving and opening the page). */
private val finder = MutableStateFlow(false)

@Composable
private fun BlePicker(graph: AppGraph, done: () -> Unit) {
    val known by graph.connection.boardName.collectAsStateWithLifecycle()
    val found = remember { mutableStateListOf<BleLink.Found>() }
    var scanning by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        found.addAll(graph.ble.bonded(known))
        try {
            withTimeoutOrNull(SCAN_MS) {
                graph.ble.scan(known).collect { f ->
                    val i = found.indexOfFirst { it.address == f.address }
                    if (i < 0) found += f
                    else found[i] = f.copy(name = f.name.ifEmpty { found[i].name }, bonded = f.bonded || found[i].bonded)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The scan did not start (Bluetooth busy or off): the paired list stays.
        }
        scanning = false
    }
    AlertDialog(
        onDismissRequest = done,
        title = { Text(stringResource(R.string.pick_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                if (scanning) {
                    PageNote(stringResource(R.string.pick_scanning))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                for (f in found) {
                    ListItem(
                        headlineContent = { Text(f.name.ifEmpty { f.address }, fontSize = Dimens.Body) },
                        supportingContent = {
                            val parts = listOfNotNull(f.address, if (f.bonded) stringResource(R.string.pick_paired) else null,
                                f.rssi?.let { stringResource(R.string.pick_rssi, it) })
                            Text(parts.joinToString(" · "), fontSize = Dimens.Label, color = Palette.InkDim)
                        },
                        leadingContent = { Icon(Icons.Filled.Bluetooth, null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.heightIn(min = Dimens.Row).clickable {
                            graph.save { setBleBoard(f.address, f.name) }
                            done()
                        },
                    )
                }
                if (!scanning && found.isEmpty()) {
                    PageNote(stringResource(R.string.pick_none))
                    PageNote(stringResource(R.string.ble_hint))
                    if (Build.VERSION.SDK_INT < 31) PageNote(stringResource(R.string.pick_location_note))
                }
            }
        },
        confirmButton = { TextButton(onClick = done) { Text(stringResource(R.string.pick_cancel), fontSize = Dimens.Label) } },
    )
}

private const val SCAN_MS = 15_000L
