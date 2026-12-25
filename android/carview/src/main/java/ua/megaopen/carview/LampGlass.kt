package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance

/**
 * The car's glass (lamp.mat). In the lamps' the bulbs that are lit are seen, and in the red plastic their light
 * spreads (the subsurface scattering, a view's own: [SceneRig.apply]) instead of filling it evenly. Two
 * instances serve every lamp node: the headlamps' clear glass and the rear's red; a [pane] is a window.
 */
internal class LampGlass(private val engine: Engine, assets: AssetManager) {
    private val material = material(engine, assets, "lamp")
    val head: MaterialInstance = instance("lamp_head", 0.09f, 0.1f, 0.11f, 0.16f, 0.05f)
    val tail: MaterialInstance = instance("lamp_tail", 0.30f, 0.008f, 0.010f, 0.92f, 0.14f)

    private val bulb = FloatArray(MAX * 4)
    private val light = FloatArray(MAX * 4)

    init {
        tail.setParameter("scatter", 1f)
        show(emptyList())
    }

    private fun instance(name: String, r: Float, g: Float, b: Float, a: Float, roughness: Float) = material.createInstance(name).also {
        it.setParameter("color", r, g, b, a); it.setParameter("roughness", roughness); it.setParameter("emissiveFactor", 0f, 0f, 0f)
        it.setParameter("scatter", 0f); it.setParameter("bulbs", 0)
    }

    /** Glass without a bulb: a window. The caller destroys it. */
    fun pane(m: GltfMaterial): MaterialInstance = instance(m.name, m.color[0], m.color[1], m.color[2], m.color[3], m.roughness)

    /** The lamps that are lit ([CarLights.lit]): each end's glass shows its own. */
    fun show(lit: List<Lit>) {
        bulbs(head, lit.filter { it.x > 0f && it.what != "fogFront" }, HEAD)
        bulbs(tail, lit.filter { it.x < 0f && it.what != "fogRear" }, TAIL)
    }

    private fun bulbs(mi: MaterialInstance, lit: List<Lit>, radius: Float) {
        val l = lit.take(MAX)
        for ((i, b) in l.withIndex()) {
            val o = i * 4
            // the bulb sits behind the glass its glow stands on
            bulb[o] = b.x - b.forward * DEPTH; bulb[o + 1] = b.y; bulb[o + 2] = b.z; bulb[o + 3] = radius
            light[o] = b.r * GAIN; light[o + 1] = b.g * GAIN; light[o + 2] = b.b * GAIN; light[o + 3] = 0f
        }
        mi.setParameter("bulb", MaterialInstance.FloatElement.FLOAT4, bulb, 0, MAX)
        mi.setParameter("light", MaterialInstance.FloatElement.FLOAT4, light, 0, MAX)
        mi.setParameter("bulbs", l.size)
    }

    /** After every renderable that used the instances is gone. */
    fun destroy() {
        engine.destroyMaterialInstance(head); engine.destroyMaterialInstance(tail)
        engine.destroyMaterial(material)
    }

    private companion object {
        const val MAX = 8
        const val DEPTH = 0.05f
        const val HEAD = 0.045f
        const val TAIL = 0.085f
        const val GAIN = 0.8f
    }
}
