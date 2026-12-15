package ua.megaopen.companion.ui

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.board.BoardStatus
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.Mo

/**
 * The board's status over the MO link (HELLO_ACK, docs/design/mo-protocol-2.0.md §3): which image
 * runs and why, the boot, the reset, the rings, the last words; the restart buttons (§4).
 * Shown only while a link session is up.
 */
@Composable
fun BoardStatusCard(graph: AppGraph) {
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
        // The main image only (§4b): every stored setting back to its default, after a yes.
        if (!h.recovery) {
            var ask by remember(u) { mutableStateOf(false) }
            ActionRow(stringResource(R.string.bs_factory), stringResource(R.string.bs_factory_go),
                note = stringResource(R.string.bs_factory_note)) { ask = true }
            if (ask) AlertDialog(
                onDismissRequest = { ask = false },
                title = { Text(stringResource(R.string.bs_factory_ask)) },
                text = { Text(stringResource(R.string.bs_factory_note)) },
                confirmButton = {
                    TextButton(onClick = {
                        ask = false
                        send(ctx, scope, u.session, Frames.FACTORY, Mo.FACTORY_WORD, R.string.bs_factory)
                    }) { Text(stringResource(R.string.bs_factory_go)) }
                },
                dismissButton = { TextButton(onClick = { ask = false }) { Text(stringResource(R.string.bset_cancel)) } },
            )
        }
    }
}

private fun reboot(ctx: Context, scope: kotlinx.coroutines.CoroutineScope, s: LinkSession, to: Int, label: Int) =
    send(ctx, scope, s, Frames.REBOOT, Mo.reboot(to), label)

/** One request answered by RESULT and then a restart (REBOOT, FACTORY); the outcome as a toast. */
private fun send(ctx: Context, scope: kotlinx.coroutines.CoroutineScope, s: LinkSession, type: Int, payload: ByteArray, label: Int) {
    scope.launch {
        val name = ctx.getString(label)
        val msg = try {
            var r: Mo.Result? = null
            s.call(type, payload, 5_000) { f -> r = Mo.result(f.payload); true }
            val got = r
            if (got == null || got.ok) ctx.getString(R.string.bs_asked, name) else ctx.getString(R.string.bs_refused, name, got.name)
        } catch (e: java.io.IOException) {
            // The reset can cut the link before the RESULT is read.
            ctx.getString(R.string.bs_asked, name)
        }
        toast(ctx, msg)
    }
}
