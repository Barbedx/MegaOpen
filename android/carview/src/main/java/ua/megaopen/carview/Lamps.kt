package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.LightManager
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.VertexBuffer
import ua.megaopen.carview.gfx.Fog
import ua.megaopen.carview.gfx.SceneDef
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A mesh of our own: positions (and custom0) as floats, triangles; one material; no shadows. */
internal class Mesh(private val engine: Engine, vertices: FloatArray, private val stride: Int, triangles: ShortArray,
                    val material: MaterialInstance, box: Box, priority: Int = 4, fog: Boolean = true, layer: Int = 1) {
    val entity = EntityManager.get().create()
    private val vb: VertexBuffer
    private val ib: IndexBuffer

    init {
        val v = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder())
        for (f in vertices) v.putFloat(f)
        val i = ByteBuffer.allocateDirect(triangles.size * 2).order(ByteOrder.nativeOrder())
        for (t in triangles) i.putShort(t)
        v.flip(); i.flip()
        vb = VertexBuffer.Builder().vertexCount(vertices.size / stride).bufferCount(1)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, stride * 4)
            .also { if (stride > 3) it.attribute(VertexBuffer.VertexAttribute.CUSTOM0, 0,
                VertexBuffer.AttributeType.FLOAT2, 12, stride * 4) }
            .build(engine)
        vb.setBufferAt(engine, 0, v)
        ib = IndexBuffer.Builder().indexCount(triangles.size).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
        ib.setBuffer(engine, i)
        RenderableManager.Builder(1).geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib).material(0, material)
            .boundingBox(box).culling(false).castShadows(false).receiveShadows(false).priority(priority).fog(fog).layerMask(0xff, layer).build(engine, entity)
    }

    fun destroy() {
        engine.destroyEntity(entity); EntityManager.get().destroy(entity)
        engine.destroyVertexBuffer(vb); engine.destroyIndexBuffer(ib)
    }

    companion object {
        /** After the floor, which is see-through too. */
        const val LIGHT_PRIORITY = 7
    }
}

/** The glow round every lit lamp of the car (flare.mat): one draw. */
internal class Flares(private val engine: Engine, assets: AssetManager, private val scene: Scene) {
    private val material = material(engine, assets, "flare")
    private val mi = material.createInstance()
    private val mesh: Mesh
    private val at = FloatArray(MAX * 4)
    private val color = FloatArray(MAX * 4)

    init {
        val v = FloatArray(MAX * 4 * 3)
        val t = ShortArray(MAX * 6)
        for (i in 0 until MAX) {
            for (c in 0 until 4) {
                val o = (i * 4 + c) * 3
                v[o] = if (c and 1 == 0) -1f else 1f; v[o + 1] = if (c < 2) -1f else 1f; v[o + 2] = i.toFloat()
            }
            for ((k, c) in intArrayOf(0, 1, 2, 2, 1, 3).withIndex()) t[i * 6 + k] = (i * 4 + c).toShort()
        }
        mesh = Mesh(engine, v, 3, t, mi, Box(0f, 0.8f, 0f, 4f, 2f, 3f), Mesh.LIGHT_PRIORITY)
        show(emptyList(), 0f)
        scene.addEntity(mesh.entity)
    }

    fun show(lit: List<Lit>, gain: Float) {
        at.fill(0f); color.fill(0f)
        for ((i, l) in lit.take(MAX).withIndex()) {
            val o = i * 4
            at[o] = l.x; at[o + 1] = l.y; at[o + 2] = l.z; at[o + 3] = l.radius
            color[o] = l.r * gain; color[o + 1] = l.g * gain; color[o + 2] = l.b * gain; color[o + 3] = l.forward.toFloat()
        }
        mi.setParameter("at", MaterialInstance.FloatElement.FLOAT4, at, 0, MAX)
        mi.setParameter("color", MaterialInstance.FloatElement.FLOAT4, color, 0, MAX)
    }

    fun destroy() {
        scene.removeEntity(mesh.entity)
        mesh.destroy()
        engine.destroyMaterialInstance(mi); engine.destroyMaterial(material)
    }

    private companion object { const val MAX = 24 }
}

/** The light seen in the air (beam.mat): a box round the headlamps' beams, one under each near street lamp. */
internal class Beams(private val engine: Engine, assets: AssetManager, private val scene: Scene) {
    private val material: Material = material(engine, assets, "beam")
    private val head = Volume(HEAD_LOW, HEAD_HIGH)
    private val street = ArrayList<Volume>()

