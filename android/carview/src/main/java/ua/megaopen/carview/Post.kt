package ua.megaopen.carview

import android.util.Log
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.LightManager
import com.google.android.filament.Scene
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.Ao
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Reflect
import ua.megaopen.carview.gfx.SceneDef
import ua.megaopen.carview.gfx.Shadows
import ua.megaopen.carview.gfx.Tone
import ua.megaopen.carview.gfx.brightness
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

/**
 * [GfxParams] onto a Filament [View] (docs/design/companion-graphics.md §2.1, §6): every key but
 * `backend` (the engine, FilamentCarView) and `ibl` (the environment, SceneRig) acts live,
 * without rebuilding anything but the sun's shadow map when [GfxParams.shadowRes] changes.
 *
 * - `scale`: dynamic resolution pinned at min = max; below 1 with FSR (quality MEDIUM), above 1
 *   supersampled.
 * - `aa`: FXAA, MSAA 2/4, both, TAA (with MSAA 4, as «Ультра» lists it). [Aa.ADAPTIVE] is
 *   MSAA 4 + FXAA in motion; [still] turns it into one SSAA 2×2 frame (scale 2) once the car
 *   stands, which FilamentCarView draws before it sleeps. TAA's 8 settle frames are the loop's.
 * - `shadows`: [Shadows.BLOB] a dark patch under the body (one disc, no shadow map), [Shadows.HARD]
 *   PCF, [Shadows.SOFT] PCSS with [GfxParams.shadowSoft] as the penumbra's scale.
 * - `shadowRes`: the map size of the scene's shadow-casting directional lights. Filament 1.74 has
 *   no live setter for a light's shadow options, so the light component is rebuilt in place (same
 *   entity, colour, intensity, direction): the rig's sun stays the rig's. A rig that builds its
 *   lights again has CarScene call [relight].
 * - `ao`: SAO; [Ao.HIGH] at high quality and bilateral upsampling.
 * - `reflect`: [Reflect.SSR] adds screen-space reflections on top of the floor's picture ([Planar], the rig's).
 */
