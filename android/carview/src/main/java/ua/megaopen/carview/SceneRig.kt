package ua.megaopen.carview

import android.content.res.AssetManager
import android.os.SystemClock
import android.util.Log
import com.google.android.filament.Colors
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Skybox
import com.google.android.filament.Texture
import com.google.android.filament.View
import ua.megaopen.carview.gfx.Fog
import ua.megaopen.carview.gfx.SceneDef
import ua.megaopen.carview.gfx.Scenes
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * A lighting scene in Filament (docs/design/companion-graphics.md §2.3, §6): the IBL, the key
 * and fill lights, the backdrop (a clear colour, a gradient or the blurred sky), the floor's look
 * and the fog, from a [SceneDef] of scenes.json.
 *
 * A scene change ([want]) never rebuilds the model and never stalls a frame for the decode: the
 * panorama is decoded and turned into cube faces on a worker thread ([Env.prepare]); [poll], called
 * each frame on Filament's thread, takes the result, filters it into the reflection cube and swaps
 * everything at once. Until then the old scene keeps drawing (no black frame). The first scene is
 * built synchronously, so the first frame is lit.
 *
 * The car's own lights (headlamp beams) and the road are CarScene's, not the rig's; the floor is
 * the road's ground, whose material CarScene hands over ([floor]).
 */
