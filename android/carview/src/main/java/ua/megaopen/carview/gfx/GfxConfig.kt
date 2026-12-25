package ua.megaopen.carview.gfx

import org.json.JSONObject

/**
 * What the user chose for graphics (§2): one JSON line in the app's DataStore (key `gfx`), the
 * same line the PC viewer takes.
 *
 *     {"v":2,"preset":"auto","scene":"studio","backend":"gles","over":{"aa":"taa","ev":0.3},"small":"eco"}
 *
 * [over] holds only what the user pinned by hand: empty is the bare preset; anything in it shows
 * «Свій (на основі …)» with «Скинути до пресета». There is no "custom" preset.
 *
 * Reading forgives: an unknown key, a wrong type or an unknown id is dropped (the rest is kept);
 * text that is no JSON is the default. v1 had [GfxOver.ev] the other way round (more was darker): its
 * sign is turned as the line is read, so the picture stays as the user set it.
 */
data class GfxConfig(
    val preset: Preset = Preset.AUTO,
    /** A scenes.json id, or "auto" («Як надворі»: night with the dipped beams or side lights on, else day). */
    val scene: String = DEFAULT_SCENE,
    val backend: Backend = Backend.GLES,
    val over: GfxOver = GfxOver(),
    /** PiP, the slot, the door window: [Small.ECO] its own budget, [Small.SAME] as the full screen. */
    val small: Small = Small.ECO,
) {
    val custom: Boolean get() = !over.isEmpty()

    /** Picking a preset drops every pinned value, as in games (owner, 2026-12-13): «Свій» only after a manual change. */
    fun withPreset(p: Preset): GfxConfig = copy(preset = p, over = GfxOver())

    fun toJson(): JSONObject = JSONObject().put("v", VERSION).put("preset", preset.id).put("scene", scene)
        .put("backend", backend.id).put("over", over.toJson()).put("small", small.id)

    /** The DataStore form. */
    fun encode(): String = toJson().toString()

    companion object {
        const val VERSION = 2
        const val DEFAULT_SCENE = "studio"
        const val AUTO_SCENE = "auto"
        private val SCENE_ID = Regex("[a-z0-9_-]{1,32}")

        fun fromJson(o: JSONObject): GfxConfig {
            val d = GfxConfig()
            return GfxConfig(
                preset = idOf<Preset>(o.optString("preset")) ?: d.preset,
                scene = o.optString("scene").takeIf { SCENE_ID.matches(it) } ?: d.scene,
                backend = idOf<Backend>(o.optString("backend")) ?: d.backend,
                over = o.optJSONObject("over")?.let { GfxOver.fromJson(it) }?.let { if (o.optInt("v", VERSION) < 2 && it.ev != null) it.copy(ev = 0f - it.ev) else it } ?: d.over,
                small = idOf<Small>(o.optString("small")) ?: d.small,
            )
        }

        /** The DataStore's line; null, blank or broken: the default (Auto). */
        fun decode(s: String?): GfxConfig =
            if (s.isNullOrBlank()) GfxConfig() else try { fromJson(JSONObject(s)) } catch (_: Exception) { GfxConfig() }
    }
}

/** The presets the user picks; [AUTO] follows the device class and the governor (§3). */
enum class Preset(override val id: String) : Id {
    AUTO("auto"), LOW("low"), MID("mid"), HIGH("high"), ULTRA("ultra");

    /** One step lower (thermal MODERATE's ceiling); LOW stays. */
    fun lower(): Preset = when (this) { ULTRA -> HIGH; HIGH -> MID; else -> LOW }
}

enum class Small(override val id: String) : Id { ECO("eco"), SAME("same") }

/**
 * The keys of [GfxParams] the user pinned by hand; null = the preset's. [backend] and [scene] are
 * not here: they are [GfxConfig]'s own choices, never a preset's.
 */
