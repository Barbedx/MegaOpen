package ua.megaopen.carview.gfx

/**
 * The twelve effects the owner asked for (#650), one entry each: which [GfxParams] keys it is, and how a
 * test or a comparison switches it alone. The manual page shows a row, and «Тест графіки» measures
 * a pair of runs, for every [ready] one; the others are keys only (OFF in every preset) until drawn.
 */
enum class Effect(
    override val id: String,
    /** The renderer draws it. */
    val ready: Boolean,
    /** The effect's keys in [GfxParams.toJson]: nothing else changes in [without] and [with]. */
    val keys: Set<String>,
    private val off: (GfxParams) -> GfxParams,
    private val on: (GfxParams) -> GfxParams,
) : Id {
    NOISE("noise", false, setOf("noise"), { it.copy(noise = Noise.OFF) }, { it.copy(noise = Noise.HIGH) }),
    NORMAL("normal", false, setOf("normal"), { it.copy(normal = Switch.OFF) }, { it.copy(normal = Switch.ON) }),
    ROUGH("rough", false, setOf("rough"), { it.copy(rough = Switch.OFF) }, { it.copy(rough = Switch.ON) }),
    AO("ao", true, setOf("ao"), { it.copy(ao = Ao.OFF) }, { it.copy(ao = Ao.HIGH) }),
    /** Off is the hard shadow map, not no shadow: the pair measures the softness. */
    SHADOWS("shadows", true, setOf("shadows"), { it.copy(shadows = Shadows.HARD) }, { it.copy(shadows = Shadows.SOFT) }),
    SSS("sss", false, setOf("sss"), { it.copy(sss = Switch.OFF) }, { it.copy(sss = Switch.ON) }),
    REFLECT("reflect", true, setOf("reflect"), { it.copy(reflect = Reflect.OFF) }, { it.copy(reflect = Reflect.FLOOR) }),
    CAUSTICS("caustics", false, setOf("caustics"), { it.copy(caustics = Switch.OFF) }, { it.copy(caustics = Switch.ON) }),
    RIM("rim", false, setOf("rim"), { it.copy(rim = Switch.OFF) }, { it.copy(rim = Switch.ON) }),
    FOG("fog", true, setOf("fog"), { it.copy(fog = Fog.OFF) }, { it.copy(fog = Fog.SIMPLE) }),
    BLOOM("bloom", true, setOf("bloom"), { it.copy(bloom = 0f) }, { it.copy(bloom = 0.15f) }),
    /** Off is the neutral mapper: a picture always needs one. */
    ACES("aces", true, setOf("tone"), { it.copy(tone = Tone.NEUTRAL) }, { it.copy(tone = Tone.ACES) });

    fun without(p: GfxParams): GfxParams = off(p)
    fun with(p: GfxParams): GfxParams = on(p)

    companion object {
        val READY: List<Effect> get() = entries.filter { it.ready }
    }
}