    private inner class Volume(val low: FloatArray, val high: FloatArray) {
        val mi: MaterialInstance = material.createInstance()
        val mesh: Mesh
        var shown = false
            set(v) { if (v != field) { field = v; if (v) scene.addEntity(mesh.entity) else scene.removeEntity(mesh.entity) } }
        private var inside = false

        init {
            val v = FloatArray(24) { i -> (((i / 3) shr (i % 3)) and 1).toFloat() }
            val h = FloatArray(3) { (high[it] - low[it]) / 2 }
            mesh = Mesh(engine, v, 3, BOX, mi, Box(low[0] + h[0], low[1] + h[1], low[2] + h[2], h[0], h[1], h[2]), Mesh.LIGHT_PRIORITY, fog = false, layer = CarScene.FLOOR_BIT)
            engine.transformManager.create(mesh.entity)
            mi.setParameter("boxMin", low[0], low[1], low[2]); mi.setParameter("boxMax", high[0], high[1], high[2])
            mi.setParameter("travel", 0f)
        }

        fun place(x: Float, y: Float, z: Float) {
            val tm = engine.transformManager
            tm.setTransform(tm.getInstance(mesh.entity), Motion.translation(x, y, z))
        }

        /** The eye at ([x], [y], [z]) of the box's own space: inside, the box is seen from within and nothing stands before it. */
        fun eye(x: Float, y: Float, z: Float) {
            val m = 0.25f   // the near plane's
            val now = x > low[0] - m && x < high[0] + m && y > low[1] - m && y < high[1] + m && z > low[2] - m && z < high[2] + m
            if (now == inside) return
            inside = now
            mi.setCullingMode(if (now) Material.CullingMode.FRONT else Material.CullingMode.BACK)
            mi.setDepthCulling(!now)
        }

        fun destroy() { shown = false; mesh.destroy(); engine.destroyMaterialInstance(mi) }
    }

    /** [fog]: how it is drawn; [air]: how much the air scatters. */
    fun show(lit: List<Lit>, s: SceneDef.Street?, fog: Fog, air: Float, gain: Float) {
        val on = fog >= Fog.CONES && air > 0f
        fun level(what: String) = if (lit.any { it.what == what && it.x > 0 }) 1f else 0f
        val low = lit.firstOrNull { it.what == "dipped" } ?: lit.firstOrNull { it.what == "main" } ?: lit.firstOrNull { it.what == "fogFront" }
        head.shown = on && low != null
        if (low != null && on) {
            val m = maxOf(low.r, low.g, low.b, 1e-4f)
            val k = AIR * air * gain / m
            head.mi.setParameter("color", low.r * k, low.g * k, low.b * k)
            head.mi.setParameter("lamp", low.x, if (low.what == "fogFront") low.y + 0.32f else low.y, kotlin.math.abs(low.z))
            head.mi.setParameter("level", level("dipped"), level("main") * 1.5f, level("fogFront") * 0.5f)
            quality(head.mi, fog)
        }
        val want = if (on && s != null) 4 else 0
        while (street.size < want) street += Volume(floatArrayOf(-2.4f, -s!!.height, -2.4f), floatArrayOf(2.4f, 0.05f, 2.4f))
        for ((i, v) in street.withIndex()) {
            v.shown = i < want
            if (i >= want) continue
            val k = STREET_AIR * air * s!!.candela
            v.mi.setParameter("color", s.color[0] * k, s.color[1] * k, s.color[2] * k)
            v.mi.setParameter("lamp", -1f, 0f, 0f); v.mi.setParameter("level", 0f, 0f, 0f)
            quality(v.mi, fog)
        }
    }

    private fun quality(mi: MaterialInstance, fog: Fog) {
        mi.setParameter("steps", if (fog == Fog.RAY) 18f else 8f)
        mi.setParameter("wisps", if (fog == Fog.RAY) 0.85f else 0f)
    }

    /** The road moved: the wisps with it, the street lamps' cones to their heads ([CarLights.near]'s order). */
    fun road(travel: Float, s: SceneDef.Street?, near: FloatArray) {
        head.mi.setParameter("travel", CarLights.mod(travel, 1000f))
        if (s == null) return
        for ((i, v) in street.withIndex()) if (v.shown) {
            v.mi.setParameter("travel", CarLights.mod(travel, 1000f))
            v.place(near[i * 2], s.height, near[i * 2 + 1])
        }
        placed = near; height = s.height
    }

    private var placed: FloatArray? = null
    private var height = 0f

    /** Before a draw: where the eye is, in the car's space. */
    fun eye(x: Float, y: Float, z: Float) {
        if (head.shown) head.eye(x, y, z)
        val n = placed ?: return
        for ((i, v) in street.withIndex()) if (v.shown) v.eye(x - n[i * 2], y - height, z - n[i * 2 + 1])
    }

    fun destroy() {
        head.destroy(); street.forEach { it.destroy() }
        engine.destroyMaterial(material)
    }

