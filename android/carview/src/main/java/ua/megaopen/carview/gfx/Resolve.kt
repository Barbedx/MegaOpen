package ua.megaopen.carview.gfx

/**
 * The one pure function from what the user chose to what a frame draws (§2):
 *
 *     GfxConfig + device class + surface + governor level (+ night, thermal) → GfxParams
 *
 * The PC viewer has the same function in JS; both run gfx-vectors.json. Order:
 *
 * 1. the preset: by hand as chosen; «Авто» the class's start ([ClassTable.start], never Ultra),
 *    one lower at thermal MODERATE; thermal SEVERE and up: Low, by hand too;
 * 2. its params, the scene's tone, bloom + the scene's bloomBias (0 stays 0), ev 0, the backend;
 * 3. the user's pinned keys ([GfxOver]; at SEVERE and up only tone and ev);
 * 4. [Surface.SMALL] with [Small.ECO]: the eco caps ([Presets.Eco]);
 * 5. «Авто» only: the governor's [level] notches ([Ladder]);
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
        level: Int = 0,
        night: Boolean = false,
        thermal: Thermal = Thermal.NONE,
    ): GfxParams {
        var p = beforeGovernor(t, scenes, config, cls, surface, night, thermal)
        if (config.preset == Preset.AUTO) p = Ladder.apply(p, level, t.governor, surface)
        if (thermal >= Thermal.SEVERE) p = p.copy(fps = minOf(p.fps, t.thermal.severeFps))
        if (thermal >= Thermal.CRITICAL) p = p.copy(fps = minOf(p.fps, t.thermal.criticalFps))
        return p.clamped()
    }

    /** The preset drawn: what «Авто» stands on now («зараз: Висока, клас B»). Never [Preset.AUTO]. */
    fun preset(t: Presets, config: GfxConfig, cls: GpuClass, thermal: Thermal = Thermal.NONE): Preset = when {
        thermal >= Thermal.SEVERE -> Preset.LOW
        config.preset != Preset.AUTO -> config.preset
        thermal >= Thermal.MODERATE -> t.classes.start(cls).lower()
        else -> t.classes.start(cls)
    }

    /** The scene drawn: «Як надворі» is night with [night] (dipped beams or side lights on), else day; unknown ids: the first scene. */
    fun scene(scenes: Scenes, config: GfxConfig, night: Boolean): String {
        val want = if (config.scene == GfxConfig.AUTO_SCENE) (if (night) "night" else "day") else config.scene
        return if (scenes.has(want)) want else scenes.list.first().id
    }

    /** How many notches the governor has for this view now ([Governor.maxLevel]). */
    fun maxLevel(t: Presets, scenes: Scenes, config: GfxConfig, cls: GpuClass, surface: Surface = Surface.FULL,
                 night: Boolean = false, thermal: Thermal = Thermal.NONE): Int =
        if (config.preset != Preset.AUTO) 0
        else Ladder.of(beforeGovernor(t, scenes, config, cls, surface, night, thermal), t.governor, surface).size

    private fun beforeGovernor(t: Presets, scenes: Scenes, config: GfxConfig, cls: GpuClass, surface: Surface,
                               night: Boolean, thermal: Thermal): GfxParams {
        val sceneId = scene(scenes, config, night)
        val sd = scenes[sceneId]
        val base = t[preset(t, config, cls, thermal)]
        var p = base.copy(
            backend = config.backend,
            tone = sd.tone,
            ev = 0f,
            bloom = if (base.bloom > 0f) (base.bloom + sd.bloomBias).coerceIn(0f, 1f) else 0f,
            scene = sceneId,
        )
        p = if (thermal >= Thermal.SEVERE) p.copy(tone = config.over.tone ?: p.tone, ev = config.over.ev ?: p.ev)
            else config.over.on(p)
        if (surface == Surface.SMALL && config.small == Small.ECO) p = t.eco.on(p)
        return p.clamped()
    }
}
