package ua.megaopen.carview

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.util.AttributeSet
import android.widget.FrameLayout
import com.google.android.filament.Camera
import com.google.android.filament.EntityManager
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderTarget
import com.google.android.filament.Scene
import com.google.android.filament.View
import com.google.android.filament.Viewport
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Reflect

/**
 * Two graphics side by side, live (docs/design/companion-graphics.md §4): tile A and tile B, one
 * engine, one model in memory, one camera angle. Landscape puts B beside A, portrait under it.
 *
 *     val cmp = CompareView(context)
 *     cmp.car.model = CarModel.load(assets, "cc")      // the car: model, paint, plates as on any FilamentCarView
 *     cmp.a = Resolve.resolve(…, Surface.TILE)          // tile A's graphics
 *     cmp.b = Resolve.resolve(…, Surface.TILE)          // tile B's
 *     cmp.thumb(params) { bitmap -> … }                 // an off-screen picture (Thumbs)
 *
 * Tile A is [car]'s own view. Tile B is a second Filament [Scene] holding the same entities, with
 * its own IBL, lights and backdrop ([SceneRig]) and its own [View] ([Post]: AA, AO, bloom, tone,
 * fog), drawn into the same swap chain. Transforms and material instances are shared, so doors,
 * wheels and paint are the same in both. Per tile, besides: the floor's material (the ground's
 * material instance is swapped to the tile's own while it draws), the mirrored car (a layer bit
 * per view, [CarScene.mirrorOthers]), the clear colour ([SceneRig.clear]) and the camera's
 * projection and exposure; the camera's place is A's (a drag on either half turns both).
 *
 * [GfxParams.backend] is A's (one engine); B's is ignored. The frame cap and TAA's settle frames
 * are the most demanding of the two. Each sun has its own shadow map, so the cost adds up.
 */
