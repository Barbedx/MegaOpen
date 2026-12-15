package ua.megaopen.companion.canview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.Palette

private val OK = Palette.Ok
private val BAD = Palette.Hot
private val DIM = Palette.InkDim
private val HI = Palette.Warn
private val MONO = FontFamily.Monospace

/**
 * The CAN view: each signal's frame, raw bytes, decoded value and age beside
 * what the app's own icon shows for it, and what the board sends the head unit.
 */
@Composable
fun CanScreen(graph: AppGraph) {
    val board by graph.connection.board.collectAsStateWithLifecycle()
    val poller = remember { CanPoller(graph) }
    val snap by poller.snapshot.collectAsStateWithLifecycle()
    var paused by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var onlyBad by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    val b = board
    LaunchedEffect(b) { if (b != null) poller.run(b) { paused } }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (b == null) { Text(stringResource(R.string.board_none), color = DIM); return@Column }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(tab == 0, { tab = 0 }, label = { Text(stringResource(R.string.can_tab_signals)) })
            FilterChip(tab == 1, { tab = 1 }, label = { Text(stringResource(R.string.can_tab_sent)) })
            FilterChip(tab == 2, { tab = 2 }, label = { Text(stringResource(R.string.cap_tab)) })
            OutlinedTextField(query, { query = it }, singleLine = true, modifier = Modifier.weight(1f),
                placeholder = { Text(stringResource(R.string.can_filter)) })
            Text(stringResource(R.string.can_pause)); Switch(paused, { paused = it })
            if (tab == 0) { Text(stringResource(R.string.can_only_bad)); Switch(onlyBad, { onlyBad = it }) }
        }
        val age = if (snap.atMs == 0L) "" else stringResource(R.string.can_app_uses, snap.appSource)
        Text(listOf(age, stringResource(R.string.can_frames, snap.frames),
            if (snap.bindingsLeft > 0) stringResource(R.string.can_loading, snap.bindingsLeft) else "",
            if (paused) stringResource(R.string.can_paused) else "", snap.error).filter { it.isNotEmpty() }.joinToString("  ·  "),
            color = if (snap.error.isEmpty()) DIM else BAD, fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp))
        if (tab == 0 && snap.frames == 0 && snap.atMs != 0L) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.can_sniff_off), color = HI, fontSize = 12.sp, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { scope.launch { runCatching { b.request("POST", "/api/can/sniff?on=1") } } }) {
                Text(stringResource(R.string.can_sniff_on))
            }
        }
        if (tab == 2) Record(graph)
        else if (tab == 0) Signals(snap.rows.filter { CanData.matches(it, query) && (!onlyBad || it.mismatch) })
        else Sent(graph, snap, query)
    }
}

@Composable
private fun Signals(rows: List<CanData.Row>) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Head(R.string.can_h_signal, 2.2f); Head(R.string.can_h_frame, 1.0f); Head(R.string.can_h_bytes, 2.2f)
        Head(R.string.can_h_board, 1.0f); Head(R.string.can_h_app, 1.0f); Head(R.string.can_h_icon, 1.6f); Head(R.string.can_h_age, 0.9f)
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(rows, key = { it.name }) { r -> SignalRow(r) }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Head(text: Int, w: Float) =
    Text(stringResource(text), color = DIM, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(w))

@Composable
private fun SignalRow(r: CanData.Row) {
    Row(Modifier.fillMaxWidth().background(if (r.mismatch) Color(0x33FF8A65) else Color.Transparent).padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(r.name, fontSize = 13.sp, modifier = Modifier.weight(2.2f))
        Text(r.idText.ifEmpty { "—" }, fontFamily = MONO, fontSize = 12.sp, color = DIM, modifier = Modifier.weight(1.0f))
        Text(bytes(r), fontFamily = MONO, fontSize = 12.sp, modifier = Modifier.weight(2.2f))
        Text(num(r.board, r.unit), fontFamily = MONO, fontSize = 13.sp, modifier = Modifier.weight(1.0f))
        Text(num(r.app, r.unit), fontFamily = MONO, fontSize = 13.sp, modifier = Modifier.weight(1.0f),
            color = if (r.board != null && r.app != null && Math.abs(r.board - r.app) > 1e-6) BAD else Color.Unspecified)
        Text(r.ui?.let { it.shown + if (it.ok) "" else "  ≠" } ?: "—", fontSize = 13.sp,
            color = when { r.ui == null -> DIM; r.ui.ok -> OK; else -> BAD }, modifier = Modifier.weight(1.6f))
        Text(ago(r.ageMs ?: r.frameAgeMs), fontFamily = MONO, fontSize = 12.sp, color = DIM, modifier = Modifier.weight(0.9f))
    }
}

/** The frame's bytes, the ones this signal reads highlighted. */
private fun bytes(r: CanData.Row): AnnotatedString {
    val raw = r.raw ?: return AnnotatedString(if (r.binding != null) "…" else "")
    val b = r.binding
    return buildAnnotatedString {
        raw.data.chunked(2).forEachIndexed { i, h ->
            val on = b != null && i >= b.byte && i < b.byte + b.len
            if (on) withStyle(SpanStyle(color = HI, fontWeight = FontWeight.Bold)) { append(h) } else append(h)
            append(' ')
        }
    }
}

