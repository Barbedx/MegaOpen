package ua.megaopen.carview.world

import kotlin.math.*

data class RoadHere(val cls: String, val brunnel: String?, val distance: Float, val heading: Float, val bend: Float, val aheadM: FloatArray,
                    /** The road at each point of [aheadM]. */
                    val ahead: List<Road>,
                    /** The road's line from the nearest point to the car on: metres east and south of the car, two by two. */
                    val path: FloatArray)

/** Match the direction as well as the position so crossing streets do not swap at a junction. */
object Roads {
    private val ignored = setOf("path", "track", "rail", "transit", "ferry", "pier")
    private fun heading(dx: Double, dz: Double) = (atan2(dx, -dz) * 180 / PI + 360) % 360
    private fun turn(from: Double, to: Double) = (to - from + 540) % 360 - 180

    fun match(tiles: List<CityTile>, east: Double, south: Double, course: Float, last: RoadHere?): RoadHere? {
        val origin = tiles.firstOrNull() ?: return null
        fun CityTile.dx() = (x - origin.x) * origin.size - east
        fun CityTile.dz() = (y - origin.y) * origin.size - south
        val bearing = (course % 360.0 + 360) % 360
        var best = Double.POSITIVE_INFINITY
        var distance = 0.0
        var direction = 0.0
        var road: Road? = null
        var tile = origin
        var next = 0
        var step = 2
        var x = 0.0
        var z = 0.0
        for (t in tiles) for (r in t.roads) {
            if (r.cls in ignored) continue
            val p = r.line
            for (i in 2 until p.size step 2) {
                val ax = t.dx() + p[i - 2]
                val az = t.dz() + p[i - 1]
                val dx = p[i].toDouble() - p[i - 2]
                val dz = p[i + 1].toDouble() - p[i - 1]
                val length2 = dx * dx + dz * dz
                if (length2 == 0.0) continue
                val u = (-(ax * dx + az * dz) / length2).coerceIn(0.0, 1.0)
                val px = ax + u * dx
                val pz = az + u * dz
                val d = hypot(px, pz)
                if (d > 25) continue
                var h = heading(dx, dz)
                val reverse = !r.oneway && abs(turn(bearing, h)) > 90
                if (reverse) h = (h + 180) % 360
                var score = d / 12 + abs(turn(bearing, h)) / 35
                if (last != null && last.cls == r.cls && abs(turn(last.heading.toDouble(), h)) < 20) score -= 0.3
                if (score > 2.5 || score >= best) continue
                best = score
                distance = d
                direction = h
                road = r
                tile = t
                next = if (reverse) i - 2 else i
                step = if (reverse) -2 else 2
                x = px
                z = pz
            }
        }

        val matched = road ?: return null
        var current = matched
        val used = mutableSetOf(matched)
        val ahead = FloatArray(24)
        val along = ArrayList<Road>()
        val path = ArrayList<Float>().apply { add(x.toFloat()); add(z.toFloat()) }
        val sin = sin(direction * PI / 180)
        val cos = cos(direction * PI / 180)
        var count = 0
        var travelled = 0.0
        var h = direction
        var bend = 0.0
        while (count < ahead.size) {
            val p = current.line
            if (next in p.indices) {
                val ex = tile.dx() + p[next]
                val ez = tile.dz() + p[next + 1]
                next += step
                val dx = ex - x
                val dz = ez - z
                val length = hypot(dx, dz)
                if (length == 0.0) continue
                val angle = heading(dx, dz)
                // Average the change of heading over the next 100 m, including bends between samples.
                if (travelled < 100) bend += turn(h, angle) * PI / 180
                h = angle
                while (count < ahead.size) {
                    val offset = (count / 2 + 1) * 25.0 - travelled
                    if (offset > length) break
                    val sx = x + dx * (offset / length)
                    val sz = z + dz * (offset / length)
                    along += current
                    ahead[count++] = (sx * sin - sz * cos).toFloat()
                    ahead[count++] = (sx * cos + sz * sin).toFloat()
                }
                travelled += length
                x = ex
                z = ez
                path += x.toFloat(); path += z.toFloat()
                continue
            }

            var smallest = Double.POSITIVE_INFINITY
            for (t in tiles) for (r in t.roads) {
                if (r.cls in ignored || r in used) continue
                val line = r.line
                for (s in 0..(if (r.oneway) 0 else 1)) {
                    val stride = if (s == 0) 2 else -2
                    val i = if (s == 0) 0 else line.size - 2
                    if (line.size < 4 || hypot(t.dx() + line[i] - x, t.dz() + line[i + 1] - z) > 0.7) continue
                    var j = i + stride
                    while (j in line.indices && line[j] == line[i] && line[j + 1] == line[i + 1]) j += stride
                    if (j !in line.indices) continue
                    val angle = heading(line[j].toDouble() - line[i], line[j + 1].toDouble() - line[i + 1])
                    val change = abs(turn(h, angle))
                    if (change >= smallest) continue
                    smallest = change
                    current = r
                    tile = t
                    next = j
                    step = stride
                }
            }
            if (!used.add(current)) break
            x = tile.dx() + current.line[next - step]
            z = tile.dz() + current.line[next - step + 1]
        }
        val curvature = if (travelled > 0) bend / min(100.0, travelled) else 0.0
        return RoadHere(matched.cls, matched.brunnel, distance.toFloat(), direction.toFloat(), curvature.toFloat(), ahead.copyOf(count), along, path.toFloatArray())
    }
}
