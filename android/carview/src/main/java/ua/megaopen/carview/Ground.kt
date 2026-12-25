package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Engine
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import ua.megaopen.carview.gfx.FloorLook
import ua.megaopen.carview.gfx.NoiseTile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask

/** One of the car view's own materials (android/carview/materials, built by tools/carview_matc.py). */
internal fun material(engine: Engine, assets: AssetManager, name: String): Material {
    val b = assets.open("carview/mat/$name.filamat").use { it.readBytes() }
    val buf = ByteBuffer.allocateDirect(b.size).order(ByteOrder.nativeOrder()).put(b).also { it.flip() }
    return Material.Builder().payload(buf, b.size).build(engine)
}

/**
 * The floor's material (ground.mat) with its noise texture: one a car view; compare tiles draw duplicates
 * of [instance]. [show] sets a scene's floor under a view's params, [move] the road's travel.
 */
internal class Ground(private val engine: Engine, assets: AssetManager) {
    private val material = material(engine, assets, "ground")
    private val noise: Texture
    val instance: MaterialInstance

    init {
        val tile = tile.get()
        val px = ByteBuffer.allocateDirect(tile.size).put(tile).also { it.flip() }
        noise = Texture.Builder().width(PX).height(PX).levels(LEVELS).sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.RGBA8)
            .usage(Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE).build(engine)
        noise.setImage(engine, 0, Texture.PixelBufferDescriptor(px, Texture.Format.RGBA, Texture.Type.UBYTE))
        noise.generateMipmaps(engine)
        val s = TextureSampler(TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.REPEAT)
        s.anisotropy = 4f
        instance = material.createInstance("ground")
        instance.setParameter("noise", noise, s)
        move(instance, 0f, 0f)
    }

    /** After every renderable and every duplicate that used the material is gone. */
    fun destroy() {
        engine.destroyMaterialInstance(instance)
        engine.destroyMaterial(material)
        engine.destroyTexture(noise)
    }

    companion object {
        private const val PX = 256
        private const val LEVELS = 9
        /** Counted once a process, off the thread: on a cold start (interpreted code) it takes longer than a frame may. */
        private val tile = FutureTask { NoiseTile.make(PX) }

        /** Start counting the texture early, beside the model's loading; more calls are free. */
        fun prepare() = Thread(tile, "carview-noise").start()

        fun show(mi: MaterialInstance, color: FloatArray, l: FloorLook) {
            mi.setParameter("color", color[0], color[1], color[2])
            mi.setParameter("alpha", l.alpha); mi.setParameter("roughness", l.roughness)
            mi.setParameter("dryAlpha", l.dryAlpha); mi.setParameter("dryRoughness", l.dryRoughness)
            mi.setParameter("detail", l.detail.toFloat())
            mi.setParameter("grain", l.grain); mi.setParameter("bump", l.bump); mi.setParameter("roughVary", l.roughVary)
            mi.setParameter("puddles", l.puddles); mi.setParameter("ripples", l.ripples)
        }

        /** [travel] metres along the road (wraps with the marks, every 64 m), [bend] as [Motion.mark]'s k. */
        fun move(mi: MaterialInstance, travel: Float, bend: Float) {
            mi.setParameter("travel", travel); mi.setParameter("bend", bend)
        }
    }
}
