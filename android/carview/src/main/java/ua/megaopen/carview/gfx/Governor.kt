package ua.megaopen.carview.gfx

import org.json.JSONObject

/** gfx.json "governor": the thresholds of [Governor] and the scale steps of [Ladder]. */
data class GovernorRules(
    val windowS: Float = 2f,
    val downOver: Float = 1.25f,
    val downHoldS: Float = 2f,
    val upUnder: Float = 0.7f,
    val upHoldS: Float = 20f,
    val swingsToPin: Int = 3,
    val homeHoldS: Float = 60f,
    val heatEveryS: Float = 60f,
    val scaleStep: Float = 0.1f,
    val scaleFloor: Float = 0.5f,
    val scaleFloorSmall: Float = 0.5f,
) {
    companion object {
        fun fromJson(o: JSONObject): GovernorRules {
            val d = GovernorRules()
            fun f(k: String, v: Float) = o.optDouble(k, v.toDouble()).toFloat()
            return GovernorRules(
                f("windowS", d.windowS), f("downOver", d.downOver), f("downHoldS", d.downHoldS), f("upUnder", d.upUnder),
                f("upHoldS", d.upHoldS), o.optInt("swingsToPin", d.swingsToPin),
                f("homeHoldS", d.homeHoldS), f("heatEveryS", d.heatEveryS),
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
        /** One layer of noise, no scattering: what is left between «Висока» and «Середня». */
        FINE_DOWN("fine_down"),
        SCALE_DOWN("scale_down"), BLOOM_OFF("bloom_off"),
        /** The world beside the road: half as far. */
        WORLD_NEAR("world_near"),
        /** The surface effects at once: no normal map, no caustics (roughness and the rim cost next to nothing: kept). */
        SURFACE_DOWN("surface_down"),
        /** The lamps: no light in the air, pools on the road only. */
        LIGHTS_DOWN("lights_down"), MSAA_OFF("msaa_off"), SHADOWS_BLOB("shadows_blob"),
    }

    /**
     * The notches that change one view's params, in order. [mid] of them lead from «Висока» to
     * «Середня» exactly (0 when the caps already took them all); all of them are «Авто»'s least.
     */
    class Way(val notches: List<Notch>, val mid: Int) {
        val size: Int get() = notches.size

        /** Where a class that starts at [p] stands ([Preset.ULTRA] and Auto have no place here: the top). */
        fun levelOf(p: Preset): Int = when (p) { Preset.LOW -> size; Preset.MID -> mid; else -> 0 }

        /** The preset the [level] is nearest to from below: what «зараз: Висока» says. */
        fun presetAt(level: Int): Preset = when {
            level >= size && size > mid -> Preset.LOW
            level >= mid -> Preset.MID
            else -> Preset.HIGH
        }
    }

    /** [p]'s way down (empty: nothing left to give). */
    fun of(p: GfxParams, r: GovernorRules, surface: Surface): Way {
        val out = ArrayList<Notch>()
        var q = p
        fun take(n: Notch) { val next = step(q, n, r, surface); if (next != q) { out += n; q = next } }
        take(Notch.FPS30)
        take(Notch.SSR_OFF)
        take(Notch.RAY_OFF)
        take(Notch.PLANAR_OFF)
        if (q.ao == Ao.HIGH) take(Notch.AO_DOWN)
        take(Notch.SHADOWS_DOWN)
        take(Notch.FINE_DOWN)
        val mid = out.size
        take(Notch.AO_DOWN)
        repeat(SCALE_NOTCHES_MAX) { take(Notch.SCALE_DOWN) }
        take(Notch.BLOOM_OFF)
        take(Notch.WORLD_NEAR)
        take(Notch.SURFACE_DOWN)
        take(Notch.LIGHTS_DOWN)
        take(Notch.MSAA_OFF)
        take(Notch.SHADOWS_BLOB)
        return Way(out, mid)
    }

    /** [p] with the first [level] notches of its way taken (level past the end: all of them). */
    fun apply(p: GfxParams, level: Int, r: GovernorRules, surface: Surface): GfxParams =
        of(p, r, surface).notches.take(level.coerceAtLeast(0)).fold(p) { q, n -> step(q, n, r, surface) }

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
        Notch.FINE_DOWN -> p.copy(noise = minOf(p.noise, Noise.LOW), sss = Switch.OFF)
        Notch.SCALE_DOWN -> {
            val floor = if (surface == Surface.SMALL) r.scaleFloorSmall else r.scaleFloor
            val next = round2(p.scale - r.scaleStep)
            if (next >= floor - 1e-4f) p.copy(scale = next) else p
        }
        Notch.BLOOM_OFF -> if (p.bloom > 0f) p.copy(bloom = 0f) else p
        Notch.WORLD_NEAR -> p.copy(world = minOf(p.world, World.NEAR))
        Notch.SURFACE_DOWN -> p.copy(normal = Switch.OFF, caustics = Switch.OFF)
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
 * Whether the frames of the last [windowS] seconds came in time ([FilamentCarView.onPace]). A frame's own
 * time cannot say it: seen through a fence it holds the pipeline's wait too, 50 ms at a steady 30 fps
 * on the owner's head unit (Mali-G57, 2026-12-27), where Auto gave away every notch for nothing.
 */
class PaceWindow(private val windowS: Float = 2f) {
    private val at = ArrayDeque<Pair<Long, Boolean>>()

    fun add(nowMs: Long, late: Boolean) {
        at.addLast(nowMs to late)
        while (nowMs - at.first().first > windowS * 1000) at.removeFirst()
    }

    /** At most one frame in ten was late; false with no frames told. */
    val kept: Boolean get() = at.isNotEmpty() && late * 10 <= at.size

    /** The late frames in the window, of [size]. */
    val late: Int get() = at.count { it.second }
    val size: Int get() = at.size

    fun clear() = at.clear()
}

/**
 * The governor (§3 step 2): a pure state machine over (time, p90, budgets, thermal) that moves a
 * level 0…[maxLevel] (the [Ladder]'s notches). It runs in «Авто» only; by hand the caller does
 * not feed it (thermal SEVERE and up still act, in [Resolve]).
 *
 * It starts at [home]: the level this unit is known to hold (a guess by the GPU's class the first
 * time, [Learned] after that), and looks for a better one from there.
 *
 * - down: p90 > downOver × budget, without a break, for downHoldS → one notch down (the hold
 *   starts again for the next one);
 * - up: p90 < upUnder × the budget of the notch above, for upHoldS back towards home and for
 *   homeHoldS past it → one notch up;
 * - a down then an up is a swing; the [GovernorRules.swingsToPin]-th swing does not go up but
 *   pins the level: nothing above it is tried again (a new session is a new governor);
 * - pinned, it still goes down when the frames get slower (a heavier scene, navigation beside), and
 *   back up to the pinned level at most, after homeHoldS a notch. A return that fails doubles that
 *   hold, up to [RETURN_MAX] times: a load that stays is not a swing every minute.
 *   A return that holds for homeHoldS has not failed, and at the pinned level it ends the doubling;
 * - home: homeHoldS of drawing on one level, or a pin, makes it home; below a pin home stays;
 * - heat (MODERATE and up) is counted beside it: one notch more at once and one every heatEveryS
 *   while it is hot, one back per upHoldS once it is cool. It is no swing and never home: the unit
 *   is not slower for it tomorrow.
 *
 * Feed [sample] whenever the window can be judged ([FrameWindow.judged]: its p90, or at a few
 * fps the fastest of its frames; each drawn frame, or a few times a second); a gap (the scene
 * asleep) holds the state: nothing is judged without frames, and nothing heats either.
 */
class Governor(private val r: GovernorRules = GovernorRules(), maxLevel: Int, start: Int = 0, triedBefore: Boolean = false) {
    var maxLevel: Int = maxLevel.coerceAtLeast(0)
        set(v) {
            field = v.coerceAtLeast(0)
            speed = speed.coerceAtMost(field); home = home.coerceAtMost(field); heat = heat.coerceAtMost(field - speed)
        }

    /** The level the unit's speed asks for. */
    private var speed = start.coerceIn(0, this.maxLevel)

    /** The notches taken for the heat, on top. */
    var heat: Int = 0
        private set

    /** The level drawn. */
    val level: Int get() = (speed + heat).coerceAtMost(maxLevel)

    /** The level this unit is known to hold. */
    var home: Int = speed
        private set

    /** [home] was found by drawing here, not guessed or given: worth remembering. */
    var found: Boolean = false
        private set
    var pinned: Boolean = false
        private set

    /** A unit that was pinned once gets one try past home a session, not three. */
    var swings: Int = if (triedBefore) r.swingsToPin - 1 else 0
        private set

    private var overSince = -1L
    private var underSince = -1L
    private var lastAt = -1L
    private var lastWasDown = false
    /** Pinned: how many times homeHoldS a notch back up waits. */
    private var returnHolds = 1
    /** Pinned: went a notch back up, and it has not held for homeHoldS yet. */
    private var returning = false
    /** Drawn on this level, ms (gaps count for [GAP_MS] at most). */
    private var steadyMs = 0L
    private var heatAt = -1L
    private var coolSince = -1L

    /**
     * One observation at [nowMs]: [p90Ms] of the last window, the frame [budgetMs] of the params
     * drawn now, [upBudgetMs] of the notch above (60 fps after 30), the [thermal] status. Returns
     * the level (changed or not).
     */
    fun sample(nowMs: Long, p90Ms: Float, budgetMs: Float, thermal: Thermal = Thermal.NONE, upBudgetMs: Float = budgetMs): Int {
        val dt = if (lastAt < 0) 0L else (nowMs - lastAt).coerceIn(0L, GAP_MS)
        lastAt = nowMs
        val hot = thermal >= Thermal.MODERATE
        warm(nowMs, hot)
        val over = p90Ms > r.downOver * budgetMs
        val under = !hot && heat == 0 && p90Ms < r.upUnder * upBudgetMs
        overSince = if (over) (if (overSince < 0) nowMs else overSince) else -1L
        underSince = if (under) (if (underSince < 0) nowMs else underSince) else -1L
        if (!hot && heat == 0 && !over) steadyMs += dt
        if (steadyMs >= r.homeHoldS * 1000) {
            if (!pinned) { home = speed; found = true }
            returning = false
            if (speed == home) returnHolds = 1
        }
        if (over && nowMs - overSince >= r.downHoldS * 1000 && speed < maxLevel) {
            if (returning) returnHolds = (returnHolds * 2).coerceAtMost(RETURN_MAX)
            move(speed + 1)
            lastWasDown = true
            returning = false
            overSince = nowMs
        } else if (under && speed > (if (pinned) home else 0) && nowMs - underSince >= upHold() * 1000) {
            if (lastWasDown && !pinned) {
                swings++
                if (swings >= r.swingsToPin) { pinned = true; home = speed; found = true; return level }
            }
            move(speed - 1)
            lastWasDown = false
            returning = pinned
            underSince = nowMs
        }
        return level
    }

    private fun upHold(): Float = when {
        pinned -> r.homeHoldS * returnHolds
        speed > home -> r.upHoldS
        else -> r.homeHoldS
    }

    private fun move(to: Int) { speed = to; steadyMs = 0; overSince = -1L; underSince = -1L }

    private fun warm(nowMs: Long, hot: Boolean) {
        if (hot) {
            coolSince = -1L
            if (heatAt < 0 || nowMs - heatAt >= r.heatEveryS * 1000) {
                heatAt = nowMs
                if (speed + heat < maxLevel) heat++
            }
        } else {
            heatAt = -1L
            if (heat == 0) return
            if (coolSince < 0) coolSince = nowMs
            else if (nowMs - coolSince >= r.upHoldS * 1000) { heat--; coolSince = nowMs }
        }
    }

    private companion object {
        const val GAP_MS = 1000L
        const val RETURN_MAX = 16
    }
}

/**
 * What «Авто» found on this unit, for the next start (the app's DataStore, key `gfx_auto`): the
 * level that held on each kind of surface, of how many (another ladder, by pinned keys or by an
 * update, makes the number mean nothing: then the class's guess again), and whether it was pinned
 * there. Valid for the system build it was found on.
 */
data class Learned(val fingerprint: String, val full: At? = null, val small: At? = null) {
    data class At(val level: Int, val of: Int, val pinned: Boolean)

    fun at(s: Surface): At? = if (s == Surface.SMALL) small else full
    fun with(s: Surface, a: At): Learned = if (s == Surface.SMALL) copy(small = a) else copy(full = a)

    fun encode(): String {
        fun o(a: At?) = a?.let { JSONObject().put("level", it.level).put("of", it.of).put("pinned", it.pinned) }
        return JSONObject().put("fp", fingerprint).putOpt("full", o(full)).putOpt("small", o(small)).toString()
    }

    companion object {
        /** Null: nothing stored, or text that is not a [Learned]. */
        fun decode(s: String?): Learned? = try {
            fun at(o: JSONObject?) = o?.let { At(it.getInt("level"), it.getInt("of"), it.optBoolean("pinned")) }
            if (s.isNullOrBlank()) null else JSONObject(s).let { Learned(it.optString("fp"), at(it.optJSONObject("full")), at(it.optJSONObject("small"))) }
        } catch (_: Exception) { null }
    }
}
