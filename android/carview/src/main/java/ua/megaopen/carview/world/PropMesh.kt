package ua.megaopen.carview.world

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import ua.megaopen.carview.world.PropKind.*

/** Ten floats per vertex: position, unit normal, colour (the square root of the light) and glow. [toArrays] trims unused space. */
class MeshOut {
    var vertices = FloatArray(2560)
        private set
    var indices = IntArray(384)
        private set
    var vertexCount = 0
        private set
    var triangleCount = 0
        private set

    fun toArrays(): Pair<FloatArray, IntArray> {
        vertices = vertices.copyOf(vertexCount * 10)
        indices = indices.copyOf(triangleCount * 3)
        return vertices to indices
    }

    internal fun vertex(p: Point, n: Point, colour: Int, glow: Float) {
        var i = vertexCount++ * 10
        if (i + 10 > vertices.size) vertices = vertices.copyOf((i + 10) * 2)
        vertices[i++] = p.x
        vertices[i++] = p.y
        vertices[i++] = p.z
        vertices[i++] = n.x
        vertices[i++] = n.y
        vertices[i++] = n.z
        vertices[i++] = (colour shr 16) / 255f
        vertices[i++] = (colour shr 8 and 255) / 255f
        vertices[i++] = (colour and 255) / 255f
        vertices[i] = glow
    }

    /** Four ready vertices of [v] from [at] on. */
    internal fun quad(v: FloatArray, at: Int) {
        val i = vertexCount * 10
        if (i + 40 > vertices.size) vertices = vertices.copyOf((i + 40) * 2)
        v.copyInto(vertices, i, at, at + 40)
        triangle(vertexCount, vertexCount + 1, vertexCount + 2); triangle(vertexCount, vertexCount + 2, vertexCount + 3)
        vertexCount += 4
    }

    internal fun triangle(a: Int, b: Int, c: Int) {
        val i = triangleCount++ * 3
        if (i + 3 > indices.size) indices = indices.copyOf((i + 3) * 2)
        indices[i] = a
        indices[i + 1] = b
        indices[i + 2] = c
    }
}

internal class Point(val x: Float, val y: Float, val z: Float) {
    operator fun minus(b: Point) = Point(x - b.x, y - b.y, z - b.z)
    operator fun plus(b: Point) = Point(x + b.x, y + b.y, z + b.z)
    operator fun times(k: Float) = Point(x * k, y * k, z * k)
    fun cross(b: Point) = Point(y * b.z - z * b.y, z * b.x - x * b.z, x * b.y - y * b.x)
    fun unit() = this * (1f / sqrt(x * x + y * y + z * z))
}

object PropMesh {
    fun add(out: MeshOut, p: Prop, night: Boolean) = Builder(out, p, night).build()

    /** A street lamp of the map: its post, its arm to the head, the head's lit lower face. */
    fun lamp(out: MeshOut, l: Streets.Lamp, height: Float) {
        val dx = l.headX - l.x; val dz = l.headZ - l.z
        val r = sqrt(dx * dx + dz * dz)
        // along x of its own: from the post to the head
        val p = Prop(PropKind.LAMP, l.x, l.z, kotlin.math.atan2(-dz, dx), r, height, 0f, 0)
        Builder(out, p, true).build()
    }

    fun segment(s: Segment, night: Boolean): MeshOut {
        val out = MeshOut()
        for (p in s.props) add(out, p, night)
        return out
    }
}

/** Build in the object's own space. Colours are packed red, green and blue, square roots of the light. */
private class Builder(val out: MeshOut, val p: Prop, val night: Boolean) {
    private val w = p.width / 2
    private val h = p.height
    private val d = p.depth / 2
    private val side = if (p.z > 0) 1f else -1f
    private val dice = Dice(p.variant.toLong())
    private val steel = 0x394751
    private val wood = 0x442718
    private val blue = 0x102e67
    private val pale = 0x89918f
    private val cosine = cos(p.turn)
    private val sine = sin(p.turn)

    private fun world(a: Point) = Point(p.x + cosine * a.x + sine * a.z, a.y, p.z - sine * a.x + cosine * a.z)