data class GfxOver(
    val scale: Float? = null,
    val fps: Int? = null,
    val aa: Aa? = null,
    val shadows: Shadows? = null,
    val shadowRes: Int? = null,
    val shadowSoft: Float? = null,
    val ao: Ao? = null,
    val bloom: Float? = null,
    val tone: Tone? = null,
    val ev: Float? = null,
    val reflect: Reflect? = null,
    val ibl: Ibl? = null,
    val noise: Noise? = null,
    val normal: Switch? = null,
    val rough: Switch? = null,
    val sss: Switch? = null,
    val caustics: Switch? = null,
    val rim: Switch? = null,
    val fog: Fog? = null,
    val lamps: Lamps? = null,
    val world: World? = null,
    val detail: Detail? = null,
) {
    fun isEmpty(): Boolean = this == GfxOver()

    /** [p] with every pinned key put on it (not clamped: [GfxParams.clamped]). */
    fun on(p: GfxParams): GfxParams = p.copy(
        scale = scale ?: p.scale, fps = fps ?: p.fps, aa = aa ?: p.aa, shadows = shadows ?: p.shadows,
        shadowRes = shadowRes ?: p.shadowRes, shadowSoft = shadowSoft ?: p.shadowSoft, ao = ao ?: p.ao,
        bloom = bloom ?: p.bloom, tone = tone ?: p.tone, ev = ev ?: p.ev, reflect = reflect ?: p.reflect, ibl = ibl ?: p.ibl,
        noise = noise ?: p.noise, normal = normal ?: p.normal, rough = rough ?: p.rough, sss = sss ?: p.sss,
        caustics = caustics ?: p.caustics, rim = rim ?: p.rim, fog = fog ?: p.fog,
        lamps = lamps ?: p.lamps, world = world ?: p.world, detail = detail ?: p.detail,
    )

    fun toJson(): JSONObject = JSONObject().apply {
        scale?.let { put("scale", it.toDouble()) }; fps?.let { put("fps", it) }; aa?.let { put("aa", it.id) }
        shadows?.let { put("shadows", it.id) }; shadowRes?.let { put("shadowRes", it) }
        shadowSoft?.let { put("shadowSoft", it.toDouble()) }; ao?.let { put("ao", it.id) }
        bloom?.let { put("bloom", it.toDouble()) }; tone?.let { put("tone", it.id) }; ev?.let { put("ev", it.toDouble()) }
        reflect?.let { put("reflect", it.id) }; ibl?.let { put("ibl", it.id) }
        noise?.let { put("noise", it.id) }; normal?.let { put("normal", it.id) }; rough?.let { put("rough", it.id) }
        sss?.let { put("sss", it.id) }; caustics?.let { put("caustics", it.id) }; rim?.let { put("rim", it.id) }; fog?.let { put("fog", it.id) }
        lamps?.let { put("lamps", it.id) }; world?.let { put("world", it.id) }; detail?.let { put("detail", it.id) }
    }

    companion object {
        fun fromJson(o: JSONObject) = GfxOver(
            scale = o.num("scale")?.toFloat(),
            fps = o.num("fps")?.toInt(),
            aa = idOf<Aa>(o.str("aa")),
            shadows = idOf<Shadows>(o.str("shadows")),
            shadowRes = o.num("shadowRes")?.toInt(),
            shadowSoft = o.num("shadowSoft")?.toFloat(),
            ao = idOf<Ao>(o.str("ao")),
            bloom = o.num("bloom")?.toFloat(),
            tone = idOf<Tone>(o.str("tone")),
            ev = o.num("ev")?.toFloat(),
            reflect = idOf<Reflect>(o.str("reflect")),
            ibl = idOf<Ibl>(o.str("ibl")),
            noise = idOf<Noise>(o.str("noise")),
            normal = idOf<Switch>(o.str("normal")),
            rough = idOf<Switch>(o.str("rough")),
            sss = idOf<Switch>(o.str("sss")),
            caustics = idOf<Switch>(o.str("caustics")),
            rim = idOf<Switch>(o.str("rim")),
            fog = idOf<Fog>(o.str("fog")),
            lamps = idOf<Lamps>(o.str("lamps")),
            world = idOf<World>(o.str("world")),
            detail = idOf<Detail>(o.str("detail")),
        )

        private fun JSONObject.num(k: String): Double? = (opt(k) as? Number)?.toDouble()?.takeIf { it.isFinite() }
        private fun JSONObject.str(k: String): String? = opt(k) as? String
    }
}
