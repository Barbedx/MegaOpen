package ua.megaopen.companion.ui.settings.pages

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Page
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage
import ua.megaopen.companion.update.Step
import ua.megaopen.companion.update.UpdateRunner
import ua.megaopen.companion.update.UpdateState

/**
 * Settings › Updates (AppGraph.update, mockup «Оновлення»): the versions, the rc switch,
 * «Check», «Update», the run's steps with a percent, a rollback with its reason. The page
 * only shows [UpdateRunner.state] and calls the runner: the run lives in AppGraph.scope, so
 * leaving the page stops nothing and coming back shows the step it is at.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdatesPage(graph: AppGraph) {
    val runner = graph.update
    val st by runner.state.collectAsStateWithLifecycle()
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val board by graph.connection.board.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val running = st is UpdateState.Running
    val busy = running || st is UpdateState.Checking

    Page {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.Group), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
            Line(stringResource(R.string.update_app, BuildConfig.VERSION_NAME))
            val b = board
            Line(if (b != null) stringResource(R.string.update_board, b.fw.ifEmpty { "—" }, b.via.name.uppercase()) else stringResource(R.string.update_board_none))
        }
        val rec by runner.recovery.collectAsStateWithLifecycle()
        rec?.let { r -> Recovery(r, busy) { runner.startMain() } }
        ToggleRow(stringResource(R.string.update_pre), s.pre, stringResource(R.string.update_pre_note)) { v ->
            // the setting only (no network); the old check was for the other channel
            scope.launch { graph.settings.setPre(v) }
            runner.dismiss()
        }

        when (val u = st) {
            UpdateState.Idle -> Line(stringResource(R.string.update_idle), Palette.Muted)
            UpdateState.Checking -> Line(stringResource(R.string.update_checking), Palette.Muted)
            is UpdateState.UpToDate -> {
                Line(stringResource(R.string.update_up_to_date, u.appTag.ifEmpty { BuildConfig.VERSION_NAME }), Palette.Ok)
                Line(if (u.boardTag == null) stringResource(R.string.update_board_unchecked)
                    else stringResource(R.string.update_board_current, u.boardTag.ifEmpty { "—" }), Palette.Muted)
            }
            is UpdateState.Available -> Offer(u.plan.tag, u.plan.app?.tag, u.plan.board?.let { (u.boardNow ?: "").ifEmpty { "—" } to it.tag }) { runner.start() }
            is UpdateState.NeedsInstallPermission -> {
                StatusRow(stringResource(R.string.update_available, u.plan.tag), RowState.Warn, stringResource(R.string.update_need_install),
                    stringResource(R.string.update_to_permissions)) { nav.go(Dest.Settings(SettingsPage.Permissions)) }
                Button(onClick = { runner.start() }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.update_go), fontSize = Dimens.Body)
                }
            }
            is UpdateState.Running -> {
                Line(u.tag, Palette.Ink, Dimens.Title)
                Steps(u.steps, u.step, u.percent)
                Line(stringResource(R.string.update_keep_on), Palette.Muted)
            }
            is UpdateState.Done -> {
                Line(stringResource(R.string.update_done, u.tag), Palette.Ok)
                if (u.appPending) Line(stringResource(R.string.update_confirm), Palette.Warn)
            }
            is UpdateState.Failed -> {
                val why = if (u.message == UpdateRunner.NO_BOARD) stringResource(R.string.update_no_board) else u.message
                val step = u.step
                Line(if (step != null) stringResource(R.string.update_failed_at, stringResource(stepName(step)), why)
                    else stringResource(R.string.update_failed, why), Palette.Bad)
            }
            is UpdateState.NotTaken -> Line(if (u.recovery) stringResource(R.string.update_not_taken_recovery, u.wanted)
                else stringResource(R.string.update_not_taken_other, u.wanted, u.runningFw.ifEmpty { "—" }), Palette.Bad)
            is UpdateState.Late -> Line(stringResource(R.string.update_late, u.wanted), Palette.Warn)
        }

        if (!busy) OutlinedButton(onClick = { runner.check() }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.update_check), fontSize = Dimens.Body)
        }
    }
}

@Composable
private fun Line(text: String, color: Color = Palette.Ink, size: androidx.compose.ui.unit.TextUnit = Dimens.Body) =
    Text(text, color = color, fontSize = size)

/** «New: X [Update]» and what it brings: the app's tag, the board's from → to. */
@Composable
private fun Offer(tag: String, app: String?, board: Pair<String, String>?, start: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Line(stringResource(R.string.update_available, tag), Palette.Ink, Dimens.Title)
            if (board != null) Line(stringResource(R.string.update_will_board, board.first, board.second), Palette.InkDim)
            if (app != null) Line(stringResource(R.string.update_will_app, app), Palette.InkDim)
        }
        Spacer(Modifier.width(Dimens.Gap))
        Button(onClick = start, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.update_go), fontSize = Dimens.Body) }
    }
}

/** The run's steps: done ones ticked, the current one with its bar and percent, the rest dotted. */
@Composable
private fun Steps(steps: List<Step>, now: Step, percent: Int?) {
    val at = steps.indexOf(now)
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
        steps.forEachIndexed { i, step ->
            val (icon, color, word) = when {
                i < at -> Triple(Icons.Filled.CheckCircle, Palette.Ok, R.string.update_step_done)
                i == at -> Triple(Icons.Filled.PlayArrow, Palette.Ink, R.string.update_step_now)
                else -> Triple(Icons.Filled.RadioButtonUnchecked, Palette.Muted, R.string.update_step_next)
            }
            val name = stringResource(stepName(step))
            val state = stringResource(word)
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).semantics(mergeDescendants = true) { contentDescription = "$name: $state" },
                verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(Dimens.Gap))
                Text(name, color = if (i > at) Palette.Muted else Palette.Ink, fontSize = Dimens.Body, modifier = Modifier.weight(1f))
                if (i == at && percent != null) {
                    LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.width(160.dp))
                    Spacer(Modifier.width(Dimens.Gap))
                    Text("$percent %", color = Palette.Ink, fontSize = Dimens.Body)
                }
            }
        }
    }
}

@StringRes
private fun stepName(s: Step): Int = when (s) {
    Step.BoardDownload -> R.string.update_step_board_download
    Step.BoardRecovery -> R.string.update_step_board_recovery
    Step.BoardWrite -> R.string.update_step_board_write
    Step.BoardReboot -> R.string.update_step_board_reboot
    Step.BoardConfirm -> R.string.update_step_board_confirm
    Step.AppDownload -> R.string.update_step_app_download
    Step.AppInstall -> R.string.update_step_app_install
}

/**
 * The board in its recovery image (mo-protocol-2.0.md §17.3): why it is there, and «start the
 * main image» (`REBOOT 2`) when its main slot is valid; «Update» above writes a new one.
 */
@Composable
private fun Recovery(r: UpdateRunner.Recovery, busy: Boolean, startMain: () -> Unit) {
    StatusRow(stringResource(if (r.why == "crashes") R.string.update_recovery_crashes else R.string.update_recovery_manual),
        RowState.Warn, if (r.mainValid) null else stringResource(R.string.update_recovery_no_main))
    if (r.mainValid && !busy) OutlinedButton(onClick = startMain, enabled = !r.starting, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.update_start_main), fontSize = Dimens.Body)
    }
    if (r.error.isNotEmpty()) Line(stringResource(R.string.update_start_main_failed, r.error), Palette.Bad)
}
