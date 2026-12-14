package ua.megaopen.companion.ui.service.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.canview.Sources
import ua.megaopen.companion.ui.ChoiceRow
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.toast

/**
 * Service › «Моніторинг» (docs/design/can-architecture.md §2.5, step 10a): what the car's CAN is
 * read for, from `GET /api/sources` every 2 s while the page is up, each with its switch
 * (`POST /api/sources`). A switch or an interval flips at once and goes back, with the board's
 * reason in a toast, when the board refuses it. The broadcast is passive: no switch.
 */
@Composable
fun MonitoringPage(graph: AppGraph) {
    val board by graph.connection.board.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<Sources.Source>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    // ids with a change on its way: a poll does not overwrite what the user just set
    var busy by remember { mutableStateOf(emptySet<String>()) }

    val b = board
    LaunchedEffect(b) {
        rows = emptyList(); error = ""
        if (b == null) return@LaunchedEffect
        while (true) {
            try {
                val got = withContext(Dispatchers.IO) { Sources.parse(b.json(Sources.PATH)) }
                val local = rows.associateBy { it.id }
                rows = got.map { s -> if (s.id in busy) local[s.id] ?: s else s }
                error = ""
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            delay(2_000)
        }
    }

    fun change(board: Board, old: Sources.Source, new: Sources.Source) {
        val body = Sources.body(new) ?: return
        rows = rows.map { if (it.id == old.id) new else it }
        busy = busy + old.id
        scope.launch {
            val why = try {
                val r = withContext(Dispatchers.IO) {
                    board.request("POST", Sources.PATH, mapOf("X-MegaOpen" to "1", "Content-Type" to "application/json"),
                        body.toString().toByteArray())
                }
                if (r.code == 200) null else r.text().trim().ifBlank { "HTTP ${r.code}" }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            busy = busy - old.id
            if (why != null) {
                rows = rows.map { if (it.id == old.id) old else it }
                toast(ctx, ctx.getString(R.string.mon_refused, why))
            }
        }
    }

    ServicePageColumn {
        Group(stringResource(R.string.page_monitoring), first = true) {
            Line(stringResource(R.string.mon_note))
            if (b == null) { Line(stringResource(R.string.svc_no_board), main = true); return@Group }
            if (error.isNotEmpty()) Line(stringResource(R.string.mon_error, error), color = Palette.Bad)
            else if (rows.isEmpty()) Line(stringResource(R.string.mon_loading))
        }
        for (s in rows) Group(name(s.id)) { SourceRow(s) { new -> change(b ?: return@SourceRow, s, new) } }
    }
}

/** One source: its state line, the switch (not for the broadcast), the climate's interval, its signals. */
@Composable
private fun SourceRow(s: Sources.Source, set: (Sources.Source) -> Unit) {
    val facts = listOfNotNull(
        s.ecuText?.let { stringResource(R.string.mon_ecu, it) },
        stateWord(s.state),
        s.agoMs?.let { age(it) },
        s.fps?.let { stringResource(R.string.mon_fps, it) },
        s.dtc?.let { stringResource(R.string.mon_dtc, it) },
    ).joinToString(" · ")
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Line(facts, main = true, color = when (Sources.tone(s.state)) {
            Sources.Tone.Ok -> Palette.Ok
            Sources.Tone.Busy -> Palette.Warn
            Sources.Tone.Bad -> Palette.Bad
            Sources.Tone.Idle -> Palette.InkDim
        })
        s.warn?.let { Line(warnText(it), color = Palette.Warn) }
        if (s.switchable) ToggleRow(stringResource(R.string.mon_on), s.on) { set(s.copy(on = it)) }
        else Line(stringResource(R.string.mon_passive))
        s.intervalS?.let { cur ->
            ChoiceRow(stringResource(R.string.mon_interval),
                Sources.intervals(cur, s.intervalMin ?: Sources.INTERVAL_MIN, s.intervalMax ?: Sources.INTERVAL_MAX), cur,
                { stringResource(R.string.mon_seconds, it) }) { set(s.copy(intervalS = it)) }
        }
        if (s.signals.isNotEmpty()) Line(s.signals.joinToString(", "))
    }
}

/** A row's warning by the board's key; an unknown key is shown raw. */
@Composable
private fun warnText(key: String): String = when (key) {
    "cluster_reboot" -> stringResource(R.string.mon_warn_cluster_reboot)
    else -> key
}

/** A source's name; an id the app does not know is shown as the board says it. */
@Composable
private fun name(id: String): String = when (id) {
    "broadcast" -> stringResource(R.string.mon_src_broadcast)
    "climate" -> stringResource(R.string.mon_src_climate)
    "indicators" -> stringResource(R.string.mon_src_indicators)
    "engine_stop" -> stringResource(R.string.mon_src_engine_stop)
    "engine_watch" -> stringResource(R.string.mon_src_engine_watch)
    "ddt_watch" -> stringResource(R.string.mon_src_ddt_watch)
    "blk_abs" -> stringResource(R.string.mon_src_blk_abs)
    "blk_dae" -> stringResource(R.string.mon_src_blk_dae)
    "blk_cluster" -> stringResource(R.string.mon_src_blk_cluster)
    "blk_uch" -> stringResource(R.string.mon_src_blk_uch)
    "blk_roof" -> stringResource(R.string.mon_src_blk_roof)
    "blk_upc" -> stringResource(R.string.mon_src_blk_upc)
    "blk_escl" -> stringResource(R.string.mon_src_blk_escl)
    "blk_airbag" -> stringResource(R.string.mon_src_blk_airbag)
    "blk_fpa" -> stringResource(R.string.mon_src_blk_fpa)
    "blk_gearbox" -> stringResource(R.string.mon_src_blk_gearbox)
    "blk_lpg" -> stringResource(R.string.mon_src_blk_lpg)
    else -> id
}

/** A state's word; one the app does not know is shown raw. */
@Composable
private fun stateWord(state: String): String = when (state) {
    "off" -> stringResource(R.string.mon_st_off)
    "idle" -> stringResource(R.string.mon_st_idle)
    "waiting" -> stringResource(R.string.mon_st_waiting)
    "quiet" -> stringResource(R.string.mon_st_quiet)
    "backoff" -> stringResource(R.string.mon_st_backoff)
    "stopped" -> stringResource(R.string.mon_st_stopped)
    "fault" -> stringResource(R.string.mon_st_fault)
    "refused" -> stringResource(R.string.mon_st_refused)
    "sweep" -> stringResource(R.string.mon_st_sweep)
    "pass" -> stringResource(R.string.mon_st_pass)
    "live" -> stringResource(R.string.mon_st_live)
    "obd" -> stringResource(R.string.mon_st_obd)
    else -> state
}

/** "12 s ago", "3 min ago", "2 h ago". */
@Composable
private fun age(ms: Long): String = when {
    ms < 60_000 -> stringResource(R.string.mon_ago_s, (ms / 1000).toInt())
    ms < 3_600_000 -> stringResource(R.string.mon_ago_min, (ms / 60_000).toInt())
    else -> stringResource(R.string.mon_ago_h, (ms / 3_600_000).toInt())
}
