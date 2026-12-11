package ua.megaopen.companion.itpms

import kotlin.math.abs

/**
 * The tyre check without a calibrate button (owner, 2026-12-11): the app learns
 * each wheel's normal on its own and watches it, from the wheels' speeds the
 * board reads off the ABS (the head unit's canbox has none); the board only
 * passes the raw speeds, the work is here.
 *
 * A soft tyre has a smaller rolling radius, so it turns faster than the others.
 * Only steady straight driving counts (40-130 km/h, the wheel near centre, no
 * brake, moderate throttle: no slip, no cornering). Each wheel's speed over the
 * four's mean, summed over a window of [WINDOW_M] metres, gives a ratio; the
 * first [ItpmsConfig.learnKm] km of such windows give the normal (a median), then each
 * window is compared to it. A wheel off by [ItpmsConfig.watchPct] for [STREAK] windows in a
 * row turns yellow (check it), by [ItpmsConfig.lowPct] orange (going down). The diagonal FL+RR-FR-RL must agree (a bend or a load
 * does not fool it). Two or more wheels off by [RELEARN_PCT] at once, not as one
 * flat tyre drags the other three, means tyres swapped or changed: it learns
 * again (a change all round cancels in the ratios and needs nothing). Distances come from the speed, so no odometer is needed.
 */
class ItpmsAuto(private var saved: Saved = Saved(), var config: ItpmsConfig = ItpmsConfig()) {
    enum class State { LEARNING, OK, WATCH, LOW }

    /** What survives a restart (SharedPreferences): the normal and the progress. */
    data class Saved(
        val normal: DoubleArray? = null,
        val learnRatios: List<DoubleArray> = emptyList(),
        val km: Double = 0.0,
    )

    data class View(
        val state: List<State>,
        /** Each wheel's deviation from its normal, %, from the last window (null while learning). */
        val devPct: List<Double?>,
        /** 0…1 while learning. */
        val learned: Double,
        val km: Double,
    )

    private var winM = 0.0
    private val winSum = DoubleArray(4)
    private var winN = 0
    private val streakWatch = IntArray(4)
    private val streakLow = IntArray(4)
    private var lastDev: DoubleArray? = null
    private val state = Array(4) { if (saved.normal == null) State.LEARNING else State.OK }

    val saveState: Saved get() = saved

    /**
     * One sample: [v] the car's signals by the board's names (wheel_fl … wheel_rr
     * raw, speed km/h, steering deg, brake, throttle %), [dtS] seconds since the
     * last. Returns true when a window closed (the view changed).
     */
    fun update(v: Map<String, Double>, dtS: Double): Boolean {
        val speed = v["speed"] ?: return false
        if (dtS <= 0 || dtS > 1.0) return false
        saved = saved.copy(km = saved.km + speed / 3.6 * dtS / 1000)
        val w = listOf("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr").map { v[it] ?: return false }
        val steady = speed in 40.0..130.0 &&
            abs(v["steering"] ?: 0.0) < 15 &&
            (v["brake"] ?: 0.0) == 0.0 &&
            (v["throttle"] ?: 20.0) < 60
        val mean = w.sum() / 4
        if (!steady || mean <= 0) return false
        for (i in 0 until 4) winSum[i] += w[i] / mean
        winN++
        winM += speed / 3.6 * dtS
        if (winM < WINDOW_M) return false
        val ratio = DoubleArray(4) { winSum[it] / winN }
        winM = 0.0; winN = 0; winSum.fill(0.0)
        closeWindow(ratio)
        return true
    }

