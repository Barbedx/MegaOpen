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
import com.google.android.filament.gltfio.FilamentInstance
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Reflect
import ua.megaopen.carview.gfx.SceneDef
import ua.megaopen.carview.world.Solid
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The Filament side: the engine, the assets (the car, the road), the car's own lamps, and what changes each frame. Owned by [FilamentCarView], on its thread.
 * The lighting scene is [SceneRig]'s ([sceneDef], scenes.json), the graphics params [Post]'s.
 *
 * Every light and emissive value below is in display units (1 = full white before tone
 * mapping, the camera's exposure at 1).
 */
internal class CarScene(
    private val assets: AssetManager,
    /** The model shown (a compare tile's thumbnail camera aims at its centre). */
    internal val model: CarModel,
    /** The .glb of it that is drawn ([CarModel.file]). */
    file: String,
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
    internal val floor: Ground

    private val materials = UbershaderProvider(engine)
    /** The model's loader and resources: a compare tile's [Post] loads its blob through them (CompareView). */
    internal val loader = AssetLoader(engine, materials, EntityManager.get())
    internal val resources = ResourceLoader(engine)
    /** The model, drawn twice: [car], and [mirror] upside down under the see-through road, the floor's reflection. */
    private val asset: FilamentAsset
    private val car: Body
    private val mirror: Body
    private val body: CarBody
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
    internal var roadStyle = CarModel.roadStyle(null)
        private set
    /** The road's travel, and its marks': times the style's [CarModel.RoadStyle.move]. */
    private var travel = 0f
    private var markTravel = 0f
    /** The front and the rear axle's x, m. */
    internal val axles: Pair<Float, Float> get() = if (wheelParts.size < 4) 1.4f to -1.3f else wheelParts[0][0].base[12] to wheelParts[2][0].base[12]
    private var city = 0
    /** 0 parked … 1 driving (car.js modeT). */
    private var drive = 0f
    private var stoppedFor = 0f
    /** The params on the view ([apply]); the floor's reflection follows [GfxParams.reflect]. */
    private var params = GfxParams()
    /** The lamps that are lit: their glow and light on the road are the rig's ([SceneRig.lights]), a compare tile's too. */
    internal var lit: List<Lit> = emptyList()
        private set
    internal var onLights: ((List<Lit>) -> Unit)? = null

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
        val glb = bytes(file)
        val two = arrayOfNulls<FilamentInstance>(2)
        asset = loader.createInstancedAsset(glb, two) ?: throw IllegalStateException("cannot load $file")
        loaded(asset)
        car = Body(asset, two[0]!!); mirror = Body(asset, two[1]!!)
        body = CarBody(engine, assets, GltfMaterial.read(glb), model.paint)
        body.wear(listOf(car, mirror))
        tm.setTransform(tm.getInstance(mirror.root), floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))
        road = load("carview/road.glb")

        for ((door, h) in model.doors) listOfNotNull(part(car, h.node), part(mirror, h.node)).takeIf { it.isNotEmpty() }?.let { doorParts[door] = it }
        for (w in model.wheels) listOfNotNull(part(car, w), part(mirror, w)).takeIf { it.isNotEmpty() }?.let { wheelParts += it }
        for (n in model.roof.map { it.node }.distinct()) listOfNotNull(part(car, n), part(mirror, n)).takeIf { it.isNotEmpty() }?.let { roofParts[n] = it }
        for ((w, sl) in model.windows) listOfNotNull(part(car, sl.node), part(mirror, sl.node)).takeIf { it.isNotEmpty() }?.let { windowParts[w] = it }
        for (a in listOf(car, mirror)) for (n in model.plates) byNode(a, n) { plateGlass += it }
        for (n in model.glow.map { it.node }.distinct() - model.redGlass.toSet()) {
            val mis = ArrayList<MaterialInstance>()
            for (a in listOf(car, mirror)) byNode(a, n) { mis += it }
            if (mis.isNotEmpty()) glowGlass[n] = mis
        }
        city = road.getFirstEntityByName("city")
        if (city != 0 && rm.hasComponent(city)) rm.setLayerMask(rm.getInstance(city), 0xff, 0)

        for (e in car.entities) shadows(e, cast = true, receive = true)
        for (e in mirror.entities) shadows(e, cast = false, receive = false)
        for (e in road.renderableEntities) shadows(e, cast = false, receive = true)
        for (a in listOf(car, mirror)) for (e in a.entities) if (rm.hasComponent(e)) rm.setLightChannel(rm.getInstance(e), FILL_CHANNEL, true)

        for (a in listOf(car, mirror)) {
            wear(a, model.headGlass, body.glass.head)
            for (n in model.redGlass) wear(a, n, body.glass.tail)
        }
        // Brake discs belong to the body and stand still: dark, so the turning rims read as turning.
        for (a in listOf(car, mirror)) byNode(a, model.discs) { it.setParameter("baseColorFactor", Colors.RgbaType.LINEAR, 0.05f, 0.05f, 0.055f, 1f) }

        view.scene = scene
        view.camera = camera
        layer(ground, FLOOR_BIT)
        rig = SceneRig(engine, scene, view, renderer, assets, sceneDef)
        floor = Ground(engine, assets)
        post = Post(engine, view, camera, scene, loader, resources, asset.boundingBox)
        ground.takeIf { it != 0 && rm.hasComponent(it) }?.let { rm.setMaterialInstanceAt(rm.getInstance(it), 0, floor.instance) }
        rig.floor(listOf(floor.instance), axles, floor)
        rig.skyline(city)
        setLamps(0)
    }

    private fun load(path: String): FilamentAsset {
        val a = loader.createAsset(bytes(path)) ?: throw IllegalStateException("cannot load $path")
        loaded(a)
        return a
    }

    private fun bytes(path: String): ByteBuffer {
        val b = assets.open(path).use { it.readBytes() }
        return ByteBuffer.allocateDirect(b.size).order(ByteOrder.nativeOrder()).put(b).also { it.flip() }
    }

    private fun loaded(a: FilamentAsset) {
        resources.loadResources(a)
        a.releaseSourceData()
        scene.addEntities(a.entities)
    }

    private fun part(a: Body, name: String): Part? {
        val e = a.node(name).takeIf { it != 0 } ?: return null
        val i = tm.getInstance(e)
        return Part(e, tm.getTransform(i, FloatArray(16)))
    }

    private fun layer(e: Int, bits: Int) { if (e != 0 && rm.hasComponent(e)) rm.setLayerMask(rm.getInstance(e), 0xff, bits) }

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

    /** The renderables named [node] drawn with [mi]. */
    private fun wear(a: Body, node: String, mi: MaterialInstance) {
        val e = a.node(node)
        if (e == 0 || !rm.hasComponent(e)) return
        val ri = rm.getInstance(e)
        for (p in 0 until rm.getPrimitiveCount(ri)) rm.setMaterialInstanceAt(ri, p, mi)
    }

    /** The material instances of the renderables named [node] ("body|lens"). */
    private fun byNode(a: Body, node: String, f: (MaterialInstance) -> Unit) {
        a.node(node).takeIf { it != 0 }?.let { eachMaterial(it, f) }
    }

    /** The material instances of every renderable whose material name (after "|") is [kind]. */
    private fun byKind(a: Body, kind: String, f: (MaterialInstance) -> Unit) {
        for ((n, e) in a.nodes()) if (n.substringAfter('|', "") == kind) eachMaterial(e, f)
    }

    /** The race drives the view; null: the car's data. */
    var pilot: Pilot? = null
        set(p) {
            field = p
            if (p != null && rivals == null && p.others.isNotEmpty()) rivals = Rivals(engine, loader, resources, scene, assets, p.others.size)
        }
    private var rivals: Rivals? = null

    private var shownDrive = -1

    /** The city while driving; the floor's reflection while parked (car.js hides its Reflector past 0.6), when the params and the scene allow it. */
    private fun showDriving() {
        val d = if (drive > 0.6f) 2 else if (drive > 0.02f) 1 else 0
        if (d == shownDrive) return
        shownDrive = d
        if (city != 0 && rm.hasComponent(city)) rm.setLayerMask(rm.getInstance(city), 0xff, if (d > 0 && rig.def.background.skyline) 1 else 0)
        rig.drive(d > 0); onDrive?.invoke(d > 0)
        val mirrorOn = d < 2 && params.reflect == Reflect.FLOOR && rig.def.floor.mirror
        // alone: layer 0, as everything; compared: this view's own bit, and the other tiles' bits (CompareView)
        val others = mirrorOthers
        val mask = if (others == null) (if (mirrorOn) 1 else 0) else (if (mirrorOn) MIRROR_BIT else 0) or (if (d < 2) others else 0)
        for (e in mirror.entities) if (rm.hasComponent(e)) rm.setLayerMask(rm.getInstance(e), 0xff, mask)
        view.setVisibleLayers(0xff, FLOOR_BIT or if (others == null) 1 else 1 or MIRROR_BIT)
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

    /** Every entity of the model's assets (car, its mirror, road): a compare tile's scene holds them too. */
    internal fun shared(): IntArray = asset.entities + road.entities

    /** The road moved (travel, bend, the marks' travel, speed): a compare tile's rig follows it. */
    internal var onRoad: ((Float, Float, Float, Float) -> Unit)? = null

    /** The car went from standing to driving or back: a compare tile's rig follows it. */
    internal var onDrive: ((Boolean) -> Unit)? = null

    /** The road's drawn skyline (0: none). */
    internal val skyline: Int get() = city

    /** Moving, as the chase view has it. */
    internal val driving: Boolean get() = shownDrive > 0

    /** The road's ground (0: none): a compare tile draws it with its own floor material. */
    internal val ground: Int get() = road.getFirstEntityByName("ground")

    /** The car's bounds: a compare tile's [Post] places its blob by them. */
    internal val carBox: com.google.android.filament.Box get() = asset.boundingBox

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

    /** The share of the camera's distance that is free of the world, and the one drawn. */
    private var free = 1f
    private var sight = 1f

    /** The camera: the orbit's [eye] parked, behind the car driving (car.js: from (-8.3, 3.1, 0) to (4.5, 0.6, 0)). */
    fun look(eye: FloatArray, offset: FloatArray) {
        val a = Motion.smooth(drive)
        // driving, the finger still turns the view: the chase camera swung by the orbit's offset
        val yaw = Math.toRadians(offset[0].toDouble() + (pilot?.lean ?: 0f)).toFloat()
        // a tall slot: the chase camera closer, the car from behind fills about two thirds of the width
        val pull = if (slotBackdrop) SLOT_CHASE_PULL else 1f
        val rel = Motion.lerp(floatArrayOf(0f, 0f, 0f), floatArrayOf((CHASE_EYE[0] - CHASE_TARGET[0]) * pull, (CHASE_EYE[1] - CHASE_TARGET[1]) * pull + offset[1] * 0.12f, (CHASE_EYE[2] - CHASE_TARGET[2]) * pull), offset[2])
        val c = kotlin.math.cos(yaw); val s = kotlin.math.sin(yaw)
        val chase = floatArrayOf(CHASE_TARGET[0] + rel[0] * c - rel[2] * s, CHASE_TARGET[1] + rel[1].coerceAtLeast(0.4f), CHASE_TARGET[2] + rel[0] * s + rel[2] * c)
        val far = Motion.lerp(eye, chase, a)
        // before the first wall or crown on the way: at once closer, slowly back ([step])
        free = Solid.keep(model.center, far, rig.free(model.center, far))
        sight = minOf(sight, free)
        val e = Motion.lerp(model.center, far, sight)
        // turned away from behind, look at the car itself, not the road ahead of it
        val toCar = (kotlin.math.abs(offset[0]) / 60f).coerceIn(0f, 1f)
        val t = Motion.lerp(model.center, Motion.lerp(CHASE_TARGET, model.center, toCar), a)
        rig.eye(e[0], e[1], e[2])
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

        /** The layer of what the floor does not reflect: itself, the light in the air. Every view but [Planar]'s shows it. */
        const val FLOOR_BIT = 0x20

        /** What lights a lamp, by its bit in [setLamps]' mask. */
        private val BITS = listOf("position", "dipped", "main", "fogFront", "fogRear", "brake", "reverse", "left", "right")

        /** The channel of the lights without a shadow (the fill, the neon, the street's): the car only. On the floor they would shine through the car. */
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
        // everything on the road repeats every [Motion.ROAD] m
        travel = CarLights.mod(travel + speed * dt, Motion.ROAD)
        markTravel = CarLights.mod(markTravel + speed * dt * roadStyle.move, Motion.ROAD)
        val p = pilot
        if (p != null) {
            moving = true
            rig.hold(p.place, p.pose.east.toDouble(), p.pose.south.toDouble(), p.pose.heading)
            rivals?.place(p.pose, p.others, dt)
        }
        if (travel != shownTravel || k != shownBend || p != null) {
            rig.road(travel, k, markTravel, speed); onRoad?.invoke(travel, k, markTravel, speed)
            shownTravel = travel; shownBend = k
        }
        if (rig.alive) moving = true
        if (sight < free - 0.002f) { sight += (free - sight) * (1f - kotlin.math.exp(-dt / 0.8f)); moving = true }
        // the driving view
        stoppedFor = if (s.speedKmh > 3f) 0f else stoppedFor + dt
        val was = drive
        drive = if (p != null) 1f else Motion.driveMode(drive, s.speedKmh, stoppedFor, dt)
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
        lit = CarLights.lit(model.flares, { mask and (1 shl BITS.indexOf(it)) != 0 }, CarModel.light, CarModel.light.tint(headTint))
        rig.lights(lit); onLights?.invoke(lit); body.glass.show(lit)
        val position = mask and 1 != 0; val dipped = mask and 2 != 0; val main = mask and 4 != 0; val brake = mask and 32 != 0
        val L = CarModel.light
        val tint = L.tint(headTint)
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
    }

    /** The road's look while driving ([CarModel.RoadStyle], Settings). */
    fun road(style: CarModel.RoadStyle) {
        roadStyle = style
        shownTravel = Float.NaN
        rig.style(style)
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

    /** The headlamps' colour (glass, glow, beams); [position] is kept for the API, the side lights share the glass. */
    fun lampTint(head: LampTint, @Suppress("UNUSED_PARAMETER") position: LampTint) {
        headTint = head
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
        rivals?.destroy()
        for (a in listOf(asset, road)) { scene.removeEntities(a.entities); loader.destroyAsset(a) }
        body.destroy()
        materials.destroyMaterials(); materials.destroy()
        loader.destroy(); resources.destroy()
        rig.destroy()
        floor.destroy()
        plateTexture?.let { engine.destroyTexture(it) }
        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
        engine.destroy()
    }
}
