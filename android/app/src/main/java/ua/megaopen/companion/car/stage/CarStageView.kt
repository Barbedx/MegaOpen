package ua.megaopen.companion.car.stage

import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * The stage's car view in a box, with the veil of the CC's roof swap over it. Nothing (the
 * box alone) until the stored look is read. No background: the car's TextureView paints the
 * whole box.
 *
 * One stage has one view, so a CarStageView must be composed at most once per stage at a time
 * (MainActivity keeps its one under the shell, CarActivity its own): composing it somewhere
 * else moves the view and rebuilds its scene.
 */
@Composable
fun CarStageView(stage: CarStage, modifier: Modifier = Modifier) {
    val car by stage.view.collectAsStateWithLifecycle()
    val veil by stage.veil.collectAsStateWithLifecycle()
    Box(modifier) {
        car?.let { v ->
            key(v) {
                AndroidView(factory = { (v.parent as? ViewGroup)?.removeView(v); v }, modifier = Modifier.fillMaxSize())
            }
        }
        if (veil > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = veil)))
    }
}
