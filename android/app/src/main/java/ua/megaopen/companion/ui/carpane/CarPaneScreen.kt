package ua.megaopen.companion.ui.carpane

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarActivity
import ua.megaopen.companion.car.stage.LocalCarStage
import ua.megaopen.companion.car.stage.StageButton
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.gfx.SceneAndCompare
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage

/**
 * The «Машинка» section (architecture §3.5, mockup 3): the shell gives the scene the whole
 * area (StageSlot.Full) and draws this screen over it: three round buttons at the right, PiP
 * (CarActivity in picture-in-picture, [CarActivity.EXTRA_PIP]), reset the view, ⚙
 * (Settings › car look); at the bottom right the scene chip and «Порівняти» (SceneAndCompare,
 * docs/design/companion-graphics.md §5). The speed and the lamps are the scene's own (CarHud). No background
 * and nothing else that takes touches: the car under it turns.
 */
@Composable
fun CarPaneScreen(graph: AppGraph) {
    val ctx = LocalContext.current
    val stage = LocalCarStage.current
    val nav = LocalNav.current
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.TopEnd).padding(Dimens.Pad), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
            if (Build.VERSION.SDK_INT >= 26) StageButton(Icons.Filled.PictureInPictureAlt, stringResource(R.string.car_pip)) {
                ctx.startActivity(Intent(ctx, CarActivity::class.java).putExtra(CarActivity.EXTRA_PIP, true))
            }
            StageButton(Icons.Filled.Refresh, stringResource(R.string.car_reset_view)) { stage?.resetView() }
            StageButton(Icons.Filled.Settings, stringResource(R.string.stage_look)) { nav.go(Dest.Settings(SettingsPage.CarLook)) }
        }
        // the round street map at the left, between the speed and the lamps
        ua.megaopen.companion.ui.map.MiniMap(graph, Modifier.align(Alignment.CenterStart).padding(start = Dimens.Pad)) { nav.go(Dest.CarMap) }
        // the scene chip «Сцена: Студія ▾» and «Порівняти» (car/compare), bottom right: the lamp chips are bottom left
        SceneAndCompare(graph, Modifier.align(Alignment.BottomEnd).padding(Dimens.Pad))
    }
}
