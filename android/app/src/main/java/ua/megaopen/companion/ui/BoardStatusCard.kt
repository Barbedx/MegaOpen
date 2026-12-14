package ua.megaopen.companion.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.board.BoardSettings
import ua.megaopen.companion.board.BoardStatus
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.Mo

/**
 * The board's status over the MO link (HELLO_ACK, docs/design/mo-protocol-2.0.md §3): which image
 * runs and why, the boot, the reset, the rings, the last words; the restart buttons (§4) and the
 * few settings (§12, HTTP). Shown only while a link session is up: a WiFi board has no HELLO.
 */
@Composable
fun BoardStatusCard(graph: AppGraph, board: Board?) {
    val up by graph.moUp.collectAsStateWithLifecycle()
    val u = up ?: return
    val h = u.hello
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var words by remember(u) { mutableStateOf<String?>(null) }
    LaunchedEffect(u) { words = try { u.lastWords.await() } catch (e: Exception) { "" } }

    Section(stringResource(R.string.bs_title)) {
        val health = BoardStatus.health(h)
        StatusRow(
            stringResource(if (h.recovery) R.string.bs_image_recovery else R.string.bs_image_main),
            when (health) { BoardStatus.Health.Ok -> RowState.Ok; BoardStatus.Health.Warn -> RowState.Warn; BoardStatus.Health.Bad -> RowState.Bad },
            stringResource(R.string.bs_line, h.fw, h.build, h.boot, BoardStatus.uptime(h.upMs)),
        )
        if (h.recovery) {
            Note(stringResource(if (h.why == "crashes") R.string.bs_why_crashes else R.string.bs_why_manual))
            if (!h.mainValid) Note(stringResource(R.string.bs_no_main))
        }
        if (h.reset.isNotEmpty()) Note(stringResource(R.string.bs_reset, h.reset))
        if (h.crashes > 0) Note(stringResource(R.string.bs_crashes, h.crashes))
        h.rings.forEach { r ->
            Note(stringResource(R.string.bs_rings, r.name, r.oldest, r.newest, r.lost,
                if (r.small) stringResource(R.string.bs_ring_small) else ""))
        }
        if (h.bbDumped > 0) Note(stringResource(R.string.bs_bb, h.bbDumped))

        Text(stringResource(R.string.bs_last_words), style = androidx.compose.material3.MaterialTheme.typography.titleSmall)
        val lines = BoardStatus.tail(words.orEmpty())
        if (lines.isEmpty()) Note(stringResource(R.string.bs_none_words))
        else Note(lines.joinToString("\n"))

        if (BoardStatus.canRestartIntoRecovery(h)) {
            ActionRow(stringResource(R.string.bs_recovery), stringResource(R.string.bs_restart),
                note = stringResource(R.string.bs_restart_note)) { reboot(ctx, scope, u.session, Mo.TO_RECOVERY, R.string.bs_recovery) }
        }
        if (BoardStatus.canStartMain(h)) {
            ActionRow(stringResource(R.string.bs_start_main), stringResource(R.string.bs_restart),
                note = stringResource(R.string.bs_restart_note)) { reboot(ctx, scope, u.session, Mo.TO_MAIN, R.string.bs_start_main) }
        }
        ActionRow(stringResource(R.string.bs_restart), stringResource(R.string.bs_restart)) {
            reboot(ctx, scope, u.session, Mo.TO_NORMAL, R.string.bs_restart)
        }
        if (!h.recovery && board != null) SettingsRows(ctx, board)
    }
}

private fun reboot(ctx: Context, scope: kotlinx.coroutines.CoroutineScope, s: LinkSession, to: Int, label: Int) {
    scope.launch {
        val name = ctx.getString(label)
        val msg = try {
            var r: Mo.Result? = null
            s.call(Frames.REBOOT, Mo.reboot(to), 5_000) { f -> r = Mo.result(f.payload); true }
            val got = r
            if (got == null || got.ok) ctx.getString(R.string.bs_asked, name) else ctx.getString(R.string.bs_refused, name, got.name)
        } catch (e: java.io.IOException) {
            // The reset can cut the link before the RESULT is read.
            ctx.getString(R.string.bs_asked, name)
        }
        toast(ctx, msg)
    }
}

@Composable
private fun SettingsRows(ctx: Context, board: Board) {
    val scope = rememberCoroutineScope()
    val api = remember(board) { BoardSettings(board) }
    var lights by remember(board) { mutableStateOf<Boolean?>(null) }
    var level by remember(board) { mutableStateOf<Float?>(null) }
    LaunchedEffect(api) {
        try {
            val v = api.read()
            lights = v.lightsOn
            level = v.brightness?.toFloat()
        } catch (e: Exception) { /* the rows stay hidden */ }
    }
    fun apply(f: suspend () -> Unit) = scope.launch {
        try { f() } catch (e: Exception) { toast(ctx, ctx.getString(R.string.bs_setting_failed, e.message ?: "")) }
    }
    lights?.let { on ->
        SwitchRow(stringResource(R.string.bs_lights), on, { v -> lights = v; apply { api.setLights(v) } })
    }
    level?.let { l ->
        Column(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.bs_brightness), style = androidx.compose.material3.MaterialTheme.typography.bodyLarge)
            Slider(value = l, onValueChange = { level = it }, valueRange = 0f..255f,
                onValueChangeFinished = { apply { api.setBrightness(level?.toInt() ?: 0) } })
        }
    }
}