    private fun closeWindow(r: DoubleArray) {
        val normal = saved.normal
        if (normal == null) {
            val all = saved.learnRatios + listOf(r)
            if (all.size * WINDOW_M >= config.learnM) {
                saved = saved.copy(normal = DoubleArray(4) { i -> median(all.map { it[i] }) }, learnRatios = emptyList())
                for (i in 0 until 4) state[i] = State.OK
            } else saved = saved.copy(learnRatios = all)
            return
        }
        val dev = DoubleArray(4) { (r[it] - normal[it]) / normal[it] * 100 }
        lastDev = dev
        // two or more wheels far off at once (each against the four's mean, so a
        // change all round cancels out): tyres swapped or changed: learn again.
        // Not when it is one wheel off and the other three moved with it (a flat:
        // they sit at about -x/4 each): that wheel is the news, not the new normal.
        if (dev.count { abs(it) > RELEARN_PCT } >= 2 && !oneWheelOff(dev)) {
            saved = saved.copy(normal = null, learnRatios = listOf(r))
            for (i in 0 until 4) { state[i] = State.LEARNING; streakWatch[i] = 0; streakLow[i] = 0 }
            lastDev = null
            return
        }
        // FL + RR - FR - RL: a bend, the drive or a side's load move two wheels the
        // same way and leave it alone; one wheel off by x moves it by x
        val diag = dev[0] + dev[3] - dev[1] - dev[2]
        for (i in 0 until 4) {
            // a soft tyre turns faster: a positive deviation, and the diagonal says
            // the same (its share is 0.75 of x), or it is twice the threshold (two
            // tyres of one axle or side leave the diagonal alone)
            val sign = if (i == 0 || i == 3) 1.0 else -1.0
            fun hit(thr: Double) = dev[i] > thr && (DIAG_SHARE * sign * diag > thr || dev[i] > 2 * thr)
            streakWatch[i] = if (hit(config.watchPct)) streakWatch[i] + 1 else 0
            streakLow[i] = if (hit(config.lowPct)) streakLow[i] + 1 else 0
            state[i] = when {
                streakLow[i] >= STREAK -> State.LOW
                streakWatch[i] >= STREAK -> State.WATCH
                dev[i] < config.watchPct * 0.6 -> State.OK          // back to normal (pumped up)
                else -> state[i]
            }
        }
    }

    /**
     * One wheel k off by x (its ratio up by 0.75 x) leaves the other three at -x/4
     * each. True when [dev] is that picture, within a tolerance well above the
     * noise (0.03 %) and well below a real swap's mismatch.
     */
    private fun oneWheelOff(dev: DoubleArray): Boolean {
        val k = dev.indices.maxBy { abs(dev[it]) }
        val x = dev[k] / DIAG_SHARE
        val tol = maxOf(ONE_WHEEL_TOL_PCT, 0.1 * abs(x))
        return dev.indices.all { it == k || abs(dev[it] + x / 4) <= tol }
    }

    fun view(): View {
        val learned = if (saved.normal != null) 1.0 else (saved.learnRatios.size * WINDOW_M / config.learnM).coerceIn(0.0, 1.0)
        val dev = lastDev
        return View(state.toList(), List(4) { dev?.get(it) }, learned, saved.km)
    }

    private fun median(xs: List<Double>): Double {
        val s = xs.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    companion object {
        const val WINDOW_M = 2_000.0
        const val RELEARN_PCT = 1.2
        const val STREAK = 3
        /** One wheel off by x shows as 0.75 x against the mean of four. */
        const val DIAG_SHARE = 0.75
        const val ONE_WHEEL_TOL_PCT = 0.3

        /** Saved as text for SharedPreferences: "normal;km;learn1|learn2…", each a comma list. */
        fun encode(s: Saved): String =
            listOf(s.normal?.joinToString(",") ?: "", s.km.toString(), s.learnRatios.joinToString("|") { it.joinToString(",") }).joinToString(";")

        fun decode(t: String?): Saved {
            if (t.isNullOrBlank()) return Saved()
            val p = t.split(';')
            fun arr(x: String) = x.split(',').mapNotNull { it.toDoubleOrNull() }.toDoubleArray().takeIf { it.size == 4 }
            return Saved(
                normal = p.getOrNull(0)?.let { arr(it) },
                km = p.getOrNull(1)?.toDoubleOrNull() ?: 0.0,
                learnRatios = p.getOrNull(2)?.split('|')?.mapNotNull { arr(it) } ?: emptyList(),
            )
        }
    }
}
