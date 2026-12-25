package ua.megaopen.carview.world

import ua.megaopen.carview.world.Biome.*

/** The ground beside the road, one segment long: a pavement, grass, snow or water, in patches of slightly other colours. */
object Verge {
    /** [toZ]: nothing past this z (the scene's own water begins there). */
    fun add(out: MeshOut, s: Segment, toZ: Float = Float.MAX_VALUE) {
        for (side in listOf(-1f, 1f)) when (s.biome) {
            CITY -> {
                kerb(out, side, 6.2f, .14f, 0x86857f)
                rows(out, s, side, .14f, floatArrayOf(6.2f, 8.4f, 10.8f, 13.6f), 0x68665f, .06f, toZ)
                rows(out, s, side, .1f, floatArrayOf(13.6f, 30f, 90f), 0x4a5040, .12f, toZ)
            }
            SUBURB, HIGHWAY, FOREST -> {
                val shoulder = if (s.biome == HIGHWAY) 7.4f else 6.6f
                rows(out, s, side, .03f, floatArrayOf(6.1f, shoulder), 0x5a5348, .15f, toZ)
                rows(out, s, side, .04f, floatArrayOf(shoulder, 9.5f, 13f, 19f, 30f, 50f, 90f), if (s.biome == FOREST) 0x35421f else 0x445a2a, .13f, toZ)
            }
            WINTER -> rows(out, s, side, .05f, floatArrayOf(6.1f, 8f, 11f, 16f, 26f, 48f, 90f), 0xcad0d8, .07f, toZ)
            BRIDGE -> {
                kerb(out, side, 6.2f, .14f, 0x86857f)
                rows(out, s, side, .14f, floatArrayOf(6.2f, 7.5f), 0x68665f, .06f, toZ)
                rows(out, s, side, .02f, floatArrayOf(7.5f, 20f, 45f, 90f), 0x22384a, .25f, toZ)
            }
            TUNNEL, SYNTH -> Unit
        }
    }

    private val UP = Point(0f, 1f, 0f)

    private fun quad(out: MeshOut, a: Point, b: Point, c: Point, d: Point, n: Point, colour: Int) {
        val i = out.vertexCount
        for (p in listOf(a, b, c, d)) out.vertex(p, n, colour, 0f)
        out.triangle(i, i + 1, i + 2); out.triangle(i, i + 2, i + 3)
    }

    private fun kerb(out: MeshOut, side: Float, z: Float, h: Float, colour: Int) {
        val n = Point(0f, 0f, -side)
        for (i in 0 until STEPS) {
            val x0 = i * STEP; val x1 = x0 + STEP
            val a = Point(if (side > 0) x1 else x0, 0f, z * side); val b = Point(if (side > 0) x0 else x1, 0f, z * side)
            quad(out, a, b, Point(b.x, h, b.z), Point(a.x, h, a.z), n, colour)
        }
    }

    private fun rows(out: MeshOut, s: Segment, side: Float, y: Float, at: FloatArray, colour: Int, vary: Float, toZ: Float) {
        val dice = Dice(s.index * 31L + (side * at[0] * 10).toLong())
        for (r in 0 until at.size - 1) for (i in 0 until STEPS) {
            val near = minOf(at[r] * side, at[r + 1] * side); val far = maxOf(at[r] * side, at[r + 1] * side).coerceAtMost(toZ)
            val k = 1f + dice.between(-vary, vary)
            if (far <= near) continue
            fun ch(shift: Int) = ((colour shr shift and 255) * k).toInt().coerceIn(0, 255) shl shift
            val x0 = i * STEP; val x1 = x0 + STEP
            quad(out, Point(x0, y, near), Point(x0, y, far), Point(x1, y, far), Point(x1, y, near), UP, ch(16) or ch(8) or ch(0))
        }
    }

    private const val STEPS = 8
    private const val STEP = RoadGen.LENGTH / STEPS
}
