package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Colors
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Scene
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentInstance
import com.google.android.filament.gltfio.ResourceLoader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The race's other cars: the CC with the fewest triangles, one paint each, the side lights on. Placed round our car, which stays at 0. */
internal class Rivals(private val engine: Engine, private val loader: AssetLoader, resources: ResourceLoader, private val scene: Scene, assets: AssetManager, count: Int) {
    private val model = CarModel.load(assets, "cc")
    private val glb = assets.open(FILE).use { it.readBytes() }.let { b -> ByteBuffer.allocateDirect(b.size).order(ByteOrder.nativeOrder()).put(b).also { it.flip() } }
    private val asset: com.google.android.filament.gltfio.FilamentAsset
    private val cars: List<Body>
    private val kit: CarBody
    private val paints = ArrayList<MaterialInstance>()
    private class Wheel(val entity: Int, val base: FloatArray, val front: Boolean)
    private val wheels: List<List<Wheel>>
    private val spin = FloatArray(count)
    private val m = FloatArray(16)
    private val turned = FloatArray(16)

    init {
        val made = arrayOfNulls<FilamentInstance>(count)
        asset = loader.createInstancedAsset(glb, made) ?: throw IllegalStateException("cannot load $FILE")
        kit = CarBody(engine, assets, GltfMaterial.read(glb), model.paint)
        resources.loadResources(asset); asset.releaseSourceData()
        cars = made.map { Body(asset, it!!) }
        kit.wear(cars)
        val rm = engine.renderableManager; val tm = engine.transformManager
        for ((i, car) in cars.withIndex()) {
            for (e in car.entities) if (rm.hasComponent(e)) { val ri = rm.getInstance(e); rm.setCastShadows(ri, true); rm.setLightChannel(ri, CarScene.FILL_CHANNEL, true) }
            val c = COLOURS[i % COLOURS.size]
            var own: MaterialInstance? = null
            for ((n, e) in car.nodes()) if (n.substringAfter('|', "") == model.paint && rm.hasComponent(e)) {
                val ri = rm.getInstance(e)
                val mi = own ?: MaterialInstance.duplicate(rm.getMaterialInstanceAt(ri, 0), "rival$i").also {
                    own = it; paints += it
                    it.setParameter("baseColorFactor", Colors.RgbaType.LINEAR, c[0], c[1], c[2], 1f)
                    it.setParameter("metallicFactor", 0.45f); it.setParameter("roughnessFactor", 0.28f)
                }
                rm.setMaterialInstanceAt(ri, 0, mi)
            }
        }
        // one glass for all of them: lit once
        for (g in model.glow) if (g.what == "position") cars[0].node(g.node).takeIf { it != 0 && rm.hasComponent(it) }?.let { e ->
            val c = if (g.tint == 'r') CarModel.light.red else CarModel.light.tint(LampTint.COLD)
            rm.getMaterialInstanceAt(rm.getInstance(e), 0).setParameter("emissiveFactor", c[0] * g.level, c[1] * g.level, c[2] * g.level)
        }
        wheels = cars.map { car -> model.wheels.mapIndexedNotNull { i, n -> car.node(n).takeIf { it != 0 }?.let { Wheel(it, tm.getTransform(tm.getInstance(it), FloatArray(16)), i < 2) } } }
        scene.addEntities(asset.entities)
    }

    /** [others] as seen from [me]: x ahead, z to the right. */
    fun place(me: Pose, others: List<Pose>, dt: Float) {
        val tm = engine.transformManager
        val h = me.heading * RAD; val s = sin(h); val c = cos(h)
        for ((i, car) in cars.withIndex()) {
            val o = others.getOrNull(i) ?: continue
            val e = o.east - me.east; val so = o.south - me.south
            val a = o.heading * RAD - h
            m.fill(0f)
            m[0] = cos(a); m[2] = sin(a); m[5] = 1f; m[8] = -sin(a); m[10] = cos(a); m[15] = 1f
            m[12] = s * e - c * so; m[14] = c * e + s * so
            tm.setTransform(tm.getInstance(car.root), m)
            spin[i] = (spin[i] - Motion.spinStep(o.speed * dt / model.wheelRadius)) % (2 * PI.toFloat())
            Motion.wheelInto(m, 0f, spin[i])
            for (w in wheels[i]) { Motion.mulInto(turned, w.base, m); tm.setTransform(tm.getInstance(w.entity), turned) }
        }
    }

    fun destroy() {
        scene.removeEntities(asset.entities)
        loader.destroyAsset(asset)
        for (p in paints) engine.destroyMaterialInstance(p)
        kit.destroy()
    }

    private companion object {
        const val FILE = "carview/megane_cc_l2.glb"
        const val RAD = PI.toFloat() / 180f
        /** Red, blue, yellow; linear. */
        val COLOURS = arrayOf(floatArrayOf(0.55f, 0.02f, 0.02f), floatArrayOf(0.02f, 0.10f, 0.45f), floatArrayOf(0.70f, 0.38f, 0.02f))
    }
}
