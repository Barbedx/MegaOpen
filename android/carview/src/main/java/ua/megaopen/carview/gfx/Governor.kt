package ua.megaopen.carview.gfx

import org.json.JSONObject

/** gfx.json "governor": the thresholds of [Governor] and the scale steps of [Ladder]. */
data class GovernorRules(
    val windowS: Float = 2f,
    val downOver: Float = 1.25f,
    val downHoldS: Float = 2f,
    val upUnder: Float = 0.7f,
    val upHoldS: Float = 20f,
    val upEveryS: Float = 20f,
    val swingsToPin: Int = 3,
    val scaleStep: Float = 0.1f,
    val scaleFloor: Float = 0.6f,
    val scaleFloorSmall: Float = 0.5f,
) {
    companion object {
        fun fromJson(o: JSONObject): GovernorRules {
            val d = GovernorRules()
            fun f(k: String, v: Float) = o.optDouble(k, v.toDouble()).toFloat()
            return GovernorRules(
                f("windowS", d.windowS), f("downOver", d.downOver), f("downHoldS", d.downHoldS), f("upUnder", d.upUnder),
                f("upHoldS", d.upHoldS), f("upEveryS", d.upEveryS), o.optInt("swingsToPin", d.swingsToPin),
                f("scaleStep", d.scaleStep), f("scaleFloor", d.scaleFloor), f("scaleFloorSmall", d.scaleFloorSmall),
            )
        }
    }
}

/**
 * The governor's way down (§3 step 2), least visible loss first. A level is a number of
 * notches taken from the top of [of]'s list; level 0 is the params as resolved.
 */
object Ladder {
    /** One notch: what it changes. */
    enum class Notch(override val id: String) : Id {
        FPS30("fps30"), SSR_OFF("ssr_off"),
        /** The fog: rays to cones. */
        RAY_OFF("ray_off"),
        /** The second picture of the scene: back to the mirrored car. */
        PLANAR_OFF("planar_off"), AO_DOWN("ao_down"), SHADOWS_DOWN("shadows_down"),
        SCALE_DOWN("scale_down"), BLOOM_OFF("bloom_off"),
        /** The surface effects at once: one layer of noise, no normal map, no scattering, no caustics (roughness and the rim cost next to nothing: kept). */
        SURFACE_DOWN("surface_down"),
        /** The lamps: no light in the air, pools on the road only. */
        LIGHTS_DOWN("lights_down"), MSAA_OFF("msaa_off"), SHADOWS_BLOB("shadows_blob"),
    }

    /** The notches that change [p], in order (an empty list: nothing left to give). */
    fun of(p: GfxParams, r: GovernorRules, surface: Surface): List<Notch> {
        val out = ArrayList<Notch>()
        var q = p
        fun take(n: Notch) { val next = step(q, n, r, surface); if (next != q) { out += n; q = next } }
        take(Notch.FPS30)
        take(Notch.SSR_OFF)
        take(Notch.RAY_OFF)
        take(Notch.PLANAR_OFF)
        repeat(2) { take(Notch.AO_DOWN) }
        take(Notch.SHADOWS_DOWN)
        repeat(SCALE_NOTCHES_MAX) { take(Notch.SCALE_DOWN) }
        take(Notch.BLOOM_OFF)
        take(Notch.SURFACE_DOWN)
        take(Notch.LIGHTS_DOWN)
        take(Notch.MSAA_OFF)
        take(Notch.SHADOWS_BLOB)
        return out
    }

    /** [p] with the first [level] notches of its ladder taken (level past the end: all of them). */
    fun apply(p: GfxParams, level: Int, r: GovernorRules, surface: Surface): GfxParams =
        of(p, r, surface).take(level.coerceAtLeast(0)).fold(p) { q, n -> step(q, n, r, surface) }

    /** One notch on [p]; unchanged when it does not apply. */
    fun step(p: GfxParams, n: Notch, r: GovernorRules, surface: Surface): GfxParams = when (n) {
        Notch.FPS30 -> if (p.fps > 30) p.copy(fps = 30) else p
        Notch.SSR_OFF -> if (p.reflect == Reflect.SSR) p.copy(reflect = Reflect.PLANAR) else p
        Notch.RAY_OFF -> if (p.fog == Fog.RAY) p.copy(fog = Fog.CONES) else p
        Notch.PLANAR_OFF -> if (p.reflect == Reflect.PLANAR) p.copy(reflect = Reflect.FLOOR) else p
        Notch.AO_DOWN -> when (p.ao) { Ao.HIGH -> p.copy(ao = Ao.LOW); Ao.LOW -> p.copy(ao = Ao.OFF); Ao.OFF -> p }
        Notch.SHADOWS_DOWN -> if (p.shadows == Shadows.SOFT)
            p.copy(shadows = Shadows.HARD, shadowRes = GfxParams.SHADOW_RES.lastOrNull { it < p.shadowRes } ?: GfxParams.SHADOW_RES.first())
            else p
        Notch.SCALE_DOWN -> {
            val floor = if (surface == Surface.SMALL) r.scaleFloorSmall else r.scaleFloor
            val next = round2(p.scale - r.scaleStep)
            if (next >= floor - 1e-4f) p.copy(scale = next) else p
        }
        Notch.BLOOM_OFF -> if (p.bloom > 0f) p.copy(bloom = 0f) else p
        Notch.SURFACE_DOWN -> p.copy(noise = minOf(p.noise, Noise.LOW), normal = Switch.OFF, sss = Switch.OFF, caustics = Switch.OFF)
        Notch.LIGHTS_DOWN -> p.copy(lamps = Lamps.SIMPLE, fog = minOf(p.fog, Fog.SIMPLE))
        Notch.MSAA_OFF -> if (p.aa != Aa.OFF && p.aa != Aa.FXAA) p.copy(aa = Aa.FXAA) else p
        Notch.SHADOWS_BLOB -> if (p.shadows > Shadows.BLOB || p.reflect != Reflect.OFF)
            p.copy(shadows = if (p.shadows > Shadows.BLOB) Shadows.BLOB else p.shadows, reflect = Reflect.OFF) else p
    }

