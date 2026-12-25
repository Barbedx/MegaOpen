package ua.megaopen.carview

import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderTarget
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.View
import com.google.android.filament.Viewport

/**
 * The floor's reflection as a picture: the scene seen from under the floor, at half the size of [main]'s
 * window, that ground.mat bends by its slope and blurs by its roughness (the picture's mips). The eye below
 * looks the same way up as the real one, so the picture is upside down (the material turns it) and no
 * triangle changes its side. Without shadows and post-processing: it is seen through water.
 */
internal class Planar(private val engine: Engine, private val renderer: Renderer, scene: Scene, private val main: View) {
    private val entity = EntityManager.get().create()
    private val camera = engine.createCamera(entity)
    private val view = engine.createView().also {
        it.scene = scene; it.camera = camera
        it.setPostProcessingEnabled(false); it.setShadowingEnabled(false)
        it.setVisibleLayers(0xff, 1)
    }
    private var color: Texture? = null
    /** The picture before a change of size: the floor's material names it until the next beginFrame. */
    private var old: Texture? = null
    private var depth: Texture? = null
    private var target: RenderTarget? = null
    private var w = 0
    private var h = 0
    private val sampler = TextureSampler(TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.CLAMP_TO_EDGE)
    private val m = DoubleArray(16)
    private val p = DoubleArray(16)
    private val c = DoubleArray(16)
    private val g = FloatArray(4)

    /** Draws the picture for [main]'s camera and hands it to the [floor]. Between beginFrame and endFrame, before [main]. */
    fun draw(floor: List<MaterialInstance>) {
        old?.let { engine.destroyTexture(it) }; old = null
        val v = main.viewport
        if (!size((v.width / 2).coerceAtLeast(16), (v.height / 2).coerceAtLeast(16))) return
        val from = main.camera ?: return
        from.getModelMatrix(m)
        m[13] = -m[13]; m[9] = -m[9]
        turned(from.getProjectionMatrix(p)); turned(from.getCullingProjectionMatrix(c))
        camera.lookAt(m[12], m[13], m[14], m[12] - m[8], m[13] - m[9], m[14] - m[10], 0.0, 1.0, 0.0)
        camera.setCustomProjection(p, c, from.near.toDouble(), from.cullingFar.toDouble())
        camera.setExposure(from.aperture, from.shutterSpeed, from.sensitivity)
        for (i in 0..2) view.setMaterialGlobal(i, main.getMaterialGlobal(i, g))
        view.fogOptions = main.fogOptions
        renderer.render(view)
        val t = color ?: return
        t.generateMipmaps(engine)
        for (mi in floor) { mi.setParameter("reflection", t, sampler); mi.setParameter("planar", 1f) }
    }

    /** The textures at [w] x [h]; false: this GPU cannot draw them. */
    private fun size(w: Int, h: Int): Boolean {
        if (w == this.w && h == this.h) return target != null
        free()
        this.w = w; this.h = h
        val f = Texture.InternalFormat.R11F_G11F_B10F
        if (!Texture.isTextureFormatMipmappable(engine, f)) return false
        val levels = (32 - Integer.numberOfLeadingZeros(minOf(w, h))).coerceAtMost(LEVELS)
        val c = Texture.Builder().width(w).height(h).levels(levels).sampler(Texture.Sampler.SAMPLER_2D).format(f)
            .usage(Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE or Texture.Usage.GEN_MIPMAPPABLE).build(engine)
        val d = Texture.Builder().width(w).height(h).levels(1).sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.DEPTH24).usage(Texture.Usage.DEPTH_ATTACHMENT).build(engine)
        color = c; depth = d
        target = RenderTarget.Builder().texture(RenderTarget.AttachmentPoint.COLOR, c)
            .texture(RenderTarget.AttachmentPoint.DEPTH, d).build(engine)
        view.renderTarget = target
        view.viewport = Viewport(0, 0, w, h)
        return true
    }

    private fun free() {
        view.renderTarget = null
        target?.let { engine.destroyRenderTarget(it) }
        old = color
        depth?.let { engine.destroyTexture(it) }
        target = null; color = null; depth = null
    }

    /** A frame after the floor has another picture ([Ground.plain]): Filament writes a material's textures in beginFrame. */
    fun destroy() {
        old?.let { engine.destroyTexture(it) }
        free()
        old?.let { engine.destroyTexture(it) }
        engine.destroyView(view)
        engine.destroyCameraComponent(entity)
        EntityManager.get().destroy(entity)
    }

    companion object {
        private const val LEVELS = 6

        /**
         * The projection [p] (column major) for a picture that is upside down: F P F with F = diag(1, -1, 1, 1),
         * the window's shift up or down turned. In place.
         */
        fun turned(p: DoubleArray) {
            for (i in intArrayOf(1, 4, 6, 7, 9, 13)) p[i] = -p[i]
        }
    }
}