    private fun face(colour: Int, a: Point, b: Point, c: Point, last: Point? = null, glow: Float = 0f) {
        val start = out.vertexCount
        val first = world(a)
        val second = world(b)
        val third = world(c)
        val normal = (second - first).cross(third - first).unit()
        out.vertex(first, normal, colour, glow)
        out.vertex(second, normal, colour, glow)
        out.vertex(third, normal, colour, glow)
        out.triangle(start, start + 1, start + 2)
        if (last != null) {
            out.vertex(world(last), normal, colour, glow)
            out.triangle(start, start + 2, start + 3)
        }
    }

    private fun box(colour: Int, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, glow: Float = 0f) {
        val a = Point(x0, y0, z0)
        val b = Point(x1, y0, z0)
        val c = Point(x1, y1, z0)
        val e = Point(x0, y1, z0)
        val offset = Point(0f, 0f, z1 - z0)
        face(colour, e, c, b, a, glow)
        face(colour, a + offset, b + offset, c + offset, e + offset, glow)
        fun edge(u: Point, v: Point) = face(colour, u, v, v + offset, u + offset, glow)
        edge(a, b)
        edge(b, c)
        edge(c, e)
        edge(e, a)
    }

    private fun window(x: Float, y: Float, half: Float, height: Float, shop: Boolean) {
        val lit = night && (shop || dice.pick(5) < 2)
        val colour = if (!lit) 0x101d2b else if (dice.pick(6) == 0) 0xb0d0ff else 0xffca83
        val z = -side * (d + .02f)
        val r = half * side
        face(colour, Point(x + r, y, z), Point(x - r, y, z), Point(x - r, y + height, z),
            Point(x + r, y + height, z), if (lit) 1f else 0f)
    }

    private fun building() {
        val tower = p.kind == TOWER
        val house = p.kind == HOUSE
        val top = if (house) h * .75f else h
        val wall = if (tower) 0x263e50 else when (dice.pick(3)) {
            0 -> 0x827460
            1 -> 0x736059
            else -> 0x696e70
        }
        box(wall, -w, 0f, -d, w, top, d)
        box(0x443d39, -w - .01f, 0f, -d - .01f, w + .01f, .52f, d + .01f)
        if (house) {
            val peak = Point(0f, h, 0f)
            val left = Point(-w, top, 0f)
            val right = Point(w, top, 0f)
            val end = Point(0f, 0f, d)
            face(wall, left + end, right + end, peak + end)
            face(wall, right - end, left - end, peak - end)
            face(0x50251d, left + end, peak + end, peak - end, left - end)
            face(0x50251d, peak + end, right + end, right - end, peak - end)
        } else box(0x53504c, -w - .04f, h - .28f, -d - .12f, w + .04f, h, d + .12f)
        val floors = if (house) 2 else (h / 3.1f + .5f).toInt()
        val shops = !house && dice.pick(3) == 0
        repeat(floors) { floor ->
            val shop = floor == 0 && shops
            val count = if (tower) 1 else if (shop) 2 else if (house) 3 else 4
            val pitch = 2 * w / count
            repeat(count) {
                window((it + .5f) * pitch - w, floor * 3.1f + .65f,
                    pitch * (if (tower || shop) .45f else .29f), if (shop || tower) 2.1f else 1.55f, shop)
            }
        }
    }

    private fun ring(i: Int, count: Int): Point {
        val angle = (2 * PI * (i % count) / count).toFloat()
        return Point(cos(angle), 0f, sin(angle))
    }

    /** Split each octahedron face in four, sharing the displaced midpoints. */
    private fun crown(centre: Point, radius: Point, colour: Int) {
        fun point(v: Point): Point {
            val u = v.unit() * dice.between(.83f, 1f)
            return centre + Point(u.x * radius.x, u.y * radius.y, u.z * radius.z)
        }
        val belt = Array(8) { point(ring(it, 8)) }
        for (sign in listOf(1f, -1f)) {
            val pole = Point(0f, sign, 0f)
            val tip = point(pole)
            val middle = Array(4) { point(ring(it, 4) + pole) }
            for (i in 0..3) {
                val j = (i + 1) % 4
                val a = if (sign > 0) j else i
                val b = if (sign > 0) i else j
                val m = belt[2 * i + 1]
                face(colour, tip, middle[a], middle[b])
                face(colour, middle[a], belt[2 * a], m)
                face(colour, middle[b], m, belt[2 * b])
                face(colour, middle[a], m, middle[b])
            }
        }
    }

