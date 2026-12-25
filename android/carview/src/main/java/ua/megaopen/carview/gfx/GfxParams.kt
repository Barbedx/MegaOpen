package ua.megaopen.carview.gfx

import org.json.JSONObject

/**
 * Everything one frame of the car needs to know about graphics (docs/design/companion-graphics.md
 * §2.1): the output of [Resolve.resolve], the input of the renderer (FilamentCarView.gfx, the PC
 * viewer's applyGfx). The same keys and ids in Kotlin, in gfx.json and in gfx-vectors.json; no
 * Android here.
 *
 * The defaults are the preset «Середня» in the studio.
 */
data class GfxParams(
    /** Render scale, 0.5…2.0; below 1 with the FSR upscaler. */
    val scale: Float = 1f,
    /** Frame cap: 15 (thermal CRITICAL only), 30 or 60. */
    val fps: Int = 30,
    val backend: Backend = Backend.GLES,
    val aa: Aa = Aa.ADAPTIVE,
    val shadows: Shadows = Shadows.HARD,
    /** The key light's shadow map, px: 1024, 2048 or 4096. */
    val shadowRes: Int = 1024,
    /** Penumbra of [Shadows.SOFT], 0…1. */
    val shadowSoft: Float = 0.5f,
    val ao: Ao = Ao.LOW,
    /** Bloom strength, 0…1; 0 = off. */
    val bloom: Float = 0.12f,
    val tone: Tone = Tone.ACES,
    /** The user's exposure shift in stops, −2…+2, on top of the scene's base exposure. */
    val ev: Float = 0f,
    val reflect: Reflect = Reflect.FLOOR,
    val ibl: Ibl = Ibl.HIGH,
    /** Procedural noise on the floor (grain, puddles). */
    val noise: Noise = Noise.OFF,
    /** Normal mapping of the floor's grain. */
    val normal: Switch = Switch.OFF,
    /** The floor's roughness map (the grain, the wet patches). */
    val rough: Switch = Switch.OFF,
    /** Subsurface scattering (lamp plastic, snow). */
    val sss: Switch = Switch.OFF,
    val caustics: Switch = Switch.OFF,
    /** Fresnel rim light along the body's edges. */
    val rim: Switch = Switch.OFF,
    val fog: Fog = Fog.SIMPLE,
    /** The lighting scene drawn (scenes.json id; never "auto": [Resolve] picks day or night). */
    val scene: String = "studio",
) {
    /** The frame budget, ms. */
    val budgetMs: Float get() = 1000f / fps

    fun toJson(): JSONObject = JSONObject()
        .put("scale", scale.toDouble()).put("fps", fps).put("backend", backend.id).put("aa", aa.id)
        .put("shadows", shadows.id).put("shadowRes", shadowRes).put("shadowSoft", shadowSoft.toDouble())
        .put("ao", ao.id).put("bloom", bloom.toDouble()).put("tone", tone.id).put("ev", ev.toDouble())
        .put("reflect", reflect.id).put("ibl", ibl.id)
        .put("noise", noise.id).put("normal", normal.id).put("rough", rough.id).put("sss", sss.id)
        .put("caustics", caustics.id).put("rim", rim.id).put("fog", fog.id).put("scene", scene)

    /** Every key in range ([LIMITS]): what [Resolve] always returns. */
    fun clamped(): GfxParams = copy(
        scale = scale.coerceIn(SCALE_MIN, SCALE_MAX),
        fps = FPS.lastOrNull { it <= fps } ?: FPS.first(),
        shadowRes = SHADOW_RES.lastOrNull { it <= shadowRes } ?: SHADOW_RES.first(),
        shadowSoft = shadowSoft.coerceIn(0f, 1f),
        bloom = bloom.coerceIn(0f, 1f),
        ev = ev.coerceIn(EV_MIN, EV_MAX),
    )

    companion object {
        const val SCALE_MIN = 0.5f
        const val SCALE_MAX = 2.0f
        const val EV_MIN = -2f
        const val EV_MAX = 2f
        val FPS = listOf(15, 30, 60)
        val SHADOW_RES = listOf(1024, 2048, 4096)

        /**
         * One object of params as JSON; a missing key keeps [base]'s value, an unknown key or a
         * value that is no id is ignored (a preset in gfx.json lists them all).
         */
        fun fromJson(o: JSONObject, base: GfxParams = GfxParams()): GfxParams = GfxOver.fromJson(o).on(base).copy(
            backend = idOf<Backend>(o.optString("backend")) ?: base.backend,
            scene = o.optString("scene").ifEmpty { base.scene },
        )
    }
}

