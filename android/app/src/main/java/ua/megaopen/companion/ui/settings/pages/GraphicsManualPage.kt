package ua.megaopen.companion.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R

/**
 * Settings › Графіка › «Ручні параметри» (`settings/graphics/manual`): every GfxParams key as the
 * user's pinned value (GfxConfig.over) and «Скинути до пресета»; the scene beside it. A stub (G0)
 * until package G4 builds it.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun GraphicsManualPage(graph: AppGraph) {
    SettingsColumn {
        PageNote(stringResource(R.string.gfx_stub))
    }
}
