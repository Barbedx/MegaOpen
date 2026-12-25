package ua.megaopen.carview.game

import kotlin.math.*

class MeshChunk(val vertices: FloatArray, val indices: IntArray)
class MeshData(val chunks: List<MeshChunk>)

/** Position, up, linear RGB and glow. Each chunk has its own indices. */
object TrackMesh {
    private const val WHITE = 0xeeeeee

    fun road(t: Track): MeshData {
        val b = Builder(t)
        val x = t.points.x
        val z = t.points.z
        val l = x.min()-40
        val r = x.max()+40
        val a = z.min()-40
        val c = z.max()+40
        b.quad(Point(l,a),Point(l,c),Point(r,c),Point(r,a),-.05f,0x214710)
        val w = t.width/2
        for (i in x.indices) {
            val s = i*t.spacing
            b.band(s,s+t.spacing,-w,w,0f,0x242529)
            b.band(s,s+t.spacing,-w,-w+.16f,.01f,WHITE)
            b.band(s,s+t.spacing,w-.16f,w,.01f,WHITE)
        }
        return b.build()
    }

    fun kerbs(t: Track): MeshData {
        val b = Builder(t)
        for (i in t.points.x.indices) {
            val s = i*t.spacing
            val k = t.curvature(s+t.spacing/2)
            if (abs(k) <= 1f/90) continue
            val edge = sign(k)*t.width/2
            val l = min(edge,edge+sign(k)*.9f)
            b.band(s,s+t.spacing/2,l,l+.9f,.015f,0xc80a06)
            b.band(s+t.spacing/2,s+t.spacing,l,l+.9f,.015f,WHITE)
        }
        return b.build()
    }

    fun line(t: Track): MeshData {
        val b = Builder(t)
        val columns = max(1,(t.width*2).roundToInt())
        val size = t.width/columns
        for (i in 0 until columns) for (j in 0..1) {
            val l = i*size-t.width/2
            b.band((j-1)*size,j*size,l,l+size,.02f,if ((i+j)%2 == 0) WHITE else 0x060606)
        }
        return b.build()
    }

    private class Builder(val track: Track) {
        private val chunks = ArrayList<MeshChunk>()
        private var data = FloatArray(4096)
        private var used = 0

        fun band(s: Float,end: Float,l: Float,r: Float,y: Float,color: Int) =
            quad(track.at(s,l),track.at(s,r),track.at(end,r),track.at(end,l),y,color)

        fun quad(a: Point,b: Point,c: Point,d: Point,y: Float,color: Int) {
            if (used == 600000) flush()
            if (used+40 > data.size) data = data.copyOf(data.size*2)
            for (p in arrayOf(a,b,c,d)) {
                data[used++] = p.x
                data[used++] = y
                data[used++] = p.z
                data[used++] = 0f
                data[used++] = 1f
                data[used++] = 0f
                for (shift in 16 downTo 0 step 8) data[used++] = ((color shr shift) and 255)/255f
                data[used++] = 0f
            }
        }

        private fun flush() {
            if (used == 0) return
            val order = intArrayOf(0,1,2,0,2,3)
            chunks += MeshChunk(data.copyOf(used),IntArray(used/40*6) { it/6*4+order[it%6] })
            used = 0
        }

        fun build(): MeshData {
            flush()
            return MeshData(chunks)
        }
    }
}
