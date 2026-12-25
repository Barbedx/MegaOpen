package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Engine
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import ua.megaopen.carview.gfx.FloorKind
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
    private val s: TextureSampler
    val instance: MaterialInstance

    init {
        val tile = tile.get()
        val px = ByteBuffer.allocateDirect(tile.size).put(tile).also { it.flip() }
        noise = Texture.Builder().width(PX).height(PX).levels(LEVELS).sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.RGBA8)
            .usage(Texture.Usage.DEFAULT or Texture.Usage.GEN_MIPMAPPABLE).build(engine)
        noise.setImage(engine, 0, Texture.PixelBufferDescriptor(px, Texture.Format.RGBA, Texture.Type.UBYTE))
        noise.generateMipmaps(engine)
        s = TextureSampler(TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.REPEAT)
        s.anisotropy = 4f
        instance = material.createInstance("ground")
        instance.setParameter("noise", noise, s)
        plain(instance); noCity(instance)
        water(instance, FloatArray(3), 0f)
        move(instance, 0f, 0f, 0f, 0f)
        under(instance, 1.4f to -1.3f)
        lights(instance, CarLights.Road(), false)
        marks(instance, CarModel.roadStyle(null))
    }

    /**
     * [mi] (the [instance] or a duplicate) without [Planar]'s picture. A sampler must have a texture, and one
     * that lives: a destroyed picture still named here ends the process at the next frame.
     */
    fun plain(mi: MaterialInstance) { mi.setParameter("reflection", noise, s); mi.setParameter("planar", 0f) }

    /** [mi] without the map's streets; their picture must be a texture that lives, as [plain]'s. */
    fun noCity(mi: MaterialInstance) { mi.setParameter("cityMap", noise, s); mi.setParameter("city", 0f); mi.setParameter("cityAt", 0f, 0f, 0f, 0f) }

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

        fun show(mi: MaterialInstance, k: FloorKind, l: FloorLook) {
            val color = k.color; val g = k.grid
            mi.setParameter("grid", g?.get(0) ?: 0f, g?.get(1) ?: 0f, g?.get(2) ?: 0f)
            mi.setParameter("color", color[0], color[1], color[2])
            mi.setParameter("alpha", l.alpha); mi.setParameter("roughness", l.roughness)
            mi.setParameter("dryAlpha", l.dryAlpha); mi.setParameter("dryRoughness", l.dryRoughness)
            mi.setParameter("detail", l.detail.toFloat())
            mi.setParameter("grain", l.grain); mi.setParameter("bump", l.bump); mi.setParameter("roughVary", l.roughVary)
            mi.setParameter("puddles", l.puddles); mi.setParameter("ripples", l.ripples)
        }

        /** The water beside the road: the [color] of the light it throws, the z where it begins (0: none). */
        fun water(mi: MaterialInstance, color: FloatArray, shore: Float) {
            mi.setParameter("caustics", color[0], color[1], color[2]); mi.setParameter("shore", shore)
        }

        /** The lamps on the road; [streaks]: and in its wet. */
        fun lights(mi: MaterialInstance, r: CarLights.Road, streaks: Boolean) {
            mi.setParameter("lamps", r.count)
            mi.setParameter("lampAt", MaterialInstance.FloatElement.FLOAT4, r.at, 0, CarLights.MAX)
            mi.setParameter("lampColor", MaterialInstance.FloatElement.FLOAT4, r.color, 0, CarLights.MAX)
            mi.setParameter("streaks", if (streaks) 1f else 0f)
        }

        /** The shade under the car: its front and rear axles' x, m. */
        fun under(mi: MaterialInstance, axles: Pair<Float, Float>) = mi.setParameter("under", 1f, axles.first, axles.second, WHEEL_Z)

        /** The painted marks as the road's style has them: our lane's dashes, the edges (or our lane's solid sides). */
        fun marks(mi: MaterialInstance, s: CarModel.RoadStyle) {
            val c = CarModel.lineColor
            mi.setParameter("marks", if (s.dashes) 1f else 0f, if (s.edges) 1f else 0f, if (s.lanes) Motion.LANE_HALF else EDGE_Z, HALF_MARK * s.width)
            mi.setParameter("markColor", c[0] * s.brightness, c[1] * s.brightness, c[2] * s.brightness)
        }

        /** The road's edges, half a mark's width, the tyres' middle: m. */
        private const val EDGE_Z = 5.25f
        private const val HALF_MARK = 0.07f
        private const val WHEEL_Z = 0.73f

        /**
         * [travel] metres along the road (the noise and the marks repeat every 64 m), [bend] as [Motion.curvature];
         * [marks] the painted marks' own travel, [rush] 0…1: too fast for the eye to hold the stones.
         */
        fun move(mi: MaterialInstance, travel: Float, bend: Float, marks: Float, rush: Float) {
            mi.setParameter("travel", travel); mi.setParameter("bend", bend)
            mi.setParameter("markTravel", marks); mi.setParameter("rush", rush)
        }
    }
}
