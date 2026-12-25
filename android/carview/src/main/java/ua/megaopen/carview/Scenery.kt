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
import com.google.android.filament.VertexBuffer
import ua.megaopen.carview.gfx.SceneDef
import ua.megaopen.carview.gfx.World
import ua.megaopen.carview.world.Biome
import ua.megaopen.carview.world.MeshOut
import ua.megaopen.carview.world.Place
import ua.megaopen.carview.world.PropMesh
import ua.megaopen.carview.world.RoadContext
import ua.megaopen.carview.world.RoadGen
import ua.megaopen.carview.world.RoadWindow
import ua.megaopen.carview.world.Segment
import ua.megaopen.carview.world.Solid
import ua.megaopen.carview.world.SynthSun
import ua.megaopen.carview.world.Verge
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor

/**
 * What stands beside the road (scenery.mat): the segments of [RoadWindow], each a mesh of its own, made on
 * [worker] and moved by the material as the road goes. One draw a segment.
 */
internal class Scenery(private val engine: Engine, private val assets: AssetManager, private val scene: Scene, private val worker: Executor) {
    private class Made(val generation: Int, val index: Int, val vertices: ByteBuffer, val indices: ByteBuffer, val nv: Int, val ni: Int)

    private inner class Piece(m: Made, mi: MaterialInstance, fog: Boolean = true) {
        val entity = EntityManager.get().create()
        private val vb = VertexBuffer.Builder().vertexCount(m.nv).bufferCount(1)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, STRIDE)
            .attribute(VertexBuffer.VertexAttribute.CUSTOM0, 0, VertexBuffer.AttributeType.BYTE4, 12, STRIDE).normalized(VertexBuffer.VertexAttribute.CUSTOM0)
            .attribute(VertexBuffer.VertexAttribute.COLOR, 0, VertexBuffer.AttributeType.UBYTE4, 16, STRIDE).normalized(VertexBuffer.VertexAttribute.COLOR)
            .build(engine)
        private val ib = IndexBuffer.Builder().indexCount(m.ni).bufferType(IndexBuffer.Builder.IndexType.UINT).build(engine)

