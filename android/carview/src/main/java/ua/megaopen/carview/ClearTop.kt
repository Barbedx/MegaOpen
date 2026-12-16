package ua.megaopen.carview

/**
 * Fits the car between boxes laid over the scene (the compact overview's column at the top, its
 * action line and CarHud's chips at the bottom; #421, owner 2026-12-16: the cards must not cover
 * the car): the car's bounding box projected with the camera's matrices (Filament's, column-major),
 * then the projection's scale (never above 1, never below [MIN_SCALE]) and its vertical shift that
 * put the car's top at least [top] + [MARGIN] below the viewport's top and its bottom at least
 * [bottom] + [MARGIN] above the viewport's bottom; the car stays as centred as that allows. The
 * perspective and the orbit stay as they are. Pure: ClearTopTest.
 */
internal object ClearTop {
    /** Air between a box and the car (a share of the viewport's height). */
    const val MARGIN = 0.02
    /** The car is never drawn smaller than this (of its size with no boxes). */
    const val MIN_SCALE = 0.6

    /** The projection's change: [scale] (x and y) and [shiftY] in NDC (2 per viewport height, up positive). */
    data class Fit(val scale: Double, val shiftY: Double) {
        companion object { val NONE = Fit(1.0, 0.0) }
    }

    /** [top], [bottom]: how far the boxes reach in from the top and the bottom, shares of the height (0: none). */
    fun fit(proj: DoubleArray, view: DoubleArray, center: FloatArray, half: FloatArray, top: Double, bottom: Double): Fit {
        if (top <= 0.0 && bottom <= 0.0) return Fit.NONE
        var hi = Double.NEGATIVE_INFINITY   // the car's highest point, NDC y
        var lo = Double.POSITIVE_INFINITY
        for (i in 0 until 8) {
            val x = center[0] + if (i and 1 == 0) -half[0] else half[0]
            val y = center[1] + if (i and 2 == 0) -half[1] else half[1]
            val z = center[2] + if (i and 4 == 0) -half[2] else half[2]
            val vx = view[0] * x + view[4] * y + view[8] * z + view[12]
            val vy = view[1] * x + view[5] * y + view[9] * z + view[13]
            val vz = view[2] * x + view[6] * y + view[10] * z + view[14]
            val vw = view[3] * x + view[7] * y + view[11] * z + view[15]
            val cy = proj[1] * vx + proj[5] * vy + proj[9] * vz + proj[13] * vw
            val cw = proj[3] * vx + proj[7] * vy + proj[11] * vz + proj[15] * vw
            if (cw <= 1e-6) return Fit.NONE   // a corner behind the eye: the orbit is too close to fit anything
            val ny = cy / cw
            hi = maxOf(hi, ny); lo = minOf(lo, ny)
        }
        val ceil = 1.0 - 2.0 * (top.coerceAtLeast(0.0) + MARGIN)        // NDC the car's top may reach
        val floor = -1.0 + 2.0 * (bottom.coerceAtLeast(0.0) + MARGIN)   // NDC the car's bottom may reach
        val room = ceil - floor
        val tall = hi - lo
        if (room <= 0.0 || tall <= 0.0) return Fit.NONE
        val s = (room / tall).coerceIn(MIN_SCALE, 1.0)
        // scaled about the centre: the car spans [lo*s, hi*s]; move it as little as puts it inside
        var d = 0.0
        if (hi * s + d > ceil) d = ceil - hi * s
        if (lo * s + d < floor) d = maxOf(d, floor - lo * s).let { if (hi * s + it > ceil) (ceil + floor - (hi + lo) * s) / 2 else it }
        return Fit(s, d)
    }
}
