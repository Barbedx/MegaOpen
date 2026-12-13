package ua.megaopen.companion.ui.settings.pages

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.cloud.CatChange
import ua.megaopen.companion.cloud.CloudCat
import ua.megaopen.companion.cloud.CloudClient
import ua.megaopen.companion.cloud.CloudConn
import ua.megaopen.companion.cloud.CloudDevices
import ua.megaopen.companion.cloud.CloudScreen
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow
import ua.megaopen.companion.ui.ToggleRow

/**
 * Settings › Cloud (docs/design/cloud-sync.md §2.4, §2.5): the board's `/api/cloud` through the
 * board link, the same parts as the board's web card: the connection, this device and the
 * others in the repository, what to sync. The board keeps the token and does the work; the page
 * shows [CloudClient.state] and sends the owner's changes, all in AppGraph.scope.
 */
@Composable
fun CloudPage(graph: AppGraph) {
    val client = remember(graph) { CloudClient.of(graph) }
    DisposableEffect(client) {
        client.open()
        onDispose { client.close() }
    }
    val st by client.state.collectAsStateWithLifecycle()

    SettingsColumn {
        when (val s = st) {
            CloudScreen.NoBoard -> StatusRow(stringResource(R.string.cl_page), RowState.Warn, stringResource(R.string.cl_board_offline))
            CloudScreen.Loading -> StatusRow(stringResource(R.string.cl_page), RowState.Idle, stringResource(R.string.cl_loading))
            is CloudScreen.Failed -> StatusRow(stringResource(R.string.cl_page), RowState.Bad,
                if (s.code == 404) stringResource(R.string.cl_board_old)
                else stringResource(R.string.cl_board_failed, if (s.code == 0) "—" else "HTTP ${s.code}"))
            is CloudScreen.Ready -> Ready(s, client)
        }
    }
}

