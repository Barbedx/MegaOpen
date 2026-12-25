package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.VertexBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

/** The falling rain of a scene with `rain` > 0, or its [snow] (rain.mat moves the drops by the clock): one draw call. */
internal class Rain(private val engine: Engine, assets: AssetManager, private val scene: Scene, amount: Float, private val snow: Boolean = false) {
    private val material = material(engine, assets, "rain")
    private val instance = material.createInstance()
    private val entity = EntityManager.get().create()
    private val vb: VertexBuffer
    private val ib: IndexBuffer

    init {
        val n = (MAX * amount.coerceIn(0f, 1f)).toInt().coerceAtLeast(1)
        val rnd = Random(7)
        // a corner (x, y, z) and the drop's seed (4), the same for its four corners
        val v = ByteBuffer.allocateDirect(n * 4 * STRIDE).order(ByteOrder.nativeOrder())
        val i = ByteBuffer.allocateDirect(n * 6 * 2).order(ByteOrder.nativeOrder())
        for (d in 0 until n) {
            val seed = FloatArray(4) { rnd.nextFloat() }
            for (c in 0 until 4) {
                v.putFloat(if (c and 1 == 0) -1f else 1f).putFloat(if (c < 2) 0f else 1f).putFloat(0f)
                for (s in seed) v.putFloat(s)
            }
            for (k in intArrayOf(0, 1, 2, 2, 1, 3)) i.putShort((d * 4 + k).toShort())
        }
        v.flip(); i.flip()
        vb = VertexBuffer.Builder().vertexCount(n * 4).bufferCount(1)
            .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, STRIDE)
            .attribute(VertexBuffer.VertexAttribute.CUSTOM0, 0, VertexBuffer.AttributeType.FLOAT4, 12, STRIDE)
            .build(engine)
        vb.setBufferAt(engine, 0, v)
        ib = IndexBuffer.Builder().indexCount(n * 6).bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
        ib.setBuffer(engine, i)
        instance.setParameter("snow", if (snow) 1f else 0f)
        if (snow) instance.setParameter("color", 0.75f, 0.8f, 0.9f) else instance.setParameter("color", 0.16f, 0.18f, 0.24f)
        lean(0f)
        RenderableManager.Builder(1)
            .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib).material(0, instance)
            .boundingBox(Box(0f, 3.5f, 0f, 16f, 4.5f, 10f)).culling(false)
            .castShadows(false).receiveShadows(false).build(engine, entity)
        scene.addEntity(entity)
    }

    /** The drops fall back at [speed] m/s of the car; 9 m/s is a drop's own, 2 a flake's. */
    fun lean(speed: Float) = instance.setParameter("lean", (-speed / (if (snow) 2f else 9f)).coerceIn(-1.2f, 1.2f))

    fun destroy() {
        scene.removeEntity(entity)
        engine.destroyEntity(entity); EntityManager.get().destroy(entity)
        engine.destroyVertexBuffer(vb); engine.destroyIndexBuffer(ib)
        engine.destroyMaterialInstance(instance); engine.destroyMaterial(material)
    }

    private companion object {
        const val MAX = 900
        const val STRIDE = 28
    }
}
