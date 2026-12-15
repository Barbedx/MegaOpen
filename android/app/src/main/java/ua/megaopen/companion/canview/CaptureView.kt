package ua.megaopen.companion.canview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.capture.CanGaps
import ua.megaopen.companion.ui.Palette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** CAN › «Запис»: the app's CAN record (capture/CanCapture): the two switches, the live stream's counters, the holes. */
@Composable
internal fun Record(graph: AppGraph) {
    val v by graph.capture.view.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Toggle(R.string.cap_ring, R.string.cap_ring_hint, v.switches.ring) { graph.capture.setRing(it) }
        Toggle(R.string.cap_live, R.string.cap_live_hint, v.switches.live) { graph.capture.setLive(it) }
        val stream = when {
            v.streaming -> stringResource(R.string.cap_streaming, v.batches, v.frames, v.dropped, v.missed)
            v.switches.live -> stringResource(R.string.cap_not_streaming)
            else -> ""
        }
        Text(listOf(stream, stringResource(R.string.cap_kept, v.segments, v.bytes / (1024 * 1024)), v.error)
            .filter { it.isNotEmpty() }.joinToString("  ·  "),
            color = if (v.error.isEmpty() && v.dropped == 0L && v.missed == 0L) Palette.InkDim else Palette.Warn, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.cap_gaps, v.gaps.size), fontSize = 14.sp, modifier = Modifier.weight(1f))
            if (v.gaps.isNotEmpty()) OutlinedButton(onClick = { graph.capture.clearGaps() }) { Text(stringResource(R.string.cap_gaps_clear)) }
        }
        if (v.gaps.isEmpty()) Text(stringResource(R.string.cap_gaps_none), color = Palette.InkDim, fontSize = 12.sp)
        LazyColumn(Modifier.fillMaxSize()) {
            items(v.gaps.asReversed()) { g -> GapRow(g) }
        }
    }
}

@Composable
private fun Toggle(title: Int, hint: Int, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), fontSize = 14.sp)
            Text(stringResource(hint), color = Palette.InkDim, fontSize = 12.sp)
        }
        Switch(on, set)
    }
}

@Composable
private fun GapRow(g: CanGaps.Gap) {
    val text = when (g.kind) {
        CanGaps.Kind.Power -> stringResource(R.string.cap_gap_power, g.seconds, g.boot)
        CanGaps.Kind.Restart -> stringResource(R.string.cap_gap_restart, g.reset, g.seconds, g.boot)
        CanGaps.Kind.Overwritten -> stringResource(R.string.cap_gap_overwritten, g.segments, g.boot)
        CanGaps.Kind.BoardDropped -> stringResource(R.string.cap_gap_dropped, g.frames, g.boot)
        CanGaps.Kind.Live -> stringResource(R.string.cap_gap_live, g.frames, g.batches)
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(TIME.get()!!.format(Date(g.fromMs)), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Palette.InkDim)
        Text(g.device, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Palette.InkDim)
        Text(text, fontSize = 13.sp, color = if (g.kind == CanGaps.Kind.Power || g.kind == CanGaps.Kind.Restart) Palette.Warn else Palette.Ink,
            modifier = Modifier.weight(1f))
    }
}

// Not ThreadLocal.withInitial: that is API 26, the app runs from 24 (Android 7 head units).
private val TIME = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue() = SimpleDateFormat("dd.MM HH:mm:ss", Locale.ROOT)
}
