package ua.megaopen.companion.ui.service.pages

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.media.VisualizerProbe
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.service.CompanionService
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette

/**
 * Service › Beat: the Visualizer check (owner, 2026-12-12): does this head unit let the app
 * hear the music? Start, then the bars should move while music plays through Android
 * (Spotify, a player). Nothing goes to the board but the result, into its log. The microphone
 * permission is granted on Settings › Permissions; without it there is no Start, only the
 * way there. Copied from the old home screen's visualizer test block.
 */
@Composable
fun BeatPage(graph: AppGraph) {
    val ctx = LocalContext.current
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    val mic = perms.has(Permissions.Kind.Mic)
    val probe = remember { VisualizerProbe() }
    DisposableEffect(Unit) { onDispose { probe.stop() } }
    val s by probe.state.collectAsStateWithLifecycle()
    // A refusal goes into the board's log too: the record that leaves the car.
    LaunchedEffect(s.error) {
        if (s.error.isNotEmpty()) graph.boardLog.say("visualizer: refused: ${s.error}")
    }
    LaunchedEffect(s.nonSilent > 0, s.frames >= 50) {
        if (s.frames >= 50) graph.boardLog.say("visualizer: ${s.frames} captures, ${s.nonSilent} with sound")
    }

    ServicePageColumn {
        Group(stringResource(R.string.vis_title), first = true) {
            Line(stringResource(R.string.vis_hint))
            if (!mic) MissingPermission(Permissions.Kind.Mic)
            else if (!s.running) Button(onClick = {
                probe.start()
                // The service takes the microphone type now, so its beat hears the music too.
                CompanionService.retype(ctx)
            }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.vis_start), fontSize = Dimens.Label) }
            else OutlinedButton(onClick = { probe.stop() }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.vis_stop), fontSize = Dimens.Label)
            }
            if (s.error.isNotEmpty()) Line(stringResource(R.string.vis_error, s.error), color = Palette.Warn)
        }
        if (s.running || s.frames > 0) Group(stringResource(R.string.svc_beat_result)) {
            Line(stringResource(R.string.vis_stats, s.frames, s.nonSilent, s.rateMhz / 1000, s.size,
                s.rmsMb?.let { "%.1f dB".format(it / 100f) } ?: "—"))
            Line(stringResource(when {
                s.frames < 10 -> R.string.vis_wait
                s.nonSilent == 0 -> R.string.vis_silent
                else -> R.string.vis_moving
            }), main = true)
            val lit = MaterialTheme.colorScheme.primary
            val dark = MaterialTheme.colorScheme.surfaceVariant
            Canvas(Modifier.size(width = 320.dp, height = 96.dp)) {
                drawRect(dark)
                val w = size.width / VisualizerProbe.BANDS
                s.bands.forEachIndexed { i, v ->
                    val h = size.height * v
                    drawRect(lit, Offset(i * w + 2f, size.height - h), Size(w - 4f, h))
                }
            }
        }
    }
}
