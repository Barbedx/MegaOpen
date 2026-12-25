package ua.megaopen.carview

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import ua.megaopen.carview.world.CityTile
import ua.megaopen.carview.world.Road
import ua.megaopen.carview.world.Streets
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * The map's streets from above as a picture for ground.mat. A pixel is a third of a metre, so the edges are
 * kept as distances and stay sharp: red goes from 0 to 1 across the kerb ([REACH] m out to as much in), green
 * the same across the middle line (and is 0 at the edge of a road with no painted edge), blue is the ground
 * (0 paving, half grass, full water) and, on a road, where the middle line's dashes are. [SIZE] metres,
 * north up. Drawn off the thread.
 */
internal object CityGround {
    const val PX = 1024
    /** The picture's side, m. */
    const val SIZE = 384f
    /** The distances' reach, m; ground.mat knows it. */
    private const val REACH = 1.2f

    /** The picture whose north-west corner is [east], [south] metres from the corner of tile ([tileX], [tileY]), each [size] m. */
    fun draw(tiles: List<CityTile>, tileX: Int, tileY: Int, size: Float, east: Double, south: Double, green: Boolean): ByteBuffer {
        val b = Bitmap.createBitmap(PX, PX, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.BLACK)
        val k = PX / SIZE
        fun each(f: (CityTile) -> Unit) {
            for (t in tiles) {
                c.save()
                c.scale(k, k)
                c.translate(((t.x - tileX) * size.toDouble() - east).toFloat(), ((t.y - tileY) * size.toDouble() - south).toFloat())
                c.scale(size / t.size, size / t.size)
                // the tiles overlap by their margin: each draws its own part
                c.clipRect(0f, 0f, t.size, t.size)
                f(t)
                c.restore()
            }
        }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        fun strokes(color: Int, only: (Road) -> Boolean, width: (String) -> Float) = each { t ->
            line.color = color
            for (r in t.roads) if (r.brunnel != "tunnel" && only(r)) {
                line.strokeWidth = width(r.cls)
                c.drawPath(Path().apply { ring(this, r.line, false) }, line)
            }
        }
        val drive = { r: Road -> Streets.drivable(r.cls) }
        val big = { r: Road -> r.cls in Streets.MARKED }
        // green: a painted edge past the kerb, then the way across from the middle
        strokes(Color.rgb(0, 64, 0), big) { Streets.width(it) + 2 * REACH }
        val across = Paint()
        val turn = Matrix()
        val fade = LinearGradient(-REACH, 0f, REACH, 0f, Color.rgb(0, 0, 0), Color.rgb(0, 255, 0), Shader.TileMode.CLAMP)
        across.shader = fade
        each { t ->
            for (r in t.roads) if (r.brunnel != "tunnel" && big(r)) for (i in 2 until r.line.size step 2) {
                val x = r.line[i - 2]; val y = r.line[i - 1]
                val dx = r.line[i] - x; val dy = r.line[i + 1] - y
                turn.setRotate(Math.toDegrees(atan2(dy, dx).toDouble()).toFloat() - 90f); turn.postTranslate(x, y)
                c.save(); c.concat(turn)
                c.drawRect(-REACH, -0.3f, REACH, hypot(dx, dy) + 0.3f, across)
                c.restore()
            }
        }
        // blue: the ground, and none of it under a pavement or a road
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = MOST }
        fill.color = GRASS; c.drawPaint(fill)
        if (!green) {
            // blocks stand on paving, with lawns between
            line.xfermode = LEAST; line.color = Color.rgb(255, 255, 0); line.strokeWidth = 18f
            each { t -> for (h in t.buildings) c.drawPath(Path().apply { ring(this, h.outline, true) }, line) }
        }
        for (water in listOf(false, true)) each { t ->
            fill.color = if (water) WATER else GRASS
            for (a in t.areas) if (a.water == water) c.drawPath(Path().apply { fillType = Path.FillType.EVEN_ODD; for (r in a.rings) ring(this, r, true) }, fill)
        }
        line.xfermode = LEAST
        strokes(Color.rgb(255, 255, 0), drive) { Streets.width(it) + 6f }
        strokes(Color.rgb(255, 255, 0), { it.cls == "path" }) { 2.4f }
        line.xfermode = MOST
        // red: how far inside the carriageway
        for (n in 1..STEPS) {
            val v = n.toFloat() / STEPS
            strokes(Color.rgb((v * 255).toInt(), 0, 0), drive) { Streets.width(it) + 2 * REACH * (1 - 2 * v) }
        }
        // blue on a road: where the middle line is painted
        line.strokeCap = Paint.Cap.BUTT
        line.pathEffect = DashPathEffect(floatArrayOf(2f, 4f), 0f)
        strokes(Color.rgb(0, 0, 255), big) { 1.2f }
        val out = ByteBuffer.allocateDirect(PX * PX * 4).order(ByteOrder.nativeOrder())
        b.copyPixelsToBuffer(out)
        b.recycle()
        close(out)
        out.flip()
        return out
    }

    /** The strip under a metre and a half between two carriageways is road too: the red widened by 2 pixels, then narrowed by as much. */
    private fun close(px: ByteBuffer) {
        val was = ByteArray(PX * PX * 4); px.position(0); px.get(was)
        var a = IntArray(PX * PX) { was[it * 4].toInt() and 255 }
        var t = IntArray(PX * PX)
        for ((step, most) in listOf(1 to true, PX to true, 1 to false, PX to false)) {
            for (y in 0 until PX) for (x in 0 until PX) {
                val i = y * PX + x
                val at = if (step == 1) x else y
                var v = a[i]
                for (o in -2..2) if (at + o in 0 until PX) { val n = a[i + o * step]; if (if (most) n > v else n < v) v = n }
                t[i] = v
            }
            val s = a; a = t; t = s
        }
        for (i in a.indices) was[i * 4] = a[i].toByte()
        px.position(0); px.put(was)
    }

    private fun ring(p: Path, a: FloatArray, close: Boolean) {
        p.moveTo(a[0], a[1])
        for (i in 2 until a.size step 2) p.lineTo(a[i], a[i + 1])
        if (close) p.close()
    }

    private const val STEPS = 8
    private val GRASS = Color.rgb(0, 0, 128)
    private val WATER = Color.rgb(0, 0, 255)
    /** Each colour of its own: the greater, the lesser. */
    private val MOST = PorterDuffXfermode(PorterDuff.Mode.LIGHTEN)
    private val LEAST = PorterDuffXfermode(PorterDuff.Mode.DARKEN)
}
