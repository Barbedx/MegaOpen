package ua.megaopen.companion.itpms

import ua.megaopen.companion.car.Sig
import kotlin.math.abs

/**
 * The tyre check without a calibrate button (owner, 2026-12-11): the app learns
 * each wheel's normal on its own and watches it, from the wheels' speeds the
 * board reads off the ABS (the head unit's canbox has none); the board only
 * passes the raw speeds, the work is here.
 *
 * A soft tyre has a smaller rolling radius, so it turns faster than the others.
 * Only steady straight driving counts (30-140 km/h, the wheel near centre, no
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
        /** The last window's deviations: what the first window after a stop is compared with. */
        val lastDev: DoubleArray? = null,
        /** A wheel that jumped after a stop and is being watched for [CAND_WINDOWS] windows. */
        val cand: Candidate? = null,
        /** Each wheel's level when saved: a LOW wheel stays LOW across a restart (it read OK for six windows and was announced again). */
        val levels: List<State>? = null,
    )

    /** [wheel] jumped by [jump] % (its own share, negative = slower) after a stop; [ratios] the windows since (each the four wheels' ratio). */
    data class Candidate(val wheel: Int, val ratios: List<DoubleArray>, val jump: Double)

    data class View(
        val state: List<State>,
        /** Each wheel's excess over the mean of the other three against its normal, %, from the last window: one wheel x % faster reads x (null while learning). */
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
    private var lastDev: DoubleArray? = saved.lastDev
    /** The newest window's ratios, for relearning at once ([changedTyre]); not saved. */
    private var lastRatio: DoubleArray? = null
    /** A stop was seen (no data for a while, or standing still): the next window is the first after it. */
    private var parked = true
    private var stoppedS = 0.0
    private var changed: Int? = null
    private var asked: Int? = null
    private val state = Array(4) { i ->
        if (saved.normal == null) State.LEARNING
        else saved.levels?.getOrNull(i)?.takeIf { it != State.LEARNING } ?: State.OK
    }

    val saveState: Saved get() = saved.copy(levels = state.toList())

    /**
     * One sample: [v] the car's signals by the board's names (wheel_fl … wheel_rr
     * raw, speed km/h, steering deg, brake, throttle %), [dtS] seconds since the
     * last. Returns true when a window closed (the view changed).
     */
    fun update(v: Map<String, Double>, dtS: Double): Boolean {
        if (dtS >= PARK_GAP_S) parked = true          // the car was off
        val speed = v[Sig.SPEED] ?: return false
        if (dtS <= 0 || dtS > 1.0) return false
        if (speed < 1.0) { stoppedS += dtS; if (stoppedS >= STOP_S) parked = true } else stoppedS = 0.0
        saved = saved.copy(km = saved.km + speed / 3.6 * dtS / 1000)
        val w = Sig.WHEELS.map { v[it] ?: return false }
        val steady = speed in 30.0..140.0 &&
            abs(v[Sig.STEERING] ?: 0.0) < 25 &&
            (v[Sig.BRAKE] ?: 0.0) == 0.0 &&
            (v[Sig.THROTTLE] ?: 20.0) < 60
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
        lastRatio = r
        val dev = DoubleArray(4) { (r[it] - normal[it]) / normal[it] * 100 }
        val pre = lastDev
        lastDev = dev
        saved = saved.copy(lastDev = dev)
        // how far each wheel stands above the mean of the OTHER three, %: one wheel x faster
        // reads x (against the mean of all four it would read 0.75 x), so the thresholds
        // mean what the settings say
        val ex = excess(dev)
        val afterStop = parked
        parked = false
        // two or more wheels far off at once (each against the four's mean, so a
        // change all round cancels out): tyres swapped or changed: learn again.
        // Not when it is one wheel off and the other three moved with it (a flat:
        // they sit at about -x/4 each): that wheel is the news, not the new normal.
        if (dev.count { abs(it) > RELEARN_PCT } >= 2 && !oneWheelOff(dev)) {
            saved = saved.copy(normal = null, learnRatios = listOf(r)).copy(cand = null)
            for (i in 0 until 4) { state[i] = State.LEARNING; streakWatch[i] = 0; streakLow[i] = 0 }
            lastDev = null
            return
        }
        if (watchNewTyre(r, dev, ex, pre, afterStop, normal)) return
        // FL + RR - FR - RL: a bend, the drive or a side's load move two wheels the
        // same way and leave it alone; one wheel off by x moves it by x
        val diag = dev[0] + dev[3] - dev[1] - dev[2]
        for (i in 0 until 4) {
            // a soft tyre turns faster: a positive deviation, and the diagonal says
            // the same (it reads x itself), or it is twice the threshold (two
            // tyres of one axle or side leave the diagonal alone)
            val sign = if (i == 0 || i == 3) 1.0 else -1.0
            fun hit(thr: Double) = ex[i] > thr && (sign * diag > thr || ex[i] > 2 * thr)
            streakWatch[i] = if (hit(config.watchPct)) streakWatch[i] + 1 else 0
            streakLow[i] = if (hit(config.lowPct)) streakLow[i] + 1 else 0
            state[i] = when {
                streakLow[i] >= STREAK -> State.LOW
                streakWatch[i] >= STREAK -> State.WATCH
                ex[i] < config.watchPct * 0.6 -> State.OK          // back to normal (pumped up)
                else -> state[i]
            }
        }
    }

    /** [dev] (each wheel against the mean of all four) as each wheel against the mean of the other three. */
    private fun excess(dev: DoubleArray): DoubleArray {
        val q = DoubleArray(4) { 1 + dev[it] / 100 }
        val sum = q.sum()
        return DoubleArray(4) { (q[it] / ((sum - q[it]) / 3) - 1) * 100 }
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

    /**
     * A tyre changed while the car stood: one wheel's deviation jumps between two
     * windows around a stop and then stays (a puncture or a leak keeps growing).
     * Watched for [CAND_WINDOWS] windows (50 km); flat across them: the new tyre's
     * size is the new normal, learned quietly ([changed] says which wheel) when it
     * turns slower (a bigger, newer tyre); when it turns faster, which a low tyre
     * does too, nothing is learned and [asked] says which wheel to ask about. Never
     * for a wheel that is orange (a low tyre that stopped dropping is still low)
     * and never for a jump to orange: those are the alarm, or [changedTyre].
     * True when it relearned (the rest of the window is moot).
     */
    private fun watchNewTyre(r: DoubleArray, dev: DoubleArray, ex: DoubleArray, pre: DoubleArray?, afterStop: Boolean, normal: DoubleArray): Boolean {
        if (afterStop && pre != null) {
            val jump = DoubleArray(4) { dev[it] - pre[it] }
            val k = jump.indices.maxBy { abs(jump[it]) }
            if (abs(jump[k]) >= NEW_TYRE_JUMP_PCT && oneWheelOff(jump) && ex[k] < config.lowPct) {
                saved = saved.copy(cand = Candidate(k, listOf(r), jump[k]))
                return false
            }
        }
        val c = saved.cand ?: return false
        if (ex[c.wheel] >= config.lowPct) { saved = saved.copy(cand = null); return false }     // it is going down
        val all = c.ratios + listOf(r)
        if (all.size < CAND_WINDOWS) { saved = saved.copy(cand = c.copy(ratios = all)); return false }
        val k = c.wheel
        val devs = all.map { (it[k] - normal[k]) / normal[k] * 100 }
        val third = CAND_WINDOWS / 3
        val trend = devs.takeLast(third).average() - devs.take(third).average()
        if (trend >= TREND_PCT) { saved = saved.copy(cand = null); return false }                 // still growing: a leak
        if (c.jump > 0) {                    // faster and steady: a low tyre looks just like this, so ask, never learn it
            saved = saved.copy(cand = null)
            asked = k
            return false
        }
        val last = all.takeLast(third)
        relearnFrom(DoubleArray(4) { i -> median(last.map { it[i] }) })
        changed = k
        return true
    }

    /** The wheels' normal is these ratios now; nothing to learn, every wheel is OK. */
    private fun relearnFrom(n: DoubleArray) {
        saved = saved.copy(normal = n, learnRatios = emptyList(), cand = null, lastDev = DoubleArray(4))
        lastDev = DoubleArray(4)
        for (i in 0 until 4) { state[i] = State.OK; streakWatch[i] = 0; streakLow[i] = 0 }
    }

    /** The wheel that was just taken for a changed tyre, once (then null). */
    fun takeChangedWheel(): Int? = changed.also { changed = null }

    /** The wheel that stayed faster after a stop for 50 km: maybe a new tyre, maybe a low one; the owner is asked, once (then null). */
    fun takeAskedWheel(): Int? = asked.also { asked = null }

    /**
     * The owner says a tyre was changed (the action on the tyre alert): the newest
     * window is the normal now. Without one yet (just started) it learns from
     * scratch.
     */
    fun changedTyre() {
        val r = lastRatio
        if (r != null) relearnFrom(r.copyOf())
        else {
            saved = saved.copy(normal = null, learnRatios = emptyList(), cand = null, lastDev = null)
            lastDev = null
            for (i in 0 until 4) { state[i] = State.LEARNING; streakWatch[i] = 0; streakLow[i] = 0 }
        }
    }

    fun view(): View {
        val learned = if (saved.normal != null) 1.0 else (saved.learnRatios.size * WINDOW_M / config.learnM).coerceIn(0.0, 1.0)
        val dev = lastDev
        val ex = dev?.let { excess(it) }
        return View(state.toList(), List(4) { ex?.get(it) }, learned, saved.km)
    }

    private fun median(xs: List<Double>): Double {
        val s = xs.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    companion object {
        const val WINDOW_M = 1_000.0
        const val RELEARN_PCT = 1.2
        /** 6 windows of 1 km = 6 km running (it was 3 windows of 2 km). */
        const val STREAK = 6
        /** One wheel off by x shows as 0.75 x against the mean of four. */
        const val DIAG_SHARE = 0.75
        const val ONE_WHEEL_TOL_PCT = 0.3
        /** No data this long: the car was off. */
        const val PARK_GAP_S = 120.0
        /** Standing this long (speed 0): parked. */
        const val STOP_S = 300.0
        /** A wheel's own share jumping this much (%) across a stop: maybe a tyre change. */
        const val NEW_TYRE_JUMP_PCT = 0.3
        /** 50 windows = 50 km of steady driving. */
        const val CAND_WINDOWS = 50
        /** Growth (%) of the wheel's share, first third of those windows to the last, under which the jump counts as stable (about 3x the noise). */
        const val TREND_PCT = 0.08

        /**
         * Saved as text for SharedPreferences: "normal;km;learn1|learn2…;lastDev;wheel:jump:r1|r2…",
         * each ratio a comma list of four (the last two fields came later; older text lacks them).
         */
        fun encode(s: Saved): String = listOf(
            s.normal?.joinToString(",") ?: "",
            s.km.toString(),
            s.learnRatios.joinToString("|") { it.joinToString(",") },
            s.lastDev?.joinToString(",") ?: "",
            s.cand?.let { c -> "${c.wheel}:${c.jump}:" + c.ratios.joinToString("|") { it.joinToString(",") } } ?: "",
            s.levels?.joinToString(",") { it.name } ?: "",
        ).joinToString(";")

        fun decode(t: String?): Saved {
            if (t.isNullOrBlank()) return Saved()
            val p = t.split(';')
            fun arr(x: String) = x.split(',').mapNotNull { it.toDoubleOrNull() }.toDoubleArray().takeIf { it.size == 4 }
            return Saved(
                normal = p.getOrNull(0)?.let { arr(it) },
                km = p.getOrNull(1)?.toDoubleOrNull() ?: 0.0,
                learnRatios = p.getOrNull(2)?.split('|')?.mapNotNull { arr(it) } ?: emptyList(),
                lastDev = p.getOrNull(3)?.let { arr(it) },
                cand = p.getOrNull(4)?.split(':', limit = 3)?.takeIf { it.size == 3 }?.let { (w, j, rs) ->
                    val wheel = w.toIntOrNull()?.takeIf { it in 0..3 } ?: return@let null
                    Candidate(wheel, rs.split('|').mapNotNull { arr(it) }, j.toDoubleOrNull() ?: return@let null)
                },
                levels = p.getOrNull(5)?.split(',')?.mapNotNull { n -> State.values().firstOrNull { it.name == n } }?.takeIf { it.size == 4 },
            )
        }
    }
}