    private companion object {
        val HEAD_LOW = floatArrayOf(1.98f, 0f, -6f)
        val HEAD_HIGH = floatArrayOf(20f, 2f, 6f)
        const val AIR = 0.3f
        const val STREET_AIR = 0.0016f
        /** The unit box's faces, outwards; corner i is (i & 1, i >> 1 & 1, i >> 2). */
        val BOX = shortArrayOf(0, 2, 1, 1, 2, 3, 4, 5, 6, 5, 7, 6, 0, 1, 4, 1, 5, 4, 2, 6, 3, 3, 6, 7, 0, 4, 2, 2, 4, 6, 1, 3, 5, 3, 7, 5)
    }
}

/** The street lamps of a scene ([SceneDef.Street]): their posts (street.mat, one draw) and the two that light the car. */
internal class Street(private val engine: Engine, assets: AssetManager, private val scene: Scene, val def: SceneDef.Street) {
    private val material = material(engine, assets, "street")
    private val mi = material.createInstance()
    private val mesh: Mesh
    private val lights = IntArray(4) { EntityManager.get().create() }

    init {
        val v = ArrayList<Float>(); val t = ArrayList<Short>()
        fun box(at: Float, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, lit: Boolean) {
            val o = v.size / 5
            // the head's light is its lower face alone: a box of its own
            for (i in 0 until 8) { v += if (i and 1 == 0) x0 else x1; v += if (i and 2 == 0) y0 else y1; v += if (i and 4 == 0) z0 else z1; v += at; v += if (lit) 1f else 0f }
            for (i in FACES) t += (o + i).toShort()
        }
        val n = (REACH / def.spacing).toInt() + 1
        for (side in 0..1) for (i in -n..n) {
            val at = CarLights.start(def, side) + i * def.spacing
            val s = if (side == 0) -1f else 1f
            val z = s * def.side
            val post = z + s * 1.4f
            box(at, -0.06f, 0f, minOf(post - 0.06f, post + 0.06f), 0.06f, def.height + 0.1f, post + 0.06f, false)
            box(at, -0.035f, def.height + 0.05f, minOf(z, post), 0.035f, def.height + 0.12f, maxOf(z, post), false)
            box(at, -0.14f, def.height + 0.02f, z - 0.32f, 0.14f, def.height + 0.13f, z + 0.32f, false)
            box(at, -0.11f, def.height - 0.03f, z - 0.27f, 0.11f, def.height + 0.02f, z + 0.27f, true)
        }
        mesh = Mesh(engine, v.toFloatArray(), 5, t.toShortArray(), mi, Box(0f, def.height / 2, 0f, REACH + def.spacing, def.height, 40f))
        mi.setParameter("post", 0.012f, 0.013f, 0.016f)
        mi.setParameter("light", def.color[0] * HEAD, def.color[1] * HEAD, def.color[2] * HEAD)
        mi.setParameter("spacing", def.spacing)
        posts(true)
        // on the car only: the floor counts them itself, with the car's shadow
        for (e in lights) {
            LightManager.Builder(LightManager.Type.POINT).position(0f, def.height, 0f).color(def.color[0], def.color[1], def.color[2])
                .intensityCandela(def.candela).falloff(def.spacing * 0.62f).castShadows(false)
                .lightChannel(0, false).lightChannel(CarScene.FILL_CHANNEL, true).build(engine, e)
            scene.addEntity(e)
        }
    }

    private var standing = false

    /** The posts and their heads stand along the road; false: only their light (a tunnel's own lamps give it). */
    fun posts(on: Boolean) {
        val show = on && def.posts
        if (show == standing) return
        standing = show
        if (show) scene.addEntity(mesh.entity) else scene.removeEntity(mesh.entity)
    }

    fun road(travel: Float, bend: Float, near: FloatArray) {
        mi.setParameter("travel", travel); mi.setParameter("bend", bend)
        val lm = engine.lightManager
        for ((i, e) in lights.withIndex()) lm.setPosition(lm.getInstance(e), near[i * 2], def.height, near[i * 2 + 1])
    }

    fun destroy() {
        scene.removeEntity(mesh.entity)
        for (e in lights) { scene.removeEntity(e); engine.destroyEntity(e); EntityManager.get().destroy(e) }
        mesh.destroy()
        engine.destroyMaterialInstance(mi); engine.destroyMaterial(material)
    }

    private companion object {
        /** Posts stand this far ahead and behind, m: past it is the fog. */
        const val REACH = 60f
        const val HEAD = 5f
        val FACES = intArrayOf(0, 2, 1, 1, 2, 3, 4, 5, 6, 5, 7, 6, 0, 1, 4, 1, 5, 4, 2, 6, 3, 3, 6, 7, 0, 4, 2, 2, 4, 6, 1, 3, 5, 3, 7, 5)
    }
}