    private const val SCALE_NOTCHES_MAX = 15
    private fun round2(v: Float) = Math.round(v * 100f) / 100f
}

/**
 * The p90 of the frame times of the last [windowS] seconds (only frames actually drawn: a still
 * scene adds nothing). Pure: times in ms from any clock.
 */
class FrameWindow(private val windowS: Float = 2f) {
    private val at = ArrayDeque<Long>()
    private val ms = ArrayDeque<Float>()

    fun add(nowMs: Long, frameMs: Float) {
        at.addLast(nowMs); ms.addLast(frameMs)
        while (at.isNotEmpty() && nowMs - at.first() > windowS * 1000) { at.removeFirst(); ms.removeFirst() }
    }

    /** The frames' count in the window. */
    val size: Int get() = ms.size

    /** p90 in ms; null with fewer than [MIN_FRAMES] frames (not enough to judge). */
    fun p90(): Float? {
        if (ms.size < MIN_FRAMES) return null
        val s = ms.sorted()
        return s[((s.size - 1) * 0.9f).toInt()]
    }

    /**
     * The frame time the governor judges, ms: the [p90] with [MIN_FRAMES] or more; with
     * [MIN_SPARSE] to [MIN_FRAMES]-1 (a slow unit: at 2 fps a GPU-timed frame comes about once
     * a second, FilamentCarView measures one at a time) the fastest of them, so the window is
     * "over" only when every frame in it was; fewer than [MIN_SPARSE]: null.
     *
     * The fastest, not the slowest and not the fps count: one slow frame among fast ones (a
     * spike, a shader compiled after a wake) stays forgiven, and a scene that sleeps between
     * a few frames (few frames a second, each one quick) never reads as slow.
     */
    fun judged(): Float? = p90() ?: if (ms.size >= MIN_SPARSE) ms.min() else null

    fun clear() { at.clear(); ms.clear() }

    companion object {
        const val MIN_FRAMES = 8
        /** The fewest frames [judged] goes by (one frame alone is never judged). */
        const val MIN_SPARSE = 2
    }
}

/**
 * The governor (§3 step 2): a pure state machine over (time, p90, budget, thermal) that moves a
 * level 0…[maxLevel] (the [Ladder]'s notches). It runs in «Авто» only; by hand the caller does
 * not feed it (thermal SEVERE and up still act, in [Resolve]).
 *
 * - down: p90 > downOver × budget, without a break, for downHoldS → one notch down (the hold
 *   starts again for the next one);
 * - up: p90 < upUnder × budget for upHoldS and thermal below MODERATE, at most one notch per
 *   upEveryS → one notch up;
 * - a down then an up is a swing; the [GovernorRules.swingsToPin]-th swing does not go up but
 *   pins the level until [reset] (the end of the session).
 *
 * Feed [sample] whenever the window can be judged ([FrameWindow.judged]: its p90, or at a few
 * fps the fastest of its frames; each drawn frame, or a few times a second); a gap (the scene
 * asleep) holds the state: nothing is judged without frames.
 */
class Governor(private val r: GovernorRules = GovernorRules(), maxLevel: Int) {
    var maxLevel: Int = maxLevel
        set(v) { field = v.coerceAtLeast(0); level = level.coerceAtMost(field) }

    var level: Int = 0
        private set
    var pinned: Boolean = false
        private set
    var swings: Int = 0
        private set

    private var overSince = -1L
    private var underSince = -1L
    private var lastUp = Long.MIN_VALUE / 2
    private var lastWasDown = false

    /**
     * One observation at [nowMs]: [p90Ms] of the last window, the frame [budgetMs] of the
     * params drawn now, the [thermal] status. Returns the level (changed or not).
     */
    fun sample(nowMs: Long, p90Ms: Float, budgetMs: Float, thermal: Thermal = Thermal.NONE): Int {
        if (pinned) return level
        val over = p90Ms > r.downOver * budgetMs
        val under = p90Ms < r.upUnder * budgetMs && thermal < Thermal.MODERATE
        overSince = if (over) (if (overSince < 0) nowMs else overSince) else -1L
        underSince = if (under) (if (underSince < 0) nowMs else underSince) else -1L
        if (over && nowMs - overSince >= r.downHoldS * 1000 && level < maxLevel) {
            level++
            lastWasDown = true
            overSince = nowMs
            underSince = -1L
        } else if (under && level > 0 && nowMs - underSince >= r.upHoldS * 1000 && nowMs - lastUp >= r.upEveryS * 1000) {
            if (lastWasDown) {
                swings++
                if (swings >= r.swingsToPin) { pinned = true; return level }
            }
            level--
            lastWasDown = false
            lastUp = nowMs
            underSince = nowMs
        }
        return level
    }

    /** A new session: level 0, not pinned. */
    fun reset() {
        level = 0; pinned = false; swings = 0
        overSince = -1L; underSince = -1L; lastUp = Long.MIN_VALUE / 2; lastWasDown = false
    }
}
