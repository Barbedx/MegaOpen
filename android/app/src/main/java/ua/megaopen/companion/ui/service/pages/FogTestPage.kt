package ua.megaopen.companion.ui.service.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.diag.FogTest
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette

/**
 * Service › «Тест протитуманок» ([FogTest]): two ways to put the front fogs on for 20 s, side by
 * side. The one that runs counts down and stops on a second press; the other waits.
 */
@Composable
fun FogTestPage(graph: AppGraph) {
    val s by graph.fogTest.state.collectAsStateWithLifecycle()
    val mo by graph.moUp.collectAsStateWithLifecycle()
    val main = mo?.hello?.takeIf { !it.recovery }
    val frame = main != null && "fog" in main.caps

    ServicePageColumn {
        if (main == null) Line(stringResource(R.string.svc_no_board), main = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dimens.Pad)) {
            FogButton(graph, s, FogTest.Way.Diag, R.string.fog_diag, main != null, Modifier.weight(1f))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.Gap / 2)) {
                FogButton(graph, s, FogTest.Way.Frame, R.string.fog_frame, frame, Modifier.fillMaxWidth())
                if (main != null && !frame) Line(stringResource(R.string.fog_need_fw, FogTest.FRAME_FW))
            }
        }
        s.result?.let { r ->
            Group(stringResource(if (r.way == FogTest.Way.Diag) R.string.fog_diag else R.string.fog_frame)) {
                Line(stringResource(endText(r.end)), main = true,
                    color = if (r.end == FogTest.End.Time || r.end == FogTest.End.Stopped) null else Palette.Warn)
                if (r.lit != null || r.end == FogTest.End.Time)
                    Line(when (r.lit) {
                        true -> stringResource(R.string.fog_on, r.changes)
                        false -> stringResource(R.string.fog_not_on)
                        null -> stringResource(R.string.fog_unknown)
                    }, main = true, color = if (r.lit == true) Palette.Ok else null)
            }
        }
    }
}

@Composable
private fun FogButton(graph: AppGraph, s: FogTest.State, way: FogTest.Way, name: Int, able: Boolean, modifier: Modifier) {
    val press = { graph.fogTest.press(way) }
    val m = modifier.heightIn(min = Dimens.Row)
    if (s.running == way) Button(onClick = press, modifier = m) {
        Text(stringResource(R.string.fog_left, s.leftS), fontSize = Dimens.Body, textAlign = TextAlign.Center)
    } else OutlinedButton(onClick = press, enabled = able && s.running == null, modifier = m) {
        Text(stringResource(name), fontSize = Dimens.Body, textAlign = TextAlign.Center)
    }
}

private fun endText(e: FogTest.End): Int = when (e) {
    FogTest.End.Time -> R.string.fog_end_time
    FogTest.End.Stopped -> R.string.fog_end_stopped
    FogTest.End.Link -> R.string.fog_end_link
    FogTest.End.Moving -> R.string.fog_end_moving
    FogTest.End.Asleep -> R.string.fog_end_asleep
    FogTest.End.CanError -> R.string.fog_end_can
    FogTest.End.Busy -> R.string.fog_end_busy
    FogTest.End.AlreadyOn -> R.string.fog_end_already
    FogTest.End.KeyOff -> R.string.fog_end_key
    FogTest.End.Refused -> R.string.fog_end_refused
    FogTest.End.Silent -> R.string.fog_end_silent
    FogTest.End.Board -> R.string.fog_end_board
}
