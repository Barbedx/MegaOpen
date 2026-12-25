package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Colors
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One of the model's two cars: the car itself or the one upside down under the floor. Same geometry, own nodes. */
internal class Body(asset: FilamentAsset, instance: FilamentInstance) {
    val root = instance.root
    val entities: IntArray = instance.entities
    private val names = HashMap<String, Int>()
    init { for (e in entities) asset.getName(e)?.let { names.putIfAbsent(it, e) } }

    /** The node named [name], or 0. */
    fun node(name: String): Int = names[name] ?: 0
    fun nodes(): Set<Map.Entry<String, Int>> = names.entries
}

/** A glTF material's numbers, as the exporter wrote them. */
internal class GltfMaterial(val name: String, val color: FloatArray, val metallic: Float, val roughness: Float,
                            val coat: Float, val coatRoughness: Float, val blend: Boolean, val textured: Boolean) {
    /** The part after "|": what it is, whichever lamp it is of. */
    val kind: String get() = name.substringAfterLast('|')

    companion object {
        /** Every material of a .glb by its name. Pure. */
        fun read(glb: ByteBuffer): Map<String, GltfMaterial> {
            val b = glb.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val text = ByteArray(b.getInt(12))
            b.position(20); b.get(text)
            val a = JSONObject(String(text, Charsets.UTF_8)).optJSONArray("materials") ?: return emptyMap()
            return (0 until a.length()).map { a.getJSONObject(it) }.map { m ->
                val p = m.optJSONObject("pbrMetallicRoughness") ?: JSONObject()
                val c = p.optJSONArray("baseColorFactor")
                val coat = m.optJSONObject("extensions")?.optJSONObject("KHR_materials_clearcoat")
                GltfMaterial(m.optString("name"), FloatArray(4) { c?.getDouble(it)?.toFloat() ?: 1f },
                    p.optDouble("metallicFactor", 1.0).toFloat(), p.optDouble("roughnessFactor", 1.0).toFloat(),
                    coat?.optDouble("clearcoatFactor", 0.0)?.toFloat() ?: 0f, coat?.optDouble("clearcoatRoughnessFactor", 0.0)?.toFloat() ?: 0f,
                    m.optString("alphaMode") == "BLEND", p.has("baseColorTexture"))
            }.associateBy { it.name }
        }
    }
}

/**
 * The car's materials, our own (car.mat, lamp.mat) in place of the loader's: one instance a glTF material,
 * for both [Body]s. Materials with a picture (the plates) stay the loader's.
 */
internal class CarBody(private val engine: Engine, assets: AssetManager, from: Map<String, GltfMaterial>, paint: String) {
    private val opaque = material(engine, assets, "car")
    val glass = LampGlass(engine, assets)
    private val made = HashMap<String, MaterialInstance>()

    init {
        for ((name, m) in from) if (!m.textured) made[name] = if (m.blend) glass.pane(m) else opaque.createInstance(name).apply {
            setParameter("baseColorFactor", Colors.RgbaType.LINEAR, m.color[0], m.color[1], m.color[2], 1f)
            setParameter("metallicFactor", m.metallic); setParameter("roughnessFactor", m.roughness)
            setParameter("clearCoatFactor", m.coat); setParameter("clearCoatRoughnessFactor", m.coatRoughness)
            setParameter("emissiveFactor", 0f, 0f, 0f)
            setParameter("paint", if (m.kind == paint) 1f else 0f)
        }
    }

    /** Dresses the model's nodes in them. */
    fun wear(bodies: List<Body>) {
        val rm = engine.renderableManager
        for (b in bodies) for (e in b.entities) if (rm.hasComponent(e)) {
            val ri = rm.getInstance(e)
            for (p in 0 until rm.getPrimitiveCount(ri)) made[rm.getMaterialInstanceAt(ri, p).name]?.let { rm.setMaterialInstanceAt(ri, p, it) }
        }
    }

    /** After every renderable that used the instances is gone. */
    fun destroy() {
        for (mi in made.values) engine.destroyMaterialInstance(mi)
        engine.destroyMaterial(opaque)
        glass.destroy()
    }
}
