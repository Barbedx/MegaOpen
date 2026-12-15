package ua.megaopen.companion.ui.gfx

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.stage.LocalCarStage
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage

/**
 * One of [all] as chips a whole [Dimens.Row] tall (the graphics pages' targets are ≥ 64 dp, the
 * shared ChoiceRow's chips are 48): the label, the chips, an optional grey note.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <E> GfxChoiceRowBy(label: String, all: List<E>, isOn: (E) -> Boolean, name: @Composable (E) -> String,
                     note: String? = null, pick: (E) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = Dimens.Gap), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
        Text(label, color = Palette.Ink, fontSize = Dimens.Body)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
            all.forEach { e ->
                FilterChip(selected = isOn(e), onClick = { pick(e) },
                    label = { Text(name(e), fontSize = Dimens.Body, modifier = Modifier.padding(horizontal = 4.dp)) },
                    modifier = Modifier.heightIn(min = Dimens.Row))
            }
        }
        if (note != null) Text(note, color = Palette.Muted, fontSize = Dimens.Label)
    }
}

/** [GfxChoiceRow] with one current value. */
@Composable
fun <E> GfxChoiceRow(label: String, all: List<E>, cur: E, name: @Composable (E) -> String, note: String? = null, pick: (E) -> Unit) =
    GfxChoiceRowBy(label, all, { it == cur }, name, note, pick)

/**
 * The status line under the preview (§5): `58 fps · 14 мс · 100 % · Висока · рівень 1/4 ·
 * гріється · 34 °C`. Only on the graphics pages. The fps is the stage's (frames drawn in the
 * last second); the frame time (p90, else the last measured frame), the scale, the preset and the governor's level are the
 * live view's (GfxController.now, [GfxNow.live]), the resolved ones while no view draws.
 */
@Composable
fun GfxStatusLine(now: GfxNow) {
    val stage = LocalCarStage.current
    val fps = stage?.fps?.collectAsStateWithLifecycle()?.value
    val temp by rememberTempC()
    val live = now.live
    val parts = buildList {
        if (fps != null) add(stringResource(R.string.gfx_st_fps, fps.toString()))
        // the p90; the last frame while the 2 s window holds too few (a few fps)
        (live?.p90Ms ?: live?.lastMs)?.let { add(stringResource(R.string.gfx_st_ms, String.format(java.util.Locale.US, "%.1f", it))) }
        add(pctName((live?.params ?: now.params).scale))
        add(stringResource(presetName(live?.preset ?: now.drawn)))
        if (live != null && live.maxLevel > 0) add(stringResource(R.string.gfx_st_level, live.level.toString(), live.maxLevel.toString()))
        heatName(now.thermal)?.let { add(it) }
        temp?.let { add(stringResource(R.string.gfx_st_temp, it.toString())) }
    }
    Text(parts.joinToString(" · "), color = Palette.InkDim, fontSize = Dimens.Body,
        modifier = Modifier.fillMaxWidth().background(Palette.GlassChip, RoundedCornerShape(Dimens.Gap))
            .padding(horizontal = Dimens.Pad, vertical = Dimens.Gap))
}

/** A whole row (≥ [Dimens.Row]) that leads somewhere: its label, a grey note, a ›. */
@Composable
fun GfxNavRow(label: String, note: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).clickable(role = Role.Button, onClick = onClick)
        .padding(vertical = Dimens.Gap), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Palette.Ink, fontSize = Dimens.Body)
            if (note != null) Text(note, color = Palette.Muted, fontSize = Dimens.Label)
        }
        Spacer(Modifier.width(Dimens.Gap))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Palette.InkDim, modifier = Modifier.size(28.dp))
    }
}

/** The link «Графіка: Авто · Студія ›» (Settings › car look). */
@Composable
fun GfxLinkRow(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val c = s.gfx
    GfxNavRow(stringResource(R.string.gfx_link, qualityName(c) + " · " + sceneName(c.scene))) {
        nav.go(Dest.Settings(SettingsPage.Graphics))
    }
}

/**
 * «Машинка»'s quick scene change: a chip «Сцена: Студія ▾» with the scenes in a menu, and
 * «Порівняти» (car/compare). Each a [Dimens.Target] tall target.
 */
@Composable
fun SceneAndCompare(graph: AppGraph, modifier: Modifier = Modifier) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val tables = rememberGfxTables()
    val nav = LocalNav.current
    var open by remember { mutableStateOf(false) }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(Dimens.Gap), verticalAlignment = Alignment.CenterVertically) {
        if (tables != null) Box {
            FilledTonalButton(onClick = { open = true }, modifier = Modifier.heightIn(min = Dimens.Target)) {
                Text(stringResource(R.string.gfx_scene_chip, sceneName(s.gfx.scene)), fontSize = Dimens.Body)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                (tables.scenes.ids + GfxConfig.AUTO_SCENE).forEach { id ->
                    DropdownMenuItem(text = { Text(sceneName(id), fontSize = Dimens.Body,
                        color = if (id == s.gfx.scene) Palette.Ok else Palette.Ink) },
                        onClick = { open = false; graph.editGfx { it.copy(scene = id) } },
                        modifier = Modifier.heightIn(min = Dimens.Row))
                }
            }
        }
        FilledTonalButton(onClick = { nav.go(Dest.CarCompare) }, modifier = Modifier.heightIn(min = Dimens.Target)) {
            Icon(Icons.Filled.Compare, contentDescription = null)
            Spacer(Modifier.width(Dimens.Gap))
            Text(stringResource(R.string.gfx_compare), fontSize = Dimens.Body)
        }
    }
}
