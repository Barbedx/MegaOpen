package ua.megaopen.carview

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tan

/** Pure math of the view (no Filament): tested on the JVM. */
object Motion {
    /** Steering wheel to road wheel: the Mégane II's ratio is about 15:1. */
    const val STEERING_RATIO = 15f
    /** The road repeats every so many metres: the marks (4 m), the floor's noise (64 m), the street lamps. */
    const val ROAD = 64f
    const val LANE_HALF = 1.75f
    const val KMH = 1f / 3.6f

    /** Below this width/height the camera keeps the width instead of the height. */
    const val WIDE_ASPECT = 1.3

    /** Below this width/height the window is a tall slot (the launcher's vertical slot, PiP): the car is brought closer. */
    const val TALL_ASPECT = 0.8
    /** The field of view of a tall slot is this share of the narrow one (the parked car then fills about 70 % of the width). */
    const val TALL_ZOOM = 0.8

    /**
     * The horizontal field of view in degrees for a narrow window: what 32°
     * vertical gives at [WIDE_ASPECT], a little wider as the window narrows
     * (the car is longer than it is tall), at most 75°.
     */
    fun narrowFovH(aspect: Double): Double {
        val base = Math.toDegrees(2 * kotlin.math.atan(kotlin.math.tan(Math.toRadians(15.0)) * WIDE_ASPECT))
        val fov = (base + (WIDE_ASPECT - aspect.coerceAtLeast(0.3)) * 18).coerceAtMost(75.0)
        return if (aspect < TALL_ASPECT) fov * TALL_ZOOM else fov
    }

    /** The front wheels' angle in radians, positive = left. */
    fun wheelAngle(steeringDeg: Float): Float = (steeringDeg / STEERING_RATIO) * (PI.toFloat() / 180f)

    /**
     * The road's lateral offset per metre²: z = k·x². Turning left (positive)
     * bends the road ahead to the left, which is -z.
     */
    fun curvature(steeringDeg: Float, wheelbase: Float): Float {
        val a = wheelAngle(steeringDeg).coerceIn(-0.6f, 0.6f)
        // half the real bend: the true circle looked too sharp on screen (owner)
        return -tan(a) / (4f * wheelbase)
    }

    /** car.js: the driving view comes in over 1.35 s and leaves 1.4 s after the car stops. */
    fun driveMode(cur: Float, speedKmh: Float, stoppedFor: Float, dt: Float): Float {
        val on = speedKmh > 3f || (cur > 0f && stoppedFor < 1.4f)
        return approach(cur, if (on) 1f else 0f, 1f / 1.35f, dt)
    }

    fun smooth(t: Float) = t * t * (3f - 2f * t)

    fun lerp(a: FloatArray, b: FloatArray, t: Float) = FloatArray(a.size) { a[it] + (b[it] - a[it]) * t }

    /**
     * A wheel's turn in one frame, capped at 0.3 rad: past ~0.6 rad a frame the
     * five spokes strobe (they seem to stand still or turn back).
     */
    fun spinStep(rad: Float): Float = rad.coerceIn(-0.3f, 0.3f)

    /**
     * The car's speed over the ground in m/s, negative backwards: in reverse (the reverse lamps,
     * which the host lights from the gear) or when the source gives a negative speed. The wheels
     * and the road go by it (the owner, rc1: reversing looked like driving forwards).
     */
    fun groundSpeed(speedKmh: Float, reverse: Boolean): Float {
        val v = kotlin.math.abs(speedKmh) * KMH
        return if (reverse || speedKmh < 0f) -v else v
    }

    /** Follows a sample with time constant [tau] seconds, landing exactly within [snap]. */
    fun ease(cur: Float, target: Float, dt: Float, tau: Float, snap: Float): Float {
        val next = cur + (target - cur) * (1f - exp(-dt / tau))
        return if (abs(target - next) <= snap) target else next
    }

    /** Eases [cur] toward [target] at [rate] per second. */
    fun approach(cur: Float, target: Float, rate: Float, dt: Float): Float {
        val d = target - cur
        val step = rate * dt
        return if (abs(d) <= step) target else cur + if (d > 0) step else -step
    }

    /** The indicators' blink: 0.66 s period, on for the first half. */
    fun blinkOn(tSeconds: Double): Boolean = (tSeconds % 0.66) < 0.33

    // --- 4x4 column-major ---
    fun identity() = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    fun translation(x: Float, y: Float, z: Float) = identity().also { it[12] = x; it[13] = y; it[14] = z }

