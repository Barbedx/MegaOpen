package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Camera
import com.google.android.filament.Colors
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.LightManager
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Reflect
import ua.megaopen.carview.gfx.SceneDef
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The Filament side: the engine, the three assets (car, its lamp halos, the
 * road), the car's own lights, and what changes each frame. Owned by [FilamentCarView], on its thread.
 * The lighting scene is [SceneRig]'s ([sceneDef], scenes.json), the graphics params [Post]'s.
 *
 * Every light and emissive value below is in display units (1 = full white before tone
 * mapping, the camera's exposure at 1).
 */
internal class CarScene(
    private val assets: AssetManager,
    /** The model shown (a compare tile's thumbnail camera aims at its centre). */
    internal val model: CarModel,
    sceneDef: SceneDef,
    /** Made by FilamentCarView (the backend, the Vulkan -> GLES fallback); destroyed here. */
    val engine: Engine,
) {
    val renderer: Renderer = engine.createRenderer()
    val scene: Scene = engine.createScene()
    val view: View = engine.createView()
    private val cameraEntity = EntityManager.get().create()
    val camera: Camera = engine.createCamera(cameraEntity)
    /** The lighting scene of [view] (a compare tile sets its clear colour again before this view draws). */
    internal val rig: SceneRig
    private val post: Post
    private val floor: Ground

    private val materials = UbershaderProvider(engine)
    /** The model's loader and resources: a compare tile's [Post] loads its blob through them (CompareView). */
    internal val loader = AssetLoader(engine, materials, EntityManager.get())
    internal val resources = ResourceLoader(engine)
    private val car: FilamentAsset
    /** The car upside down under the see-through road: the floor's reflection (car.js: a Reflector). */
    private val mirror: FilamentAsset
    /** Null when the model's own glass lights ([CarModel.glow]). */
    private val lamps: FilamentAsset?
    private val road: FilamentAsset

    private val tm = engine.transformManager
    private val rm = engine.renderableManager

    /** A part's node and its transform as loaded. */
    private class Part(val entity: Int, val base: FloatArray)
    private val doorParts = HashMap<Door, List<Part>>()
    private val roofParts = HashMap<String, List<Part>>()
    private val windowParts = HashMap<Window, List<Part>>()
    private val windowPos = HashMap<Window, Float>()
    /** The number plates' material instances and their texture (FilamentCarView.plate). */
    private val plateGlass = ArrayList<MaterialInstance>()
    private var plateTexture: Texture? = null
    /** The model's own lamp glass: per node, its material instances (car and mirror). */
    private val glowGlass = HashMap<String, List<MaterialInstance>>()
    private val wheelParts = ArrayList<List<Part>>()
    /** Road marks: entity, its lateral place, its index along the road. */
    private class Mark(val entity: Int, val z0: Float, val i: Int, val spacing: Float, val edge: Boolean)
    private var roadStyle = CarModel.roadStyle(null)
    /** The marks' travel: the road's, times the style's [CarModel.RoadStyle.move]. */
    private var markTravel = 0f
    private val marks = ArrayList<Mark>()
    private var city = 0
    /** 0 parked … 1 driving (car.js modeT). */
    private var drive = 0f
    private var stoppedFor = 0f
    /** The params on the view ([apply]); the floor's reflection follows [GfxParams.reflect]. */
    private var params = GfxParams()
    private val lampGroups = HashMap<String, List<Int>>()
    /** Headlamp spot lights: dipped (2), main (2). */
    private val lowBeams = ArrayList<Int>()
    private val mainBeams = ArrayList<Int>()
    private var beamsShown = -1

    // the car's own glass
    private val headGlass = ArrayList<MaterialInstance>()
    private val tailGlass = ArrayList<MaterialInstance>()
    private val highBrakeGlass = ArrayList<MaterialInstance>()
    private var headTint = LampTint.WARM

    // animated
    private val doorOpen = HashMap<Door, Float>()
    /** The roof's fold, 0 up … 1 stowed; null until the first step. */
    private var roofPos: Float? = null
    private var speed = Float.NaN
    private var steering = Float.NaN
    private var spin = 0f
    private var shownSpin = Float.NaN
    private var shownWheel = Float.NaN
    private var shownTravel = Float.NaN
    private var shownBend = Float.NaN
    private val wheelM = FloatArray(16)
    private val transform = FloatArray(16)
    /** Includes the delay before the camera starts back to the parked view. */
    internal val parking: Boolean get() = drive > 0f && stoppedFor > 0f
    private var shownLamps = -1

    init {
        Ground.prepare()
        car = load(model.car)
        mirror = load(model.car)
        tm.setTransform(tm.getInstance(mirror.root), floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))
        lamps = if (model.lamps.isEmpty()) null else load(model.lamps)
        road = load("carview/road.glb")

        for ((door, h) in model.doors) listOfNotNull(part(car, h.node), part(mirror, h.node)).takeIf { it.isNotEmpty() }?.let { doorParts[door] = it }
        for (w in model.wheels) listOfNotNull(part(car, w), part(mirror, w)).takeIf { it.isNotEmpty() }?.let { wheelParts += it }
        for (n in model.roof.map { it.node }.distinct()) listOfNotNull(part(car, n), part(mirror, n)).takeIf { it.isNotEmpty() }?.let { roofParts[n] = it }
        for ((w, sl) in model.windows) listOfNotNull(part(car, sl.node), part(mirror, sl.node)).takeIf { it.isNotEmpty() }?.let { windowParts[w] = it }
        for (a in listOf(car, mirror)) for (n in model.plates) byNode(a, n) { plateGlass += it }
        for (n in model.glow.map { it.node }.distinct()) {
            val mis = ArrayList<MaterialInstance>()
            for (a in listOf(car, mirror)) byNode(a, n) { mis += it }
            if (mis.isNotEmpty()) glowGlass[n] = mis
        }
        for (e in road.entities) {
            val n = road.getName(e) ?: continue
            val z0 = when {
                n.startsWith("dash_") -> Motion.LANE_HALF
                n.startsWith("edge_") -> 5.25f
                else -> { if (n == "city") city = e; continue }
            }
            // dashes every 4 m (16 a side), edge pieces every 2 m (32 a side)
            marks += Mark(e, if (n[5] == 'L') -z0 else z0, n.takeLast(2).toInt(), if (n.startsWith("edge_")) 2f else Motion.DASH_SPACING, n.startsWith("edge_"))
        }
        if (city != 0 && rm.hasComponent(city)) rm.setLayerMask(rm.getInstance(city), 0xff, 0)
        if (lamps != null) for ((what, names) in CarModel.lampNodes)
            lampGroups[what] = names.mapNotNull { n -> lamps.getFirstEntityByName(n).takeIf { it != 0 } }

        for (e in car.renderableEntities) shadows(e, cast = true, receive = true)
        for (e in mirror.renderableEntities) shadows(e, cast = false, receive = false)
        for (e in road.renderableEntities) shadows(e, cast = false, receive = true)
        // The beams light the road only: they cast no shadow, so on the car they would light the
        // cabin and the inner faces through the body (on the car's Mali-G57, 2026-12-16: white
        // patches in the rear window, on the bumper and the mirrors). The car stays on channel 0.
        for (e in road.renderableEntities) if (rm.hasComponent(e)) rm.setLightChannel(rm.getInstance(e), BEAM_CHANNEL, true)
        for (a in listOf(car, mirror)) for (e in a.renderableEntities) if (rm.hasComponent(e)) rm.setLightChannel(rm.getInstance(e), FILL_CHANNEL, true)
        for (e in lamps?.renderableEntities ?: IntArray(0)) shadows(e, cast = false, receive = false)

        for (a in listOf(car, mirror)) {
            byNode(a, model.headGlass) { headGlass += it }
            for (n in model.tailGlass) byNode(a, n) { tailGlass += it }
            byNode(a, model.highBrakeGlass) { highBrakeGlass += it }
        }
        // Brake discs belong to the body and stand still: dark, so the turning rims read as turning.
        for (a in listOf(car, mirror)) byNode(a, model.discs) { it.setParameter("baseColorFactor", Colors.RgbaType.LINEAR, 0.05f, 0.05f, 0.055f, 1f) }
        // Halos: HDR, so the bloom picks them up.
        for (e in lamps?.renderableEntities ?: IntArray(0)) eachMaterial(e) { mi ->
            val c = CarModel.light.halo[mi.name] ?: return@eachMaterial
            mi.setParameter("baseColorFactor", Colors.RgbaType.LINEAR, c[0] * c[3], c[1] * c[3], c[2] * c[3], 1f)
        }

        // Headlamps: spot lights on the road, in the car's space (the car does not move).
        for ((i, at) in model.headlamps.withIndex()) {
            val side = if (at[2] < 0) -0.06f else 0.06f
            lowBeams += spot(at, floatArrayOf(1f, -0.10f, side), 900f, 26f, 30f)
            mainBeams += spot(at, floatArrayOf(1f, -0.035f, side * 0.5f), 2600f, 12f, 70f)
            if (i > 1) break
        }

        view.scene = scene
        view.camera = camera
        rig = SceneRig(engine, scene, view, renderer, assets, sceneDef)
        floor = Ground(engine, assets)
        post = Post(engine, view, camera, scene, loader, resources, car.boundingBox)
        ground.takeIf { it != 0 && rm.hasComponent(it) }?.let { rm.setMaterialInstanceAt(rm.getInstance(it), 0, floor.instance) }
        rig.floor(listOf(floor.instance))
        setLamps(0)
    }

    private fun spot(at: FloatArray, dir: FloatArray, candela: Float, coneDeg: Float, falloff: Float): Int {
        val e = EntityManager.get().create()
        val r = Math.toRadians(coneDeg.toDouble()).toFloat()
        LightManager.Builder(LightManager.Type.FOCUSED_SPOT)
            .position(at[0] + 0.1f, at[1], at[2]).direction(dir[0], dir[1], dir[2])
            .color(1f, 0.93f, 0.82f).intensityCandela(candela).falloff(falloff)
            .spotLightCone(r * 0.55f, r).castShadows(false)
            .lightChannel(0, false).lightChannel(BEAM_CHANNEL, true)   // the road's only (see init)
            .build(engine, e)
        return e
    }

    private fun load(path: String): FilamentAsset {
        val bytes = assets.open(path).use { it.readBytes() }
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.flip() }
        val a = loader.createAsset(buf) ?: throw IllegalStateException("cannot load $path")
        resources.loadResources(a)
        a.releaseSourceData()
        scene.addEntities(a.entities)
        return a
    }

    private fun part(a: FilamentAsset, name: String): Part? {
        val e = a.getFirstEntityByName(name).takeIf { it != 0 } ?: return null
        val i = tm.getInstance(e)
        return Part(e, tm.getTransform(i, FloatArray(16)))
    }

    private fun shadows(e: Int, cast: Boolean, receive: Boolean) {
        if (!rm.hasComponent(e)) return
        val i = rm.getInstance(e)
        rm.setCastShadows(i, cast); rm.setReceiveShadows(i, receive)
    }

    private fun eachMaterial(e: Int, f: (MaterialInstance) -> Unit) {
        if (!rm.hasComponent(e)) return
        val ri = rm.getInstance(e)
        for (p in 0 until rm.getPrimitiveCount(ri)) f(rm.getMaterialInstanceAt(ri, p))
    }

    /** The material instances of the renderables named [node] ("body|lens"). */
    private fun byNode(a: FilamentAsset, node: String, f: (MaterialInstance) -> Unit) {
        for (e in a.renderableEntities) if (a.getName(e) == node) eachMaterial(e, f)
    }

    /** The material instances of every renderable whose material name (after "|") is [kind]. */
    private fun byKind(a: FilamentAsset, kind: String, f: (MaterialInstance) -> Unit) {
        for (e in a.renderableEntities) if (a.getName(e)?.substringAfter('|', "") == kind) eachMaterial(e, f)
    }

    private var shownDrive = -1

    /** The city while driving; the floor's reflection while parked (car.js hides its Reflector past 0.6), when the params and the scene allow it. */
    private fun showDriving() {
        val d = if (drive > 0.6f) 2 else if (drive > 0.02f) 1 else 0
        if (d == shownDrive) return
        shownDrive = d
        if (city != 0 && rm.hasComponent(city)) rm.setLayerMask(rm.getInstance(city), 0xff, if (d > 0 && rig.def.background.skyline) 1 else 0)
        val mirrorOn = d < 2 && params.reflect != Reflect.OFF && rig.def.floor.mirror
        // alone: layer 0, as everything; compared: this view's own bit, and the other tiles' bits (CompareView)
        val others = mirrorOthers
        val mask = if (others == null) (if (mirrorOn) 1 else 0) else (if (mirrorOn) MIRROR_BIT else 0) or (if (d < 2) others else 0)
        for (e in mirror.renderableEntities) if (rm.hasComponent(e)) rm.setLayerMask(rm.getInstance(e), 0xff, mask)
        view.setVisibleLayers(0xff, if (others == null) 1 else 1 or MIRROR_BIT)
    }

    /**
     * CompareView: the mirrored car is shown per view, each view seeing layer 0 (everything else)
     * and its own bit: [MIRROR_BIT] for this view, the bits the other tiles set here for theirs
     * (the tiles whose scene and params have the floor's reflection). Null: alone, layer 0.
     */
    internal var mirrorOthers: Int? = null
        set(v) {
            if (v == field) return
            field = v
            shownDrive = -1
            showDriving()
        }

    /** Every entity of the model's assets (car, its mirror, halos, road): a compare tile's scene holds them too. */
    internal fun shared(): IntArray = listOfNotNull(car, mirror, lamps, road).flatMap { it.entities.asList() }.toIntArray()

    /** The road moved (travel, bend, speed): a compare tile's rig follows it. */
    internal var onRoad: ((Float, Float, Float) -> Unit)? = null

    /** The road's ground (0: none): a compare tile draws it with its own floor material. */
    internal val ground: Int get() = road.getFirstEntityByName("ground")

    /** The car's bounds: a compare tile's [Post] places its blob by them. */
    internal val carBox: com.google.android.filament.Box get() = car.boundingBox

    /** The road style's share of the fog ([CarModel.RoadStyle.fog]): a compare tile's rig takes it too. */
    internal val fogScale: Float get() = roadStyle.fog

    /**
     * The graphics params ([Post]) and the floor's reflection. A new [GfxParams.scene] or
     * [GfxParams.ibl] is decoded off the thread and swapped in by [step] (the model stays).
     */
    fun apply(p: GfxParams) {
        params = p
        rig.want(SceneRig.scenes(assets)[p.scene], p.ibl.px)
        rig.apply(p)
        shownDrive = -1
        showDriving()
        post.apply(p, rig.def)
    }

    private var carOnlyOn = false
    private var slotBackdrop = false

    /**
     * Only the car (the popup of the open door): no road, no reflection, no fog, a transparent
     * backdrop, so the window shows the car and whatever is behind it. The host's view must be
     * non-opaque too (FilamentCarView.carOnly does that).
     */
    fun carOnly(on: Boolean) {
        if (on == carOnlyOn) return
        carOnlyOn = on
        if (on) { scene.removeEntities(road.entities); scene.removeEntities(mirror.entities) }
        else { scene.addEntities(road.entities); scene.addEntities(mirror.entities) }
        view.blendMode = if (on) View.BlendMode.TRANSLUCENT else View.BlendMode.OPAQUE
        rig.carOnly(on)
    }

    fun resize(w: Int, h: Int) {
        view.viewport = Viewport(0, 0, w, h)
        val aspect = project(camera, w, h)
        // a tall slot gets a lighter dusk behind the car: a red car does not melt into a black backdrop
        val tall = aspect < Motion.TALL_ASPECT
        if (tall != slotBackdrop) { slotBackdrop = tall; rig.tall(tall) }
    }

    /**
     * Boxes over the scene reach this far in from its top and its bottom (shares of the viewport's
     * height; 0: none): the car is fitted between them ([ClearTop]) by the projection's scale and
     * shift, so the perspective and the orbit stay as they are. The compact overview.
     */
    var clearTop = 0f
    var clearBottom = 0f
    /** A column at the right edge reaches this far in (a share of the width; 0: none): the car keeps left of it. */
    var clearRight = 0f
    private val projM = DoubleArray(16)
    private val viewM = DoubleArray(16)

    /** The camera: the orbit's [eye] parked, behind the car driving (car.js: from (-8.3, 3.1, 0) to (4.5, 0.6, 0)). */
    fun look(eye: FloatArray, offset: FloatArray) {
        val a = Motion.smooth(drive)
        // driving, the finger still turns the view: the chase camera swung by the orbit's offset
        val yaw = Math.toRadians(offset[0].toDouble()).toFloat()
        // a tall slot: the chase camera closer, the car from behind fills about two thirds of the width
        val pull = if (slotBackdrop) SLOT_CHASE_PULL else 1f
        val rel = Motion.lerp(floatArrayOf(0f, 0f, 0f), floatArrayOf((CHASE_EYE[0] - CHASE_TARGET[0]) * pull, (CHASE_EYE[1] - CHASE_TARGET[1]) * pull + offset[1] * 0.12f, (CHASE_EYE[2] - CHASE_TARGET[2]) * pull), offset[2])
        val c = kotlin.math.cos(yaw); val s = kotlin.math.sin(yaw)
        val chase = floatArrayOf(CHASE_TARGET[0] + rel[0] * c - rel[2] * s, CHASE_TARGET[1] + rel[1].coerceAtLeast(0.4f), CHASE_TARGET[2] + rel[0] * s + rel[2] * c)
        val e = Motion.lerp(eye, chase, a)
        // turned away from behind, look at the car itself, not the road ahead of it
        val toCar = (kotlin.math.abs(offset[0]) / 60f).coerceIn(0f, 1f)
        val t = Motion.lerp(model.center, Motion.lerp(CHASE_TARGET, model.center, toCar), a)
        camera.lookAt(e[0].toDouble(), e[1].toDouble(), e[2].toDouble(),
            t[0].toDouble(), t[1].toDouble(), t[2].toDouble(), 0.0, 1.0, 0.0)
        val fit = if (clearTop <= 0f && clearBottom <= 0f && clearRight <= 0f) ClearTop.Fit.NONE else {
            camera.setScaling(1.0, 1.0); camera.setShift(0.0, 0.0)
            camera.getProjectionMatrix(projM); camera.getViewMatrix(viewM)
            val b = carBox
            ClearTop.fit(projM, viewM, b.center, b.halfExtent, clearTop.toDouble(), clearBottom.toDouble(), clearRight.toDouble())
        }
        camera.setScaling(fit.scale, fit.scale)
        // Filament's shift is in viewport units (1 = the whole width / height), NDC spans 2: half the NDC
        // move (seen on the emulator 2026-12-16: the NDC value as is moved the car twice as far)
        camera.setShift(fit.shiftX / 2, fit.shiftY / 2)
    }

    internal companion object {
        /** The mirrored car's layer bit for [view] while compared ([mirrorOthers]); a tile's bits are higher. */
        const val MIRROR_BIT = 2

        /** The headlamp beams' light channel: only the road's renderables take it, never the car. */
        const val BEAM_CHANNEL = 1

        /** The fill light's channel: the car only. It casts no shadow, so on the floor it would shine through the car. */
        const val FILL_CHANNEL = 2

        /**
         * [camera]'s projection for a [w] x [h] viewport; returns the aspect. Wide windows keep the
         * height; narrow ones (a third of the screen, a phone-like PiP) keep the car's length in:
         * the field of view widens.
         */
        fun project(camera: Camera, w: Int, h: Int): Double {
            val aspect = w.toDouble() / h.coerceAtLeast(1)
            if (aspect >= Motion.WIDE_ASPECT) camera.setProjection(30.0, aspect, 0.1, 200.0, Camera.Fov.VERTICAL)
            else camera.setProjection(Motion.narrowFovH(aspect), aspect, 0.1, 200.0, Camera.Fov.HORIZONTAL)
            return aspect
        }

        /** The chase camera's distance in a tall slot (share of the full-screen one). */
        const val SLOT_CHASE_PULL = 0.78f
        val CHASE_EYE = floatArrayOf(-8.3f, 3.1f, 0f)
        val CHASE_TARGET = floatArrayOf(4.5f, 0.6f, 0f)
    }

    /**
     * One step of the world for [s] over [dt] seconds; true while something is
     * still moving (a frame is needed again soon).
     */
    fun step(s: CarState, dt: Float, tSeconds: Double): Boolean {
        var moving = false
        // a scene asked for in apply, once decoded: swapped in, and the params again on its exposure and tone
        if (rig.poll()) { relight(); apply(params); moving = true }
        // doors
        for ((door, p) in doorParts) {
            val h = model.doors.getValue(door)
            val cur = doorOpen[door]
            val target = if (door in s.doors) 1f else 0f
            val next = Motion.approach(cur ?: target, target, 1.4f, dt)
            if (cur == null || next != cur) {
                doorOpen[door] = next
                val eased = next * next * (3f - 2f * next)
                val turn = Motion.rotation(h.axis, h.sign * h.maxRad * eased)
                for (q in p) tm.setTransform(tm.getInstance(q.entity), Motion.mul(q.base, turn))
            }
            if (next != target) moving = true
        }
        // the roof: unknown counts as up
        if (roofParts.isNotEmpty()) {
            val target = if (s.roofUp == false) 1f else 0f
            val cur = roofPos
            // folding (towards 1) and rising take the car's own, different times
            val secs = if (target > (cur ?: target)) model.roofFoldSeconds else model.roofRaiseSeconds
            val next = Motion.approach(cur ?: target, target, 1f / secs, dt)
            if (cur == null || next != cur) {
                roofPos = next
                foldRoof(next)
            }
            if (next != target) moving = true
        }
        // side glass: as told, else with the roof (down while it folds or is stowed)
        val roofDown = s.roofUp == false || (roofPos ?: 0f) > 0f
        for ((w, parts) in windowParts) {
            val sl = model.windows.getValue(w)
            val target = if (s.windows[w] ?: roofDown) 1f else 0f
            val cur = windowPos[w]
            val next = Motion.approach(cur ?: target, target, 1f / model.windowSeconds, dt)
            if (cur == null || next != cur) {
                windowPos[w] = next
                val d = sl.amount * Motion.smooth(next)
                val t = when (sl.axis) { 'x' -> Motion.translation(d, 0f, 0f); 'y' -> Motion.translation(0f, d, 0f); else -> Motion.translation(0f, 0f, d) }
                for (q in parts) tm.setTransform(tm.getInstance(q.entity), Motion.mul(q.base, t))
            }
            if (next != target) moving = true
        }
        // wheels and road
        val targetSpeed = Motion.groundSpeed(s.speedKmh, s.lamps.reverse)
        speed = if (speed.isNaN()) targetSpeed else Motion.ease(speed, targetSpeed, dt, 0.25f, 0.02f)
        steering = if (steering.isNaN()) s.steeringDeg else Motion.ease(steering, s.steeringDeg, dt, 0.15f, 0.1f)
        if (speed != targetSpeed || steering != s.steeringDeg || kotlin.math.abs(speed) > 0.05f) moving = true
        // The rims turn no more than 0.3 rad a frame: faster, the spokes strobe
        // (they seem to stand or turn back); capped, they read as "fast".
        spin -= Motion.spinStep(speed * dt / model.wheelRadius)
        spin %= (2 * Math.PI).toFloat()
        val wheel = Motion.wheelAngle(steering)
        if (spin != shownSpin || wheel != shownWheel) {
            for (i in wheelParts.indices) {
                if (i >= 2 && spin == shownSpin) break
                Motion.wheelInto(wheelM, if (i < 2) wheel else 0f, spin)
                val parts = wheelParts[i]
                for (j in parts.indices) {
                    val q = parts[j]
                    Motion.mulInto(transform, q.base, wheelM)
                    tm.setTransform(tm.getInstance(q.entity), transform)
                }
            }
            shownSpin = spin; shownWheel = wheel
        }
        val k = Motion.curvature(steering, model.wheelbase) * roadStyle.bend
        markTravel += speed * dt * roadStyle.move
        if (kotlin.math.abs(markTravel) > 1e4f) markTravel %= Motion.DASH_SPACING * Motion.DASHES
        if (markTravel != shownTravel || k != shownBend) {
            for (i in marks.indices) {
                val mk = marks[i]
                // the style's lanes: the solid pieces run along our lane's sides instead of the road's edges
                val z0 = if (mk.edge && roadStyle.lanes) kotlin.math.sign(mk.z0) * Motion.LANE_HALF else mk.z0
                Motion.markInto(transform, mk.i, z0, markTravel, k, mk.spacing, roadStyle.width)
                tm.setTransform(tm.getInstance(mk.entity), transform)
            }
            rig.road(markTravel, k, speed); onRoad?.invoke(markTravel, k, speed)
            shownTravel = markTravel; shownBend = k
        }
        if (rig.raining) moving = true
        // the driving view
        stoppedFor = if (s.speedKmh > 3f) 0f else stoppedFor + dt
        val was = drive
        drive = Motion.driveMode(drive, s.speedKmh, stoppedFor, dt)
        if (drive != was || was == 0f && drive == 0f && city != 0 && shownDrive < 0) {
            if (drive in 0.001f..0.999f) moving = true
            showDriving()
        }
        // lamps
        val blink = Motion.blinkOn(tSeconds)
        val left = (s.indicatorLeft || s.hazard) && blink
        val right = (s.indicatorRight || s.hazard) && blink
        if (s.indicatorLeft || s.indicatorRight || s.hazard) moving = true
        val l = s.lamps
        var mask = 0
        if (l.position || l.dipped || l.main) mask = mask or 1
        if (l.dipped || l.main) mask = mask or 2
        if (l.main) mask = mask or 4
        if (l.fogFront) mask = mask or 8
        if (l.fogRear) mask = mask or 16
        if (l.brake) mask = mask or 32
        if (l.reverse) mask = mask or 64
        if (left) mask = mask or 128
        if (right) mask = mask or 256
        setLamps(mask)
        return moving
    }

    /** Every roof node at fold [p]: its steps, eased each over its own span, added up. */
    private fun foldRoof(p: Float) {
        for ((node, parts) in roofParts) {
            var m = Motion.identity()
            for (st in model.roof) {
                if (st.node != node) continue
                val t = ((p - st.from) / (st.to - st.from)).coerceIn(0f, 1f)
                val v = st.amount * t * t * (3f - 2f * t)
                m = Motion.mul(m, if (st.kind == 't') when (st.axis) {
                    'x' -> Motion.translation(v, 0f, 0f); 'y' -> Motion.translation(0f, v, 0f); else -> Motion.translation(0f, 0f, v)
                } else Motion.rotation(st.axis, v))
            }
            for (q in parts) tm.setTransform(tm.getInstance(q.entity), Motion.mul(q.base, m))
        }
    }

    private fun setLamps(mask: Int) {
        if (mask == shownLamps) return
        shownLamps = mask
        val bits = listOf("position", "dipped", "main", "fogFront", "fogRear", "brake", "reverse", "left", "right")
        bits.forEachIndexed { i, what ->
            val on = mask and (1 shl i) != 0
            for (e in lampGroups[what].orEmpty()) if (rm.hasComponent(e)) rm.setLayerMask(rm.getInstance(e), 0xff, if (on) 1 else 0)
        }
        val position = mask and 1 != 0; val dipped = mask and 2 != 0; val main = mask and 4 != 0; val brake = mask and 32 != 0
        // The glass itself: headlamps (blended glass: its emission is scaled by its alpha), tail lamps, high brake lamp
        // (the numbers: models.json "light", after car.js; brake lower than its 3.2: past ~2 ACES turns the red orange).
        val L = CarModel.light
        val tint = L.tint(headTint)
        val head = L.headGain * when { main -> L.headLevel["main"]; dipped -> L.headLevel["dipped"]; position -> L.headLevel["position"]; else -> 0f }!!
        for (mi in headGlass) mi.setParameter("emissiveFactor", tint[0] * head, tint[1] * head, tint[2] * head)
        val tail = (if (position) L.tailPosition else 0f) + (if (brake) L.tailBrake else 0f)
        for (mi in tailGlass) mi.setParameter("emissiveFactor", L.red[0] * tail, L.red[1] * tail, L.red[2] * tail)
        val high = if (brake) L.highBrake else 0f
        for (mi in highBrakeGlass) mi.setParameter("emissiveFactor", L.red[0] * high, L.red[1] * high, L.red[2] * high)
        // The model's own lamp glass (the CC): each node, the sum of what lights it.
        if (glowGlass.isNotEmpty()) {
            val on = mapOf("position" to position, "dipped" to dipped, "main" to main, "fogFront" to (mask and 8 != 0),
                "fogRear" to (mask and 16 != 0), "brake" to brake, "reverse" to (mask and 64 != 0),
                "left" to (mask and 128 != 0), "right" to (mask and 256 != 0))
            val sum = HashMap<String, FloatArray>()
            for (g in model.glow) {
                if (on[g.what] != true) continue
                val c = when (g.tint) { 'a' -> L.amber; 'r' -> L.red; else -> tint }
                val acc = sum.getOrPut(g.node) { FloatArray(3) }
                for (i in 0..2) acc[i] += c[i] * g.level
            }
            for ((node, mis) in glowGlass) {
                val c = sum[node] ?: floatArrayOf(0f, 0f, 0f)
                for (mi in mis) mi.setParameter("emissiveFactor", c[0], c[1], c[2])
            }
        }
        // The beams on the road.
        val beams = (if (dipped || main) 1 else 0) or (if (main) 2 else 0)
        if (beams != beamsShown) {
            beamsShown = beams
            for (e in lowBeams) if (beams and 1 != 0) scene.addEntity(e) else scene.removeEntity(e)
            for (e in mainBeams) if (beams and 2 != 0) scene.addEntity(e) else scene.removeEntity(e)
        }
    }

    /** The road's look while driving ([CarModel.RoadStyle], Settings). */
    fun road(style: CarModel.RoadStyle) {
        roadStyle = style
        shownTravel = Float.NaN
        for (mk in marks) if (rm.hasComponent(mk.entity))
            rm.setLayerMask(rm.getInstance(mk.entity), 0xff, if (if (mk.edge) style.edges else style.dashes) 1 else 0)
        val c = CarModel.lineColor
        for (mk in marks) eachMaterial(mk.entity) { it.setParameter("baseColorFactor", Colors.RgbaType.LINEAR, c[0] * style.brightness, c[1] * style.brightness, c[2] * style.brightness, 1f) }
        rig.fogScale(style.fog)
    }

    /** The number plates' picture ([Plate.render]); bodies without plates ignore it. */
    fun plate(b: android.graphics.Bitmap) {
        if (plateGlass.isEmpty()) return
        val tex = Texture.Builder().width(b.width).height(b.height).levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D).format(Texture.InternalFormat.SRGB8_A8).build(engine)
        val buf = java.nio.ByteBuffer.allocateDirect(b.byteCount)
        b.copyPixelsToBuffer(buf); buf.flip()
        tex.setImage(engine, 0, Texture.PixelBufferDescriptor(buf, Texture.Format.RGBA, Texture.Type.UBYTE))
        val sampler = TextureSampler(TextureSampler.MinFilter.LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.CLAMP_TO_EDGE)
        for (mi in plateGlass) mi.setParameter("baseColorMap", tex, sampler)
        plateTexture?.let { engine.destroyTexture(it) }
        plateTexture = tex
    }

    /** Body colour, linear RGB 0..1. */
    fun paint(r: Float, g: Float, b: Float, finish: Finish) {
        for (a in listOf(car, mirror)) byKind(a, model.paint) { mi ->
            mi.setParameter("baseColorFactor", Colors.RgbaType.LINEAR, r, g, b, 1f)
            mi.setParameter("metallicFactor", finish.metallic)
            mi.setParameter("roughnessFactor", finish.roughness)
        }
    }

    fun rims(r: Float, g: Float, b: Float) {
        for (a in listOf(car, mirror)) byKind(a, model.rim) { mi ->
            mi.setParameter("baseColorFactor", Colors.RgbaType.LINEAR, r, g, b, 1f)
            mi.setParameter("metallicFactor", 0.9f)
            mi.setParameter("roughnessFactor", 0.25f)
        }
    }

    /** The headlamps' colour (glass, halos, beams); [position] is kept for the API, the side lights share the glass. */
    fun lampTint(head: LampTint, @Suppress("UNUSED_PARAMETER") position: LampTint) {
        headTint = head
        val lm = engine.lightManager
        CarModel.light.tint(head).let { t -> for (e in lowBeams + mainBeams) lm.setColor(lm.getInstance(e), t[0], t[1], t[2]) }
        for (e in lamps?.renderableEntities ?: IntArray(0)) eachMaterial(e) { mi ->
            val h = CarModel.light.halo["halo_white"]
            val t = CarModel.light.tint(head)
            if (mi.name == "halo_white" && h != null) mi.setParameter("baseColorFactor", Colors.RgbaType.LINEAR, t[0] * h[3], t[1] * h[3], t[2] * h[3], 1f)
        }
        val mask = shownLamps.coerceAtLeast(0)
        shownLamps = -1
        setLamps(mask)
    }

    /** The rig built its lights again (a scene change): [Post] sets their shadow maps again. */
    fun relight() = post.relight()

    /** [Post.still]: the adaptive AA's SSAA frame before the view sleeps. */
    fun still(on: Boolean): Boolean = post.still(on)

    fun destroy() {
        post.destroy()   // first: the blob is the loader's asset
        for (a in listOfNotNull(car, mirror, lamps, road)) { scene.removeEntities(a.entities); loader.destroyAsset(a) }
        materials.destroyMaterials(); materials.destroy()
        loader.destroy(); resources.destroy()
        rig.destroy()
        floor.destroy()
        plateTexture?.let { engine.destroyTexture(it) }
        for (e in lowBeams + mainBeams) { engine.destroyEntity(e); EntityManager.get().destroy(e) }
        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
        engine.destroy()
    }
}
