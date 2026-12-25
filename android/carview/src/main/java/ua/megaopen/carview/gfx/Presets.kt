package ua.megaopen.carview.gfx

import org.json.JSONObject

/**
 * assets/carview/gfx.json as data: the four presets, the small windows' eco caps, the device
 * classes, the governor's numbers, the thermal limits. Pure; the app reads it once
 * ([load]) and hands it to [Resolve] and [Governor].
 */
class Presets(
    /** [Preset.LOW] … [Preset.ULTRA]; never [Preset.AUTO]. tone and ev are the defaults (the scene's). */
    val presets: Map<Preset, GfxParams>,
    val eco: Eco,
    val classes: ClassTable,
    val governor: GovernorRules,
    val thermal: ThermalRules,
) {
    /** The preset's params; [Preset.AUTO] has none of its own (resolve the class first). */
    operator fun get(p: Preset): GfxParams = presets[p] ?: presets.getValue(Preset.MID)

    /** Caps for [Surface.SMALL] under [Small.ECO]: each lowers a key, never raises it. */
    data class Eco(
        val fps: Int = 30,
        val reflect: Reflect = Reflect.FLOOR,
        val ao: Ao = Ao.OFF,
        val shadows: Shadows = Shadows.HARD,
        val shadowRes: Int = 1024,
        val ibl: Ibl = Ibl.LOW,
        val noise: Noise = Noise.LOW,
        val normal: Switch = Switch.OFF,
        val sss: Switch = Switch.OFF,
        val caustics: Switch = Switch.OFF,
        val fog: Fog = Fog.SIMPLE,
        val lamps: Lamps = Lamps.SIMPLE,
        val world: World = World.NEAR,
    ) {
        fun on(p: GfxParams): GfxParams = p.copy(
            fps = minOf(p.fps, fps),
            reflect = minOf(p.reflect, reflect),
            ao = minOf(p.ao, ao),
            shadows = minOf(p.shadows, shadows),
            shadowRes = minOf(p.shadowRes, shadowRes),
            ibl = minOf(p.ibl, ibl),
            noise = minOf(p.noise, noise),
            normal = minOf(p.normal, normal),
            sss = minOf(p.sss, sss),
            caustics = minOf(p.caustics, caustics),
            fog = minOf(p.fog, fog),
            lamps = minOf(p.lamps, lamps),
            world = minOf(p.world, world),
        )
    }

    data class ThermalRules(val severeFps: Int = 30, val criticalFps: Int = 15)

    companion object {
        const val FILE = "carview/gfx.json"

        fun parse(text: String): Presets {
            val o = JSONObject(text)
            val ps = o.getJSONObject("presets")
            val presets = Preset.entries.filter { it != Preset.AUTO }.associateWith { p ->
                GfxParams.fromJson(ps.getJSONObject(p.id))
            }
            val e = o.optJSONObject("eco") ?: JSONObject()
            val d = Eco()
            val eco = Eco(
                fps = e.optInt("fps", d.fps),
                reflect = idOf<Reflect>(e.optString("reflect")) ?: d.reflect,
                ao = idOf<Ao>(e.optString("ao")) ?: d.ao,
                shadows = idOf<Shadows>(e.optString("shadows")) ?: d.shadows,
                shadowRes = e.optInt("shadowRes", d.shadowRes),
                ibl = idOf<Ibl>(e.optString("ibl")) ?: d.ibl,
                noise = idOf<Noise>(e.optString("noise")) ?: d.noise,
                normal = idOf<Switch>(e.optString("normal")) ?: d.normal,
                sss = idOf<Switch>(e.optString("sss")) ?: d.sss,
                caustics = idOf<Switch>(e.optString("caustics")) ?: d.caustics,
                fog = idOf<Fog>(e.optString("fog")) ?: d.fog,
                lamps = idOf<Lamps>(e.optString("lamps")) ?: d.lamps,
                world = idOf<World>(e.optString("world")) ?: d.world,
            )
            val t = o.optJSONObject("thermal") ?: JSONObject()
            return Presets(
                presets = presets,
                eco = eco,
                classes = ClassTable.fromJson(o.getJSONObject("classes")),
                governor = GovernorRules.fromJson(o.optJSONObject("governor") ?: JSONObject()),
                thermal = ThermalRules(t.optInt("severeFps", 30), t.optInt("criticalFps", 15)),
            )
        }

        fun load(assets: android.content.res.AssetManager): Presets =
            parse(assets.open(FILE).use { it.readBytes().toString(Charsets.UTF_8) })
    }
}
