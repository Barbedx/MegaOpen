package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.View
import ua.megaopen.carview.gfx.SceneDef

/**
 * A lighting scene in Filament (docs/design/companion-graphics.md §2.3, §6): the IBL, the key
 * and fill lights, the backdrop (the renderer's clear colour) and the fog, from a [SceneDef] of
 * scenes.json. Moved out of CarScene's init by G0 without changing the look; G2 grows it (the
 * other scenes, sky and gradient backdrops, the floor, a scene change without a rebuild).
 *
 * The car's own lights (headlamp beams) and the road are CarScene's, not the rig's.
 */
internal class SceneRig(
    private val engine: Engine,
    private val scene: Scene,
    private val view: View,
    private val renderer: Renderer,
    assets: AssetManager,
    val def: SceneDef,
) {
    private val key = EntityManager.get().create()
    private val fill = EntityManager.get().create()
    private val ibl: IndirectLight
    private val envTexture: Texture

    private var tall = false
    private var carOnly = false
    private var fogScale = 1f

    init {
        // car.js: a white key light 1.6 from (3, 7, -5) with the shadows, a cool
        // fill #BFD5FF 0.6 from (-6, 3, 5); both aimed at the origin.
        light(key, def.sun)
        def.fill?.let { light(fill, it) }

        val t0 = android.os.SystemClock.elapsedRealtime()
        val (light, tex) = Env.build(engine, assets, def.ibl.ktx ?: Env.FILE, def.ibl.intensity)
        android.util.Log.i("carview", "env ${def.id}: ${android.os.SystemClock.elapsedRealtime() - t0} ms")
        ibl = light; envTexture = tex
        scene.indirectLight = ibl
        applyFog()
        applyBackdrop()
    }

    private fun light(e: Int, l: SceneDef.LightDef) {
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(l.color[0], l.color[1], l.color[2]).intensity(l.intensity).direction(l.dir[0], l.dir[1], l.dir[2])
            .castShadows(l.shadow).build(engine, e)
        scene.addEntity(e)
    }

    /** A tall slot gets the scene's lighter backdrop: a red car does not melt into a black one. */
    fun tall(on: Boolean) {
        if (on == tall) return
        tall = on
        applyBackdrop()
    }

    /** Only the car (the door popup): a transparent backdrop and no fog. */
    fun carOnly(on: Boolean) {
        carOnly = on
        view.fogOptions = view.fogOptions.apply { enabled = def.fog.on && !on }
        applyBackdrop()
    }

    /** The road style's fog ([CarModel.RoadStyle.fog]): a share of the scene's density. */
    fun fogScale(f: Float) {
        fogScale = f
        view.fogOptions = view.fogOptions.apply { density = def.fog.density * f }
    }

    private fun applyFog() {
        val f = def.fog
        view.fogOptions = View.FogOptions().apply {
            enabled = f.on && !carOnly; distance = f.distance; density = f.density * fogScale
            heightFalloff = f.heightFalloff; maximumOpacity = f.maxOpacity
            color = def.background.color
        }
    }

    private fun applyBackdrop() {
        val c = if (tall) def.background.tall else def.background.color
        renderer.clearOptions = Renderer.ClearOptions().apply {
            clearColor = doubleArrayOf(c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), if (carOnly) 0.0 else 1.0); clear = true
        }
        view.fogOptions = view.fogOptions.apply { color = c }
    }

    fun destroy() {
        scene.indirectLight = null
        engine.destroyIndirectLight(ibl)
        engine.destroyTexture(envTexture)
        for (e in listOf(key, fill)) { scene.removeEntity(e); engine.destroyEntity(e); EntityManager.get().destroy(e) }
    }
}
