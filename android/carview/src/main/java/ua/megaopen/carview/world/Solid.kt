package ua.megaopen.carview.world

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What the camera may not go into: a house ([outline], x and z by turns) or a tree's crown (a disc of [r] m at
 * [x], [z]), from [y0] to [y1] m up.
 */
class Solid private constructor(private val outline: FloatArray?, private val x: Float, private val z: Float, private val r: Float,
                                private val y0: Float, private val y1: Float) {
    private val west: Float; private val north: Float; private val east: Float; private val south: Float

    init {
        if (outline == null) { west = x - r; north = z - r; east = x + r; south = z + r }
        else {
            var a = Float.MAX_VALUE; var b = a; var c = -a; var d = -a
            for (i in outline.indices step 2) { a = min(a, outline[i]); c = max(c, outline[i]); b = min(b, outline[i + 1]); d = max(d, outline[i + 1]) }
            west = a; north = b; east = c; south = d
        }
    }

    fun touches(west: Float, north: Float, east: Float, south: Float) = this.west < east && this.east > west && this.north < south && this.south > north

    /** The share of the way from [a] to [b] (x, y, z) before it comes in here; 1: it never does. */
    fun free(a: FloatArray, b: FloatArray): Float {
        if (!touches(min(a[0], b[0]) - 0.01f, min(a[2], b[2]) - 0.01f, max(a[0], b[0]) + 0.01f, max(a[2], b[2]) + 0.01f)) return 1f
        // the part of the way at its height
        val up = b[1] - a[1]
        var from = 0f; var to = 1f
        if (kotlin.math.abs(up) < 1e-4f) { if (a[1] < y0 || a[1] > y1) return 1f }
        else {
            val p = (y0 - a[1]) / up; val q = (y1 - a[1]) / up
            from = max(0f, min(p, q)); to = min(1f, max(p, q))
        }
        if (from >= to) return 1f
        val dx = b[0] - a[0]; val dz = b[2] - a[2]
        if (outline == null) {
            val ox = a[0] - x; val oz = a[2] - z
            val l2 = dx * dx + dz * dz
            if (l2 < 1e-6f) return if (ox * ox + oz * oz < r * r) from else 1f
            val half = (ox * dx + oz * dz) / l2
            val d = half * half - (ox * ox + oz * oz - r * r) / l2
            if (d <= 0f) return 1f
            val s = sqrt(d)
            val t = max(from, -half - s)
            return if (t < min(to, -half + s)) t else 1f
        }
        if (Streets.holds(outline, a[0] + dx * from, a[2] + dz * from)) return from
        var best = 1f
        var j = outline.size - 2
        for (i in outline.indices step 2) {
            val ex = outline[i] - outline[j]; val ez = outline[i + 1] - outline[j + 1]
            val px = outline[j] - a[0]; val pz = outline[j + 1] - a[2]
            val n = dx * ez - dz * ex
            j = i
            if (n == 0f) continue
            val t = (px * ez - pz * ex) / n; val u = (px * dz - pz * dx) / n
            if (u in 0f..1f && t >= from && t < to && t < best) best = t
        }
        return best
    }

    companion object {
        fun house(outline: FloatArray, y0: Float, y1: Float) = Solid(outline, 0f, 0f, 0f, y0, y1)
        fun crown(x: Float, z: Float, r: Float, y0: Float, y1: Float) = Solid(null, x, z, r, y0, y1)
        /** A tree [size] m wide, as [PropMesh] draws it. */
        fun tree(x: Float, z: Float, size: Float) = crown(x, z, size / 2, size * 1.65f * 0.35f, size * 1.65f)

        /** Those of a made-up segment that begins at [start] m; [shift]: how far aside the bend takes a thing so far ahead. */
        fun of(p: Prop, start: Float, shift: (Float) -> Float): List<Solid> {
            val x = start + p.x; val z = p.z + shift(start + p.x)
            fun box(w: Float, d: Float, y0: Float, y1: Float, dz: Float = 0f): Solid {
                val c = kotlin.math.cos(p.turn) * 0.5f; val s = kotlin.math.sin(p.turn) * 0.5f
                fun corner(a: Float, b: Float) = floatArrayOf(x + c * a * w + s * b * d, z + dz - s * a * w + c * b * d)
                return house(corner(-1f, -1f) + corner(1f, -1f) + corner(1f, 1f) + corner(-1f, 1f), y0, y1)
            }
            return when (p.kind) {
                PropKind.BLOCK, PropKind.TOWER, PropKind.HOUSE -> listOf(box(p.width, p.depth, 0f, p.height))
                PropKind.TREE -> listOf(crown(x, z, p.width / 2, p.height * 0.35f, p.height))
                PropKind.FIR -> listOf(crown(x, z, p.width / 2, p.height * 0.16f, p.height))
                PropKind.PALM -> listOf(crown(x, z, p.width / 2, p.height * 0.7f, p.height))
                PropKind.BUSH -> listOf(crown(x, z, p.width / 2, 0f, p.height))
                PropKind.PYRAMID -> listOf(crown(x, z, p.width / 2, 0f, p.height))
                // its walls and its vault, from the inside
                PropKind.TUNNEL_RING -> listOf(box(p.width, 6f, 0f, p.height, p.depth / 2 + 3f), box(p.width, 6f, 0f, p.height, -p.depth / 2 - 3f), box(p.width, p.depth, VAULT, p.height + 20f))
                else -> emptyList()
            }
        }

        /** The camera stays this low under a tunnel's lamps, m. */
        private const val VAULT = 4.6f
        /** From the first wall or crown, m. */
        private const val ROOM = 0.4f
        /** The camera stays out of the car itself, m from its middle. */
        private const val NEAREST = 2.8f

        /** How much of the way from the car at [a] to the eye at [b] is kept when [free] of it is clear. */
        fun keep(a: FloatArray, b: FloatArray, free: Float): Float {
            if (free >= 1f) return 1f
            val l = sqrt((b[0] - a[0]) * (b[0] - a[0]) + (b[1] - a[1]) * (b[1] - a[1]) + (b[2] - a[2]) * (b[2] - a[2]))
            return if (l < 1e-3f) 1f else max(free * l - ROOM, NEAREST).coerceAtMost(l) / l
        }
    }
}