    private fun plant() {
        if (p.kind == BUSH) {
            crown(Point(0f, h * .5f, 0f), Point(w, h * .5f, d), 0x203e18)
            return
        }
        val palm = p.kind == PALM
        val trunk = h * (if (palm) .86f else .63f)
        box(wood, -.14f, 0f, -.14f, .14f, trunk, .14f)
        when (p.kind) {
            TREE -> {
                val green = if (dice.pick(2) == 0) 0x294e21 else 0x3c5624
                crown(Point(0f, h * .73f, 0f), Point(w, h * .27f, d), green)
                crown(Point(w * .32f, h * .56f, 0f), Point(w * .66f, h * .21f, d * .83f), 0x203e19)
            }
            FIR -> {
                val sides = 6 + dice.pick(2)
                repeat(3) { level ->
                    val base = Point(0f, h * (.16f + .19f * level), 0f)
                    val tip = base + Point(0f, .46f * h, 0f)
                    val radius = w * (1f - .22f * level)
                    repeat(sides) {
                        val a = base + ring(it, sides) * radius
                        val b = base + ring(it + 1, sides) * radius
                        face(0x123326 + level * 0x040601, tip, b, a)
                        face(0x10291c, base, a, b)
                    }
                }
            }
            PALM -> repeat(9) {
                val dir = ring(it, 9)
                val across = Point(-dir.z, 0f, dir.x) * .45f
                val root = Point(0f, trunk, 0f)
                val mid = dir * (w * .48f) + Point(0f, h, 0f)
                val end = dir * w + Point(0f, trunk - dice.between(.2f, 1.3f), 0f)
                for (s in listOf(-1f, 1f)) {
                    face(0x166352, root, mid + across * s, mid - across * s)
                    face(0x125544, end, mid - across * s, mid + across * s)
                }
            }
            else -> Unit
        }
    }

    /** Sweep a cross section from one end of the segment to the other. */
    private fun strip(colour: Int, z0: Float, y0: Float, z1: Float, y1: Float) {
        face(colour, Point(-w, y0, z0), Point(w, y0, z0), Point(w, y1, z1), Point(-w, y1, z1))
    }

    private fun tunnel() {
        for (s in listOf(-1f, 1f)) {
            fun wall(colour: Int, a: Float, y: Float, b: Float, top: Float) {
                if (s < 0) strip(colour, -a, y, -b, top) else strip(colour, b, top, a, y)
            }
            wall(0x20232a, d, 0f, d, 1.15f)
            wall(0x57595a, d, 1.15f, d, 3f)
            wall(0x48494a, d, 3f, 6.35f, 4.7f)
            wall(0x383a40, 6.35f, 4.7f, 3.6f, 5.7f)
            wall(0x31343b, 3.6f, 5.7f, 0f, h)
            box(0xffe6bc, -w + .4f, 4.88f, s * 5.6f - .09f, w - .4f, 4.98f, s * 5.6f + .09f, 1f)
        }
    }

    private fun portal() {
        val bridge = p.kind == BRIDGE_ARCH
        val colour = if (bridge) 0x304c56 else steel
        for (s in listOf(-1f, 1f)) {
            val z = (d - .2f) * s
            box(colour, -w, 0f, z - .2f, w, h, z + .2f)
        }
        box(colour, -w, h - .35f, -d, w, h, d)
        if (bridge) {
            box(colour, -w, h - 1.7f, -d, w, h - 1.43f, d)
            repeat(10) {
                val a = -d + it * d / 5
                val b = a + d / 5
                val y = if (it % 2 == 0) h - 1.56f else h - .2f
                val top = 2 * h - 1.76f - y
                for (x in listOf(-w, w)) {
                    val r = if (x > 0) .1f else -.1f
                    face(colour, Point(x, y - r, a), Point(x, y + r, a), Point(x, top + r, b), Point(x, top - r, b))
                }
            }
        } else for (s in listOf(-1f, 1f)) {
            val z = 2.8f * s
            box(pale, -w - .12f, h - 1.86f, z - 2.38f, -w, h, z + 2.38f)
            box(blue, -w - .14f, h - 1.78f, z - 2.3f, -w - .12f, h - .08f, z + 2.3f)
        }
    }