private fun num(v: Double?, unit: String): String =
    if (v == null) "—" else (if (v == Math.rint(v)) v.toLong().toString() else "%.2f".format(v)) + if (unit.isNotEmpty()) " $unit" else ""

private fun ago(ms: Long?): String = when {
    ms == null -> "—"
    ms < 10_000 -> "%.1f s".format(ms / 1000.0)
    ms < 3_600_000 -> "${ms / 60_000} min".let { if (ms < 60_000) "${ms / 1000} s" else it }
    else -> "${ms / 3_600_000} h"
}

@Composable
private fun Sent(graph: AppGraph, s: CanPoller.Snapshot, q: String) {
    val t = q.trim().lowercase()
    LazyColumn(Modifier.fillMaxSize()) {
        item { Text(stringResource(R.string.can_sent_hu), fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp)) }
        items(s.sent.filter { t.isEmpty() || it.name.lowercase().contains(t) || "%02x".format(it.cmd).contains(t) }) { m ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(m.name, fontSize = 13.sp, modifier = Modifier.weight(2f))
                Text("%02X".format(m.cmd), fontFamily = MONO, fontSize = 12.sp, color = DIM, modifier = Modifier.weight(0.5f))
                Text("${m.intervalMs} ms", fontFamily = MONO, fontSize = 12.sp, color = DIM, modifier = Modifier.weight(0.8f))
                Text(if (!m.enabled) stringResource(R.string.can_off) else if (!m.ready) stringResource(R.string.can_no_data) else CanData.spaced(m.bytes),
                    fontFamily = MONO, fontSize = 12.sp, color = if (m.ready && m.enabled) Color.Unspecified else DIM, modifier = Modifier.weight(3f))
            }
        }
        item { Text(stringResource(R.string.can_uart, s.uartTotal), fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp)) }
        items(s.uart.filter { t.isEmpty() || it.cmd.lowercase().contains(t) || it.ascii.lowercase().contains(t) || it.dir.lowercaseChar().toString() == t }) { f ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(when (f.dir) { 'T' -> "→ HU"; 'R' -> "HU →"; else -> "?" }, fontSize = 12.sp, color = if (f.dir == 'T') OK else HI, modifier = Modifier.weight(0.6f))
                Text(f.cmd, fontFamily = MONO, fontSize = 12.sp, modifier = Modifier.weight(0.5f))
                Text(CanData.spaced(f.data), fontFamily = MONO, fontSize = 12.sp, modifier = Modifier.weight(3f))
                Text(f.ascii, fontFamily = MONO, fontSize = 12.sp, color = DIM, modifier = Modifier.weight(1.5f))
                Text(ago(f.ageMs), fontFamily = MONO, fontSize = 12.sp, color = DIM, modifier = Modifier.weight(0.7f))
            }
        }
        item { HuParsed(graph, s, t) }
        item { Text(stringResource(R.string.can_panel_note), color = HI, fontSize = 12.sp, modifier = Modifier.padding(vertical = 12.dp)) }
    }
}

/** "What the head unit parsed" (com.syu.ms) beside what the board sent: the same fact twice, differences marked. */
@Composable
private fun HuParsed(graph: AppGraph, s: CanPoller.Snapshot, t: String) {
    // bound while this section is on screen: nothing else reads the head unit's canbus service now
    androidx.compose.runtime.DisposableEffect(Unit) { graph.syu.start(); onDispose { graph.syu.stop() } }
    val state by graph.syu.state.collectAsStateWithLifecycle()
    val values by graph.syu.values.collectAsStateWithLifecycle()
    val dash by graph.syu.dash.collectAsStateWithLifecycle()
    val up = state == ua.megaopen.companion.car.SyuCanbus.State.Connected
    Text(stringResource(R.string.can_hu_parsed), fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
    if (!up) {
        Text(stringResource(R.string.can_syu_none, state.name), color = HI, fontSize = 13.sp, modifier = Modifier.padding(vertical = 4.dp))
        return
    }
    val rows = HuCompare.rows(HuCompare.sentPayloads(s.uart)) { values[it]?.ints?.firstOrNull() }
        .filter { t.isEmpty() || it.label.lowercase().contains(t) }
    if (rows.isEmpty()) Text(stringResource(R.string.can_hu_nothing), color = DIM, fontSize = 12.sp)
    for (r in rows) Row(Modifier.fillMaxWidth().background(if (r.ok == false) Color(0x33FF8A65) else Color.Transparent).padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(r.label, fontSize = 13.sp, modifier = Modifier.weight(2.4f))
        Text(stringResource(R.string.can_we_sent) + " " + r.sent, fontFamily = MONO, fontSize = 12.sp, modifier = Modifier.weight(1.6f))
        Text(stringResource(R.string.can_hu_said) + " " + r.hu, fontFamily = MONO, fontSize = 12.sp, modifier = Modifier.weight(1.6f))
        Text(when (r.ok) { true -> "✓"; false -> "≠"; null -> "—" }, color = when (r.ok) { true -> OK; false -> BAD; null -> DIM }, modifier = Modifier.weight(0.4f))
    }
    if (dash.isNotEmpty()) {
        Text(stringResource(R.string.can_dash), fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
        Text(dash.toSortedMap().entries.joinToString("   ") { (i, v) -> "${HuCompare.dashName(i) ?: "#$i"}=$v" },
            fontFamily = MONO, fontSize = 12.sp, color = DIM)
    }
}
