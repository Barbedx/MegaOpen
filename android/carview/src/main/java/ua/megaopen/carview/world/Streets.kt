package ua.megaopen.carview.world

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** What stands along the map's streets: the lamps and the trees, clear of the houses and of every carriageway. Pure. */
object Streets {
    /** A carriageway's width by its class, m: the tiles do not carry the lanes. */
    fun width(cls: String): Float = when (cls) {
        "motorway", "trunk" -> 11f
        "primary" -> 10.5f
        "secondary" -> 9f
        "tertiary" -> 7.5f
        "minor", "raceway", "busway" -> 6f
        "service", "motorway_construction", "minor_construction" -> 4f
        else -> 2f
    }

    /** The roads with painted marks. */
    val MARKED = setOf("motorway", "trunk", "primary", "secondary", "tertiary")

    /** Where our lane is, metres to the right of the line: a one-way street with no marks is driven in its middle. */
    fun lane(r: Road): Double = if (r.oneway && r.cls !in MARKED) 0.0 else r.width / 4.0

    /** Cars drive on it. */
    fun drivable(cls: String) = cls !in setOf("path", "track", "rail", "transit", "ferry", "pier")

    /** A lamp: its post, and its head over the road. */
    class Lamp(val x: Float, val z: Float, val headX: Float, val headZ: Float)
    class Tree(val x: Float, val z: Float, val size: Float, val variant: Int)
    class Things(val lamps: List<Lamp>, val trees: List<Tree>)

    /** Those of [t] inside the box. The same each time. */
    fun things(t: CityTile, west: Float, north: Float, east: Float, south: Float): Things {
        val lamps = ArrayList<Lamp>(); val trees = ArrayList<Tree>()
        fun inside(x: Float, z: Float) = x >= west && x < east && z >= north && z < south
        t.dress?.let { d -> return Things(d.things.lamps.filter { inside(it.x, it.z) }, d.things.trees.filter { inside(it.x, it.z) }) }
        val houses = t.buildings.filter { it.outline[0] in west - 200..east + 200 && it.outline[1] in north - 200..south + 200 }
        val roads = t.roads.filter { drivable(it.cls) && near(it.line, west, north, east, south) }
        for (r in roads) {
            if (r.cls == "service" || r.brunnel != null) continue
            val half = r.width / 2
            val dice = Dice((r.line[0] * 8).toLong() * 73856093L + (r.line[1] * 8).toLong())
            var next = 12f
            var n = 0
            walk(r.line) { x, z, dx, dz, at ->
                if (at < next) return@walk
                next += 10f; n++
                val side = if (n % 2 == 0) 1f else -1f
                val size = dice.between(3f, 4.4f); val keep = dice.pick(5); val variant = dice.next()
                val nx = -dz * side; val nz = dx * side
                if (n % 3 == 0) {
                    val px = x + nx * (half + 1.3f); val pz = z + nz * (half + 1.3f)
                    if (inside(px, pz) && clear(px, pz, 0.6f, r, roads, houses)) lamps += Lamp(px, pz, x + nx * (half - 0.2f), z + nz * (half - 0.2f))
                } else if (keep < 3 && r.cls != "motorway" && r.cls != "trunk") {
                    val px = x + nx * (half + 2.6f); val pz = z + nz * (half + 2.6f)
                    if (inside(px, pz) && clear(px, pz, 1.6f, r, roads, houses)) trees += Tree(px, pz, size, variant)
                }
            }
        }
        return Things(lamps, trees)
    }

    private fun near(p: FloatArray, west: Float, north: Float, east: Float, south: Float): Boolean {
        var x0 = Float.MAX_VALUE; var x1 = -x0; var z0 = x0; var z1 = -x0
        for (i in p.indices step 2) { x0 = min(x0, p[i]); x1 = max(x1, p[i]); z0 = min(z0, p[i + 1]); z1 = max(z1, p[i + 1]) }
        return x1 > west - 15 && x0 < east + 15 && z1 > north - 15 && z0 < south + 15
    }

    /** [f] at every metre of the line: the place, the way, the metres gone. */
    private inline fun walk(p: FloatArray, f: (Float, Float, Float, Float, Float) -> Unit) {
        var gone = 0f
        for (i in 2 until p.size step 2) {
            val dx = p[i] - p[i - 2]; val dz = p[i + 1] - p[i - 1]
            val l = hypot(dx, dz)
            if (l < 0.01f) continue
            var s = 0f
            while (s < l) { f(p[i - 2] + dx * s / l, p[i - 1] + dz * s / l, dx / l, dz / l, gone + s); s += 1f }
            gone += l
        }
    }

    private fun clear(x: Float, z: Float, room: Float, own: Road, roads: List<Road>, houses: List<Building>): Boolean {
        for (r in roads) if (r !== own && distance(r.line, x, z, false) < r.width / 2 + room) return false
        for (h in houses) {
            if (hypot(h.outline[0] - x, h.outline[1] - z) > 150) continue
            if (holds(h.outline, x, z) || distance(h.outline, x, z, true) < room) return false
        }
        return true
    }

    /** To the line, or to the ring's edge ([closed]). */
    fun distance(p: FloatArray, x: Float, z: Float, closed: Boolean): Float {
        var best = Float.MAX_VALUE
        var i = if (closed) 0 else 2
        while (i < p.size) {
            val j = (i + p.size - 2) % p.size
            val dx = p[i] - p[j]; val dz = p[i + 1] - p[j + 1]
            val l2 = dx * dx + dz * dz
            val u = if (l2 == 0f) 0f else (((x - p[j]) * dx + (z - p[j + 1]) * dz) / l2).coerceIn(0f, 1f)
            best = min(best, hypot(p[j] + dx * u - x, p[j + 1] + dz * u - z))
            i += 2
        }
        return best
    }

    fun holds(p: FloatArray, x: Float, z: Float): Boolean {
        var odd = false
        var j = p.size - 2
        for (i in p.indices step 2) {
            if (p[i + 1] > z != p[j + 1] > z && x < (p[j] - p[i]) * (z - p[i + 1]) / (p[j + 1] - p[i + 1]) + p[i]) odd = !odd
            j = i
        }
        return odd
    }
}
