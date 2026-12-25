package ua.megaopen.carview.gfx

/**
 * The one pure function from what the user chose to what a frame draws (§2):
 *
 *     GfxConfig + device class + surface + governor level (+ night, thermal) → GfxParams
 *
 * gfx-vectors.json holds its answers. Order:
 *
 * 1. the preset: by hand as chosen; «Авто» always «Висока» (never Ultra), the level says how far
 *    down from it; thermal SEVERE and up: Low, by hand too;
 * 2. its params, the scene's tone, bloom + the scene's bloomBias (0 stays 0), ev 0, the backend;
 *    «Авто» draws the mesh of its class's start ([ClassTable.start]): the governor changes no file;
 * 3. the user's pinned keys ([GfxOver]; at SEVERE and up only tone, ev and the mesh);
 * 4. [Surface.SMALL] with [Small.ECO]: the eco caps ([Presets.Eco]);
 * 5. «Авто» only, below SEVERE: the governor's level notches ([Ladder]); no level given: where the
 *    class starts;
 * 6. thermal SEVERE: fps at most severeFps; CRITICAL: criticalFps;
 * 7. every key into its range ([GfxParams.clamped]).
 */
object Resolve {
    fun resolve(
        t: Presets,
        scenes: Scenes,
        config: GfxConfig,
        cls: GpuClass,
        surface: Surface = Surface.FULL,
        level: Int? = null,
        night: Boolean = false,
        thermal: Thermal = Thermal.NONE,
    ): GfxParams {
        var p = beforeGovernor(t, scenes, config, cls, surface, night, thermal)
        if (governed(config, thermal)) p = Ladder.apply(p, level ?: Ladder.of(p, t.governor, surface).levelOf(t.classes.start(cls)), t.governor, surface)
        if (thermal >= Thermal.SEVERE) p = p.copy(fps = minOf(p.fps, t.thermal.severeFps))
        if (thermal >= Thermal.CRITICAL) p = p.copy(fps = minOf(p.fps, t.thermal.criticalFps))
        return p.clamped()
    }

    /** The governor moves this view: «Авто», and not so hot that only Low is left. */
    fun governed(config: GfxConfig, thermal: Thermal): Boolean = config.preset == Preset.AUTO && thermal < Thermal.SEVERE

    /** The preset drawn: what «Авто» stands on now («зараз: Висока, клас B»). Never [Preset.AUTO]. */
    fun preset(t: Presets, scenes: Scenes, config: GfxConfig, cls: GpuClass, surface: Surface = Surface.FULL, level: Int? = null,
               thermal: Thermal = Thermal.NONE): Preset = when {
        thermal >= Thermal.SEVERE -> Preset.LOW
        config.preset != Preset.AUTO -> config.preset
        level == null -> t.classes.start(cls)
        else -> way(t, scenes, config, cls, surface).presetAt(level)
    }

    /** The scene drawn: «Як надворі» is night with [night] (dipped beams or side lights on), else day; unknown ids: the first scene. */
    fun scene(scenes: Scenes, config: GfxConfig, night: Boolean): String {
        val want = if (config.scene == GfxConfig.AUTO_SCENE) (if (night) "night" else "day") else config.scene
        return if (scenes.has(want)) want else scenes.list.first().id
    }

    /** «Авто»'s way down for this view ([Governor.maxLevel] is its size). */
    fun way(t: Presets, scenes: Scenes, config: GfxConfig, cls: GpuClass, surface: Surface = Surface.FULL, night: Boolean = false): Ladder.Way =
        Ladder.of(beforeGovernor(t, scenes, config, cls, surface, night, Thermal.NONE), t.governor, surface)

    private fun beforeGovernor(t: Presets, scenes: Scenes, config: GfxConfig, cls: GpuClass, surface: Surface,
                               night: Boolean, thermal: Thermal): GfxParams {
        val sceneId = scene(scenes, config, night)
        val sd = scenes[sceneId]
        val auto = config.preset == Preset.AUTO
        val base = t[if (thermal >= Thermal.SEVERE) Preset.LOW else if (auto) Preset.HIGH else config.preset]
        var p = base.copy(
            backend = config.backend,
            tone = sd.tone,
            ev = 0f,
            bloom = if (base.bloom > 0f) (base.bloom + sd.bloomBias).coerceIn(0f, 1f) else 0f,
            // the heat loads no other file either
            detail = t[if (auto) t.classes.start(cls) else config.preset].detail,
            scene = sceneId,
        )
        p = if (thermal >= Thermal.SEVERE) p.copy(tone = config.over.tone ?: p.tone, ev = config.over.ev ?: p.ev, detail = config.over.detail ?: p.detail)
            else config.over.on(p)
        if (surface == Surface.SMALL && config.small == Small.ECO) p = t.eco.on(p)
        return p.clamped()
    }
}