/** An enum whose JSON form is [id]. */
interface Id { val id: String }

inline fun <reified E> idOf(s: String?): E? where E : Enum<E>, E : Id = enumValues<E>().firstOrNull { it.id == s }

/** Filament's backend (§1.1); a change rebuilds the engine. */
enum class Backend(override val id: String) : Id { GLES("gles"), VULKAN("vulkan") }

/**
 * Anti-aliasing. [ADAPTIVE]: [MSAA4_FXAA] in motion, one frame at scale 2 (SSAA 2×2) once the car
 * and the finger stop. [TAA]: 8 frames after the last motion so its history settles.
 */
enum class Aa(override val id: String) : Id {
    OFF("off"), FXAA("fxaa"), MSAA2("msaa2"), MSAA4("msaa4"), MSAA4_FXAA("msaa4_fxaa"), TAA("taa"), ADAPTIVE("adaptive")
}

/** [BLOB]: a dark patch under the body (one quad), no shadow map. [HARD]: PCF. [SOFT]: PCSS. */
enum class Shadows(override val id: String) : Id { OFF("off"), BLOB("blob"), HARD("hard"), SOFT("soft") }

enum class Ao(override val id: String) : Id { OFF("off"), LOW("low"), HIGH("high") }

/** Tone mappers: ACESLegacy, Filmic, AgX, PBRNeutral. */
enum class Tone(override val id: String) : Id { ACES("aces"), FILMIC("filmic"), AGX("agx"), NEUTRAL("neutral") }

/** [FLOOR]: the mirrored car under the see-through floor. [SSR]: screen-space reflections. */
enum class Reflect(override val id: String) : Id { OFF("off"), FLOOR("floor"), SSR("ssr") }

/** [LOW]: one layer of grain. [HIGH]: a second, finer layer. */
enum class Noise(override val id: String) : Id { OFF("off"), LOW("low"), HIGH("high") }

enum class Switch(override val id: String) : Id { OFF("off"), ON("on") }

/** [SIMPLE]: Filament's distance and height fog, the scene's numbers. */
enum class Fog(override val id: String) : Id { OFF("off"), SIMPLE("simple") }

/** The environment cube: 256 px ([LOW]) or 512 px ([HIGH]). */
enum class Ibl(override val id: String, val px: Int) : Id { LOW("low", 256), HIGH("high", 512) }

/**
 * Where a view is drawn (§3 «Бюджет малих вікон»). [FULL]: the overview, «Машинка». [SIDE]: the
 * preview beside a settings page. [SMALL]: PiP, the launcher's slot, the door window, and every
 * live view but the touched one when several run. [TILE]: a compare tile.
 */
enum class Surface(override val id: String) : Id { FULL("full"), SIDE("side"), SMALL("small"), TILE("tile") }

/** PowerManager's thermal status (API 29+), in its order; [NONE] also when the unit says nothing. */
enum class Thermal(override val id: String) : Id {
    NONE("none"), LIGHT("light"), MODERATE("moderate"), SEVERE("severe"), CRITICAL("critical"), EMERGENCY("emergency"), SHUTDOWN("shutdown");

    companion object {
        /** PowerManager.THERMAL_STATUS_* (0…6) to a [Thermal]. */
        fun of(status: Int): Thermal = entries.getOrElse(status.coerceAtLeast(0)) { SHUTDOWN }
    }
}