        init {
            vb.setBufferAt(engine, 0, m.vertices); ib.setBuffer(engine, m.indices)
            RenderableManager.Builder(1).geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib).material(0, mi)
                // tall and wide enough for the bend too
                .boundingBox(Box(RoadGen.LENGTH / 2, 25f, 0f, RoadGen.LENGTH / 2 + 1, 26f, 300f))
                .fog(fog).castShadows(false).receiveShadows(false).build(engine, entity)
            if (!hidden) scene.addEntity(entity)
        }

        fun place(at: Float) {
            val tm = engine.transformManager
            tm.setTransform(tm.getInstance(entity), Motion.translation(at, 0f, 0f))
        }

        fun destroy() {
            scene.removeEntity(entity)
            engine.destroyEntity(entity); EntityManager.get().destroy(entity)
            engine.destroyVertexBuffer(vb); engine.destroyIndexBuffer(ib)
        }
    }

    private val lazyMaterial: Lazy<Material> = lazy { material(engine, assets, "scenery") }
    private val material: Material by lazyMaterial
    private val lazyInstance: Lazy<MaterialInstance> = lazy { material.createInstance() }
    private val mi: MaterialInstance by lazyInstance
    private var window = RoadWindow(SEED)
    private val pieces = HashMap<Int, Piece>()
    private val made = ConcurrentLinkedQueue<Made>()
    /** The segments sent to the worker and not back yet. */
    private var waiting = 0
    @Volatile private var generation = 0
    /** The sun on the horizon ([Biome.SYNTH]). */
    private var sun: Piece? = null
    private var sunMi: MaterialInstance? = null

    private var def: SceneDef? = null
    private var level = World.OFF
    private var sh = FloatArray(12)
    private var lit: List<Lit> = emptyList()
    private var travel = 0f
    private var bend = 0f
    private var speed = 0f
    /** Where the car is on the map; null: not known. */
    var place: Place? = null

    /** Segments are still being made: a frame is needed soon. */
    val building: Boolean get() = waiting > 0
    /** The road under the car is roofed: no street lamps there. */
    val roofed: Boolean get() = level != World.OFF && !hidden && window.here?.biome == Biome.TUNNEL

    /** Draw [d]'s world at [w] ([World.OFF]: none), lit by the sky's harmonics [sh] times the scene's intensity. */
    fun show(d: SceneDef, w: World, sh: FloatArray) {
        val same = def?.world == d.world && def?.caustics?.shore == d.caustics?.shore && w == level
        def = d; level = w
        for (i in 0 until 12) this.sh[i] = sh[i] * d.ibl.intensity
        if (!same) clear()
        if (w == World.OFF) return
        light(mi)
        if (d.world?.biome == Biome.SYNTH && sun == null) {
            val m = SynthSun.mesh()
            val (v, i) = pack(m)
            val own = material.createInstance().also { sunMi = it }
            light(own)
            own.setParameter("glow", 0.6f); own.setParameter("reach", 1000f); own.setParameter("bend", 0f)
            sun = Piece(Made(generation, 0, v, i, m.vertexCount, m.triangleCount * 3), own, fog = false).also { it.place(SynthSun.FAR) }
        }
        road(travel, bend, speed)
    }

    fun lights(l: List<Lit>) { lit = l; if (level != World.OFF) beams(mi) }

    /** Out of sight while the map's own town is drawn. */
    var hidden = false
        set(v) { if (v != field) { field = v; for (p in pieces.values) if (v) scene.removeEntity(p.entity) else scene.addEntity(p.entity) } }

    /** The road moved: [travel] m (it wraps at [Motion.ROAD]), [bend] as [Motion.curvature], [speed] m/s. */
    fun road(travel: Float, bend: Float, speed: Float) {
        this.travel = travel; this.bend = bend; this.speed = speed
        window.move(travel, Motion.ROAD)
        val d = def ?: return
        val w = d.world
        if (level == World.OFF || w == null) return
        val kmh = kotlin.math.abs(speed) * 3.6f
        val on = place
        // a scene with a world of its own keeps it wherever the car is
        val ctx: (Float) -> RoadContext = if (w.biome != null || on == null) { _ -> RoadContext(kmh, w.biome) } else { m -> on.at(m, kmh) }
        for (s in window.fill(BEHIND, level.reach, ctx)) ask(s, w.night, d.caustics?.shore)
        take()
        val stand = window.all.mapTo(HashSet()) { it.index }
        val out = pieces.iterator()
        while (out.hasNext()) { val e = out.next(); if (e.key !in stand) { e.value.destroy(); out.remove() } }
        for ((i, p) in pieces) p.place(window.start(i))
        mi.setParameter("bend", bend)
        d.street?.let { mi.setParameter("lampStart", CarLights.start(it, 0) - travel, CarLights.start(it, 1) - travel) }
    }

    /** The share of the way from [a] to [b] (the car's space) before a house, a tree or a tunnel's wall. */
    fun free(a: FloatArray, b: FloatArray): Float {
        if (level == World.OFF || hidden) return 1f
        var best = 1f
        for (s in window.all) {
            val at = window.start(s.index)
            if (at > NEAR || at + RoadGen.LENGTH < -NEAR) continue
            // aside as scenery.mat bends the road
            for (p in s.props) for (q in Solid.of(p, at) { x -> bend * x * x }) best = minOf(best, q.free(a, b))
        }
        return best
    }

    /** What the worker made since the last frame; true: something new stands. */
    fun poll(): Boolean {
        if (waiting == 0 || made.isEmpty()) return false
        road(travel, bend, speed)
        return true
    }

    private fun take() {
        while (true) {
            val m = made.poll() ?: return
            if (m.generation != generation) continue
            waiting--
            if (m.ni > 0 && m.index !in pieces) pieces[m.index] = Piece(m, mi)
        }
    }

    private fun ask(s: Segment, night: Boolean, shore: Float?) {
        val g = generation
        waiting++
        worker.execute {
            val m = try { if (g == generation) make(g, s, night, shore) else null } catch (e: Throwable) { Log.w("carview", "segment ${s.index}: $e"); null }
            made += m ?: Made(g, s.index, EMPTY, EMPTY, 0, 0)
        }
    }

    /** The scene's light on [mi], a scenery.mat. */
    fun light(mi: MaterialInstance) {
        val d = def ?: return
        val n = kotlin.math.sqrt(d.sun.dir.fold(0f) { a, v -> a + v * v })
        mi.setParameter("reach", level.reach)
        mi.setParameter("sunDir", d.sun.dir[0] / n, d.sun.dir[1] / n, d.sun.dir[2] / n)
        val k = d.sun.intensity / PI
        mi.setParameter("sunColor", d.sun.color[0] * k, d.sun.color[1] * k, d.sun.color[2] * k)
        mi.setParameter("sky", MaterialInstance.FloatElement.FLOAT3, sh, 0, 4)
        mi.setParameter("glow", GLOW)
        mi.setParameter("snow", if (d.snow > 0f) 1f else 0f)
        val s = d.street.takeIf { level == World.FAR }
        val c = (s?.candela ?: 0f) / PI
        mi.setParameter("lampColor", (s?.color?.get(0) ?: 0f) * c, (s?.color?.get(1) ?: 0f) * c, (s?.color?.get(2) ?: 0f) * c)
        mi.setParameter("lampGrid", s?.spacing ?: 32f, s?.height ?: 6f, s?.side ?: 6f)
        mi.setParameter("lampStart", 0f, 0f)
        mi.setParameter("grow", 1f); mi.setParameter("night", 0f)
        mi.setParameter("spots", MaterialInstance.FloatElement.FLOAT4, FloatArray(16), 0, 4)
        beams(mi)
    }

    fun beams(mi: MaterialInstance) {
        val gain = def?.lampGain ?: 0f
        for ((what, name) in listOf("dipped" to "near_beam", "main" to "far_beam")) {
            val l = lit.firstOrNull { it.what == what && it.x > 0 }
            val k = if (l == null) 0f else BEAM * gain / maxOf(l.r, l.g, l.b, 1e-4f)
            mi.setParameter(name, (l?.r ?: 0f) * k, (l?.g ?: 0f) * k, (l?.b ?: 0f) * k)
        }
    }

    private fun clear() {
        generation++
        waiting = 0
        sun?.destroy(); sun = null
        sunMi?.let { engine.destroyMaterialInstance(it) }; sunMi = null
        for (p in pieces.values) p.destroy()
        pieces.clear()
        window.clear()
    }

    fun destroy() {
        clear()
        if (lazyInstance.isInitialized()) engine.destroyMaterialInstance(mi)
        if (lazyMaterial.isInitialized()) engine.destroyMaterial(material)
    }

    companion object {
        private const val SEED = 20261225L
        const val STRIDE = 20
        /** The camera is never further from the car, m. */
        private const val NEAR = 20f
        /** The road behind the car, m. */
        private const val BEHIND = 70f
        private const val PI = Math.PI.toFloat()
        /** A lit window's and a lamp's brightness. */
        private const val GLOW = 0.85f
        private const val BEAM = 1.1f
        private val EMPTY: ByteBuffer = ByteBuffer.allocateDirect(0)

        private fun make(g: Int, s: Segment, night: Boolean, shore: Float?): Made {
            val toZ = shore ?: Float.MAX_VALUE
            // beside the scene's own water nothing stands on that side
            val m = PropMesh.segment(if (shore == null) s else s.copy(props = s.props.filter { it.z <= 0f }), night)
            Verge.add(m, s, toZ)
            val (v, i) = pack(m)
            return Made(g, s.index, v, i, m.vertexCount, m.triangleCount * 3)
        }

        /** [m] as the material takes it: the place in floats, the normal and the colour in bytes ([STRIDE] a vertex). */
        fun pack(m: MeshOut): Pair<ByteBuffer, ByteBuffer> {
            val v = ByteBuffer.allocateDirect(m.vertexCount * STRIDE).order(ByteOrder.nativeOrder())
            pack(m.vertices, m.vertexCount, v, house = false)
            val i = ByteBuffer.allocateDirect(m.triangleCount * 12).order(ByteOrder.nativeOrder())
            for (n in 0 until m.triangleCount * 3) i.putInt(m.indices[n])
            v.flip(); i.flip()
            return v to i
        }

        /** [count] vertices of [a] into [v]; [house]: the last number is the share of lit windows, not a glow. */
        fun pack(a: FloatArray, count: Int, v: ByteBuffer, house: Boolean) {
            for (n in 0 until count) {
                val o = n * 10
                v.putFloat(a[o]).putFloat(a[o + 1]).putFloat(a[o + 2])
                for (k in 3..5) v.put(Math.round(a[o + k] * 127f).toByte())
                v.put(if (house) 127 else 0)
                // the palette is written by eye, a square root of the light: as linear it was all pastel
                val lit = if (house) 0f else a[o + 9]
                for (k in 6..8) v.put(Math.round((a[o + k] * (lit + (1f - lit) * a[o + k])).coerceIn(0f, 1f) * 255f).toByte())
                v.put(Math.round(a[o + 9] * 255f).toByte())
            }
        }
    }
}
