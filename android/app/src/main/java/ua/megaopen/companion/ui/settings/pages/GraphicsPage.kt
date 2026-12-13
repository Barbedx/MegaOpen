package ua.megaopen.companion.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.gfx.presetName
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage

/**
 * Settings › «Графіка» (`settings/graphics`, docs/design/companion-graphics.md §5): the engine,
 * the preset and what it turns on, Auto's state, the scene, the small windows; the shell puts the
 * live scene beside it (StageSlot Side / Top). A stub (G0) until package G4 builds it: the stored
 * preset (Settings.gfx) and the way to «Ручні параметри».
 */
@Composable
fun GraphicsPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val nav = LocalNav.current
    SettingsColumn {
        PageNote(stringResource(R.string.gfx_stub))
        PageNote(stringResource(R.string.gfx_now, stringResource(presetName(s.gfx.preset))))
        ActionRow(stringResource(R.string.gfx_manual_page), stringResource(R.string.gfx_open)) {
            nav.go(Dest.Settings(SettingsPage.GraphicsManual))
        }
    }
}
