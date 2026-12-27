package ua.megaopen.companion.car.gfx

import ua.megaopen.carview.FilamentCarView

/**
 * Joins a [FilamentCarView]'s drawn frames to its [GfxController.View]: the one place that
 * knows where frame times come from. They are the GPU's ([FilamentCarView.onFrameMs]: a fence
 * per measured frame, the time rounded up to the display frame, one frame measured at a time),
 * and whether each frame came in time ([FilamentCarView.onPace]);
 * the per-second count ([FilamentCarView.onFps]) goes to the view's fps and to [attach]'s [fps].
 */
object FrameFeed {
    /** Where the frame times come from; written into the test report and the gfx log line. */
    const val SOURCE = "gpu"

    /** [v]'s frames into [h]; [fps] also gets each second's count (the stage's own fps flow). */
    fun attach(v: FilamentCarView, h: GfxController.View, fps: ((Int) -> Unit)? = null) {
        h.backendOf = { v.backend }
        v.onFrameMs = { h.frame(it) }
        v.onPace = { h.pace(it) }
        v.onFps = { fps?.invoke(it); h.fps(it) }
    }
}
