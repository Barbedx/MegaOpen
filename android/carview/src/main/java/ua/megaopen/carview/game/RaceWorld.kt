package ua.megaopen.carview.game

import ua.megaopen.carview.world.Building
import ua.megaopen.carview.world.CityTile
import ua.megaopen.carview.world.Dress
import ua.megaopen.carview.world.Prop
import ua.megaopen.carview.world.PropKind
import ua.megaopen.carview.world.Road
import ua.megaopen.carview.world.Streets
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * The track as a tile of a map: its ring is a road, a made-up town stands round it. The view draws it as it
 * draws the real streets, so every scene and graphics setting works in the race. The track's 0 is the tile's middle.
 */
object RaceWorld {
    const val SIZE = 1000f
    const val MIDDLE = SIZE / 2
    /** The barriers, m from the middle line: [RaceCar] stops at 11 with its side. */
    private const val WALL = 12.2f

    fun tile(t: Track): CityTile {
        val p = t.points
        val n = p.x.size
        val ring = FloatArray(n * 2 + 2) { val i = it / 2 % n; (if (it % 2 == 0) p.x[i] else p.z[i]) + MIDDLE }
        val dice = Dice(t.seed * 31 + 7)
        fun between(a: Float, b: Float) = a + (b - a) * dice.next()
        fun clear(x: Float, z: Float): Float { var best = Float.MAX_VALUE; for (i in 0 until n) best = minOf(best, hypot(ring[i * 2] - x, ring[i * 2 + 1] - z)); return best }

        val houses = ArrayList<Building>()
        val trees = ArrayList<Streets.Tree>()
        val grid = 34f
        var x = 40f
        while (x < SIZE - 40) {
            var z = 40f
            while (z < SIZE - 40) {
                val cx = x + between(-3f, 3f); val cz = z + between(-3f, 3f)
                val w = between(9f, 14.5f); val d = between(6f, 11f)
                val far = clear(cx, cz)
                val pick = dice.next(); val height = if (dice.next() > 0.88f) between(34f, 52f) else between(9f, 26f)
                if (far > WALL + 9 + hypot(w, d) && pick < (if (far < 75) 0.8f else 0.5f)) {
                    houses += Building(floatArrayOf(cx - w, cz - d, cx + w, cz - d, cx + w, cz + d, cx - w, cz + d), 0f, height)
                } else if (far > WALL + 5) trees += Streets.Tree(cx, cz, between(3.5f, 5.5f), (pick * 1e6f).toInt())
                z += grid
            }
            x += grid
        }

        val lamps = ArrayList<Streets.Lamp>()
        val props = ArrayList<Prop>()
        fun at(s: Float, side: Float) = t.at(s, side).let { Point(it.x + MIDDLE, it.z + MIDDLE) }
        for (i in 0 until (t.length / LAMPS).toInt()) {
            val s = 12 + i * LAMPS; val side = if (i % 2 == 0) 1f else -1f
            val a = at(s, side * (WALL + 0.9f)); val b = at(s, side * (WALL - 2.2f))
            lamps += Streets.Lamp(a.x, a.z, b.x, b.z)
            if (dice.next() < 0.7f) at(s + LAMPS / 2, -side * (WALL + 3.5f)).let { trees += Streets.Tree(it.x, it.z, between(3f, 4.6f), i) }
        }
        val pieces = max(1, (t.length / 8).toInt())
        val step = t.length / pieces
        for (i in 0 until pieces) for (side in listOf(-WALL, WALL)) {
            val a = at(i * step, side); val b = at((i + 1) * step, side)
            props += Prop(PropKind.BARRIER, (a.x + b.x) / 2, (a.z + b.z) / 2, -kotlin.math.atan2(b.z - a.z, b.x - a.x), hypot(b.x - a.x, b.z - a.z) + 0.1f, 0.85f, 0.5f, 0)
        }
        at(3f, 0f).let { props += Prop(PropKind.GANTRY, it.x, it.z, -t.heading(3f), 0.5f, 7.5f, 2 * WALL + 1.4f, 0) }

        val paint = (TrackMesh.kerbs(t).chunks + TrackMesh.line(t).chunks).map { c ->
            c.vertices.copyOf().also { v -> for (k in v.indices step 10) { v[k] += MIDDLE; v[k + 2] += MIDDLE } }
        }
        return CityTile(0, 0, SIZE, houses, listOf(Road("primary", null, true, ring, t.width)), emptyList(), Dress(Streets.Things(lamps, trees), props, paint))
    }

    /** A track's heading (from x to z) as the map's (from the north, clockwise), degrees. */
    fun north(heading: Float): Float = ((heading * 180 / PI + 450) % 360).toFloat()

    private const val LAMPS = 32f
}
