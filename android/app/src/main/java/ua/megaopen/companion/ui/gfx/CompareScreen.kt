package ua.megaopen.companion.ui.gfx

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.shell.LocalNav

/**
 * «Машинка › Порівняти» (`car/compare`, docs/design/companion-graphics.md §4): A | B with a shared
 * camera and the grid of scenes × presets. The shell gives it no stage (StageSlot.None): its tiles
 * are its own views (CompareView, Thumbs). A stub (G0) until package G5 builds it; the signature
 * `CompareScreen(graph)` is the shell's contract.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun CompareScreen(graph: AppGraph) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { nav.back() }, modifier = Modifier.heightIn(min = Dimens.Row).width(Dimens.Row)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.shell_back))
            }
            Text(stringResource(R.string.gfx_compare_page), color = Palette.Ink, fontSize = Dimens.Title)
        }
        Text(stringResource(R.string.gfx_stub), color = Palette.InkDim, fontSize = Dimens.Body, modifier = Modifier.padding(Dimens.Pad))
    }
}
