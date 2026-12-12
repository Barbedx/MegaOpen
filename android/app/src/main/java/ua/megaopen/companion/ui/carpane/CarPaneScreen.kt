package ua.megaopen.companion.ui.carpane

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarActivity
import ua.megaopen.companion.ui.Dimens

/**
 * The «Машинка» section (architecture §3.5): the shell gives the scene the whole area
 * (StageSlot.Full) and this screen is drawn over it: the round buttons PiP, reset view,
 * ⚙ (→ settings/car-look). Stub of package P01: a button to CarActivity. Filled by P02.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun CarPaneScreen(graph: AppGraph) {
    val ctx = LocalContext.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Button(onClick = { ctx.startActivity(Intent(ctx, CarActivity::class.java)) }, modifier = Modifier.heightIn(min = Dimens.Target)) {
            Text(stringResource(R.string.car_open), fontSize = Dimens.Body)
        }
    }
}
