package ua.megaopen.carview

import android.content.res.AssetManager
import android.util.Log
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.VertexBuffer
import ua.megaopen.carview.gfx.SceneDef
import ua.megaopen.carview.gfx.World
import ua.megaopen.carview.world.City
import ua.megaopen.carview.world.CityTile
import ua.megaopen.carview.world.MeshOut
import ua.megaopen.carview.world.Place
import ua.megaopen.carview.world.Prop
import ua.megaopen.carview.world.PropKind
import ua.megaopen.carview.world.PropMesh
import ua.megaopen.carview.world.Ride
import ua.megaopen.carview.world.Solid
import ua.megaopen.carview.world.Streets
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The real streets round the car, out of the offline map: its houses, lamps and trees in cells of a quarter
 * of a kilometre (scenery.mat, one draw each) and the ground from above ([CityGround], ground.mat). The car
 * stays at 0, the town turns and slides under it ([Ride]). Drawn while [town]; [Scenery] stands elsewhere.
 */
internal class CityWorld(private val engine: Engine, private val assets: AssetManager, private val scene: Scene, private val worker: Executor) {
    private class Made(val generation: Int, val key: Long, val vertices: ByteBuffer, val indices: ByteBuffer, val nv: Int, val ni: Int,
                       val box: FloatArray, val k: Float, val lamps: FloatArray, val solids: List<Solid>)
    private class Picture(val generation: Int, val px: ByteBuffer, val east: Double, val south: Double)

    private inner class Cell(val m: Made) {
        val entity = EntityManager.get().create()
        private val vb = VertexBuffer.Builder().vertexCount(m.nv).bufferCount(1)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, Scenery.STRIDE)
            .attribute(VertexBuffer.VertexAttribute.CUSTOM0, 0, VertexBuffer.AttributeType.BYTE4, 12, Scenery.STRIDE).normalized(VertexBuffer.VertexAttribute.CUSTOM0)
            .attribute(VertexBuffer.VertexAttribute.COLOR, 0, VertexBuffer.AttributeType.UBYTE4, 16, Scenery.STRIDE).normalized(VertexBuffer.VertexAttribute.COLOR)
            .build(engine)
        private val ib = IndexBuffer.Builder().indexCount(m.ni).bufferType(IndexBuffer.Builder.IndexType.UINT).build(engine)

