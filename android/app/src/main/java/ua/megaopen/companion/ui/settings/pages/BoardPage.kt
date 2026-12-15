package ua.megaopen.companion.ui.settings.pages

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.board.BoardHealth
import ua.megaopen.companion.ui.BoardStatusCard
import ua.megaopen.companion.ui.Note
import ua.megaopen.companion.ui.Page
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.Section
import ua.megaopen.companion.ui.StatusRow

/**
 * Settings › Board (architecture §3.8): the board's status from its HELLO (the image, the
 * boot, the last words, the restart buttons: [BoardStatusCard]), its parts from
 * `/api/health` and every setting ([BoardSettingsRows]). Native since 2.0: the board's web
 * page went with WiFi.
 */
@Composable
fun BoardPage(graph: AppGraph) {
    val board by graph.connection.board.collectAsStateWithLifecycle()
    val up by graph.moUp.collectAsStateWithLifecycle()
    Page {
        if (up == null) {
            Section(stringResource(R.string.page_board)) { Note(stringResource(R.string.board_none)) }
            return@Page
        }
        BoardStatusCard(graph)
        board?.takeIf { up?.hello?.recovery == false }?.let {
            Health(it)
            BoardSettingsRows(it)
        }
    }
}

// The parts, read every few seconds while the page is open.
@Composable
private fun Health(board: Board) {
    var chains by remember(board) { mutableStateOf<List<BoardHealth.Chain>?>(null) }
    var error by remember(board) { mutableStateOf("") }
    LaunchedEffect(board) {
        while (true) {
            try {
                chains = BoardHealth.parse(board.json("/api/health"))
                error = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            delay(3_000)
        }
    }
    Section(stringResource(R.string.bh_title)) {
        if (error.isNotEmpty()) Note(stringResource(R.string.board_unreachable, error))
        chains?.forEach { c ->
            val state = when (c.state) {
                BoardHealth.State.Ok -> RowState.Ok
                BoardHealth.State.Idle, BoardHealth.State.Off -> RowState.Idle
                BoardHealth.State.Broken -> RowState.Bad
            }
            val words = codeText(c.code)?.let { stringResource(it) } ?: c.code
            StatusRow(chainName(c.id)?.let { stringResource(it) } ?: c.id, state, words)
        }
    }
}

@StringRes
private fun chainName(id: String): Int? = when (id) {
    "panel" -> R.string.bh_panel
    "media" -> R.string.bh_media
    "clock" -> R.string.bh_clock
    "keys" -> R.string.bh_keys
    "hu" -> R.string.bh_hu
    "knobs" -> R.string.bh_knobs
    "lights" -> R.string.bh_lights
    "app" -> R.string.bh_app
    else -> null
}

/** The words for a chain's code (src/net/WebUiStatus.cpp); null: the code itself is shown. */
@StringRes
private fun codeText(code: String): Int? = when (code) {
    "panel_off" -> R.string.hc_panel_off
    "panel_unregistered" -> R.string.hc_panel_unregistered
    "panel_ok" -> R.string.hc_ok
    "panel_foreign_master" -> R.string.hc_panel_foreign_master
    "panel_cluster_only" -> R.string.hc_panel_cluster_only
    "panel_beside_radio" -> R.string.hc_panel_beside_radio
    "panel_no_radio" -> R.string.hc_panel_no_radio
    "media_off" -> R.string.hc_media_off
    "media_no_panel" -> R.string.hc_media_no_panel
    "media_no_source" -> R.string.hc_media_no_source
    "media_no_track" -> R.string.hc_media_no_track
    "media_ok" -> R.string.hc_ok
    "clock_off" -> R.string.hc_clock_off
    "clock_hu" -> R.string.hc_clock_hu
    "clock_no_source" -> R.string.hc_clock_no_source
    "keys_none" -> R.string.hc_keys_none
    "keys_ok" -> R.string.hc_ok
    "hu_off" -> R.string.hc_hu_off
    "hu_silent" -> R.string.hc_hu_silent
    "hu_quiet" -> R.string.hc_hu_quiet
    "hu_seen" -> R.string.hc_hu_seen
    "hu_dialect_vw" -> R.string.hc_hu_dialect_vw
    "hu_ok" -> R.string.hc_ok
    "knobs_no_expander" -> R.string.hc_knobs_no_expander
    "knobs_ok" -> R.string.hc_ok
    "lights_off" -> R.string.hc_lights_off
    "lights_fail" -> R.string.hc_lights_fail
    "lights_ok" -> R.string.hc_ok
    "app_usb" -> R.string.hc_app_usb
    "app_none" -> R.string.hc_app_none
    else -> null
}
