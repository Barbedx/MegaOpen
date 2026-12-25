package ua.megaopen.carview.world

import kotlin.math.*

data class Building(val outline: FloatArray, val base: Float, val height: Float) {
    // A real façade can sit exactly on a tile edge. Only omit walls on sides we clipped.
    internal var cuts = 0
}
class Road(val cls: String, val brunnel: String?, val oneway: Boolean, val line: FloatArray, val width: Float = Streets.width(cls))
/** Grass and woods, or [water]: rings, the holes among them. */
class Area(val water: Boolean, val rings: List<FloatArray>)
class CityTile(val x: Int, val y: Int, val size: Float, val buildings: List<Building>, val roads: List<Road>, val areas: List<Area> = emptyList(),
               /** What stands along the roads; null: as [Streets.things] finds it. */
               val dress: Dress? = null)
/** A made-up place's own things, and [paint]: flat quads on the ground, four vertices of a [CityMesh] each. */
class Dress(val things: Streets.Things, val props: List<Prop>, val paint: List<FloatArray>)
class CityMesh(val vertices: FloatArray, val indices: IntArray)

/** Work in local metres so even small façades keep their shape far from the map origin. */
object City {
    private val layers = setOf("building", "transportation", "landcover", "landuse", "water")
    private val green = setOf("cemetery", "pitch", "stadium", "playground")
    private val walls = intArrayOf(0x95816b, 0x918a7f, 0x82766c, 0x947061, 0xa6977e, 0x7b807b, 0x88816e, 0xa18b79)

    fun of(tile: ByteArray, x: Int, y: Int): CityTile {
        val size = Geo.metresPerTile(Geo.lat(y + 0.5, 14), 14).toFloat()
        val decoded = Mvt.decode(tile, layers)
        val buildings = mutableListOf<Building>()
        val roads = mutableListOf<Road>()
        decoded["building"]?.let { layer ->
            val limit = layer.extent.toFloat()
            for (f in layer.features) {
                if (f.type != 3 || f.str("hide_3d") == "true" || f.num("hide_3d") == 1.0) continue
                val base = f.num("render_min_height")?.toFloat() ?: 0f
                val height = f.num("render_height")?.toFloat() ?: 6f
                if (!base.isFinite() || !height.isFinite() || height <= base) continue
                for (ring in f.parts) {
                    if (area(ring) <= 0) continue
                    var a = ring
                    var cuts = 0
                    for (side in 0..3) {
                        val lower = side % 2 == 0
                        val clipped = clip(a, side / 2, if (lower) 0f else limit, lower)
                        if (clipped !== a) cuts = cuts or (1 shl side)
                        a = clipped
                    }
                    val p = simplify(a)
                    for (i in p.indices) p[i] = p[i] / limit * size
                    if (area(p) >= 12) buildings.add(Building(p, base, height).also { it.cuts = cuts })
                }
            }
        }
        decoded["transportation"]?.let { layer ->
            for (f in layer.features) {
                if (f.type != 2) continue
                val cls = f.str("class") ?: continue
                val direction = f.str("oneway")
                val reverse = direction == "-1"
                val one = reverse || direction == "1" || direction == "true" || direction == "yes"
                for (line in f.parts) {
                    val p = FloatArray(line.size) { i ->
                        line[if (reverse) line.size - 2 - (i and -2) + (i and 1) else i] / layer.extent * size
                    }
                    roads.add(Road(cls, f.str("brunnel"), one, p))
                }
            }
        }
        val areas = mutableListOf<Area>()
        for (name in listOf("landcover", "landuse", "water")) decoded[name]?.let { layer ->
            for (f in layer.features) {
                if (f.type != 3 || name == "landuse" && f.str("class") !in green || f.str("class") == "sand" || f.str("brunnel") == "tunnel") continue
                areas.add(Area(name == "water", f.parts.map { p -> FloatArray(p.size) { p[it] / layer.extent * size } }))
            }
        }
        return CityTile(x, y, size, buildings, roads, areas)
    }

    private fun clip(a: FloatArray, axis: Int, edge: Float, lower: Boolean): FloatArray {
        fun inside(v: Float) = if (lower) v >= edge else v <= edge
        if ((axis until a.size step 2).all { inside(a[it]) }) return a
        val out = FloatArray(a.size * 2)
        var n = 0
        var j = a.size - 2
        for (i in a.indices step 2) {
            val u = a[j + axis]
            val v = a[i + axis]
            if (inside(u) != inside(v)) {
                val k = 1 - axis
                out[n + axis] = edge
                out[n + k] = a[j + k] + (a[i + k] - a[j + k]) * ((edge - u) / (v - u))
                n += 2
            }
            if (inside(v)) {
                out[n++] = a[i]
                out[n++] = a[i + 1]
            }
            j = i
        }
        return out.copyOf(n)
    }

    private fun cross(p: FloatArray, i: Int, j: Int, k: Int) =
        (p[j] - p[i]) * (p[k + 1] - p[i + 1]) - (p[j + 1] - p[i + 1]) * (p[k] - p[i])

    private fun area(p: FloatArray): Double {
        var sum = 0.0
        for (i in 2 until p.size - 2 step 2) sum += cross(p, 0, i, i + 2)
        return sum / 2
    }

    private fun simplify(p: FloatArray): FloatArray {
        var n = p.size
        var i = 0
        while (n >= 6 && i < n) {
            if (abs(cross(p, (i + n - 2) % n, i, (i + 2) % n)) < 0.0001f) {
                p.copyInto(p, i, i + 2, n)
                n -= 2
                i = max(0, i - 2)
            } else i += 2
        }
        return if (n == p.size) p else p.copyOf(n)
    }