        init {
            vb.setBufferAt(engine, 0, m.vertices); ib.setBuffer(engine, m.indices)
            val b = m.box
            RenderableManager.Builder(1).geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib).material(0, mi)
                .boundingBox(Box((b[0] + b[3]) / 2, (b[1] + b[4]) / 2, (b[2] + b[5]) / 2, (b[3] - b[0]) / 2 + 0.1f, (b[4] - b[1]) / 2 + 0.1f, (b[5] - b[2]) / 2 + 0.1f))
                .castShadows(false).receiveShadows(false).build(engine, entity)
            scene.addEntity(entity)
        }

        fun destroy() {
            scene.removeEntity(entity)
            engine.destroyEntity(entity); EntityManager.get().destroy(entity)
            engine.destroyVertexBuffer(vb); engine.destroyIndexBuffer(ib)
        }
    }

    private val lazyMaterial: Lazy<Material> = lazy { material(engine, assets, "scenery") }
    private val lazyInstance: Lazy<MaterialInstance> = lazy { lazyMaterial.value.createInstance() }
    private val mi: MaterialInstance by lazyInstance
    private val cells = HashMap<Long, Cell>()
    private val asked = HashSet<Long>()
    private val made = ConcurrentLinkedQueue<Made>()
    private val pictures = ConcurrentLinkedQueue<Picture>()
    @Volatile private var generation = 0
    private val ride = Ride()

    private var def: SceneDef? = null
    private var level = World.OFF
    private var place: Place? = null
    private var travel = Float.NaN
    /** 0..1: the houses rise with the first metres. */
    private var grow = 0f

    private var ground: Texture? = null
    private val sampler = TextureSampler(TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.CLAMP_TO_EDGE).also { it.anisotropy = 4f }
    /** The picture's north-west corner, and the one being drawn. */
    private var pictureAt: DoubleArray? = null
    private var drawing: DoubleArray? = null
    private val m = FloatArray(16)

    /** The map's streets are drawn here and now. */
    val town: Boolean get() = inTown && seen
    private var inTown = false
    private var seen = false
    val building: Boolean get() = town && (asked.size > cells.size + empty.size || pictureAt == null)

    /** Draw [d]'s town at [w], or only keep it when not [seen] (a scene with a world of its own, or none: nothing), lit through [light]. */
    fun show(d: SceneDef, w: World, seen: Boolean, light: (MaterialInstance) -> Unit) {
        val on = if (d.world == null || d.world.biome != null || d.caustics != null) World.OFF else w
        if (d !== def || on != level) clear()
        def = d; level = on
        if (seen != this.seen) {
            this.seen = seen
            for (c in cells.values) if (seen) scene.addEntity(c.entity) else scene.removeEntity(c.entity)
        }
        if (on == World.OFF) { inTown = false; return }
        light(mi)
        mi.setParameter("reach", 5000f); mi.setParameter("bend", 0f)
        mi.setParameter("night", if (d.world!!.night) 1f else 0f)
        mi.setParameter("grow", grow)
        decide()
    }

    /** The car's own beams on the houses. */
    fun beams(set: (MaterialInstance) -> Unit) { if (level != World.OFF) set(mi) }

    fun take(p: Place?) {
        place = p
        if (p != null) ride.take(p)
        decide()
    }

    /** The race: the car is at [east], [south] of [p]'s tile, and the wheels do not move it. */
    fun hold(p: Place, east: Double, south: Double, heading: Float) {
        ride.put(p.tiles[0], east, south, heading)
        if (p !== place) { clear(); held = true; place = p; decide(); grow = 1f; mi.setParameter("grow", 1f) }
    }
    private var held = false

    private fun decide() {
        val was = inTown
        inTown = level != World.OFF && place.let { it != null && (it.town || was && !it.wild) }
        if (inTown && !was) grow = 0f
        if (was && !inTown) clear()
    }

    /** The road moved: [travel] m (it wraps), at [speed] m/s. Fills [near] with the four lamps nearest to the car, x and z each. */
    fun road(travel: Float, speed: Float, near: FloatArray) {
        var d = if (this.travel.isNaN()) 0f else travel - this.travel
        if (d > Motion.ROAD / 2) d -= Motion.ROAD else if (d < -Motion.ROAD / 2) d += Motion.ROAD
        this.travel = travel
        if (!held) ride.move(d, speed)
        if (!town) return
        if (grow < 1f && cells.isNotEmpty()) { grow = (grow + kotlin.math.abs(d) / RISE).coerceAtMost(1f); mi.setParameter("grow", grow) }
        take()
        val p = place
        if (p != null) ask(p)
        val h = Math.toRadians(ride.heading.toDouble())
        val s = sin(h).toFloat(); val c = cos(h).toFloat()
        val tm = engine.transformManager
        var n = 0
        val best = FloatArray(4) { Float.MAX_VALUE }
        for (cell in cells.values) {
            val k = cell.m.k
            val e = (tileEast(cell.m.key) - ride.east).toFloat(); val so = (tileSouth(cell.m.key) - ride.south).toFloat()
            m.fill(0f)
            // east: (s, 0, c), up, south: (-c, 0, s) in the car's x ahead, z right
            m[0] = s * k; m[2] = c * k; m[5] = 1f; m[8] = -c * k; m[10] = s * k; m[15] = 1f
            m[12] = s * e - c * so; m[14] = c * e + s * so
            tm.setTransform(tm.getInstance(cell.entity), m)
            val l = cell.m.lamps
            for (i in l.indices step 2) {
                val x = m[0] * l[i] + m[8] * l[i + 1] + m[12]; val z = m[2] * l[i] + m[10] * l[i + 1] + m[14]
                // nearer counts the one ahead
                val far = hypot(x - 6f, z)
                var j = 3
                if (far >= best[3]) continue
                while (j > 0 && best[j - 1] > far) { best[j] = best[j - 1]; near[j * 2] = near[j * 2 - 2]; near[j * 2 + 1] = near[j * 2 - 1]; j-- }
                best[j] = far; near[j * 2] = x; near[j * 2 + 1] = z
                n++
            }
        }
        // none so near: its light is far under the horizon of what is seen
        for (j in n until 4) { near[j * 2] = -500f; near[j * 2 + 1] = 0f }
        val y = def?.street?.height ?: 0f
        for (j in 0 until 4) { spots[j * 4] = near[j * 2]; spots[j * 4 + 1] = y; spots[j * 4 + 2] = near[j * 2 + 1]; spots[j * 4 + 3] = if (def?.street == null) 0f else 1f }
        mi.setParameter("spots", MaterialInstance.FloatElement.FLOAT4, spots, 0, 4)
    }
    private val spots = FloatArray(16)

    /** The share of the way from [a] to [b] (the car's space) before a house or a tree of the town. */
    fun free(a: FloatArray, b: FloatArray): Float {
        val h = Math.toRadians(ride.heading.toDouble())
        val s = sin(h).toFloat(); val c = cos(h).toFloat()
        var best = 1f
        for (cell in cells.values) {
            val k = cell.m.k
            val e = (ride.east - tileEast(cell.m.key)).toFloat(); val so = (ride.south - tileSouth(cell.m.key)).toFloat()
            fun there(p: FloatArray) = floatArrayOf((e + s * p[0] + c * p[2]) / k, p[1], (so - c * p[0] + s * p[2]) / k)
            val x = there(a); val y = there(b)
            val o = cell.m.box
            if (minOf(x[0], y[0]) > o[3] || maxOf(x[0], y[0]) < o[0] || minOf(x[2], y[2]) > o[5] || maxOf(x[2], y[2]) < o[2]) continue
            for (q in cell.m.solids) best = minOf(best, q.free(x, y))
        }
        return best
    }

    /** The ground under [floor]: the streets from above once their picture is in, else plain ([Ground.noCity] says so). */
    fun ground(floor: List<MaterialInstance>, plain: (MaterialInstance) -> Unit) {
        val at = pictureAt; val t = ground
        if (!town || at == null || t == null) { floor.forEach(plain); return }
        val h = Math.toRadians(ride.heading.toDouble())
        val k = 1.0 / CityGround.SIZE
        for (mi in floor) {
            mi.setParameter("cityMap", t, sampler)
            mi.setParameter("city", 1f)
            mi.setParameter("cityAt", (sin(h) * k).toFloat(), (cos(h) * k).toFloat(), ((ride.east - at[0]) * k).toFloat(), ((ride.south - at[1]) * k).toFloat())
        }
    }

    /** What the worker made since the last frame; true: something new to draw. */
    fun poll(): Boolean = town && (made.isNotEmpty() || pictures.isNotEmpty()) && take()

    private fun take(): Boolean {
        var new = false
        while (true) {
            val x = made.poll() ?: break
            if (x.generation != generation || x.key !in asked) continue
            if (x.ni == 0) empty += x.key else { cells.put(x.key, Cell(x))?.destroy(); new = true }
        }
        while (true) {
            val x = pictures.poll() ?: break
            if (x.generation != generation) continue
            val t = ground ?: Texture.Builder().width(CityGround.PX).height(CityGround.PX).levels(LEVELS).sampler(Texture.Sampler.SAMPLER_2D)
                .format(Texture.InternalFormat.RGBA8).usage(Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE).build(engine).also { ground = it }
            t.setImage(engine, 0, Texture.PixelBufferDescriptor(x.px, Texture.Format.RGBA, Texture.Type.UBYTE))
            t.generateMipmaps(engine)
            pictureAt = doubleArrayOf(x.east, x.south); drawing = null
            new = true
        }
        return new
    }
    /** Cells of the map with nothing in them. */
    private val empty = HashSet<Long>()

    private fun key(t: CityTile, i: Int, j: Int) = ((t.x * CELLS + i).toLong() shl 32) + (t.y * CELLS + j)
    private fun tileEast(key: Long) = (Math.floorDiv((key shr 32).toInt(), CELLS) - ride.tileX) * ride.size.toDouble()
    private fun tileSouth(key: Long) = (Math.floorDiv(key.toInt(), CELLS) - ride.tileY) * ride.size.toDouble()

    private fun ask(p: Place) {
        val reach = if (level == World.FAR) 270f else 170f
        val h = Math.toRadians(ride.heading.toDouble())
        // more of the town ahead than behind
        val e = ride.east + sin(h) * reach * 0.4; val s = ride.south - cos(h) * reach * 0.4
        val g = generation
        val street = def?.street
        // the ground's picture: the car well inside it, more ahead
        val ge = ride.east + sin(h) * 60; val gs = ride.south - cos(h) * 60
        val at = drawing ?: pictureAt
        if (at == null || drawing == null && hypot(at[0] + CityGround.SIZE / 2 - ge, at[1] + CityGround.SIZE / 2 - gs) > 45) {
            // by the period of the ground's grain: it does not jump with a new picture
            val we = Math.round((ge - CityGround.SIZE / 2) / 32) * 32.0; val ws = Math.round((gs - CityGround.SIZE / 2) / 32) * 32.0
            drawing = doubleArrayOf(we, ws)
            val tiles = p.tiles; val green = p.green; val x = ride.tileX; val y = ride.tileY; val size = ride.size
            worker.execute { if (g == generation) try { pictures += Picture(g, CityGround.draw(tiles, x, y, size, we, ws, green), we, ws) } catch (e: Throwable) { Log.w("carview", "city ground: $e") } }
        }
        for (t in p.tiles) {
            val cell = ride.size / CELLS
            val i0 = ((e - (t.x - ride.tileX) * ride.size.toDouble()) / cell); val j0 = ((s - (t.y - ride.tileY) * ride.size.toDouble()) / cell)
            for (i in 0 until CELLS) for (j in 0 until CELLS) {
                val far = hypot(maxOf(i - i0, i0 - i - 1, 0.0), maxOf(j - j0, j0 - j - 1, 0.0)) * cell
                val k = key(t, i, j)
                if (far > reach || !asked.add(k)) continue
                worker.execute { if (g == generation) made += try { make(g, k, t, i, j, ride.size / t.size, street) } catch (x: Throwable) { Log.w("carview", "city cell: $x"); Made(g, k, NONE, NONE, 0, 0, NOTHING, 1f, NOTHING, emptyList()) } }
            }
        }
        // the far ones go
        val out = asked.iterator()
        while (out.hasNext()) {
            val k = out.next()
            val ce = tileEast(k) + (Math.floorMod((k shr 32).toInt(), CELLS) + 0.5) * ride.size / CELLS
            val cs = tileSouth(k) + (Math.floorMod(k.toInt(), CELLS) + 0.5) * ride.size / CELLS
            if (hypot(ce - e, cs - s) > reach + 330) { out.remove(); empty -= k; cells.remove(k)?.destroy() }
        }
    }

    private fun clear() {
        generation++
        for (c in cells.values) c.destroy()
        cells.clear(); asked.clear(); empty.clear()
        pictureAt = null; drawing = null
    }

    fun destroy() {
        clear()
        if (lazyInstance.isInitialized()) engine.destroyMaterialInstance(mi)
        if (lazyMaterial.isInitialized()) engine.destroyMaterial(lazyMaterial.value)
        ground?.let { engine.destroyTexture(it) }
    }

    companion object {
        /** Cells along a tile's side: about 250 m each in Poland. */
        const val CELLS = 6
        private const val LEVELS = 9
        /** The houses are up after so many metres. */
        private const val RISE = 20f
        private val NONE: ByteBuffer = ByteBuffer.allocateDirect(0)
        private val NOTHING = FloatArray(0)

        private fun make(g: Int, key: Long, t: CityTile, i: Int, j: Int, k: Float, street: SceneDef.Street?): Made {
            val cell = t.size / CELLS
            val west = i * cell; val north = j * cell
            val houses = City.mesh(t, west, north, west + cell, north + cell, 7)
            val things = Streets.things(t, west, north, west + cell, north + cell)
            val out = MeshOut()
            for (x in things.trees) PropMesh.add(out, Prop(PropKind.TREE, x.x, x.z, x.variant % 6f, x.size, x.size * 1.65f, x.size, x.variant), false)
            t.dress?.let { d ->
                for (p in d.props) if (p.x >= west && p.x < west + cell && p.z >= north && p.z < north + cell) PropMesh.add(out, p, false)
                for (q in d.paint) for (n in q.indices step 40) if (q[n] >= west && q[n] < west + cell && q[n + 2] >= north && q[n + 2] < north + cell) out.quad(q, n)
            }
            if (street != null) for (l in things.lamps) PropMesh.lamp(out, l, street.height)
            val nv = houses.vertices.size / 10 + out.vertexCount
            val ni = houses.indices.size + out.triangleCount * 3
            if (ni == 0) return Made(g, key, NONE, NONE, 0, 0, NOTHING, k, NOTHING, emptyList())
            val solids = t.buildings.filter { it.outline.size >= 6 }.map { Solid.house(it.outline, it.base, it.height) }
                .filter { it.touches(west, north, west + cell, north + cell) } + things.trees.map { Solid.tree(it.x, it.z, it.size) }
            val v = ByteBuffer.allocateDirect(nv * Scenery.STRIDE).order(ByteOrder.nativeOrder())
            val ix = ByteBuffer.allocateDirect(ni * 4).order(ByteOrder.nativeOrder())
            Scenery.pack(houses.vertices, houses.vertices.size / 10, v, house = true)
            Scenery.pack(out.vertices, out.vertexCount, v, house = false)
            for (n in houses.indices) ix.putInt(n)
            for (n in 0 until out.triangleCount * 3) ix.putInt(out.indices[n] + houses.vertices.size / 10)
            v.flip(); ix.flip()
            val box = floatArrayOf(Float.MAX_VALUE, 0f, Float.MAX_VALUE, -Float.MAX_VALUE, 0f, -Float.MAX_VALUE)
            for ((a, count) in listOf(houses.vertices to houses.vertices.size / 10, out.vertices to out.vertexCount)) for (n in 0 until count) for (d in 0..2) {
                val x = a[n * 10 + d]
                if (x < box[d]) box[d] = x
                if (x > box[d + 3]) box[d + 3] = x
            }
            return Made(g, key, v, ix, nv, ni, box, k, if (street == null) NOTHING else things.lamps.flatMap { listOf(it.headX, it.headZ) }.toFloatArray(), solids)
        }
    }
}
