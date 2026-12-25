package ua.megaopen.carview

import android.content.res.AssetManager
import android.os.SystemClock
import android.util.Log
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
import ua.megaopen.carview.gfx.World
import ua.megaopen.carview.gfx.Floors
import ua.megaopen.carview.gfx.Fog
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Lamps
import ua.megaopen.carview.gfx.Noise
import ua.megaopen.carview.gfx.Reflect
import ua.megaopen.carview.gfx.SceneDef
import ua.megaopen.carview.gfx.Scenes
import ua.megaopen.carview.gfx.Switch
import ua.megaopen.carview.world.Place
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
 * the road's ground, whose material ([Ground]) CarScene hands over ([floor]).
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
    private val flares = Flares(engine, assets, scene)
    private val beams = Beams(engine, assets, scene)
    private var street: Street? = null
    private val scenery = Scenery(engine, assets, scene, worker)
    private val city = CityWorld(engine, assets, scene, worker)
    /** The car drives (the chase view): the scene's world shows. */
    private var driving = false
    /** A part of the world came in with the last [poll]: this frame is to be drawn. */
    private var grew = false
    /** The road's drawn skyline (0: none): in this scene only without the world. */
    private var skyline = 0
    private var sky4 = FloatArray(12)
    /** The car's lamps that are lit ([lights]) and all that light the road. */
    private var lit: List<Lit> = emptyList()
    private val roadLamps = CarLights.Road()
    /** The street lamps near the car, x and z each ([CarLights.near]). */
    private val near = FloatArray(8)
    private var travel = 0f
    private var bend = 0f
    private var markTravel = 0f
    /** The scene's coloured lamps ([SceneDef.neon]). */
    private val neon = ArrayList<Int>()
    private var rain: Rain? = null
    private var planar: Planar? = null
    /** Not drawn any more, destroyed one frame later ([Planar.destroy]). */
    private var gone: Planar? = null
    private var ibl: IndirectLight? = null
    private var envTexture: Texture? = null
    private var sky: Skybox? = null
    private var skyTexture: Texture? = null
    private var floorMis: List<MaterialInstance> = emptyList()
    private var ground: Ground? = null

    private var tall = false
    private var carOnly = false
    private var params = GfxParams()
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
        grew = scenery.poll()
        if (city.poll()) { grew = true; road(travel, bend, markTravel, 0f) }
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
        r.data?.sh?.copyInto(sky4, 0, 0, 12)
        def = d; px = if (r.data != null) r.px else tex.getWidth(0)
        scene.indirectLight = light
        lights()
        applyFloor()
        applyRain()
        applyWorld()
        applyStreet()
        applyBackdrop()
        applyFog()
        applyCar()
        oldIbl?.let { engine.destroyIndirectLight(it) }
        oldTex?.let { engine.destroyTexture(it) }
        oldSkyTex?.let { engine.destroyTexture(it) }
        val now = SystemClock.elapsedRealtime()
        Log.i(TAG, "scene ${d.id} ${px}px: " + (r.data?.let { "decode ${it.decodeMs} ms, cube+sh ${it.cubeMs} ms, " } ?: "ktx, ") +
            "filter ${t2 - t1} ms, asked→drawn ${now - r.t0} ms")
    }

    private fun lights() {
        val l = def.sun
        engine.lightManager.destroy(key)
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(l.color[0], l.color[1], l.color[2]).intensity(l.intensity).direction(l.dir[0], l.dir[1], l.dir[2])
            .castShadows(l.shadow).build(engine, key)
        scene.addEntity(key)
        val f = def.fill
        if (f != null) fill(f) else { scene.removeEntity(fill); engine.lightManager.destroy(fill) }
        dropNeon()
        for (n in def.neon) {
            val e = EntityManager.get().create()
            LightManager.Builder(LightManager.Type.POINT).position(n.at[0], n.at[1], n.at[2])
                .color(n.color[0], n.color[1], n.color[2]).intensityCandela(n.candela).falloff(n.reach).castShadows(false)
                // the car only: the floor counts them itself, with the car's shadow
                .lightChannel(0, false).lightChannel(CarScene.FILL_CHANNEL, true).build(engine, e)
            scene.addEntity(e)
            neon += e
        }
    }

    /**
     * The fill light. Filament lights a scene with one directional light only (a second one is ignored: until
     * 2026-12-25 no scene had its fill), so this is a spot [FILL_FAR] m away, wide enough for the car: there
     * it is as strong and as parallel as a directional one. It lights the car alone ([CarScene.FILL_CHANNEL]).
     */
    private fun fill(l: SceneDef.LightDef) {
        val n = kotlin.math.sqrt(l.dir[0] * l.dir[0] + l.dir[1] * l.dir[1] + l.dir[2] * l.dir[2])
        val d = FloatArray(3) { l.dir[it] / n }
        engine.lightManager.destroy(fill)
        LightManager.Builder(LightManager.Type.FOCUSED_SPOT)
            .position(-d[0] * FILL_FAR, -d[1] * FILL_FAR, -d[2] * FILL_FAR).direction(d[0], d[1], d[2])
            .color(l.color[0], l.color[1], l.color[2]).intensityCandela(l.intensity * FILL_FAR * FILL_FAR)
            .falloff(FILL_FAR * 4).spotLightCone(0.2f, 0.4f).castShadows(false)
            .lightChannel(0, false).lightChannel(CarScene.FILL_CHANNEL, true).build(engine, fill)
        scene.addEntity(fill)
    }

    private fun dropNeon() {
        for (e in neon) { scene.removeEntity(e); engine.destroyEntity(e); EntityManager.get().destroy(e) }
        neon.clear()
    }

    /** Something in the scene moves by itself (rain, water): the view keeps drawing. */
    val alive: Boolean get() = def.alive && !carOnly || building || grew

    /** The world beside the road is still being made: a picture of it would lack a part. */
    val building: Boolean get() = scenery.building || city.building

    /** The car drives or stands: most scenes show their world only on the go. */
    fun drive(on: Boolean) {
        if (on == driving) return
        driving = on
        if (ibl != null) { applyWorld(); road(travel, bend, markTravel, 0f) }
    }

    /** The road's drawn skyline: this scene shows it only while it has no world of its own. */
    fun skyline(e: Int) { skyline = e; if (ibl != null) applyWorld() }

    /** Where the car is on the map (null: not known): the world beside the road follows it. */
    fun place(p: Place?) { scenery.place = p; city.take(p) }

    /** The race: the car is right there in [p]'s made-up town ([CityWorld.hold]). */
    fun hold(p: Place, east: Double, south: Double, heading: Float) = city.hold(p, east, south, heading)

    private fun applyWorld() {
        val w = def.world
        val on = if (carOnly || w == null || !(driving || w.always)) World.OFF else params.world
        scenery.show(def, on, sky4)
        // a standing car's town is only put away: it is there again at once
        city.show(def, if (carOnly) World.OFF else params.world, on != World.OFF, scenery::light)
        if (skyline != 0 && !carOnly) if (on != World.OFF) scene.removeEntity(skyline) else scene.addEntity(skyline)
    }

    private fun applyRain() {
        rain?.destroy()
        rain = if (carOnly) null else if (def.rain > 0f) Rain(engine, assets, scene, def.rain) else if (def.snow > 0f) Rain(engine, assets, scene, def.snow, snow = true) else null
    }

    /** What the road does this frame: the floor, the street lamps and the rain follow it (metres travelled, [Motion.curvature], the marks' own travel, m/s). */
    fun road(travel: Float, bend: Float, marks: Float, speed: Float) {
        this.travel = travel; markTravel = marks; this.bend = bend
        city.road(travel, speed, near)
        val town = city.town
        // in a town of the map the road bends by the map, not by the wheel
        val bend = if (town) 0f else bend
        scenery.hidden = town
        city.ground(floorMis) { ground?.noCity(it) }
        val rush = ((kotlin.math.abs(speed) - 3f) / 12f).coerceIn(0f, 1f)
        for (mi in floorMis) Ground.move(mi, travel, bend, marks, rush)
        rain?.lean(speed)
        scenery.road(travel, bend, speed)
        val s = street ?: return beams.road(travel, null, near)
        if (!town) CarLights.near(s.def, travel, bend, near)
        s.road(travel, bend, near)
        s.posts(!scenery.roofed && !town)
        beams.road(travel, s.def, near)
        roadLights()
    }

    /** The car's lamps that are lit now ([CarLights.lit]). */
    fun lights(l: List<Lit>) {
        lit = l
        scenery.lights(l); city.beams(scenery::beams)
        if (ibl != null) applyLights()
    }

    private fun applyStreet() {
        street?.destroy()
        street = def.street?.takeIf { !carOnly }?.let { Street(engine, assets, scene, it) }
        applyLights()
        road(travel, bend, markTravel, 0f)
    }

    private fun applyLights() {
        flares.show(lit, def.lampGain)
        beams.show(lit, street?.def, if (carOnly) Fog.OFF else params.fog, def.fog.density / 0.04f, def.lampGain)
        beams.road(travel, street?.def, near)
        roadLights()
    }

    /** Every lamp on the road for the floor's material: the car's, the street's, the coloured ones. */
    private fun roadLights() {
        roadLamps.clear()
        roadLamps.car(lit, def.lampGain)
        street?.def?.let { s ->
            for (i in 0 until 4) roadLamps.add(near[i * 2], s.height, near[i * 2 + 1], CarLights.ROUND,
                s.color[0] * s.candela, s.color[1] * s.candela, s.color[2] * s.candela, true)
        }
        for (n in def.neon) roadLamps.add(n.at[0], n.at[1], n.at[2], CarLights.ROUND,
            n.color[0] * n.candela * NEON, n.color[1] * n.candela * NEON, n.color[2] * n.candela * NEON, true)
        for (mi in floorMis) Ground.lights(mi, roadLamps, params.lamps == Lamps.FULL)
    }

    /** The share of the way from the car at [a] to the eye at [b] (the car's space) with nothing of the world in it. */
    fun free(a: FloatArray, b: FloatArray): Float = if (city.town) city.free(a, b) else scenery.free(a, b)

    /** The eye's place before a draw (the car's space): the light in the air is drawn from within when it is there. */
    fun eye(x: Float, y: Float, z: Float) = beams.eye(x, y, z)

    /** The floor's material instances (ground.mat): the scene's floor kind and [params] set how it looks. */
    fun floor(mis: List<MaterialInstance>, axles: Pair<Float, Float>, ground: Ground) {
        // a duplicate names the picture of the rig it was made from
        mis.forEach { ground.plain(it); ground.noCity(it) }
        floorMis = mis; this.ground = ground
        for (mi in mis) Ground.under(mi, axles)
        if (ibl != null) applyFloor()
    }

    private fun applyFloor() {
        val kind = Floors.KINDS[def.floor.kind] ?: Floors.KINDS.getValue("road")
        val look = Floors.look(def, params)
        for (mi in floorMis) { Ground.show(mi, kind, look); Ground.water(mi, water(), def.caustics?.shore ?: 0f) }
        roadLights()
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
        if (ibl != null) { applyRain(); applyWorld(); applyStreet(); applyBackdrop(); applyFog() }
    }

    /** The road's style: its marks, and its share of the fog's density. */
    fun style(s: CarModel.RoadStyle) {
        fogScale = s.fog
        for (mi in floorMis) Ground.marks(mi, s)
        view.fogOptions = view.fogOptions.apply { density = def.fog.density * s.fog }
    }

    private var fogOn = true

    /** The floor's reflection picture ([Planar]) for the camera as it stands: right before [view] is drawn. */
    fun reflect() {
        gone?.destroy(); gone = null
        val on = params.reflect >= Reflect.PLANAR && def.floor.mirror && !carOnly && floorMis.isNotEmpty()
        val p = planar ?: if (on) Planar(engine, renderer, scene, view).also { planar = it } else return
        if (on) { p.draw(floorMis); return }
        ground?.let { floorMis.forEach(it::plain) }
        planar = null
        gone = p
    }

    /** The keys the rig draws: the surface effects on the floor; fog off draws none whatever the scene says. */
    fun apply(p: GfxParams) {
        params = p
        val on = p.fog != Fog.OFF
        val refog = on != fogOn
        fogOn = on
        if (ibl == null) return
        applyFloor()
        applyLights()
        applyCar()
        applyWorld()
        if (refog) applyFog()
    }

    /** What the car's materials take from the view (car.mat, lamp.mat): the rim light, the scattering, the paint's flakes. */
    private fun applyCar() {
        val r = if (params.rim == Switch.ON) def.rim else FloatArray(3)
        view.setMaterialGlobal(0, floatArrayOf(r[0], r[1], r[2], if (params.sss == Switch.ON) 1f else 0f))
        view.setMaterialGlobal(1, floatArrayOf(when (params.noise) { Noise.OFF -> 0f; Noise.LOW -> 0.5f; Noise.HIGH -> 1f }, 0f, 0f, 0f))
        val c = water()
        view.setMaterialGlobal(2, floatArrayOf(c[0], c[1], c[2], 0f))
    }

    /** The light the water throws up: none without the effect. */
    private fun water(): FloatArray = def.caustics?.color?.takeIf { params.caustics == Switch.ON } ?: FloatArray(3)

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
        scenery.destroy(); city.destroy(); rain?.destroy(); planar?.destroy(); gone?.destroy()
        street?.destroy(); flares.destroy(); beams.destroy()
        dropNeon()
        generation++   // a decode still running is dropped
        for (e in listOf(key, fill)) { scene.removeEntity(e); engine.destroyEntity(e); EntityManager.get().destroy(e) }
    }

    companion object {
        private const val TAG = "carview"
        private const val GRADIENT_PX = 32

        /** The fill light's distance, m. */
        private const val FILL_FAR = 40f
        /** A neon lamp's share on the road's stones. */
        private const val NEON = 0.25f

        /** Backdrop modes of scenes.json. */
        val BACKDROPS = setOf("color", "gradient", "sky")

        /** One worker for every view: decodes queue up instead of fighting for the CPU. */
        private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "carview-scene").apply { isDaemon = true } }

        /** scenes.json, read once a process. */
        @Volatile private var table: Scenes? = null
        fun scenes(a: AssetManager): Scenes = table ?: Scenes.load(a).also { table = it }
    }
}
