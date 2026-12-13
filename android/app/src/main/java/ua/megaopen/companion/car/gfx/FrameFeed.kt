package ua.megaopen.companion.car.gfx

import ua.megaopen.carview.FilamentCarView

/**
 * Joins a [FilamentCarView]'s drawn frames to its [GfxController.View]: the one place that
 * knows where frame times come from.
 *
 * Until G1's per-frame callback is joined (FilamentCarView.onFrameMs, fdaece0: the GPU frame
 * time rounded up to the display frame, one frame measured at a time), the times are an
 * ESTIMATE from the per-second count ([FilamentCarView.onFps], [estimate]): a view that keeps
 * its cap is taken at [AT_CAP] of the budget, one that falls short at 1000 / fps. At the merge
 * this body becomes `v.onFrameMs = { h.frame(it) }` plus the count
 * (`v.onFps = { fps?.invoke(it); h.fps(it) }`), [SOURCE] becomes "gpu" and [estimate] goes.
 */
object FrameFeed {
    /** Frame times are [estimate]d (no per-frame callback yet); written into the test report. */
    const val SOURCE = "estimate"

    /** A view at its cap: this share of the frame budget (unknown, but not over it). */
    const val AT_CAP = 0.6f

    /** [v]'s frames into [h]; [fps] also gets each second's count (the stage's own fps flow). */
    fun attach(v: FilamentCarView, h: GfxController.View, fps: ((Int) -> Unit)? = null) {
        v.onFps = { n ->
            fps?.invoke(n)
            h.fps(n)
            if (n > 0) {
                val ms = estimate(n, h.params.fps)
                repeat(n) { h.frame(ms) }
            }
        }
    }

    /** The frame time guessed from [n] frames in a second under a cap of [capFps]. Pure. */
    fun estimate(n: Int, capFps: Int): Float =
        if (n >= capFps * 0.9f) AT_CAP * 1000f / capFps else 1000f / n.coerceAtLeast(1)
}
