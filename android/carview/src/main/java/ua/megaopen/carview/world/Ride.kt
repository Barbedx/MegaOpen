package ua.megaopen.carview.world

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The car on the map between two fixes: a fix comes once a second and late, the wheels tell every frame how
 * far it went. It goes along the road's line by the wheels and is drawn gently to what the last fix says; a
 * standing car stays where it is. Metres east and south of the corner of the first tile seen. Pure.
 */
class Ride {
    /** The tile the metres are counted from, and its size. */
    var tileX = 0; private set
    var tileY = 0; private set
    var size = 0f; private set
    var east = 0.0; private set
    var south = 0.0; private set
    /** Where it heads, degrees from the north. */
    var heading = 0f; private set
    val placed: Boolean get() = size > 0f

    private var path = DoubleArray(0)
    /** Metres gone along [path] since its first point. */
    private var along = 0.0
    private var length = 0.0
    private var onRoad = false
    private var speed = 0f
    /** The next frame puts the car right at the fix. */
    private var jump = true

    fun take(p: Place) {
        val first = p.tiles[0]
        if (!placed) { tileX = first.x; tileY = first.y; size = first.size }
        val k = size / first.size
        val e = (first.x - tileX) * size.toDouble() + p.east * k
        val s = (first.y - tileY) * size.toDouble() + p.south * k
        val r = p.road
        // a fix off every road: on along the line it was on, while that is near and not at its end
        if (r == null && onRoad && along < length - 20) { val t = at(along); if (hypot(t[0] - e, t[1] - s) < KEEP) return }
        onRoad = r != null
        path = if (r == null || r.path.size < 4) {
            val a = Math.toRadians(p.course.toDouble())
            doubleArrayOf(e, s, e + sin(a) * FAR, s - cos(a) * FAR)
        } else side(DoubleArray(r.path.size) { (if (it % 2 == 0) e else s) + r.path[it] }, r.ahead.firstOrNull()?.let { Streets.lane(it) } ?: 0.0)
        length = (2 until path.size step 2).sumOf { hypot(path[it] - path[it - 2], path[it + 1] - path[it - 1]) }
        along = speed * LATE.toDouble()
        val t = at(along)
        if (hypot(t[0] - east, t[1] - south) > LOST) jump = true
    }

    /** The car is right there on [tile], whatever the wheels say. */
    fun put(tile: CityTile, east: Double, south: Double, heading: Float) {
        tileX = tile.x; tileY = tile.y; size = tile.size
        this.east = east; this.south = south; this.heading = heading
    }

    /** The car went [d] m at [speed] m/s. */
    fun move(d: Float, speed: Float) {
        this.speed = speed
        if (!placed) return
        along += d
        val t = at(along)
        val a = at(along - 3); val b = at(along + 6)
        val to = Math.toDegrees(atan2(b[0] - a[0], -(b[1] - a[1])))
        if (jump) { jump = false; east = t[0]; south = t[1]; heading = to.toFloat(); return }
        val h = Math.toRadians(heading.toDouble())
        east += sin(h) * d; south -= cos(h) * d
        val k = 1 - exp(-abs(d) / 12.0)
        east += (t[0] - east) * k; south += (t[1] - south) * k
        heading = ((heading + ((to - heading + 540) % 360 - 180) * (1 - exp(-abs(d) / 5.0)) + 360) % 360).toFloat()
    }

    /** The point [m] metres along the line, straight on past its ends. */
    private fun at(m: Double): DoubleArray {
        var left = m
        var i = 0
        while (true) {
            val dx = path[i + 2] - path[i]; val dz = path[i + 3] - path[i + 1]
            val l = hypot(dx, dz)
            if (left <= l || i + 5 >= path.size) return if (l < 1e-6) doubleArrayOf(path[i], path[i + 1]) else doubleArrayOf(path[i] + dx * left / l, path[i + 1] + dz * left / l)
            left -= l
            i += 2
        }
    }

    /** The line moved [off] m to the right: our side of the road. */
    private fun side(p: DoubleArray, off: Double): DoubleArray {
        if (off == 0.0) return p
        val out = DoubleArray(p.size)
        for (i in 0 until p.size / 2) {
            val a = maxOf(i - 1, 0) * 2; val b = minOf(i + 1, p.size / 2 - 1) * 2
            val dx = p[b] - p[a]; val dz = p[b + 1] - p[a + 1]
            val l = hypot(dx, dz).coerceAtLeast(1e-6)
            out[i * 2] = p[i * 2] - dz / l * off; out[i * 2 + 1] = p[i * 2 + 1] + dx / l * off
        }
        return out
    }

    private companion object {
        const val FAR = 300.0
        /** A fix is this old when it comes, s. */
        const val LATE = 0.6f
        /** Further off than this is not made up for, m. */
        const val LOST = 45.0
        /** A fix with no road is believed over the road's line from here on, m. */
        const val KEEP = 40.0
    }
}
