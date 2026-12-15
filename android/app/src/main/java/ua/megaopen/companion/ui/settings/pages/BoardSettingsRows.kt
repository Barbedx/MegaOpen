package ua.megaopen.companion.ui.settings.pages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import ua.megaopen.companion.R
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.board.BoardSettings
import ua.megaopen.companion.board.BoardSettingsMeta
import ua.megaopen.companion.board.BoardSettingsMeta.Entry
import ua.megaopen.companion.board.BoardSettingsMeta.Type
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Note
import ua.megaopen.companion.ui.Section
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.toast

/**
 * Every setting the board's registry offers (`/api/settings/meta`), edited through
 * `/api/settings`: a switch, a number in its range, one of a list, a text. The board checks
 * each change again and says why it refuses one. Tables are not edited here.
 */
@Composable
internal fun BoardSettingsRows(board: Board) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var rows by remember(board) { mutableStateOf<List<Entry>?>(null) }
    var values by remember(board) { mutableStateOf(JSONObject()) }
    var error by remember(board) { mutableStateOf("") }
    var editing by remember(board) { mutableStateOf<Entry?>(null) }

    suspend fun reload() { values = board.json("/api/settings") }
    LaunchedEffect(board) {
        try {
            rows = BoardSettingsMeta.parse(board.json("/api/settings/meta"))
            reload()
            error = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }
    fun set(e: Entry, v: Any) = scope.launch {
        try {
            val r = board.postJson("/api/settings", JSONObject().put(e.id, v))
            if (r.code != 200) toast(ctx, ctx.getString(R.string.bset_refused, e.tag, BoardSettings.refusal(r.code, r.text())))
            reload()
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            toast(ctx, ctx.getString(R.string.bs_setting_failed, x.message ?: ""))
        }
    }

    Section(stringResource(R.string.bset_title)) {
        if (error.isNotEmpty()) Note(stringResource(R.string.board_unreachable, error))
        val reboot = stringResource(R.string.bset_reboot)
        rows?.forEach { e ->
            val note = if (e.reboot) reboot else null
            when (e.type) {
                Type.Group -> Text(e.tag, style = MaterialTheme.typography.titleSmall)
                Type.Table -> {}
                Type.Bool -> if (values.has(e.id)) ToggleRow(e.tag, values.optBoolean(e.id), note) { v -> set(e, v) }
                else -> if (values.has(e.id)) {
                    val v = BoardSettingsMeta.text(values, e).ifEmpty { "—" } + if (e.unit.isNotEmpty()) " ${e.unit}" else ""
                    ActionRow(e.tag, v, note, enabled = !e.readOnly) { editing = e }
                }
            }
        }
        // Not in GET /api/settings (never read back): the recovery image's own WiFi.
        ActionRow(stringResource(R.string.bset_ap), stringResource(R.string.bset_change), stringResource(R.string.bset_ap_note)) {
            editing = Entry(AP_PASS, ctx.getString(R.string.bset_ap), Type.Str, maxLen = 63)
        }
    }
    editing?.let { e -> Edit(e, values, { editing = null }) { v -> editing = null; set(e, v) } }
}

private const val AP_PASS = "apPass"

@Composable
private fun Edit(e: Entry, values: JSONObject, cancel: () -> Unit, save: (Any) -> Unit) {
    var text by remember(e) { mutableStateOf(if (e.id == AP_PASS) "" else values.opt(e.id)?.toString().orEmpty()) }
    var choice by remember(e) { mutableStateOf(values.optString(e.id)) }
    val typed: Any? = when (e.type) {
        Type.Enum -> choice.takeIf { c -> e.choices.any { it.v == c } }
        Type.Int -> BoardSettingsMeta.intOf(e, text)
        else -> text.takeIf { it.length <= e.maxLen && (e.id != AP_PASS || it.length >= 8) }
    }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(e.tag) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (e.type) {
                    Type.Enum -> e.choices.forEach { c ->
                        Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).clickable { choice = c.v },
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = choice == c.v, onClick = { choice = c.v })
                            Text(c.name, fontSize = Dimens.Body)
                        }
                    }
                    else -> {
                        OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true,
                            modifier = Modifier.fillMaxWidth())
                        if (e.type == Type.Int) Note(stringResource(R.string.bset_range, e.min, e.max))
                        else if (e.id == AP_PASS) Note(stringResource(R.string.bset_ap_len))
                        else Note(stringResource(R.string.bset_len, e.maxLen))
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = typed != null, onClick = { typed?.let(save) }) { Text(stringResource(R.string.bset_save)) } },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.bset_cancel)) } },
    )
}
