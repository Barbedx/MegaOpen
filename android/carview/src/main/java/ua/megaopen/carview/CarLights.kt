package ua.megaopen.carview

import ua.megaopen.carview.gfx.SceneDef

/**
 * One lamp that is lit now: where it is (m, the car's space), where it shines ([forward]: 1 ahead, -1 back,
 * 0 all round), its colour times its strength, its glow's [radius], and [what] lights it. Pure.
 */
class Lit(val x: Float, val y: Float, val z: Float, val forward: Int, val r: Float, val g: Float, val b: Float, val radius: Float, val what: String)

/** The car's lit lamps from its state, and what they do to the road: the numbers of ground.mat's lamps. Pure. */
object CarLights {
    /** The lamps of [flares] that [on] lights: a row with z above 0 is a pair, "turn" the side blinking. */
    fun lit(flares: List<CarModel.Flare>, on: (String) -> Boolean, colors: CarModel.Light, tint: FloatArray): List<Lit> {
        val out = ArrayList<Lit>()
        for (f in flares) for (z in if (f.z > 0f) floatArrayOf(-f.z, f.z) else floatArrayOf(f.z)) {
            if (!on(if (f.what == "turn") (if (z < 0f) "left" else "right") else f.what)) continue
            val c = when (f.tint) { 'a' -> colors.amber; 'r' -> colors.red; else -> tint }
            val dir = if (f.what == "turn" && kotlin.math.abs(f.x) < 1.5f) 0 else if (f.x > 0) 1 else -1
            out += Lit(f.x, f.y, z, dir, c[0] * f.level, c[1] * f.level, c[2] * f.level, f.radius, f.what)
        }
        return out
    }

    /** ground.mat's kinds of lamps. */
    const val DIPPED = 1f
    const val MAIN = 2f
    const val FOG = 3f
    const val REAR = -1f
    const val ROUND = 0f

    /** At most this many lamps on the road (ground.mat's arrays). */
    const val MAX = 16

    /** How a lamp lights the road: its kind and how strongly; null: not to be seen there. */
    private fun road(l: Lit): Pair<Float, Float>? = when (l.what) {
        "dipped" -> DIPPED to 3.0f
        "main" -> MAIN to 2.6f
        "fogFront" -> FOG to 1.6f
        "reverse" -> REAR to 1.5f
        "brake" -> REAR to 1.5f
        "fogRear" -> REAR to 1.3f
        "position" -> if (l.forward < 0) REAR to 0.7f else FOG to 0.25f
        "turn" -> ROUND to 0.5f
        else -> null
    }

    /** The lamps on the road as ground.mat takes them: how many, [at] and [color] (4 floats each, [MAX] lamps). */
    class Road {
        val at = FloatArray(MAX * 4)
        val color = FloatArray(MAX * 4)
        var count = 0
            private set

        fun clear() { count = 0 }

        fun add(x: Float, y: Float, z: Float, kind: Float, r: Float, g: Float, b: Float, behindCar: Boolean) {
            if (count == MAX) return
            val i = count++ * 4
            at[i] = x; at[i + 1] = y; at[i + 2] = z; at[i + 3] = kind
            color[i] = r; color[i + 1] = g; color[i + 2] = b; color[i + 3] = if (behindCar) 1f else 0f
        }

        /** The car's own lamps, times the scene's [gain]; a pair side by side at the middle (the high brake lamp) counts too. */
        fun car(lit: List<Lit>, gain: Float) {
            for (l in lit) {
                val (kind, k) = road(l) ?: continue
                // the lamp's colour, not its glow's level: the road's strength is its own
                val m = maxOf(l.r, l.g, l.b, 1e-4f)
                val s = gain * k / m
                add(l.x, l.y, l.z, kind, l.r * s, l.g * s, l.b * s, false)
            }
        }
    }

    /**
     * The street lamps near the car: x and z of the four nearest heads (two a side) on the road that has moved
     * [travel] m and bends by [bend]. The posts stand every [SceneDef.Street.spacing] m, the two sides by turns.
     */
    fun near(s: SceneDef.Street, travel: Float, bend: Float, out: FloatArray) {
        for (side in 0..1) {
            val first = start(s, side) - mod(travel, s.spacing)
            // the head just behind the car and the one ahead of it
            val i = kotlin.math.floor(-first / s.spacing)
            for (n in 0..1) {
                val x = first + (i + n) * s.spacing
                out[(side * 2 + n) * 2] = x
                out[(side * 2 + n) * 2 + 1] = (if (side == 0) -1f else 1f) * s.side + bend * x * x
            }
        }
    }

    /** A side's first post at travel 0, m: never right behind the parked car. */
    fun start(s: SceneDef.Street, side: Int): Float = if (side == 0) 0.7f * s.spacing else 0.2f * s.spacing

    fun mod(a: Float, b: Float): Float = a - b * kotlin.math.floor(a / b)
}