    fun rotation(axis: Char, a: Float): FloatArray {
        val c = cos(a); val s = sin(a); val m = identity()
        when (axis) {
            'x' -> { m[5] = c; m[6] = s; m[9] = -s; m[10] = c }
            'y' -> { m[0] = c; m[2] = -s; m[8] = s; m[10] = c }
            else -> { m[0] = c; m[1] = s; m[4] = -s; m[5] = c }
        }
        return m
    }

    /** Steering about y, then the wheel's local spin about z: Ry * Rz. */
    internal fun wheelInto(m: FloatArray, steer: Float, spin: Float) {
        val c = cos(steer); val s = sin(steer)
        val u = cos(spin); val v = sin(spin)
        m.fill(0f)
        m[0] = c * u; m[1] = v; m[2] = -s * u
        m[4] = -c * v; m[5] = u; m[6] = s * v
        m[8] = s; m[10] = c; m[15] = 1f
    }

    fun mul(a: FloatArray, b: FloatArray) = FloatArray(16).also { mulInto(it, a, b) }

    internal fun mulInto(r: FloatArray, a: FloatArray, b: FloatArray) {
        for (c in 0 until 4) for (row in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[k * 4 + row] * b[c * 4 + k]
            r[c * 4 + row] = s
        }
    }
}

/** Whether the frames drawn come in time: each against the one drawn before it. */
internal class Pace {
    /** The last frame that was drawn, not skipped; 0: none since the sleep. */
    private var lastNs = 0L

    /** A frame drawn at [nowNs], at a cap's step of [stepNs]: is it late? Null for the first after a [sleep]: nothing to say. */
    fun drawn(nowNs: Long, stepNs: Long): Boolean? {
        val late = if (lastNs == 0L) null else nowNs - lastNs > stepNs * LATE
        lastNs = nowNs
        return late
    }

    fun sleep() { lastNs = 0L }

    private companion object { const val LATE = 1.25 }
}

/** The loop can stop only after the last draw and everything polled by a frame. */
internal fun canSleep(moving: Boolean, frames: Int, stillPending: Boolean, fence: Boolean,
                      scenePending: Boolean, extraPending: Boolean, parking: Boolean) =
    !moving && frames <= 0 && !stillPending && !fence && !scenePending && !extraPending && !parking

/** The orbit camera: drag turns, pinch zooms, double tap resets. */
class Orbit(private val homeYaw: Float = 310f, private val homePitch: Float = 7.5f, private val homeDist: Float = 7.1f) {   // car.js: eye (4.6, 1.5, -5.4)
    var yaw = homeYaw; private set
    var pitch = homePitch; private set
    var dist = homeDist; private set

    fun drag(dxPx: Float, dyPx: Float, widthPx: Int) {
        val k = 220f / widthPx.coerceAtLeast(1)
        yaw = (yaw + dxPx * k) % 360f
        pitch = (pitch + dyPx * k).coerceIn(4f, 70f)
    }

    fun zoom(factor: Float) { dist = (dist / factor).coerceIn(4.2f, 14f) }

    fun reset() { yaw = homeYaw; pitch = homePitch; dist = homeDist }

    /** How far the finger turned the view from home: yaw, pitch in degrees, the distance's ratio. */
    fun offset() = floatArrayOf(yaw - homeYaw, pitch - homePitch, dist / homeDist)

    fun set(yawDeg: Float, pitchDeg: Float, distance: Float) {
        yaw = yawDeg % 360f; pitch = pitchDeg.coerceIn(4f, 70f); dist = distance.coerceIn(4.2f, 14f)
    }

    /** The eye for a target. */
    fun eye(t: FloatArray): FloatArray {
        val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble())
        return floatArrayOf(
            t[0] + (dist * cos(p) * cos(y)).toFloat(),
            t[1] + (dist * sin(p)).toFloat(),
            t[2] + (dist * cos(p) * sin(y)).toFloat(),
        )
    }
}

/** Below this a picture that moves by itself (rain, water) no longer looks smooth, above it nobody watches a parked car that closely. */
private const val IDLE_FPS = 20
private const val IDLE_AFTER_MS = 60_000L

/**
 * The frame cap of a car standing untouched for [quietMs]: a still scene sleeps anyway, one that
 * moves by itself would draw at the full cap for hours. Most head units report no heat, so the
 * governor cannot know; this holds for every preset.
 */
internal fun idleFps(cap: Int, quietMs: Long): Int = if (quietMs >= IDLE_AFTER_MS) minOf(cap, IDLE_FPS) else cap
