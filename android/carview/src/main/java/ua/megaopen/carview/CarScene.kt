package ua.megaopen.carview

import android.content.res.AssetManager
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Colors
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The Filament side: the engine, the three assets (car, its lamp halos, the
 * road), the lights, and what changes each frame. Owned by [FilamentCarView], on its thread.
 *
 * A night scene with the camera's exposure at 1: every light and emissive value
 * below is in display units (1 = full white before tone mapping).
 */
internal class CarScene(private val assets: AssetManager, private val model: CarModel) {
    val engine: Engine = Engine.create()
    val renderer: Renderer = engine.createRenderer()
    val scene: Scene = engine.createScene()
    val view: View = engine.createView()
    private val cameraEntity = EntityManager.get().create()
    val camera: Camera = engine.createCamera(cameraEntity)
    private val key = EntityManager.get().create()
    private val fill = EntityManager.get().create()
    private val ibl: IndirectLight
    private val envTexture: Texture
    private val grading: ColorGrading

    private val materials = UbershaderProvider(engine)
    private val loader = AssetLoader(engine, materials, EntityManager.get())
    private val resources = ResourceLoader(engine)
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
    private var quality = Quality.MID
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
    private var travel = 0f
    private var spin = 0f
    private var shownLamps = -1

    init {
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

        // car.js: a white key light 1.6 from (3, 7, -5) with the shadows, a cool
        // fill #BFD5FF 0.6 from (-6, 3, 5); both aimed at the origin.
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1f, 1f, 1f).intensity(1.6f).direction(-3f, -7f, 5f)
            .castShadows(true).build(engine, key)
        scene.addEntity(key)
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(0.52f, 0.67f, 1f).intensity(0.6f).direction(6f, -3f, -5f)
            .castShadows(false).build(engine, fill)
        scene.addEntity(fill)
        // Headlamps: spot lights on the road, in the car's space (the car does not move).
        for ((i, at) in model.headlamps.withIndex()) {
            val side = if (at[2] < 0) -0.06f else 0.06f
            lowBeams += spot(at, floatArrayOf(1f, -0.10f, side), 900f, 26f, 30f)
            mainBeams += spot(at, floatArrayOf(1f, -0.035f, side * 0.5f), 2600f, 12f, 70f)
            if (i > 1) break
        }

        val t0 = android.os.SystemClock.elapsedRealtime()
        val (light, tex) = Env.build(engine, assets)
        android.util.Log.i("carview", "env: ${android.os.SystemClock.elapsedRealtime() - t0} ms")
        ibl = light; envTexture = tex
        scene.indirectLight = ibl

