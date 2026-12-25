package ua.megaopen.companion.ui.settings.pages

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Small
import ua.megaopen.carview.gfx.Detail
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.gfx.GfxChoiceRow
import ua.megaopen.companion.ui.gfx.GfxNavRow
import ua.megaopen.companion.ui.gfx.GfxStatusLine
import ua.megaopen.companion.ui.gfx.backendName
import ua.megaopen.companion.ui.gfx.className
import ua.megaopen.companion.ui.gfx.descLine
import ua.megaopen.companion.ui.gfx.describe
import ua.megaopen.companion.ui.gfx.editGfx
import ua.megaopen.companion.ui.gfx.heatName
import ua.megaopen.companion.ui.gfx.pinnedCount
import ua.megaopen.companion.ui.gfx.presetName
import ua.megaopen.companion.ui.gfx.qualityName
import ua.megaopen.companion.ui.gfx.rememberGfxNow
import ua.megaopen.companion.ui.gfx.rememberGfxTables
import ua.megaopen.companion.ui.gfx.rememberModelInfo
import ua.megaopen.companion.ui.gfx.sceneName
import ua.megaopen.companion.ui.gfx.smallName
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage

/**
 * Settings › «Графіка» (`settings/graphics`, docs/design/companion-graphics.md §5): the status
 * line, the engine (Filament's backend), the quality (preset; «Свій (на основі …)» with
 * «Скинути» once anything is pinned) with what it turns on in grey ([describe]), Auto's state,
 * the scene, the small windows, the way to «Ручні параметри». The shell puts the live scene
 * beside it (StageSlot Side / Top). Every change is written at once (Settings.setGfx).
 */
@Composable
fun GraphicsPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    val now = rememberGfxNow(graph)
    val tables = rememberGfxTables()
    val model = rememberModelInfo(s.car.body, now?.params?.detail ?: Detail.MID)
    val c = s.gfx

    SettingsColumn {
        if (now != null) GfxStatusLine(now)

        GfxChoiceRow(stringResource(R.string.gfx_engine), Backend.entries, c.backend, { backendName(it) },
            note = stringResource(R.string.gfx_engine_note)) { b -> graph.editGfx { it.copy(backend = b) } }

        Heading(stringResource(R.string.gfx_preset))
        GfxChoiceRow(qualityName(c), Preset.entries, c.preset, { stringResource(presetName(it)) }) { p ->
            graph.editGfx { it.withPreset(p) }
        }
        if (now != null) {
            if (c.preset == Preset.AUTO) {
                val words = if (now.measured) stringResource(R.string.gfx_auto_now, stringResource(presetName(now.drawn)), className(now.cls))
                    else stringResource(R.string.gfx_auto_unmeasured, stringResource(presetName(now.drawn)))
                Text(words, color = Palette.Ink, fontSize = Dimens.Body, modifier = Modifier.padding(vertical = Dimens.Gap))
            }
            heatName(now.thermal)?.let {
                Text(stringResource(R.string.gfx_auto_heat, it), color = Palette.Warn, fontSize = Dimens.Body)
            }
            Text(descLine(describe(now.params, model, graph.gfx.scenes[now.params.scene].alive)), color = Palette.Muted, fontSize = Dimens.Label,
                modifier = Modifier.padding(vertical = Dimens.Gap))
        }
        if (c.custom) ResetRow(graph)
        GfxNavRow(stringResource(R.string.gfx_manual_page),
            if (c.custom) stringResource(R.string.gfx_manual_pinned, pinnedCount(c.over).toString())
                else stringResource(R.string.gfx_manual_none)) {
            nav.go(Dest.Settings(SettingsPage.GraphicsManual))
        }

        Heading(stringResource(R.string.gfx_scene))
        if (tables != null) {
            GfxChoiceRow(stringResource(R.string.gfx_scene_pick), tables.scenes.ids + GfxConfig.AUTO_SCENE, c.scene, { sceneName(it) },
                note = stringResource(R.string.gfx_scene_auto_note)) { id -> graph.editGfx { it.copy(scene = id) } }
        }

        GfxChoiceRow(stringResource(R.string.gfx_small), Small.entries, c.small, { smallName(it) },
            note = stringResource(R.string.gfx_small_note)) { v -> graph.editGfx { it.copy(small = v) } }
    }
}

/** «Свій (на основі …)» and its «Скинути до пресета»: drops every pinned key. */
@Composable
internal fun ResetRow(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row), verticalAlignment = Alignment.CenterVertically) {
        Text(qualityName(s.gfx), color = Palette.Warn, fontSize = Dimens.Body, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { graph.editGfx { it.copy(over = GfxOver()) } }, enabled = s.gfx.custom,
            modifier = Modifier.heightIn(min = Dimens.Row)) {
            Text(stringResource(R.string.gfx_reset), fontSize = Dimens.Body)
        }
    }
}
