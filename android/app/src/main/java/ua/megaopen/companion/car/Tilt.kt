package ua.megaopen.companion.car

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A vector in the accelerometer's axes (Android's: at rest it reads +g upwards). */
data class Vec(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec) = Vec(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec) = Vec(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vec(x * k, y * k, z * k)
    infix fun dot(o: Vec) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec) = Vec(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val len get() = sqrt(this dot this)
    fun unit(): Vec? = len.takeIf { it > 1e-6 }?.let { this * (1 / it) }
    /** What of it is across [n] (a unit vector). */
    fun across(n: Vec) = this - n * (this dot n)

    companion object { val ZERO = Vec(0.0, 0.0, 0.0) }
}

/**
 * The car's tilt from the head unit's accelerometer, pure (TiltTest). The car's own `accel_long`
 * is computed from the wheels and says nothing of a slope (docs/BACKLOG.md, 2026-12-30), so the
 * angle is the accelerometer's, less what the driving itself does: the speed's change along the
 * car and speed x yaw rate across it, both from the board.
 *
 * The axes are not assumed. "Up" is what the sensor reads on level ground ([level], «Тут рівно»);
 * without it there is no angle at all. "Forward" is away from the screen (Android's -z) until the
 * driving shows it: over the drive the sensor's change that goes with the car's own acceleration
 * ([Learn]) IS the car's forward, and the one that goes with its turns its left, whatever way the
 * chip is soldered.
 *
 * [sample] takes every reading, [car] every answer of the board; a block between two answers is
 * one mean, matched with the speed's change over the same time.
 */
class Tilt(cal: Cal = Cal()) {
    /** Unit vectors in the sensor's axes, null: not known. */
    data class Cal(val up: Vec? = null, val fwd: Vec? = null, val left: Vec? = null)
    /** Whole degrees: [pitch] + nose up, [roll] + the right side lower. */
    data class Angles(val pitch: Int, val roll: Int)
    enum class Level { Done, Moving, NoData, Shaking }

    var cal = cal; private set

    private var sum = Vec.ZERO
    private var n = 0
    private var lastMs = 0L
    private var lastSpeed: Double? = null
    private var lastYaw: Double? = null
    private val still = ArrayDeque<Vec>()
    private var smooth: Vec? = null
    private var smoothMs = 0L
    private var shown: Angles? = null
    private val along = Learn()
    private val across = Learn()

    fun sample(v: Vec) { sum += v; n++ }

    /**
     * The board's answer at [ms]: the speed (km/h, unsigned), the yaw rate (deg/s, + left: proven against the
     * GPS course, docs/BACKLOG.md, 2026-12-30); null: it has none. Moving with no yaw rate, a turn would look
     * like a slope: that block is dropped, and the angle goes after [FRESH_MS].
     */
    fun car(ms: Long, speedKmh: Double?, yawDeg: Double?, reverse: Boolean) {
        val mean = if (n > 0) sum * (1.0 / n) else null
        sum = Vec.ZERO; n = 0
        val was = lastSpeed
        val dt = (ms - lastMs) / 1000.0
        val yaw0 = lastYaw
        lastMs = ms; lastSpeed = speedKmh; lastYaw = yawDeg
        if (mean == null || was == null || speedKmh == null || dt !in 0.1..2.5) { still.clear(); return }
        if (was < STANDS && speedKmh < STANDS) {
            still.addLast(mean)
            if (still.size > STILL) still.removeFirst()
        } else still.clear()
        // a standing car does not turn, whatever the yaw sensor says or does not
        val yaw = if (yaw0 != null && yawDeg != null) (yaw0 + yawDeg) / 2 else if (was < STANDS && speedKmh < STANDS) 0.0 else return
        val sign = if (reverse) -1 else 1
        val a = sign * (speedKmh - was) / 3.6 / dt
        val l = sign * (speedKmh + was) / 2 / 3.6 * Math.toRadians(yaw)
        if (!reverse && speedKmh > LEARN_KMH && was > LEARN_KMH) {
            along.add(mean, a); across.add(mean, l)
            along.axis?.let { f -> if (far(cal.fwd, f)) cal = cal.copy(fwd = f) }
            across.axis?.let { x -> if (far(cal.left, x)) cal = cal.copy(left = x) }
        }
        val (_, f, left) = axes() ?: return
        val g = mean - f * a - left * l
        val s = smooth
        smooth = if (s == null || ms - smoothMs > FRESH_MS) g else s + (g - s) * (1 - exp(-dt / TAU))
        smoothMs = ms
    }

