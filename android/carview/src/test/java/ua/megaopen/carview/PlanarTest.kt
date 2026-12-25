package ua.megaopen.carview

import org.junit.Assert.assertEquals
import org.junit.Test

/** The camera under the floor ([Planar]): what stands over the floor lands where its reflection is, upside down. */
class PlanarTest {
    /** [p] times the inverse of the rigid model matrix [m] times the point: x and y on the screen, -1..1. */
    private fun project(m: DoubleArray, p: DoubleArray, v: DoubleArray): DoubleArray {
        val d = DoubleArray(3) { v[it] - m[12 + it] }
        val e = DoubleArray(4) { if (it == 3) 1.0 else d[0] * m[it * 4] + d[1] * m[it * 4 + 1] + d[2] * m[it * 4 + 2] }
        val c = DoubleArray(4) { r -> (0..3).sumOf { p[it * 4 + r] * e[it] } }
        return doubleArrayOf(c[0] / c[3], c[1] / c[3])
    }

    /** A camera at [eye] looking along [f] (unit), upright. */
    private fun look(eye: DoubleArray, f: DoubleArray): DoubleArray {
        val n = Math.hypot(f[0], f[2])
        val x = doubleArrayOf(-f[2] / n, 0.0, f[0] / n)
        val y = doubleArrayOf(x[1] * f[2] - x[2] * f[1], x[2] * f[0] - x[0] * f[2], x[0] * f[1] - x[1] * f[0])
        return doubleArrayOf(x[0], x[1], x[2], 0.0, y[0], y[1], y[2], 0.0, -f[0], -f[1], -f[2], 0.0, eye[0], eye[1], eye[2], 1.0)
    }

    @Test fun theReflectionIsWhereTheMirroredCarWouldBe() {
        val f = doubleArrayOf(-0.8, -0.36, 0.48)
        val m = look(doubleArrayOf(5.0, 2.0, -3.0), f)
        // a window with a shift: the car fitted between boxes
        val p = doubleArrayOf(1.2, 0.0, 0.0, 0.0, 0.0, 2.1, 0.0, 0.0, 0.1, -0.3, -1.001, -1.0, 0.0, 0.0, -0.2, 0.0)
        val v = doubleArrayOf(0.4, 1.1, 0.7)
        val straight = project(m, p, doubleArrayOf(v[0], -v[1], v[2]))
        val p2 = p.clone()
        Planar.turned(p2)
        // the eye and the way it looks mirrored, and upright all the same
        val under = look(doubleArrayOf(m[12], -m[13], m[14]), doubleArrayOf(f[0], -f[1], f[2]))
        val seen = project(under, p2, v)
        assertEquals(straight[0], seen[0], 1e-9)
        assertEquals(straight[1], -seen[1], 1e-9)
    }
}