internal class Post(
    private val engine: Engine,
    private val view: View,
    private val camera: Camera,
    private val scene: Scene,
    private val loader: AssetLoader,
    private val resources: ResourceLoader,
    /** The car's bounds: the blob's place and size. */
    private val carBox: Box,
) {
    private var grading: ColorGrading? = null
    private var tone: Tone? = null
    private var params: GfxParams? = null
    private var still = false
    /** Shadow map size applied per light entity (rebuilt only when it changes). */
    private val sunRes = HashMap<Int, Int>()
    private var blob: FilamentAsset? = null
    private var blobShown = false

    fun apply(p: GfxParams, sceneDef: SceneDef) {
        params = p
        still = false
        frame(p)
        view.bloomOptions = view.bloomOptions.apply { enabled = p.bloom > 0f; strength = p.bloom * BLOOM; threshold = true }
        shadows(p)
        view.ambientOcclusionOptions = view.ambientOcclusionOptions.apply {
            enabled = p.ao != Ao.OFF; radius = 0.35f; intensity = 1.1f; power = 1.2f
            val high = p.ao == Ao.HIGH
            // LOW: Filament's defaults
            quality = if (high) View.QualityLevel.HIGH else View.QualityLevel.LOW
            lowPassFilter = if (high) View.QualityLevel.HIGH else View.QualityLevel.MEDIUM
            upsampling = if (high) View.QualityLevel.HIGH else View.QualityLevel.LOW
            // no bent normals: they took the whole reflection off the rims, black inside their arches
            bentNormals = false
        }
        view.screenSpaceReflectionsOptions = view.screenSpaceReflectionsOptions.apply { enabled = p.reflect == Reflect.SSR }
        if (p.tone != tone) {
            val g = ColorGrading.Builder().toneMapper(mapper(p.tone)).build(engine)
            view.colorGrading = g
            grading?.let { engine.destroyColorGrading(it) }
            grading = g; tone = p.tone
        }
        // Filament's number is how much light makes white: the more, the darker
        camera.setExposure(1f / brightness(sceneDef, p.ev))
    }

    /**
     * The still frame of [Aa.ADAPTIVE]: [on] draws at scale 2 (SSAA 2×2) without FXAA
     * (the supersampling is the anti-aliasing; [STILL_MSAA_PX]); off goes back to the params. Returns whether the
     * view is now in the still frame (always false for any other aa).
     */
    fun still(on: Boolean): Boolean {
        val p = params ?: return false
        if (p.aa != Aa.ADAPTIVE) return false
        if (on != still) { still = on; frame(p) }
        return still
    }

    /** The resolution scale and the anti-aliasing, for the params or the still frame. */
    private fun frame(p: GfxParams) {
        val scale = if (still) STILL_SCALE else p.scale
        view.dynamicResolutionOptions = View.DynamicResolutionOptions().apply {
            enabled = scale != 1f; minScale = scale; maxScale = scale
            // below 1: FSR's upscaler (quality MEDIUM and up), else the edges turn to steps
            if (scale < 1f) { quality = View.QualityLevel.MEDIUM; sharpness = FSR_SHARPNESS }
        }
        // FXAA with MSAA: MSAA smooths the geometry's edges, FXAA the thin highlights the studio
        // draws inside the paint and chrome, which MSAA does not touch.
        val v = view.viewport
        val aa = if (still) (if (v.width * v.height <= STILL_MSAA_PX) Aa.MSAA4 else Aa.OFF) else p.aa
        val fxaa = aa == Aa.FXAA || aa == Aa.MSAA4_FXAA || aa == Aa.ADAPTIVE
        val samples = when (aa) { Aa.MSAA2 -> 2; Aa.MSAA4, Aa.MSAA4_FXAA, Aa.ADAPTIVE, Aa.TAA -> 4; else -> 0 }
        view.antiAliasing = if (fxaa) View.AntiAliasing.FXAA else View.AntiAliasing.NONE
        view.multiSampleAntiAliasingOptions = View.MultiSampleAntiAliasingOptions().apply {
            enabled = samples > 0; sampleCount = if (samples > 0) samples else 4
        }
        view.temporalAntiAliasingOptions = view.temporalAntiAliasingOptions.apply { enabled = aa == Aa.TAA }
    }

    private fun shadows(p: GfxParams) {
        val map = p.shadows >= Shadows.HARD
        view.setShadowingEnabled(map)
        if (map) {
            view.setShadowType(if (p.shadows == Shadows.SOFT) View.ShadowType.PCSS else View.ShadowType.PCF)
            view.softShadowOptions = View.SoftShadowOptions().apply { penumbraScale = PENUMBRA_MIN + p.shadowSoft * PENUMBRA_SPAN }
            sun(p.shadowRes)
        }
        showBlob(p.shadows == Shadows.BLOB)
    }

    /** The rig built its lights again (a scene change): their shadow maps are set again. */
    fun relight() {
        sunRes.clear()
        params?.let { if (it.shadows >= Shadows.HARD) sun(it.shadowRes) }
    }

    /** Every directional shadow caster in the scene gets a [res] px map (rebuilt in place). */
    private fun sun(res: Int) {
        val lm = engine.lightManager
        val suns = ArrayList<Int>()
        scene.forEach { e ->
            if (lm.hasComponent(e)) {
                val i = lm.getInstance(e)
                val t = lm.getType(i)
                if ((t == LightManager.Type.DIRECTIONAL || t == LightManager.Type.SUN) && lm.isShadowCaster(i)) suns += e
            }
        }
        for (e in suns) {
            // a light never seen is at Filament's default map (1024): rebuilt once all the same,
            // so whatever the rig set, the map is ours from here on
            if (sunRes[e] == res) continue
            val i = lm.getInstance(e)
            val type = lm.getType(i)
            val color = lm.getColor(i, FloatArray(3))
            val dir = lm.getDirection(i, FloatArray(3))
            val intensity = lm.getIntensity(i)
            val sunRadius = lm.getSunAngularRadius(i)
            val haloSize = lm.getSunHaloSize(i)
            val haloFalloff = lm.getSunHaloFalloff(i)
            lm.destroy(e)
            LightManager.Builder(type)
                .color(color[0], color[1], color[2]).intensity(intensity).direction(dir[0], dir[1], dir[2])
                .sunAngularRadius(sunRadius).sunHaloSize(haloSize).sunHaloFalloff(haloFalloff)
                .castShadows(true).shadowOptions(LightManager.ShadowOptions().apply { mapSize = res; shadowBulbRadius = BULB })
                .build(engine, e)
            sunRes[e] = res
            Log.i(TAG, "shadow map ${res}px on light $e")
        }
    }

    private fun showBlob(on: Boolean) {
        if (on == blobShown) return
        val b = blob ?: (if (on) makeBlob() else null) ?: return
        if (on) scene.addEntities(b.entities) else scene.removeEntities(b.entities)
        blobShown = on
    }

    /**
     * The blob: an elliptic disc on the floor under the body, black, its alpha falling from the
     * middle to the rim (vertex colours, unlit, blended). A glb made here ([Blob]) and loaded
     * through the car's own loader, so no material of our own is needed.
     */
    private fun makeBlob(): FilamentAsset? {
        val c = carBox.center; val h = carBox.halfExtent
        val glb = Blob.glb(c[0], c[1] - h[1] + BLOB_LIFT, c[2], h[0] * BLOB_GROW, h[2] * BLOB_GROW)
        val buf = ByteBuffer.allocateDirect(glb.size).order(ByteOrder.nativeOrder()).put(glb).also { it.flip() }
        val a = loader.createAsset(buf)
        if (a == null) { Log.w(TAG, "blob: cannot load"); return null }
        resources.loadResources(a)
        a.releaseSourceData()
        val rm = engine.renderableManager
        for (e in a.renderableEntities) if (rm.hasComponent(e)) {
            val i = rm.getInstance(e)
            rm.setCastShadows(i, false); rm.setReceiveShadows(i, false)
            rm.setPriority(i, BLOB_PRIORITY)   // after the floor
            rm.setLayerMask(i, 0xff, CarScene.FLOOR_BIT)
        }
        blob = a
        return a
    }

    private fun mapper(t: Tone): ToneMapper = when (t) {
        Tone.ACES -> ToneMapper.ACESLegacy()
        Tone.FILMIC -> ToneMapper.Filmic()
        Tone.AGX -> ToneMapper.Agx()
        Tone.NEUTRAL -> ToneMapper.PBRNeutralToneMapper()
    }

    /** Before the loader is destroyed (the blob is its asset). */
    fun destroy() {
        blob?.let { if (blobShown) scene.removeEntities(it.entities); loader.destroyAsset(it) }
        blob = null; blobShown = false
        grading?.let { engine.destroyColorGrading(it) }
        grading = null
    }

    private companion object {
        const val TAG = "carview"
        /** [Aa.ADAPTIVE]'s still frame: SSAA 2×2. */
        const val STILL_SCALE = 2f
        const val FSR_SHARPNESS = 0.9f
        /** [GfxParams.shadowSoft] 0…1 onto PCSS's penumbra scale 0.5…3.5 (Filament's default is 1). */
        const val PENUMBRA_MIN = 0.5f
        const val PENUMBRA_SPAN = 3f
        /** Filament shares its strength out among the mips (6): at 0.2 of it nothing but the brightest lamp showed. */
        const val BLOOM = 5f
        /** The size of the light PCSS counts with, m (Filament's 2 cm gives an edge as sharp as [Shadows.HARD]'s). */
        const val BULB = 0.08f
        /** The still frame has MSAA too in a window this small, px: thin gaps between the panels fall between 2×2 samples. */
        const val STILL_MSAA_PX = 500_000
        /** The blob: above the floor (no z-fight), a bit past the body, drawn after the floor. */
        const val BLOB_LIFT = 0.006f
        const val BLOB_GROW = 1.12f
        const val BLOB_PRIORITY = 6
    }
}