    fun mesh(t: CityTile, west: Float, north: Float, east: Float, south: Float, seed: Long): CityMesh {
        val out = Mesh()
        for (b in t.buildings) {
            val p = b.outline
            if (p.size < 6) continue
            var x = 0.0
            var z = 0.0
            var weight = 0.0
            for (i in 2 until p.size - 2 step 2) {
                val w = cross(p, 0, i, i + 2).toDouble()
                x += (p[0] + p[i] + p[i + 2]) * w
                z += (p[1] + p[i + 1] + p[i + 3]) * w
                weight += w
            }
            if (weight <= 0) continue
            x /= 3 * weight
            z /= 3 * weight
            if (x < west || z < north || x >= east || z >= south) continue
            var hash = seed xor ((t.x.toLong() shl 32) + t.y)
            hash = (hash * 31 + x.toInt()) * 31 + z.toInt()
            hash = (hash xor (hash ushr 30)) * -4658895280553007687L
            hash = (hash xor (hash ushr 27)) * -7723592293110705685L
            val colour = walls[hash.toInt() and 7]
            // nobody lives in a kiosk or a garage
            val glow = if (weight < 160 && b.height < 9) 0f else 0.15f + (hash ushr 48) / 65535f * 0.35f
            for (i in p.indices step 2) {
                val j = (i + 2) % p.size
                val dx = p[j] - p[i]
                val dz = p[j + 1] - p[i + 1]
                // Adjacent tiles meet on these edges. A wall would run through the building.
                if (dx == 0f && p[i] == 0f && b.cuts and 1 != 0) continue
                if (dx == 0f && p[i] == t.size && b.cuts and 2 != 0) continue
                if (dz == 0f && p[i + 1] == 0f && b.cuts and 4 != 0) continue
                if (dz == 0f && p[i + 1] == t.size && b.cuts and 8 != 0) continue
                val len = hypot(dx, dz)
                if (len == 0f) continue
                val start = out.count
                for (k in 0..3) {
                    val a = if (k < 2) i else j
                    out.vertex(p[a], if (k == 1 || k == 2) b.height else b.base, p[a + 1], dz / len, 0f, -dx / len, colour, glow)
                }
                out.triangle(start, start + 1, start + 2)
                out.triangle(start, start + 2, start + 3)
            }
            out.roof(p, b.height, if (b.height < 9 && weight < 520) 0x783623 else 0x403831)
        }
        return out.build()
    }

    private class Mesh {
        private var vertices = FloatArray(640)
        private var indices = IntArray(128)
        private var v = 0
        private var n = 0
        val count get() = v / 10

        fun build() = CityMesh(vertices.copyOf(v), indices.copyOf(n))

        fun vertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, rgb: Int, glow: Float) {
            if (v + 10 > vertices.size) vertices = vertices.copyOf(vertices.size * 2)
            vertices[v++] = x
            vertices[v++] = y
            vertices[v++] = z
            vertices[v++] = nx
            vertices[v++] = ny
            vertices[v++] = nz
            vertices[v++] = (rgb shr 16) / 255f
            vertices[v++] = (rgb shr 8 and 255) / 255f
            vertices[v++] = (rgb and 255) / 255f
            vertices[v++] = glow
        }

        fun triangle(a: Int, b: Int, c: Int) {
            if (n + 3 > indices.size) indices = indices.copyOf(indices.size * 2)
            indices[n++] = a
            indices[n++] = b
            indices[n++] = c
        }

        fun roof(p: FloatArray, height: Float, colour: Int) {
            val start = count
            for (i in p.indices step 2) vertex(p[i], height, p[i + 1], 0f, 1f, 0f, colour, 0f)
            val before = n
            val ring = IntArray(p.size / 2) { it * 2 }
            var left = ring.size
            while (left >= 3) {
                var ear = -1
                for (i in 0 until left) {
                    val a = ring[(i + left - 1) % left]
                    val b = ring[i]
                    val c = ring[(i + 1) % left]
                    if (cross(p, a, b, c) <= 0) continue
                    if ((0 until left).any {
                            val k = ring[it]
                            k != a && k != b && k != c && cross(p, a, b, k) >= 0 && cross(p, b, c, k) >= 0 && cross(p, c, a, k) >= 0
                        }) continue
                    // Positive in the map plane faces down in 3D.
                    triangle(start + a / 2, start + c / 2, start + b / 2)
                    ear = i
                    break
                }
                if (ear < 0) {
                    n = before
                    hull(p, start)
                    return
                }
                ring.copyInto(ring, ear, ear + 1, left)
                left--
            }
        }

        /** Walk the outermost points if clipping left a self-touching ring. */
        private fun hull(p: FloatArray, start: Int) {
            var first = 0
            for (i in p.indices step 2) {
                if (p[i] < p[first] || (p[i] == p[first] && p[i + 1] < p[first + 1])) first = i
            }
            var a = first
            repeat(p.size / 2) {
                var b = (a + 2) % p.size
                fun distance(i: Int) = hypot(p[i] - p[a], p[i + 1] - p[a + 1])
                for (i in p.indices step 2) {
                    val turn = cross(p, a, b, i)
                    if (turn < 0 || (turn == 0f && distance(i) > distance(b))) b = i
                }
                if (b == first) return
                if (cross(p, first, a, b) > 0) triangle(start + first / 2, start + b / 2, start + a / 2)
                a = b
            }
        }
    }
}