class CompareView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    /** The car and tile A: set its model before the view is attached, its paint, lamps and plates at any time. */
    val car = FilamentCarView(context)
    private val tiles = Tiles(context.assets)

    init {
        car.extra = tiles
        addView(car, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Tile A's graphics ([FilamentCarView.gfx]). */
    var a: GfxParams
        get() = car.gfx
        set(v) { car.gfx = v; tiles.mirrors() }

    /** Tile B's graphics; live, no rebuild ([GfxParams.backend] ignored). */
    var b: GfxParams
        get() = tiles.bParams
        set(v) { if (v != tiles.bParams) { tiles.setB(v); car.redraw() } }

    /** Frames drawn in the last second (both tiles are drawn in each frame). */
    var onFps: ((Int) -> Unit)?
        get() = car.onFps
        set(v) { car.onFps = v }

    /**
     * Draws the car with [p] once, off screen, at [Thumbs.W] x [Thumbs.H] px from the default
     * angle, and calls [done] on the main thread with the picture (null: it could not be read).
     * Pictures are drawn one at a time, between the tiles' frames; the jobs wait while the view
     * is detached.
     */
    fun thumb(p: GfxParams, done: (Bitmap?) -> Unit) {
        tiles.thumbs.add(p, done)
        car.redraw()
    }

    /** Drops the pictures not drawn yet (their callbacks are never called). */
    fun cancelThumbs() = tiles.thumbs.cancel()

    /** Pictures waiting or being drawn. */
    val thumbsPending: Int get() = tiles.thumbs.pending
}

/** [CompareView]'s tile B and the thumbnails, hooked into its car's loop. */
internal class Tiles(private val assets: AssetManager) : FilamentCarView.Extra {
    var bParams = GfxParams(scene = "day")
        private set
    val thumbs = Thumbs(assets)
    private var sc: CarScene? = null
    private var b: Tile? = null
    private var w = 0
    private var h = 0
    private val m = DoubleArray(16)

    override val params: List<GfxParams> get() = listOf(bParams)
    override val pending: Boolean get() = b?.pending == true || thumbs.pending > 0

    fun setB(p: GfxParams) {
        bParams = p
        b?.apply(p)
        mirrors()
    }

    /** The mirrored car per view: A's own bit is CarScene's, B's and the thumbnail's are theirs. */
    fun mirrors() {
        val s = sc ?: return
        s.mirrorOthers = (b?.mirrorBits() ?: 0) or thumbs.mirrorBits()
    }

    override fun attach(sc: CarScene) {
        this.sc = sc
        b = Tile(sc, assets, bParams, BIT_B)
        sc.onRoad = { t, k, m, v -> b?.road(t, k, m, v) }
        sc.onLights = { b?.lights(it) }
        sc.onDrive = { b?.drive(it) }
        thumbs.attach(sc) { mirrors() }
        mirrors()
        if (w > 0) resize(sc, w, h)
    }

    override fun detach(sc: CarScene) {
        thumbs.detach()
        b?.destroy()
        b = null
        sc.mirrorOthers = null
        sc.onRoad = null; sc.onLights = null; sc.onDrive = null
        this.sc = null
    }

    override fun resize(sc: CarScene, w: Int, h: Int) {
        this.w = w; this.h = h
        if (w >= h) {
            // landscape: A left, B right
            val aw = w / 2
            sc.resize(aw, h)
            b?.place(aw, 0, w - aw, h)
        } else {
            // portrait: A on top (the viewport's origin is the bottom left), B under it
            val bh = h / 2
            sc.resize(w, h - bh)
            sc.view.viewport = Viewport(0, bh, w, h - bh)
            b?.place(0, 0, w, bh)
        }
    }

    override fun step(sc: CarScene): Boolean {
        var need = false
        if (b?.step() == true) { mirrors(); need = true }
        if (thumbs.step()) need = true
        return need
    }

    override fun render(sc: CarScene) {
        sc.rig.clear()
        sc.rig.reflect()
        sc.renderer.render(sc.view)
        b?.let { t ->
            t.camera.setModelMatrix(sc.camera.getModelMatrix(m))
            t.render()
        }
        thumbs.render()
    }

    override fun still(on: Boolean): Boolean = b?.still(on) == true

    companion object {
        /** Tile B's mirror layer bit (A's is [CarScene.MIRROR_BIT], the thumbnail's [Thumbs.BIT]). */
        const val BIT_B = 4
    }
}

/**
 * One more view of a [CarScene]'s car: its own [Scene] (the same entities; its IBL, lights,
 * backdrop: [SceneRig]), [View] ([Post]), camera, and floor material. [target] null: drawn into
 * the swap chain at [place]'s place; else off screen into it.
 */
internal class Tile(private val sc: CarScene, private val assets: AssetManager, p: GfxParams, private val bit: Int, target: RenderTarget? = null) {
    private val engine = sc.engine
    val scene: Scene = engine.createScene()
    val view: View = engine.createView()
    private val cameraEntity = EntityManager.get().create()
    val camera: Camera = engine.createCamera(cameraEntity)
    private val rig: SceneRig
    val pending: Boolean get() = rig.pending || rig.building
    private val post: Post

    /** The ground's primitives: the car's material instance and this tile's copy of it. */
    private class Floor(val instance: Int, val primitive: Int, val shared: MaterialInstance, val own: MaterialInstance)
    private val floor = ArrayList<Floor>()
    private val eye = FloatArray(3)

    var params: GfxParams = p
        private set
    /** A scene or IBL size asked for and not swapped in yet. */
    var waiting = false
        private set

    init {
        scene.addEntities(sc.shared())
        view.scene = scene
        view.camera = camera
        view.setVisibleLayers(0xff, 1 or CarScene.FLOOR_BIT or bit)
        target?.let { view.renderTarget = it }
        val rm = engine.renderableManager
        val g = sc.ground
        if (g != 0 && rm.hasComponent(g)) {
            val ri = rm.getInstance(g)
            for (i in 0 until rm.getPrimitiveCount(ri)) {
                val mi = rm.getMaterialInstanceAt(ri, i)
                floor += Floor(ri, i, mi, MaterialInstance.duplicate(mi, "ground_tile$bit"))
            }
        }
        rig = SceneRig(engine, scene, view, sc.renderer, assets, SceneRig.scenes(assets)[p.scene])
        post = Post(engine, view, camera, scene, sc.loader, sc.resources, sc.carBox)
        rig.floor(floor.map { it.own }, sc.axles, sc.floor)
        rig.style(sc.roadStyle)
        rig.lights(sc.lit)
        rig.skyline(sc.skyline)
        rig.drive(sc.driving)
        apply(p)
    }

    /** New params: live; a new scene or IBL size is decoded off the thread and swapped in by [step]. */
    fun apply(p: GfxParams) {
        params = p
        rig.want(SceneRig.scenes(assets)[p.scene], p.ibl.px)
        rig.apply(p)
        waiting = rig.def.id != p.scene || rig.px != p.ibl.px
        post.apply(p, rig.def)
    }

    /** A scene asked for swapped in, or one that moves by itself: true (a frame is needed). */
    fun step(): Boolean {
        if (!rig.poll()) return rig.alive
        waiting = rig.def.id != params.scene || rig.px != params.ibl.px
        post.relight()
        post.apply(params, rig.def)
        return true
    }

    fun road(travel: Float, bend: Float, marks: Float, speed: Float) = rig.road(travel, bend, marks, speed)
    fun lights(l: List<Lit>) = rig.lights(l)
    fun drive(on: Boolean) = rig.drive(on)

    /** This tile's bit when its params and scene show the floor's reflection, else 0. */
    fun mirrorBits(): Int = if (params.reflect == Reflect.FLOOR && rig.def.floor.mirror) bit else 0

    /** [Post.still]: the adaptive AA's SSAA frame. */
    fun still(on: Boolean): Boolean = post.still(on)

    /** The tile's place in the swap chain (px, origin bottom left), its projection and backdrop. */
    fun place(x: Int, y: Int, w: Int, h: Int) {
        view.viewport = Viewport(x, y, w, h)
        val aspect = CarScene.project(camera, w, h)
        rig.tall(aspect < Motion.TALL_ASPECT)
    }

    /** Draws the view (between the renderer's beginFrame and endFrame) with its own floor and clear colour. */
    fun render() {
        val rm = engine.renderableManager
        for (f in floor) rm.setMaterialInstanceAt(f.instance, f.primitive, f.own)
        rig.clear()
        camera.getPosition(eye)
        rig.eye(eye[0], eye[1], eye[2])
        rig.reflect()
        sc.renderer.render(view)
        for (f in floor) rm.setMaterialInstanceAt(f.instance, f.primitive, f.shared)
    }

    /** Before the car's scene is destroyed (the blob is its loader's asset, the floor copies its material's). */
    fun destroy() {
        post.destroy()
        rig.destroy()
        scene.removeEntities(sc.shared())
        val rm = engine.renderableManager
        for (f in floor) { rm.setMaterialInstanceAt(f.instance, f.primitive, f.shared); engine.destroyMaterialInstance(f.own) }
        floor.clear()
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
    }
}