@Composable
private fun Ready(s: CloudScreen.Ready, client: CloudClient) {
    val v = s.view
    val conn = v.conn
    val anyOn = v.cats.any { it.on }
    var edit by rememberSaveable { mutableStateOf("") }   // the field open now: repo, token, name, can
    var ask by remember { mutableStateOf<Pair<String, String>?>(null) }   // (cat, pull|push) to confirm
    val change = stringResource(R.string.cl_token_change)

    // ---- the connection, with «Синхронізувати зараз»
    Heading(stringResource(R.string.cl_conn), first = true)
    StatusRow(stringResource(R.string.cl_conn), connRow(conn.state), connLine(conn, v.cats),
        action = stringResource(R.string.cl_sync_now).takeIf { conn.hasToken && anyOn && !s.sending },
        onAction = { client.sync() })
    if (s.error.isNotEmpty()) StatusRow(stringResource(R.string.cl_err), RowState.Bad, errWord(s.error))

    if (edit == "repo") Editor(stringResource(R.string.cl_repo), conn.repo, stringResource(R.string.cl_repo_hint),
        onSave = { client.setRepo(it); edit = "" }, onCancel = { edit = "" })
    else ActionRow(stringResource(R.string.cl_repo), change, note = conn.repo.ifEmpty { "—" }) { edit = "repo" }

    if (edit == "token") Editor(stringResource(R.string.cl_token_new), "", stringResource(R.string.cl_token_hint), password = true,
        onSave = { if (it.isNotBlank()) client.setToken(it); edit = "" }, onCancel = { edit = "" })
    else ActionRow(stringResource(R.string.cl_token), change,
        note = stringResource(if (conn.hasToken) R.string.cl_token_set else R.string.cl_token_none) +
            " · " + stringResource(R.string.cl_token_hint)) { edit = "token" }

    // ---- this device and the others
    Heading(stringResource(R.string.cl_self))
    if (edit == "name") Editor(stringResource(R.string.cl_self), conn.name, stringResource(R.string.cl_name_hint),
        onSave = { client.rename(it); edit = "" }, onCancel = { edit = "" })
    else ActionRow(conn.name.ifEmpty { conn.device }, stringResource(R.string.cl_rename),
        note = stringResource(R.string.cl_folder, conn.device.ifEmpty { "—" })) { edit = "name" }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Box(Modifier.weight(1f)) { Heading(stringResource(R.string.cl_devices)) }
        OutlinedButton(onClick = { client.refreshDevices() }, enabled = !s.devices.loading,
            modifier = Modifier.padding(bottom = Dimens.Gap).heightIn(min = 48.dp)) {
            Text(stringResource(R.string.cl_dev_refresh), fontSize = Dimens.Label)
        }
    }
    Devices(s.devices)

    // ---- what to sync
    Heading(stringResource(R.string.cl_what))
    for (c in v.cats) {
        CatRow(c, client, onAct = { what -> if (what == "check") client.act(c.id, what) else ask = c.id to what })
        when (c.id) {
            "car" -> c.autoPull?.let { auto ->
                ToggleRow(stringResource(R.string.cl_auto_pull), auto) { client.setCat(c.id, CatChange(autoPull = it)) }
            }
            "app" -> PageNote(stringResource(R.string.cl_app_note))
            "can" -> if (edit == "can") Editor(stringResource(R.string.cl_can_limit), c.limitMB.toString(), null, number = true,
                onSave = { t -> t.trim().toIntOrNull()?.let { client.setCat(c.id, CatChange(limitMB = it)) }; edit = "" },
                onCancel = { edit = "" })
            else ActionRow(stringResource(R.string.cl_can_limit), change, note = c.limitMB.toString()) { edit = "can" }
        }
    }

    // ---- the connection's error: what happened and what to do
    val fix = when (conn.state) {
        "no_token" -> R.string.cl_fix_no_token
        "refused" -> R.string.cl_fix_refused
        "offline" -> R.string.cl_fix_offline
        else -> null
    }
    if (conn.err.isNotEmpty() || fix != null) {
        Heading(stringResource(R.string.cl_err))
        if (conn.err.isNotEmpty()) Text(errWord(conn.err), color = Palette.Bad, fontSize = Dimens.Body)
        if (fix != null) PageNote(stringResource(fix))
    }

    ask?.let { (cat, what) ->
        AlertDialog(onDismissRequest = { ask = null },
            text = { Text(stringResource(if (what == "pull") R.string.cl_act_pull_q else R.string.cl_act_push_q), fontSize = Dimens.Body) },
            confirmButton = { Button(onClick = { client.act(cat, what); ask = null }) { Text(actWord(what), fontSize = Dimens.Body) } },
            dismissButton = { TextButton(onClick = { ask = null }) { Text(stringResource(R.string.cl_cancel), fontSize = Dimens.Body) } })
    }
}

/** The devices in the repository, this board first, marked «цей». */
@Composable
private fun Devices(d: CloudDevices) {
    if (d.loading) PageNote(stringResource(R.string.cl_dev_loading))
    if (d.state == "err" && d.err.isNotEmpty()) Text(errWord(d.err), color = Palette.Bad, fontSize = Dimens.Label)
    val nowMs = System.currentTimeMillis()
    for (dev in d.list) {
        Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).padding(vertical = Dimens.Gap),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(if (dev.self) Palette.Ok else Palette.Muted, CircleShape))
            Spacer(Modifier.width(Dimens.Gap * 1.5f))
            Column(Modifier.weight(1f)) {
                Text(dev.name.ifEmpty { dev.id }, color = Palette.Ink, fontSize = Dimens.Body)
                Text(listOf(dev.id, dev.fw).filter { it.isNotEmpty() }.joinToString("  ·  "), color = Palette.InkDim, fontSize = Dimens.Label)
            }
            Spacer(Modifier.width(Dimens.Gap))
            val tail = if (dev.self) stringResource(R.string.cl_dev_this)
                else dev.seenAgoS(nowMs)?.let { stringResource(R.string.cl_ago, ago(it)) } ?: "—"
            Text(tail, color = if (dev.self) Palette.Ok else Palette.Muted, fontSize = Dimens.Label)
        }
    }
    if (!d.loading && d.state == "ok" && d.list.none { !it.self }) PageNote(stringResource(R.string.cl_dev_none))
    if (d.list.isNotEmpty()) PageNote(stringResource(R.string.cl_dev_share))
}