        view.scene = scene
        view.camera = camera
        // car.js: ACES filmic, exposure 1.25
        camera.setExposure(1.25f)
        grading = ColorGrading.Builder().toneMapper(ToneMapper.ACESLegacy()).build(engine)
        view.colorGrading = grading
        renderer.clearOptions = Renderer.ClearOptions().apply {
            clearColor = doubleArrayOf(0.007, 0.0075, 0.009, 1.0); clear = true
        }
        view.fogOptions = View.FogOptions().apply {
            enabled = true; distance = 12f; density = FOG_DENSITY; heightFalloff = 0.5f; maximumOpacity = 1f
            color = floatArrayOf(0.007f, 0.0075f, 0.009f)
        }
        setLamps(0)
    }

    private fun spot(at: FloatArray, dir: FloatArray, candela: Float, coneDeg: Float, falloff: Float): Int {
        val e = EntityManager.get().create()
        val r = Math.toRadians(coneDeg.toDouble()).toFloat()
        LightManager.Builder(LightManager.Type.FOCUSED_SPOT)
            .position(at[0] + 0.1f, at[1], at[2]).direction(dir[0], dir[1], dir[2])
            .color(1f, 0.93f, 0.82f).intensityCandela(candela).falloff(falloff)
            .spotLightCone(r * 0.55f, r).castShadows(false).build(engine, e)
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

    /** The city while driving; the floor's reflection while parked (car.js hides its Reflector past 0.6), never on LOW. */
    private fun showDriving() {
        val d = if (drive > 0.6f) 2 else if (drive > 0.02f) 1 else 0
        if (d == shownDrive) return
        shownDrive = d
        if (city != 0 && rm.hasComponent(city)) rm.setLayerMask(rm.getInstance(city), 0xff, if (d > 0) 1 else 0)
        val mirrorOn = d < 2 && quality != Quality.LOW
        for (e in mirror.renderableEntities) if (rm.hasComponent(e)) rm.setLayerMask(rm.getInstance(e), 0xff, if (mirrorOn) 1 else 0)
    }

    fun quality(q: Quality) {
        quality = q
        shownDrive = -1
        showDriving()
        view.dynamicResolutionOptions = View.DynamicResolutionOptions().apply {
            enabled = q.scale != 1f; minScale = q.scale; maxScale = q.scale
        }
        view.setShadowingEnabled(q.shadows)
        view.bloomOptions = view.bloomOptions.apply { enabled = q.bloom; strength = 0.12f; threshold = true }
        // FXAA always: MSAA smooths the geometry's edges, FXAA the thin highlights the studio
        // draws inside the paint and chrome, which MSAA does not touch. No TAA: the view stops
        // drawing a few frames after the car stands still, so its history would never settle.
        view.antiAliasing = View.AntiAliasing.FXAA
        view.multiSampleAntiAliasingOptions = View.MultiSampleAntiAliasingOptions().apply { enabled = q.msaa; sampleCount = 4 }
        view.ambientOcclusionOptions = view.ambientOcclusionOptions.apply {
            enabled = q.shadows; radius = 0.35f; intensity = 1.1f; power = 1.2f
        }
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
        view.fogOptions = view.fogOptions.apply { enabled = !on }
        applyBackdrop()
    }

    private fun applyBackdrop() {
        val c = if (slotBackdrop) SLOT_SKY else DEFAULT_SKY
        renderer.clearOptions = Renderer.ClearOptions().apply { clearColor = doubleArrayOf(c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), if (carOnlyOn) 0.0 else 1.0); clear = true }
        view.fogOptions = view.fogOptions.apply { color = c }
    }

    fun resize(w: Int, h: Int) {
        view.viewport = Viewport(0, 0, w, h)
        val aspect = w.toDouble() / h.coerceAtLeast(1)
        // Wide windows keep the height; narrow ones (a third of the screen, a
        // phone-like PiP) keep the car's length in: the field of view widens.
        if (aspect >= Motion.WIDE_ASPECT) camera.setProjection(30.0, aspect, 0.1, 200.0, Camera.Fov.VERTICAL)
        else camera.setProjection(Motion.narrowFovH(aspect), aspect, 0.1, 200.0, Camera.Fov.HORIZONTAL)
        // a tall slot gets a lighter dusk behind the car: a red car does not melt into a black backdrop
        val tall = aspect < Motion.TALL_ASPECT
        if (tall != slotBackdrop) { slotBackdrop = tall; applyBackdrop() }
    }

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
    }

    private companion object {
        const val FOG_DENSITY = 0.08f
        /** Backdrop and fog colour (linear): the near-black of the full screen, a blue-grey dusk for a tall slot. */
        /** The chase camera's distance in a tall slot (share of the full-screen one). */
        const val SLOT_CHASE_PULL = 0.78f
        val DEFAULT_SKY = floatArrayOf(0.007f, 0.0075f, 0.009f)
        val SLOT_SKY = floatArrayOf(0.035f, 0.05f, 0.08f)
        val CHASE_EYE = floatArrayOf(-8.3f, 3.1f, 0f)
        val CHASE_TARGET = floatArrayOf(4.5f, 0.6f, 0f)
    }

    /**
     * One step of the world for [s] over [dt] seconds; true while something is
     * still moving (a frame is needed again soon).
     */
    fun step(s: CarState, dt: Float, tSeconds: Double): Boolean {
        var moving = false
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
        val v = Motion.groundSpeed(s.speedKmh, s.lamps.reverse)
        travel += v * dt
        // The rims turn no more than 0.3 rad a frame: faster, the spokes strobe
        // (they seem to stand or turn back); capped, they read as "fast".
        spin -= Motion.spinStep(v * dt / model.wheelRadius)
        if (travel > 1e4f) travel -= Motion.DASH_SPACING * Motion.DASHES * 100
        if (travel < -1e4f) travel += Motion.DASH_SPACING * Motion.DASHES * 100
        spin %= (2 * Math.PI).toFloat()
        val wheel = Motion.wheelAngle(s.steeringDeg)
        wheelParts.forEachIndexed { i, p ->
            val steer = if (i < 2) Motion.rotation('y', wheel) else Motion.identity()
            val m = Motion.mul(steer, Motion.rotation('z', spin))
            for (q in p) tm.setTransform(tm.getInstance(q.entity), Motion.mul(q.base, m))
        }
        val k = Motion.curvature(s.steeringDeg, model.wheelbase) * roadStyle.bend
        markTravel += Motion.groundSpeed(s.speedKmh, s.lamps.reverse) * dt * roadStyle.move
        if (kotlin.math.abs(markTravel) > 1e4f) markTravel %= Motion.DASH_SPACING * Motion.DASHES
        for (mk in marks) {
            // the style's lanes: the solid pieces run along our lane's sides instead of the road's edges
            val z0 = if (mk.edge && roadStyle.lanes) kotlin.math.sign(mk.z0) * Motion.LANE_HALF else mk.z0
            val (x, z, yaw) = Motion.mark(mk.i, z0, markTravel, k, mk.spacing)
            tm.setTransform(tm.getInstance(mk.entity), Motion.mul(Motion.mul(Motion.translation(x, 0f, z), Motion.rotation('y', yaw)),
                Motion.identity().also { it[10] = roadStyle.width }))   // the style's width: the marks narrower across
        }
        if (kotlin.math.abs(v) > 0.05f) moving = true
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
        for (mk in marks) if (rm.hasComponent(mk.entity))
            rm.setLayerMask(rm.getInstance(mk.entity), 0xff, if (if (mk.edge) style.edges else style.dashes) 1 else 0)
        val c = CarModel.lineColor
        for (mk in marks) eachMaterial(mk.entity) { it.setParameter("baseColorFactor", Colors.RgbaType.LINEAR, c[0] * style.brightness, c[1] * style.brightness, c[2] * style.brightness, 1f) }
        view.fogOptions = view.fogOptions.apply { density = FOG_DENSITY * style.fog }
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

    fun destroy() {
        for (a in listOfNotNull(car, mirror, lamps, road)) { scene.removeEntities(a.entities); loader.destroyAsset(a) }
        materials.destroyMaterials(); materials.destroy()
        loader.destroy(); resources.destroy()
        engine.destroyIndirectLight(ibl)
        engine.destroyTexture(envTexture)
        plateTexture?.let { engine.destroyTexture(it) }
        engine.destroyColorGrading(grading)
        for (e in listOf(key, fill) + lowBeams + mainBeams) { engine.destroyEntity(e); EntityManager.get().destroy(e) }
        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
        engine.destroy()
    }
}