    /** Up, forward and left; null without [Cal.up] or while forward cannot be told. */
    private fun axes(): Triple<Vec, Vec, Vec>? {
        val up = cal.up ?: return null
        val f = (cal.fwd ?: Vec(0.0, 0.0, -1.0)).across(up).takeIf { it.len > 0.5 }?.unit() ?: return null
        val left = cal.left?.across(up)?.across(f)?.takeIf { it.len > 0.5 }?.unit() ?: (up cross f)
        return Triple(up, f, left)
    }

    /** The angles at [ms]; null: not levelled, no readings, no board, or a reading that is not gravity. */
    fun angles(ms: Long): Angles? {
        val s = smooth?.takeIf { ms - smoothMs <= FRESH_MS && it.len in 7.0..12.6 }
        val ax = axes()
        if (s == null || ax == null) { shown = null; return null }
        val (up, f, left) = ax
        val pitch = Math.toDegrees(atan2(s dot f, s dot up))
        val roll = Math.toDegrees(atan2(s dot left, s dot up))
        return Angles(step(shown?.pitch, pitch), step(shown?.roll, roll)).also { shown = it }
    }

    /** «Тут рівно»: the car stands on level ground now. */
    fun level(ms: Long): Level {
        if (lastSpeed == null || ms - lastMs > FRESH_MS) return Level.NoData
        if (lastSpeed!! >= STANDS) return Level.Moving
        if (still.size < STILL) return Level.NoData
        val m = still.reduce(Vec::plus) * (1.0 / still.size)
        if (still.any { (it - m).len > SHAKE }) return Level.Shaking
        cal = cal.copy(up = m.unit() ?: return Level.NoData)
        smooth = m; smoothMs = ms; shown = null
        return Level.Done
    }

    /**
     * The axis of a known acceleration: over the last minutes of driving, how the sensor's reading
     * goes with it (covariance / variance). A true accelerometer gives a vector about 1 long.
     */
    class Learn {
        private var w = 0.0
        private var ma = 0.0
        private var ms = Vec.ZERO
        private var va = 0.0
        private var c = Vec.ZERO
        fun add(s: Vec, a: Double) {
            w = w * KEEP + 1
            val da = a - ma
            val ds = s - ms
            ma += da / w; ms += ds * (1 / w)
            va = va * KEEP + da * (a - ma)
            c = c * KEEP + ds * (a - ma)
        }
        val axis: Vec? get() {
            if (w < ENOUGH || va / w < MIN_VAR) return null
            val k = c * (1 / va)
            return if (k.len in 0.6..1.4) k.unit() else null
        }
    }

    companion object {
        const val FRESH_MS = 3_000L
        private const val STANDS = 0.5
        private const val STILL = 8            // blocks between answers: about 3.4 s
        private const val SHAKE = 0.3          // m/s²
        private const val LEARN_KMH = 8.0
        private const val TAU = 1.5            // s
        private const val KEEP = 1 - 1.0 / 900 // about 6 min of answers
        private const val ENOUGH = 200         // about 85 s of driving
        private const val MIN_VAR = 0.12       // (m/s²)²

        /** The whole degree shown stays until the angle is clearly past it: no flicker between two. */
        internal fun step(old: Int?, x: Double): Int = if (old != null && abs(x - old) < 0.7) old else x.roundToInt()
        private fun far(a: Vec?, b: Vec) = a == null || (a dot b) < 0.998   // 3.6 deg
    }
}