/** A category: its switch, its way (↕ both, ↑ up), its state in words and the buttons the board takes now. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatRow(c: CloudCat, client: CloudClient, onAct: (String) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row)
            .clickable(role = Role.Switch) { client.setCat(c.id, CatChange(on = !c.on)) }.padding(vertical = Dimens.Gap),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(catName(c.id)) + if (c.isFile) "  ↕" else "  ↑", color = Palette.Ink, fontSize = Dimens.Body)
                Text(catLine(c), color = catColor(c), fontSize = Dimens.Label)
            }
            Spacer(Modifier.width(Dimens.Gap))
            Switch(checked = c.on, onCheckedChange = null)
        }
        if (c.acts.isNotEmpty()) FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = Arrangement.spacedBy(Dimens.Gap),
            modifier = Modifier.padding(bottom = Dimens.Gap)) {
            for (a in c.acts) OutlinedButton(onClick = { onAct(a) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(actWord(a), fontSize = Dimens.Label)
            }
        }
    }
}

// ---- words -------------------------------------------------------------------------

private fun connRow(state: String) = when (state) {
    "ok" -> RowState.Ok
    "refused" -> RowState.Bad
    "no_token", "offline" -> RowState.Warn
    else -> RowState.Idle
}

/** «Працює · через апку · 2 хв тому». */
@Composable
private fun connLine(conn: CloudConn, cats: List<CloudCat>): String {
    val parts = mutableListOf(stringResource(when (conn.state) {
        "ok" -> R.string.cl_conn_ok
        "no_token" -> R.string.cl_conn_no_token
        "refused" -> R.string.cl_conn_refused
        "offline" -> R.string.cl_conn_offline
        "paused" -> R.string.cl_conn_paused
        else -> R.string.cl_conn_off
    }))
    if (conn.state != "off") parts += stringResource(when (conn.via) {
        "wifi" -> R.string.cl_via_wifi
        "app" -> R.string.cl_via_app
        else -> R.string.cl_via_none
    })
    if (conn.state == "ok") {
        val last = cats.filter { it.on }.mapNotNull { it.okAgoS }.minOrNull()
        parts += if (last != null) stringResource(R.string.cl_ago, ago(last)) else stringResource(R.string.cl_never)
    }
    return parts.joinToString(" · ")
}

@StringRes
private fun catName(id: String) = when (id) {
    "settings" -> R.string.cl_cat_settings
    "car" -> R.string.cl_cat_car
    "app" -> R.string.cl_cat_app
    "logs" -> R.string.cl_cat_logs
    else -> R.string.cl_cat_can
}

@Composable
private fun stateWord(state: String) = stringResource(when (state) {
    "same" -> R.string.cl_st_same
    "ahead" -> R.string.cl_st_ahead
    "behind" -> R.string.cl_st_behind
    "conflict" -> R.string.cl_st_conflict
    "unknown" -> R.string.cl_st_unknown
    "sending" -> R.string.cl_st_sending
    "waiting" -> R.string.cl_st_waiting
    "stopped" -> R.string.cl_st_stopped
    else -> R.string.cl_st_off
})

