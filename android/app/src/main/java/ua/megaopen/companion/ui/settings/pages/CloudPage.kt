package ua.megaopen.companion.ui.settings.pages

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.cloud.Cloud
import ua.megaopen.companion.cloud.Outbox
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.Dimens

/**
 * Settings › Cloud (megaopen-2.0.md §0, §14: GitHub only from Android): the repository, the
 * token (kept encrypted in this app, never shown again), the board's folder, and what goes
 * there, each with how far it got or why it waits. Everything is [AppGraph.cloud]'s and
 * [AppGraph.outbox]'s; the board has no token and syncs nothing.
 */
@Composable
fun CloudPage(graph: AppGraph) {
    val st by graph.cloud.state.collectAsStateWithLifecycle()
    val pending by graph.outbox.pending.collectAsStateWithLifecycle()
    val lost by graph.outbox.lost.collectAsStateWithLifecycle()
    val c = st.config
    var edit by rememberSaveable { mutableStateOf("") }   // the field open now: repo, token
    val change = stringResource(R.string.cl_token_change)

    SettingsColumn {
        PageNote(stringResource(R.string.cl_intro))
        Heading(stringResource(R.string.cl_conn), first = true)
        val why = Cloud.Cat.entries.filter { it in c.on }.firstNotNullOfOrNull { st.cat(it).why } ?: gateWhy(c)
        val okAt = st.cats.values.maxOfOrNull { it.okAtMs } ?: 0L
        StatusRow(stringResource(R.string.cl_conn), connRow(why),
            if (why != null) whyWord(why) else if (okAt > 0) stringResource(R.string.cl_last_ok, ago((System.currentTimeMillis() - okAt) / 1000))
                else stringResource(R.string.cl_conn_ready),
            action = stringResource(R.string.cl_sync_now).takeIf { c.hasToken }, onAction = { graph.outbox.kick() })

        if (edit == "repo") Editor(stringResource(R.string.cl_repo), c.repo, stringResource(R.string.cl_repo_hint),
            onSave = { graph.cloud.setRepo(it); edit = "" }, onCancel = { edit = "" })
        else ActionRow(stringResource(R.string.cl_repo), change, note = c.repo) { edit = "repo" }

        if (edit == "token") Editor(stringResource(R.string.cl_token_new), "", stringResource(R.string.cl_token_hint), password = true,
            onSave = { if (it.isNotBlank()) graph.cloud.setToken(it); edit = "" }, onCancel = { edit = "" })
        else ActionRow(stringResource(R.string.cl_token), change,
            note = stringResource(if (c.hasToken) R.string.cl_token_set else R.string.cl_token_none) +
                " · " + stringResource(R.string.cl_token_hint)) { edit = "token" }

        Heading(stringResource(R.string.cl_folder))
        PageNote(if (c.device.isEmpty()) stringResource(R.string.cl_folder_none) else stringResource(R.string.cl_folder_is, c.repo, c.device))

        Heading(stringResource(R.string.cl_what))
        for (cat in Cloud.Cat.entries) {
            ToggleRow(stringResource(catName(cat)), cat in c.on, catLine(cat, st.cat(cat), pending[cat] ?: Outbox.Pending(), st.boardFileBad)) {
                graph.cloud.setOn(cat, it)
            }
        }
        if (lost > 0) PageNote(stringResource(R.string.cl_lost, bytes(lost)))
    }
}

/** [cat]'s queue in a line for another page (the journal, the graphics test): null when nothing waits. */
@Composable
internal fun cloudQueueLine(graph: AppGraph, cat: Cloud.Cat): String? {
    val p by graph.outbox.pending.collectAsStateWithLifecycle()
    val st by graph.cloud.state.collectAsStateWithLifecycle()
    val n = p[cat]?.files ?: 0
    if (n == 0) return null
    val why = st.cat(cat).why ?: graph.cloud.gate(cat)
    return stringResource(R.string.cl_queue_line, n, if (why != null) whyWord(why) else stringResource(R.string.cl_queue_sending))
}

private fun gateWhy(c: Cloud.Config): Cloud.Why? = when {
    !c.hasToken -> Cloud.Why.NoToken
    c.device.isEmpty() -> Cloud.Why.NoDevice
    else -> null
}

private fun connRow(why: Cloud.Why?) = when (why) {
    null -> RowState.Ok
    Cloud.Why.Refused, Cloud.Why.NoRepo, Cloud.Why.Error -> RowState.Bad
    else -> RowState.Warn
}

@Composable
private fun whyWord(w: Cloud.Why) = stringResource(when (w) {
    Cloud.Why.NoDevice -> R.string.cl_why_no_device
    Cloud.Why.Off -> R.string.cl_why_off
    Cloud.Why.NoToken -> R.string.cl_why_no_token
    Cloud.Why.NoRepo -> R.string.cl_why_no_repo
    Cloud.Why.Refused -> R.string.cl_why_refused
    Cloud.Why.Offline -> R.string.cl_why_offline
    Cloud.Why.Error -> R.string.cl_why_error
})

@StringRes
private fun catName(c: Cloud.Cat) = when (c) {
    Cloud.Cat.Logs -> R.string.cl_cat_logs
    Cloud.Cat.Can -> R.string.cl_cat_can
    Cloud.Cat.Blackbox -> R.string.cl_cat_bb
    Cloud.Cat.Journal -> R.string.cl_cat_journal
    Cloud.Cat.Gfx -> R.string.cl_cat_gfx
    Cloud.Cat.Settings -> R.string.cl_cat_settings
}

/** «12 files sent, the last 3 min ago · waiting: 2 files, 40 kB · GitHub said 403». */
@Composable
private fun catLine(cat: Cloud.Cat, s: Cloud.CatState, p: Outbox.Pending, boardFileBad: Boolean): String {
    val parts = ArrayList<String>()
    parts += if (s.okAtMs > 0) stringResource(R.string.cl_sent, s.sent, ago((System.currentTimeMillis() - s.okAtMs) / 1000))
        else stringResource(R.string.cl_never)
    if (p.files > 0) parts += stringResource(R.string.cl_waiting, p.files, bytes(p.bytes))
    s.why?.let { parts += whyWord(it) + if (s.code > 0) " (${s.code})" else "" }
    if (cat == Cloud.Cat.Settings && boardFileBad) parts += stringResource(R.string.cl_board_file_bad)
    if (cat == Cloud.Cat.Can) parts += stringResource(R.string.cl_can_note)
    return parts.joinToString(" · ")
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