internal class SceneRig(
    private val engine: Engine,
    private val scene: Scene,
    private val view: View,
    private val renderer: Renderer,
    private val assets: AssetManager,
    first: SceneDef,
) {
    /** The scene drawn now (the one asked for may still be decoding). */
    var def: SceneDef = first
        private set
    /** The reflection cube's size drawn now, px; 0 until the first build. */
    var px = 0
        private set

    private val key = EntityManager.get().create()
    private val fill = EntityManager.get().create()
    private var ibl: IndirectLight? = null
    private var envTexture: Texture? = null
    private var sky: Skybox? = null
    private var skyTexture: Texture? = null
    private var floorMis: List<MaterialInstance> = emptyList()

    private var tall = false
    private var carOnly = false
    private var fogScale = 1f

    /** What was asked last: the scene and the cube size. */
    private var wantId = ""
    private var wantPx = 0
    private var generation = 0
    /** From queuing a decode until [poll] takes its result or [want] cancels it. */
    internal var pending = false
        private set
    private val ready = AtomicReference<Ready?>(null)

    private class Ready(val gen: Int, val def: SceneDef, val px: Int, val data: Env.Data?, val error: Throwable?, val t0: Long)

    /**
     * Draw [d] with a reflection cube of [size] px (GfxParams.ibl). The first call builds at once;
     * later ones decode on the worker and swap in [poll]. Asking again for what is drawn or
     * already coming is free.
     */
    fun want(d: SceneDef, size: Int) {
        if (d.id == wantId && size == wantPx) return
        wantId = d.id; wantPx = size
        val gen = ++generation
        val t0 = SystemClock.elapsedRealtime()
        if (ibl == null) { swap(Ready(gen, d, size, prepare(d, size), null, t0)); return }
        if (d.id == def.id && size == px) { pending = false; ready.set(null); return }   // back to what is drawn
        pending = true
        worker.execute {
            val r = try { Ready(gen, d, size, prepare(d, size), null, t0) } catch (e: Throwable) { Ready(gen, d, size, null, e, t0) }
            ready.set(r)
        }
    }

    /** The scene asked for, if it is ready, swapped in; true then (a frame is needed). Filament's thread. */
    fun poll(): Boolean {
        // nothing asked before the first frame: the default size (a failed first build is not retried each frame)
        if (ibl == null) { if (wantId.isEmpty()) want(def, 512); return ibl != null }
        val r = ready.getAndSet(null) ?: return false
        if (r.gen != generation) return false
        pending = false
        if (r.error != null) {
            Log.w(TAG, "scene ${r.def.id}: ${r.error}; keeping ${def.id}")
            wantId = def.id; wantPx = px
            return false
        }
        swap(r)
        return true
    }

    /** CPU half: the panorama's faces, SH and sky; null for a KTX scene (loaded whole in [swap]). */
    private fun prepare(d: SceneDef, size: Int): Env.Data? {
        val hdr = d.ibl.hdr ?: return null
        return Env.prepare(assets, hdr, size, d.ibl.rotation, if (d.background.mode == "sky") d.background.blur else null)
    }

    private fun swap(r: Ready) {
        val d = r.def
        val t1 = SystemClock.elapsedRealtime()
        val (light, tex) = if (r.data != null) Env.upload(engine, r.data, d.ibl.intensity)
            else Env.buildKtx(engine, assets, d.ibl.ktx ?: error("scene ${d.id}: no ibl"), d.ibl.intensity)
        val newSky = r.data?.sky?.let { Env.cube(engine, it, r.data.skySize) }
        val t2 = SystemClock.elapsedRealtime()

        val oldIbl = ibl; val oldTex = envTexture; val oldSkyTex = skyTexture
        ibl = light; envTexture = tex
        skyTexture = newSky
        def = d; px = if (r.data != null) r.px else tex.getWidth(0)
        scene.indirectLight = light
        lights()
        applyFloor()
        applyBackdrop()
        applyFog()
        oldIbl?.let { engine.destroyIndirectLight(it) }
        oldTex?.let { engine.destroyTexture(it) }
        oldSkyTex?.let { engine.destroyTexture(it) }
        val now = SystemClock.elapsedRealtime()
        Log.i(TAG, "scene ${d.id} ${px}px: " + (r.data?.let { "decode ${it.decodeMs} ms, cube+sh ${it.cubeMs} ms, " } ?: "ktx, ") +
            "filter ${t2 - t1} ms, asked→drawn ${now - r.t0} ms")
    }

    private fun lights() {
        light(key, def.sun)
        val f = def.fill
        if (f != null) light(fill, f) else { scene.removeEntity(fill); engine.lightManager.destroy(fill) }
    }

    private fun light(e: Int, l: SceneDef.LightDef) {
        engine.lightManager.destroy(e)
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(l.color[0], l.color[1], l.color[2]).intensity(l.intensity).direction(l.dir[0], l.dir[1], l.dir[2])
            .castShadows(l.shadow).build(engine, e)
        scene.addEntity(e)
    }

    /** The road's ground material (road.glb "ground"): the scene's floor kind sets its colour, see-through and roughness. */
    fun floor(mis: List<MaterialInstance>) {
        floorMis = mis
        if (ibl != null) applyFloor()
    }

    private fun applyFloor() {
        val k = FLOORS[def.floor.kind] ?: FLOORS.getValue("road")
        // not mirrored: an opaque floor, the sky's lower half must not show through
        val alpha = if (def.floor.mirror) k[3] else 1f
        val rough = def.floor.roughness ?: k[4]
        for (mi in floorMis) {
            mi.setParameter("baseColorFactor", Colors.RgbaType.LINEAR, k[0], k[1], k[2], alpha)
            mi.setParameter("roughnessFactor", rough)
        }
    }

    /** A tall slot gets the scene's lighter backdrop: a red car does not melt into a black one. */
    fun tall(on: Boolean) {
        if (on == tall) return
        tall = on
        if (ibl != null) applyBackdrop()
    }

    /** Only the car (the door popup): a transparent backdrop, no sky and no fog. */
    fun carOnly(on: Boolean) {
        carOnly = on
        if (ibl != null) { applyBackdrop(); applyFog() }
    }

    /** The road style's fog ([CarModel.RoadStyle.fog]): a share of the scene's density. */
    fun fogScale(f: Float) {
        fogScale = f
        view.fogOptions = view.fogOptions.apply { density = def.fog.density * f }
    }

    private var fogOn = true

    /** GfxParams.fog: off draws no fog whatever the scene says. */
    fun fog(f: Fog) {
        val on = f != Fog.OFF
        if (on == fogOn) return
        fogOn = on
        if (ibl != null) applyFog()
    }

    /** The colour at the horizon: the fog's (and the clear colour's, behind the sky). */
    private fun horizon(): FloatArray {
        val b = def.background
        return if (b.mode == "gradient") b.horizon else if (tall) b.tall else b.color
    }

    private fun applyFog() {
        val f = def.fog
        view.fogOptions = View.FogOptions().apply {
            enabled = f.on && fogOn && !carOnly; distance = f.distance; density = f.density * fogScale
            heightFalloff = f.heightFalloff; maximumOpacity = f.maxOpacity
            color = horizon()
            fogColorFromIbl = def.background.mode == "sky"
        }
    }

    /**
     * "color": the clear colour (`tall` in a tall slot). "gradient": [SceneDef.Background.color]
     * straight up to `horizon` (`tall` when the scene names none); a tall slot lifts the top halfway to `tall`. "sky": the
     * panorama's sky cube, blurred by `blur`. Skies are lit by the IBL's intensity (Filament), so
     * the gradient's colours are divided by it to land as written.
     */
    private fun applyBackdrop() {
        val b = def.background
        clear()
        scene.skybox = null
        sky?.let { engine.destroySkybox(it) }
        sky = null
        if (b.mode == "gradient") {
            skyTexture?.let { engine.destroyTexture(it) }
            val top = if (tall) FloatArray(3) { (b.color[it] + b.tall[it]) / 2 } else b.color
            val k = 1f / def.ibl.intensity.coerceAtLeast(1e-4f)
            skyTexture = Env.cube(engine, Env.buffer(Panorama.gradientFaces(GRADIENT_PX,
                FloatArray(3) { top[it] * k }, FloatArray(3) { b.horizon[it] * k })), GRADIENT_PX)
        }
        val t = skyTexture
        if (!carOnly && t != null && (b.mode == "sky" || b.mode == "gradient")) {
            sky = Skybox.Builder().environment(t).build(engine).also { scene.skybox = it }
        }
    }

    /**
     * The renderer's clear colour for this rig's view (the backdrop behind a scene without a sky).
     * The renderer is shared by every view of an engine: CompareView sets each tile's again before
     * that tile draws.
     */
    fun clear() {
        val c = horizon()
        renderer.clearOptions = Renderer.ClearOptions().apply {
            clearColor = doubleArrayOf(c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), if (carOnly) 0.0 else 1.0); clear = true
        }
    }

    fun destroy() {
        scene.indirectLight = null
        scene.skybox = null
        sky?.let { engine.destroySkybox(it) }
        ibl?.let { engine.destroyIndirectLight(it) }
        envTexture?.let { engine.destroyTexture(it) }
        skyTexture?.let { engine.destroyTexture(it) }
        generation++   // a decode still running is dropped
        for (e in listOf(key, fill)) { scene.removeEntity(e); engine.destroyEntity(e); EntityManager.get().destroy(e) }
    }

    companion object {
        private const val TAG = "carview"
        private const val GRADIENT_PX = 32

        /**
         * Floor kinds of scenes.json: linear base colour, alpha (how much of the mirrored car shows
         * through when the scene has `mirror`), roughness (the scene's `roughness` wins). "road" is
         * road.glb's own asphalt (tools/carview_assets.js).
         */
        val FLOORS: Map<String, FloatArray> = mapOf(
            "road" to floatArrayOf(0.010f, 0.011f, 0.013f, 0.90f, 0.9f),
            "gloss" to floatArrayOf(0.016f, 0.016f, 0.018f, 0.82f, 0.35f),
            "asphalt" to floatArrayOf(0.035f, 0.035f, 0.038f, 0.97f, 0.85f),
            "wet" to floatArrayOf(0.010f, 0.010f, 0.012f, 0.80f, 0.25f),
            "concrete" to floatArrayOf(0.10f, 0.095f, 0.09f, 0.95f, 0.7f),
        )

        /** Backdrop modes of scenes.json. */
        val BACKDROPS = setOf("color", "gradient", "sky")

        /** One worker for every view: decodes queue up instead of fighting for the CPU. */
        private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "carview-scene").apply { isDaemon = true } }

        /** scenes.json, read once a process. */
        @Volatile private var table: Scenes? = null
        fun scenes(a: AssetManager): Scenes = table ?: Scenes.load(a).also { table = it }
    }
}
