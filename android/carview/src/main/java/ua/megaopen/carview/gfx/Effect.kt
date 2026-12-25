package ua.megaopen.carview.gfx

/**
 * The twelve effects the owner asked for (#650) and the lamps, one entry each: which [GfxParams] keys it is, and how a
 * test or a comparison switches it alone. The manual page shows a row, and «Тест графіки» measures
 * a pair of runs, for each.
 */
enum class Effect(
    override val id: String,
    /** The effect's keys in [GfxParams.toJson]: nothing else changes in [without] and [with]. */
    val keys: Set<String>,
    private val off: (GfxParams) -> GfxParams,
    private val on: (GfxParams) -> GfxParams,
) : Id {
    NOISE("noise", setOf("noise"), { it.copy(noise = Noise.OFF) }, { it.copy(noise = Noise.HIGH) }),
    NORMAL("normal", setOf("normal"), { it.copy(normal = Switch.OFF) }, { it.copy(normal = Switch.ON) }),
    ROUGH("rough", setOf("rough"), { it.copy(rough = Switch.OFF) }, { it.copy(rough = Switch.ON) }),
    AO("ao", setOf("ao"), { it.copy(ao = Ao.OFF) }, { it.copy(ao = Ao.HIGH) }),
    /** Off is the hard shadow map, not no shadow: the pair measures the softness. */
    SHADOWS("shadows", setOf("shadows"), { it.copy(shadows = Shadows.HARD) }, { it.copy(shadows = Shadows.SOFT) }),
    SSS("sss", setOf("sss"), { it.copy(sss = Switch.OFF) }, { it.copy(sss = Switch.ON) }),
    REFLECT("reflect", setOf("reflect"), { it.copy(reflect = Reflect.OFF) }, { it.copy(reflect = Reflect.PLANAR) }),
    CAUSTICS("caustics", setOf("caustics"), { it.copy(caustics = Switch.OFF) }, { it.copy(caustics = Switch.ON) }),
    RIM("rim", setOf("rim"), { it.copy(rim = Switch.OFF) }, { it.copy(rim = Switch.ON) }),
    FOG("fog", setOf("fog"), { it.copy(fog = Fog.OFF) }, { it.copy(fog = Fog.CONES) }),
    /** On is what the dark scenes draw on «Висока» (the preset's and the scene's bias). */
    BLOOM("bloom", setOf("bloom"), { it.copy(bloom = 0f) }, { it.copy(bloom = 0.2f) }),
    /** Off is the neutral mapper: a picture always needs one. */
    ACES("aces", setOf("tone"), { it.copy(tone = Tone.NEUTRAL) }, { it.copy(tone = Tone.ACES) }),
    /** Not one of the twelve: the lamps the owner asked for on the first pictures (2026-12-25). */
    LAMPS("lamps", setOf("lamps"), { it.copy(lamps = Lamps.SIMPLE) }, { it.copy(lamps = Lamps.FULL) }),
    /** Nor this one: the road's own world (#648). */
    WORLD("world", setOf("world"), { it.copy(world = World.OFF) }, { it.copy(world = World.FAR) });

    fun without(p: GfxParams): GfxParams = off(p)
    fun with(p: GfxParams): GfxParams = on(p)
}
