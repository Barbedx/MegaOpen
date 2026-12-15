package ua.megaopen.companion.ui.service.pages

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.toast

/**
 * Service › «Мікрофон і голос»: the microphone tests and the voice-assistant snapshot
 * (voice/VoiceDiag.kt). Nothing starts by itself but the input list; every test is a button.
 */
@Composable
fun VoicePage(graph: AppGraph) {
    val d = graph.voiceDiag
    val ctx = LocalContext.current
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    val mic = perms.has(Permissions.Kind.Mic)
    val busy by d.busy.collectAsStateWithLifecycle()
    val devices by d.devices.collectAsStateWithLifecycle()
    val last by d.lastRun.collectAsStateWithLifecycle()
    val clip by d.clip.collectAsStateWithLifecycle()
    val report by d.report.collectAsStateWithLifecycle()
    val idle = busy.isEmpty()
    LaunchedEffect(Unit) { d.peek() }

    ServicePageColumn {
        Group(stringResource(R.string.vd_mic), first = true) {
            Line(stringResource(R.string.vd_mic_hint))
            if (!mic) MissingPermission(Permissions.Kind.Mic)
            if (busy.isNotEmpty()) Line(stringResource(R.string.vd_busy, busy), main = true, color = Palette.Warn)
            Line(stringResource(R.string.vd_inputs), main = true)
            for (l in devices) Line(l)
            ActionRow(stringResource(R.string.vd_rescan), stringResource(R.string.vd_go), note = stringResource(R.string.vd_rescan_note), enabled = idle) { d.scan() }
            ActionRow(stringResource(R.string.vd_rec), stringResource(R.string.vd_go), note = stringResource(R.string.vd_rec_note), enabled = idle && mic) {
                d.record(android.media.MediaRecorder.AudioSource.MIC)
            }
            ActionRow(stringResource(R.string.vd_all_sources), stringResource(R.string.vd_go), note = stringResource(R.string.vd_all_sources_note), enabled = idle && mic) { d.allSources() }
            ActionRow(stringResource(R.string.vd_each_input), stringResource(R.string.vd_go), note = stringResource(R.string.vd_each_input_note), enabled = idle && mic) { d.eachInput() }
            ActionRow(stringResource(R.string.vd_play), stringResource(R.string.vd_go), note = stringResource(R.string.vd_play_note), enabled = idle && clip != null) { d.play() }
            if (last.isNotEmpty()) {
                Line(stringResource(R.string.vd_last), main = true)
                for (l in last) Line(l)
            }
        }
        Group(stringResource(R.string.vd_assist)) {
            Line(stringResource(R.string.vd_assist_note))
            ActionRow(stringResource(R.string.vd_snapshot), stringResource(R.string.vd_go), enabled = idle) { d.snapshot() }
        }
        Group(stringResource(R.string.vd_report)) {
            Line(stringResource(R.string.vd_report_note))
            d.path?.let { Line(stringResource(R.string.vd_report_file, it)) }
            if (report.isEmpty()) Line(stringResource(R.string.vd_report_empty))
            else {
                ActionRow(stringResource(R.string.vd_copy), stringResource(R.string.vd_copy)) {
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("voice-diag", report))
                    toast(ctx, ctx.getString(R.string.vd_copied))
                }
                ActionRow(stringResource(R.string.vd_clear), stringResource(R.string.vd_clear)) { d.clear() }
                SelectionContainer { Text(report, color = Palette.InkDim, fontSize = Dimens.Label, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}