/** «плата новіша · 2 хв тому», «чекає · файлів: 12 · у черзі 5 кБ · 40 с тому», «0 Б з 200 МБ сьогодні». */
@Composable
private fun catLine(c: CloudCat): String {
    if (!c.on) return stateWord("off")
    val parts = mutableListOf(stateWord(c.state))
    when (c.id) {
        "logs" -> {
            if (c.files > 0) parts += stringResource(R.string.cl_files, c.files)
            if (c.queuedB > 0) parts += stringResource(R.string.cl_queued, bytes(c.queuedB))
            if (c.lostB > 0) parts += stringResource(R.string.cl_lost, bytes(c.lostB))
        }
        "can" -> {
            parts += stringResource(R.string.cl_can_today, bytes(c.todayB), c.limitMB)
            if (c.budget) parts += stringResource(R.string.cl_can_budget)
        }
        else -> if (c.trial) parts += stringResource(R.string.cl_trial)
    }
    c.okAgoS?.let { parts += stringResource(R.string.cl_ago, ago(it)) }
    if (c.err.isNotEmpty()) parts += errWord(c.err)
    return parts.joinToString(" · ")
}

private fun catColor(c: CloudCat): Color = when {
    !c.on -> Palette.Muted
    c.err.isNotEmpty() || c.state == "stopped" || c.state == "conflict" -> Palette.Bad
    c.state == "ahead" || c.state == "behind" || c.budget -> Palette.Warn
    c.state == "same" -> Palette.Ok
    else -> Palette.InkDim
}

@Composable
private fun actWord(what: String) = stringResource(when (what) {
    "pull" -> R.string.cl_act_pull
    "push" -> R.string.cl_act_push
    else -> R.string.cl_act_check
})

/** A board's error code in words (e.<code> on the web page); an unknown one as itself. */
@Composable
private fun errWord(code: String): String {
    val id = when (code) {
        "push_token" -> R.string.cl_e_push_token
        "push_repo" -> R.string.cl_e_push_repo
        "push_denied" -> R.string.cl_e_push_denied
        "push_net" -> R.string.cl_e_push_net
        "push_can_mb" -> R.string.cl_e_push_can_mb
        "push_token_bad" -> R.string.cl_e_push_token_bad
        "push_repo_bad" -> R.string.cl_e_push_repo_bad
        "sync_http" -> R.string.cl_e_sync_http
        "sync_off" -> R.string.cl_e_sync_off
        "cl_body" -> R.string.cl_e_cl_body
        "cl_cat" -> R.string.cl_e_cl_cat
        "cl_what" -> R.string.cl_e_cl_what
        "cl_name" -> R.string.cl_e_cl_name
        "cl_app_json" -> R.string.cl_e_cl_app_json
        "cl_app_big" -> R.string.cl_e_cl_app_big
        CloudClient.E_LINK -> R.string.cl_e_link
        else -> null
    }
    return if (id != null) stringResource(id) else stringResource(R.string.cl_e_other, code)
}

@Composable
private fun ago(s: Long): String = when {
    s < 60 -> stringResource(R.string.cl_u_s, s.toInt())
    s < 3600 -> stringResource(R.string.cl_u_min, (s / 60).toInt())
    s < 86_400 -> stringResource(R.string.cl_u_h, (s / 3600).toInt())
    else -> stringResource(R.string.cl_u_d, (s / 86_400).toInt())
}

@Composable
private fun bytes(b: Long): String = when {
    b < 1024 -> stringResource(R.string.cl_u_b, b.toInt())
    b < 1024 * 1024 -> stringResource(R.string.cl_u_kb, (b / 1024).toInt())
    else -> stringResource(R.string.cl_u_mb, (b / (1024 * 1024)).toString())
}

/** A field opened in place: [label], the text, Save and Cancel. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(label: String, initial: String, hint: String?, password: Boolean = false, number: Boolean = false,
                   onSave: (String) -> Unit, onCancel: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    Column(Modifier.fillMaxWidth().padding(vertical = Dimens.Gap), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
        OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(label, fontSize = Dimens.Label) },
            placeholder = hint?.let { { Text(it, fontSize = Dimens.Label) } },
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = when {
                password -> KeyboardType.Password
                number -> KeyboardType.Number
                else -> KeyboardType.Text
            }))
        FlowRow(horizontalArrangement = ButtonGap) {
            Button(onClick = { onSave(text) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cl_save), fontSize = Dimens.Body) }
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cl_cancel), fontSize = Dimens.Body) }
        }
    }
}
