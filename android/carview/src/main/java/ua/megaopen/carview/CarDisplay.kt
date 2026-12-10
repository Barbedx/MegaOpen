package ua.megaopen.carview

import android.view.View

/** What both car views share: [CarView] (the author's three.js page) and [FilamentCarView] (native). */
interface CarDisplay {
    /** The view to put in a layout. */
    val view: View
    var quality: Quality
    var onFps: ((Int) -> Unit)?
    var onError: ((String) -> Unit)?
    fun set(s: CarState)
    fun paint(color: Int, finish: Finish = Finish.METALLIC, rims: Int = android.graphics.Color.rgb(190, 192, 196))
    fun lampTint(head: LampTint, position: LampTint = head)
    fun resetView()
    fun lookFrom(yawDeg: Float, pitchDeg: Float, distance: Float)
}
