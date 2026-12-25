package ua.megaopen.carview.game

import kotlin.math.*

internal class Dice(private var state: Long) {
    fun next(): Float {
        state += -7046029254386353131L
        var x = state
        x = (x xor (x ushr 30)) * -4658895280553007687L
        x = (x xor (x ushr 27)) * -7723592293110705685L
        return ((x xor (x ushr 31)) ushr 40).toFloat() / 16777216f
    }
}

internal fun angle(a: Float) = atan2(sin(a), cos(a))

data class Point(val x: Float, val z: Float)
class Points(val x: FloatArray, val z: FloatArray)
data class Location(var s: Float = 0f, var side: Float = 0f)

/** A ring of straights joined by tangent arcs. s runs along the middle, side to the right. */
class Track(val seed: Long, val width: Float = 13f) {
    val points: Points
    val length: Float
    internal val spacing: Float
    private val n: Int
    private val h: FloatArray
    private val k: FloatArray

    init {
        val dice = Dice(seed)
        while (true) {
            val ring = ring(dice) ?: continue
            if (!clear(ring.first)) continue
            points = ring.first
            h = ring.second
            length = h.size*4f
            break
        }
        n = points.x.size
        spacing = length / n
        val edge = FloatArray(n) { i ->
            val j = (i + 1) % n
            atan2(points.z[j] - points.z[i], points.x[j] - points.x[i])
        }
        k = FloatArray(n) { angle(edge[it] - edge[(it+n-1)%n]) / spacing }
    }

    private fun ring(d: Dice): Pair<Points, FloatArray>? {
        val count = 8
        val p = Array(count) {
            val a = (it + .32 * d.next()) * PI / 4
            val r = 190 + 106 * d.next() - (if (it == 3) 68 else 0)
            Point(r * cos(a).toFloat(), r * sin(a).toFloat())
        }
        val range = p.indices
        val dir = FloatArray(count) { i ->
            val b = p[(i+1)%count]
            atan2(b.z-p[i].z, b.x-p[i].x)
        }
        val turn = FloatArray(count) { angle(dir[it] - dir[(it+count-1)%count]) }
        if (turn.count { abs(it) > .45f } < 5) return null
        val radius = FloatArray(count) { 37f + 27f*d.next() }
        val trim = FloatArray(count) { radius[it] * tan(abs(turn[it])*.5f) }
        val straight = FloatArray(count) { i ->
            val j = (i+1)%count
            hypot(p[j].x-p[i].x, p[j].z-p[i].z) - trim[i] - trim[j]
        }
        val start = range.maxBy { straight[it] }
        if (straight[start] < 160 || straight.any { it < 24 }) return null
        val arc = FloatArray(count) { abs(turn[it])*radius[it] }
        val total = straight.sum() + arc.sum()
        if (total !in 1101f..1799f) return null
        val size = (total/4).roundToInt()
        val out = Points(FloatArray(size), FloatArray(size))
        val headings = FloatArray(size)
        val scale = size*4f/total
        var i = start
        var base = -60f/scale
        for (m in 0 until size) {
            val s = m * total / size
            var j = (i+1)%count
            while (s >= base + straight[i] + arc[j]) {
                base += straight[i] + arc[j]
                i = j
                j = (i+1)%count
            }
            val a = dir[i]
            val along = trim[i] + min(s-base, straight[i])
            val r = radius[j] * sign(turn[j])
            val b = a + max(0f, s-base-straight[i]) * sign(turn[j])/radius[j]
            out.x[m] = p[i].x + along*cos(a) + r*(sin(b)-sin(a))
            out.z[m] = p[i].z + along*sin(a) - r*(cos(b)-cos(a))
            out.x[m] *= scale
            out.z[m] *= scale
            headings[m] = angle(b)
        }
        return out to headings
    }

    // Leave a whole sample of margin for the two segments between samples.
    private fun clear(p: Points): Boolean {
        val size = p.x.size
        for (i in 0 until size) for (j in i+10..min(size-1,i+size-10)) {
            val x = p.x[i]-p.x[j]
            val z = p.z[i]-p.z[j]
            if (x*x+z*z < 35f*35f) return false
        }
        return true
    }

    internal fun wrap(s: Float): Float {
        val a = s % length
        return if (a < 0) (a + length) % length else a
    }

    internal fun delta(s: Float): Float = when {
        s > length/2 -> s-length
        s < -length/2 -> s+length
        else -> s
    }

    private fun index(s: Float) = (wrap(s)/spacing).coerceAtMost(n-.0001f)
    fun heading(s: Float): Float {
        val u = index(s)
        val i = u.toInt()
        return h[i] + (u-i)*angle(h[(i+1)%n]-h[i])
    }

    fun curvature(s: Float): Float {
        val u = index(s)
        val i = u.toInt()
        return k[i] + (u-i)*(k[(i+1)%n]-k[i])
    }

    fun at(s: Float, side: Float = 0f): Point {
        val u = index(s)
        val i = u.toInt()
        val j = (i+1)%n
        val a = heading(s)
        return Point(points.x[i]*(1-u+i)+points.x[j]*(u-i)-side*sin(a),
            points.z[i]*(1-u+i)+points.z[j]*(u-i)+side*cos(a))
    }

    fun nearest(x: Float, z: Float, hint: Float = -1f) = Location().also { locate(x,z,hint,it) }

    internal fun locate(x: Float, z: Float, hint: Float, out: Location) {
        val first = if (hint < 0) 0 else index(hint).toInt()+n-4
        var best = Float.MAX_VALUE
        var s = 0f
        for (m in first until first + (if (hint < 0) n else 9)) {
            val i = m%n
            val j = (i+1)%n
            val dx = points.x[j]-points.x[i]
            val dz = points.z[j]-points.z[i]
            val a = x-points.x[i]
            val b = z-points.z[i]
            val f = ((a*dx+b*dz)/(dx*dx+dz*dz)).coerceIn(0f,1f)
            val dist = (a-f*dx)*(a-f*dx)+(b-f*dz)*(b-f*dz)
            if (dist < best) {
                best = dist
                s = (i+f)*spacing
            }
        }
        // Undo the offset along the interpolated normal, including at a join.
        repeat(3) {
            val u = index(s)
            val i = u.toInt()
            val j = (i+1)%n
            val dx = x-points.x[i]-(u-i)*(points.x[j]-points.x[i])
            val dz = z-points.z[i]-(u-i)*(points.z[j]-points.z[i])
            val a = heading(s)
            out.side = dz*cos(a)-dx*sin(a)
            out.s = wrap(s)
            s += (dx*cos(a)+dz*sin(a))/(1-out.side*curvature(s)).coerceAtLeast(.5f)
        }
    }
}
