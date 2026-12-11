package ua.megaopen.carview

import android.view.View

/**
 * What both car views share: [CarView] (WebView: the page carview/view, three.js) and
 * [FilamentCarView] (native). Both draw the same [CarModel] (carview/models.json) from the same
 * [CarState]; they differ only in how they draw.
 */
interface CarDisplay {
    /** The view to put in a layout. */
    val view: View
    /** The body shown ([CarModel.load]); set it before the view is attached, or the view reloads. */
    var model: CarModel
    var quality: Quality
    var onFps: ((Int) -> Unit)?
    var onError: ((String) -> Unit)?
    fun set(s: CarState)
    fun paint(color: Int, finish: Finish = Finish.METALLIC, rims: Int = android.graphics.Color.rgb(190, 192, 196))
    fun lampTint(head: LampTint, position: LampTint = head)
    /** The road's look while driving: a style id of models.json "scene.roadStyles" ("A".."D"; null: the default). */
    fun road(style: String?)

    /** The number plates' text (the bodies with plates: the CC). */
    fun plate(p: Plate)
    fun resetView()
    fun lookFrom(yawDeg: Float, pitchDeg: Float, distance: Float)
}