/** The blob shadow's mesh as a glb (glTF 2.0 binary): pure, no Filament. */
internal object Blob {
    private const val SEGMENTS = 32
    /** Rings from the middle out: (radius share, alpha). */
    private val RINGS = listOf(0f to 0.62f, 0.55f to 0.5f, 0.82f to 0.22f, 1f to 0f)

    /** A disc centred at ([x], [y], [z]) with half-axes [rx] (along x) and [rz] (along z). */
    fun glb(x: Float, y: Float, z: Float, rx: Float, rz: Float): ByteArray {
        val pos = ArrayList<Float>(); val col = ArrayList<Float>(); val idx = ArrayList<Int>()
        pos += listOf(0f, 0f, 0f); col += listOf(0f, 0f, 0f, RINGS[0].second)
        for (r in 1 until RINGS.size) for (s in 0 until SEGMENTS) {
            val a = 2.0 * Math.PI * s / SEGMENTS
            pos += listOf((cos(a) * RINGS[r].first).toFloat(), 0f, (sin(a) * RINGS[r].first).toFloat())
            col += listOf(0f, 0f, 0f, RINGS[r].second)
        }
        for (s in 0 until SEGMENTS) idx += listOf(0, 1 + (s + 1) % SEGMENTS, 1 + s)
        for (r in 1 until RINGS.size - 1) {
            val a0 = 1 + (r - 1) * SEGMENTS; val b0 = 1 + r * SEGMENTS
            for (s in 0 until SEGMENTS) {
                val s1 = (s + 1) % SEGMENTS
                idx += listOf(a0 + s, a0 + s1, b0 + s, a0 + s1, b0 + s1, b0 + s)
            }
        }
        val n = pos.size / 3
        val posLen = pos.size * 4; val colLen = col.size * 4; val idxLen = idx.size * 2
        val bin = ByteBuffer.allocate(posLen + colLen + pad4(idxLen)).order(ByteOrder.LITTLE_ENDIAN)
        pos.forEach { bin.putFloat(it) }; col.forEach { bin.putFloat(it) }; idx.forEach { bin.putShort(it.toShort()) }
        val json = """{"asset":{"version":"2.0"},"extensionsUsed":["KHR_materials_unlit"],"scene":0,"scenes":[{"nodes":[0]}],""" +
            """"nodes":[{"name":"blob","mesh":0,"translation":[$x,$y,$z],"scale":[$rx,1,$rz]}],""" +
            """"meshes":[{"primitives":[{"attributes":{"POSITION":0,"COLOR_0":1},"indices":2,"material":0}]}],""" +
            """"materials":[{"name":"blob","alphaMode":"BLEND","doubleSided":true,""" +
            """"pbrMetallicRoughness":{"baseColorFactor":[1,1,1,1],"metallicFactor":0,"roughnessFactor":1},"extensions":{"KHR_materials_unlit":{}}}],""" +
            """"buffers":[{"byteLength":${bin.capacity()}}],""" +
            """"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":$posLen,"target":34962},""" +
            """{"buffer":0,"byteOffset":$posLen,"byteLength":$colLen,"target":34962},""" +
            """{"buffer":0,"byteOffset":${posLen + colLen},"byteLength":$idxLen,"target":34963}],""" +
            """"accessors":[{"bufferView":0,"componentType":5126,"count":$n,"type":"VEC3","min":[-1,0,-1],"max":[1,0,1]},""" +
            """{"bufferView":1,"componentType":5126,"count":$n,"type":"VEC4"},""" +
            """{"bufferView":2,"componentType":5123,"count":${idx.size},"type":"SCALAR"}]}"""
        val j = json.toByteArray(Charsets.UTF_8)
        val jLen = pad4(j.size)
        val total = 12 + 8 + jLen + 8 + bin.capacity()
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(GLTF).putInt(2).putInt(total)
        out.putInt(jLen).putInt(JSON).put(j)
        repeat(jLen - j.size) { out.put(' '.code.toByte()) }
        out.putInt(bin.capacity()).putInt(BIN).put(bin.array())
        return out.array()
    }

    private fun pad4(n: Int) = (n + 3) and 3.inv()
    private const val GLTF = 0x46546C67
    private const val JSON = 0x4E4F534A
    private const val BIN = 0x004E4942
}
