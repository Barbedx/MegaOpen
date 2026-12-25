package ua.megaopen.companion.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.North
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarFeed
import ua.megaopen.companion.car.stage.Speed
import ua.megaopen.companion.car.stage.StageButton
import ua.megaopen.companion.map.Here
import ua.megaopen.companion.map.MapFile
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.rememberClock
import ua.megaopen.companion.ui.settings.pages.save
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage

/** The map is dark with the car's side lights or beams on, as the scene «Як надворі». */
private fun night(f: CarFeed.Frame?): Boolean = f?.state?.lamps?.let { it.position || it.dipped || it.main } ?: false

/** Why the map does not show the car, or null: no permission, no fix, an old one. */
@Composable
private fun trouble(graph: AppGraph): String? {
    val here by graph.here.collectAsStateWithLifecycle()
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    val clock = rememberClock()
    val h = here
    return when {
        !perms.has(Permissions.Kind.Location) -> stringResource(R.string.map_no_permission)
        h == null -> stringResource(R.string.map_no_fix)
        clock - h.at > Here.STALE_MS -> stringResource(R.string.map_lost)
        else -> null
    }
}

/**
 * «Машинка» › the map, full screen (`car/map`; docs/design/street-map.md §2): the streets, the car's
 * arrow, its speed; at the right back, north up or the way up, closer, further, back to the car when the
 * user moved the map. With no file: where to get it.
 */
@Composable
fun MapScreen(graph: AppGraph) {
    val nav = LocalNav.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val file by graph.mapFile.state.collectAsStateWithLifecycle()
    val frame by graph.car.frames.collectAsStateWithLifecycle()
    val link by graph.car.links.collectAsStateWithLifecycle()
    val handle = remember { MapHandle() }
    Box(Modifier.fillMaxSize().background(Palette.Page)) {
        val f = file
        if (f is MapFile.State.Ready) {
            StreetMap(graph, f.file, mini = false, night = night(frame), north = s.mapNorth, handle = handle, modifier = Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.TopStart).padding(Dimens.Gap).background(Palette.GlassChip, RoundedCornerShape(Dimens.Corner))) {
                Speed(frame?.state, link, compact = true, note = null, modifier = Modifier)
            }
            trouble(graph)?.let { Chip(it, Modifier.align(Alignment.TopCenter)) }
            Credits(Modifier.align(Alignment.BottomStart))
        } else Column(Modifier.align(Alignment.Center).padding(Dimens.Pad), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimens.Pad)) {
            Text(if (f is MapFile.State.Working) stringResource(R.string.map_getting, f.pct) else stringResource(R.string.map_none),
                color = Palette.Ink, fontSize = Dimens.Title, textAlign = TextAlign.Center)
            androidx.compose.material3.Button(onClick = { nav.go(Dest.Settings(SettingsPage.Map)) }) {
                Text(stringResource(R.string.map_to_settings), fontSize = Dimens.Body)
            }
        }
        Column(Modifier.align(Alignment.TopEnd).padding(Dimens.Pad), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
            StageButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.map_back)) { nav.back() }
            if (f is MapFile.State.Ready) {
                StageButton(if (s.mapNorth) Icons.Filled.Navigation else Icons.Filled.North,
                    stringResource(if (s.mapNorth) R.string.map_way_up else R.string.map_north_up)) { graph.save { setMapNorth(!s.mapNorth) } }
                StageButton(Icons.Filled.Add, stringResource(R.string.map_closer)) { handle.zoom(1.0) }
                StageButton(Icons.Filled.Remove, stringResource(R.string.map_further)) { handle.zoom(-1.0) }
            }
            StageButton(Icons.Filled.Settings, stringResource(R.string.map_to_settings)) { nav.go(Dest.Settings(SettingsPage.Map)) }
        }
        if (f is MapFile.State.Ready && !handle.following) Box(Modifier.align(Alignment.BottomEnd).padding(Dimens.Pad)) {
            StageButton(Icons.Filled.MyLocation, stringResource(R.string.map_to_car)) { handle.follow() }
        }
    }
}

/**
 * The round map over the 3D car (the «Машинка» section and the car's own full screen): a tap opens
 * the big one. Nothing without the file or with the switch off.
 */
@Composable
fun MiniMap(graph: AppGraph, modifier: Modifier = Modifier, open: () -> Unit) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val file by graph.mapFile.state.collectAsStateWithLifecycle()
    val frame by graph.car.frames.collectAsStateWithLifecycle()
    val f = file as? MapFile.State.Ready ?: return
    if (!s.loaded || !s.mapMini) return
    val handle = remember { MapHandle() }
    BoxWithConstraints(modifier) {
        val d = min(maxWidth * 0.26f, maxHeight * 0.38f).coerceIn(120.dp, 220.dp)
        Box(Modifier.size(d).clip(CircleShape).border(3.dp, Palette.GlassChip, CircleShape)) {
            StreetMap(graph, f.file, mini = true, night = night(frame), north = s.mapNorth, handle = handle, modifier = Modifier.fillMaxSize())
            trouble(graph)?.let { Chip(it, Modifier.align(Alignment.Center)) }
            // over the map's view, which would take the touch
            Box(Modifier.fillMaxSize().border(3.dp, Palette.InkDim.copy(alpha = 0.5f), CircleShape).clickable(onClickLabel = stringResource(R.string.map_open), onClick = open))
        }
    }
}

@Composable
private fun Chip(text: String, modifier: Modifier) {
    Text(text, color = Palette.Ink, fontSize = Dimens.Label, textAlign = TextAlign.Center,
        modifier = modifier.padding(Dimens.Gap).background(Palette.GlassChip, RoundedCornerShape(Dimens.Corner)).padding(horizontal = 12.dp, vertical = 6.dp))
}

/** Whose the map is: OpenStreetMap's licence wants it seen on the map. */
@Composable
private fun Credits(modifier: Modifier) {
    Text(stringResource(R.string.map_credits), color = Palette.InkDim, fontSize = 11.sp,
        modifier = modifier.background(Palette.GlassChip).padding(horizontal = 6.dp, vertical = 2.dp))
}
