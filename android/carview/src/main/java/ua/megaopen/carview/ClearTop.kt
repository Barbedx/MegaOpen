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

    /** The projection's change: [scale] (x and y) and [shiftX], [shiftY] in NDC (2 per viewport width / height; right, up positive). */
    data class Fit(val scale: Double, val shiftY: Double, val shiftX: Double = 0.0) {
        companion object { val NONE = Fit(1.0, 0.0) }
    }

    /**
     * [top], [bottom]: how far the boxes reach in from the top and the bottom, shares of the height;
     * [right]: how far a column at the right edge reaches in, a share of the width (0: none).
     */
    fun fit(proj: DoubleArray, view: DoubleArray, center: FloatArray, half: FloatArray, top: Double, bottom: Double, right: Double = 0.0): Fit {
        if (top <= 0.0 && bottom <= 0.0 && right <= 0.0) return Fit.NONE
        var hi = Double.NEGATIVE_INFINITY   // the car's highest point, NDC y
        var lo = Double.POSITIVE_INFINITY
        var rx = Double.NEGATIVE_INFINITY   // its rightmost and leftmost, NDC x
        var lx = Double.POSITIVE_INFINITY
        for (i in 0 until 8) {
            val x = center[0] + if (i and 1 == 0) -half[0] else half[0]
            val y = center[1] + if (i and 2 == 0) -half[1] else half[1]
            val z = center[2] + if (i and 4 == 0) -half[2] else half[2]
            val vx = view[0] * x + view[4] * y + view[8] * z + view[12]
            val vy = view[1] * x + view[5] * y + view[9] * z + view[13]
            val vz = view[2] * x + view[6] * y + view[10] * z + view[14]
            val vw = view[3] * x + view[7] * y + view[11] * z + view[15]
            val cx = proj[0] * vx + proj[4] * vy + proj[8] * vz + proj[12] * vw
            val cy = proj[1] * vx + proj[5] * vy + proj[9] * vz + proj[13] * vw
            val cw = proj[3] * vx + proj[7] * vy + proj[11] * vz + proj[15] * vw
            if (cw <= 1e-6) return Fit.NONE   // a corner behind the eye: the orbit is too close to fit anything
            val ny = cy / cw
            val nx = cx / cw
            hi = maxOf(hi, ny); lo = minOf(lo, ny)
            rx = maxOf(rx, nx); lx = minOf(lx, nx)
        }
        val ceil = 1.0 - 2.0 * (top.coerceAtLeast(0.0) + MARGIN)        // NDC the car's top may reach
        val floor = -1.0 + 2.0 * (bottom.coerceAtLeast(0.0) + MARGIN)   // NDC the car's bottom may reach
        val wall = 1.0 - 2.0 * (right.coerceAtLeast(0.0) + if (right > 0.0) MARGIN else 0.0)   // NDC x the car's right may reach
        val room = ceil - floor
        val tall = hi - lo
        val roomX = wall + 1.0
        val wide = rx - lx
        if (room <= 0.0 || tall <= 0.0 || roomX <= 0.0 || wide <= 0.0) return Fit.NONE
        val s = minOf(room / tall, roomX / wide).coerceIn(MIN_SCALE, 1.0)
        return Fit(s, place(lo * s, hi * s, floor, ceil), place(lx * s, rx * s, -1.0, wall))
    }

    /** The least move that puts [a]..[b] inside [min]..[max]; centred in it when it does not fit. */
    private fun place(a: Double, b: Double, min: Double, max: Double): Double = when {
        b - a > max - min -> (min + max - a - b) / 2
        b > max -> max - b
        a < min -> min - a
        else -> 0.0
    }
}