    private fun pyramid() {
        val count = 4 + dice.pick(3)
        val tip = Point(0f, h, 0f)
        val neon = if (dice.pick(2) == 0) 0xff27bd else 0x1defff
        repeat(count) {
            val a = ring(it, count) * w
            val b = ring(it + 1, count) * w
            face(0x261835, tip, b, a)
            val offset = (b - tip).cross(a - tip).unit() * .025f
            for (end in listOf(a, b)) {
                val delta = (a + b - end * 2f).unit() * .09f
                val low = end + offset
                val high = tip + offset + (end - tip) * .012f
                if (end === a) face(neon, low, high, high + delta, low + delta, 1f)
                else face(neon, low, low + delta, high + delta, high, 1f)
            }
        }
    }

    private fun rail() {
        repeat((w / 2).toInt()) {
            val x = -w + 2f + it * 4
            box(steel, x - .07f, 0f, -.06f, x + .07f, h - .04f, .06f)
        }
        repeat(4) {
            val y = h - .36f + .09f * it
            val a = if (it % 2 == 0) .05f else d
            val b = d + .05f - a
            strip(0x677076, -b, y + .09f, -a, y)
            strip(0x677076, a, y, b, y + .09f)
        }
    }

    private fun sign() {
        val board = p.kind == BILLBOARD
        val bottom = h - if (board) 2.4f else .85f
        fun post(z: Float) = box(steel, -.05f, 0f, z - .05f, .05f, bottom, z + .05f)
        if (board) {
            post(-d * .65f)
            post(d * .65f)
        } else post(0f)
        box(pale, -w, bottom, -d, w, h, d)
        val glow = if (board && night) .55f else 0f
        val x = -w - .01f
        face(blue, Point(x, bottom + .05f, -d + .05f), Point(x, bottom + .05f, d - .05f),
            Point(x, h - .05f, d - .05f), Point(x, h - .05f, -d + .05f), glow)
        if (board) {
            val front = x - .01f
            face(0x287a77, Point(front, bottom + .1f, -2f), Point(front, bottom + .1f, 1f), Point(front, h - .3f, -.5f), glow = glow)
            face(0x965228, Point(front, h - .2f, 2f), Point(front, h - .2f, .1f), Point(front, bottom + .3f, 2f), glow = glow)
        }
    }

    fun build() {
        when (p.kind) {
            BLOCK, HOUSE, TOWER -> building()
            TREE, FIR, BUSH, PALM -> plant()
            SIGN, BILLBOARD -> sign()
            RAIL -> rail()
            GANTRY, BRIDGE_ARCH -> portal()
            PYRAMID -> pyramid()
            TUNNEL_RING -> tunnel()
            BARRIER -> {
                box(0x555656, -w, 0f, -d, w, .29f, d)
                box(0x67696a, -w, .29f, -d * .6f, w, h, d * .6f)
            }
            SNOWBANK -> {
                strip(0x899199, d, 0f, .2f, h)
                strip(0x939699, .2f, h, -.15f, h * .9f)
                strip(0x738095, -.15f, h * .9f, -d, 0f)
            }
            LAMP -> {
                val dark = 0x1c1e22
                box(dark, -.06f, 0f, -.06f, .06f, h + .1f, .06f)
                box(dark, 0f, h + .05f, -.035f, p.width, h + .12f, .035f)
                box(dark, p.width - .3f, h + .02f, -.14f, p.width + .3f, h + .13f, .14f)
                box(0xffd9a0, p.width - .26f, h - .03f, -.11f, p.width + .26f, h + .02f, .11f, 1f)
            }
            BENCH -> {
                for (x in listOf(-w * .7f, w * .7f)) box(steel, x - .05f, 0f, -.23f, x + .05f, .43f, .23f)
                box(wood, -w, .43f, -d, w, .5f, d)
                box(wood, -w, .5f, side * .28f - .04f, w, h, side * .28f + .04f)
            }
        }
    }
}
