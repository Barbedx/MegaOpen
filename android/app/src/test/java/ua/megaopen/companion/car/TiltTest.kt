package ua.megaopen.companion.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.car.stage.tiltFigures
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** The tilt from a made-up car: what its accelerometer would read, by physics, whatever way it is mounted. */
class TiltTest {
    /** A mounting: the sensor's axes from the car's (forward, left, up). */
    private fun interface Mount { fun of(f: Double, l: Double, u: Double): Vec }
    /** The screen upright, facing back: x to the right, y up, z to the driver. */
    private val upright = Mount { f, l, u -> Vec(-l, u, -f) }
    /** The screen leaned back 20°, and its picture turned (x up). */
    private val leaned = Mount { f, l, u ->
        val a = Math.toRadians(20.0)
        val z = -f * cos(a) + u * sin(a); val y = f * sin(a) + u * cos(a)
        Vec(y, l, z)
    }
    /** The chip the wrong way round: z to the engine and x to the left (forward and left both opposite to the standard's). */
    private val turned = Mount { f, l, u -> Vec(l, u, f) }
    /** A chip lying flat on the main board: z up. */
    private val flat = Mount { f, l, u -> Vec(f, l, u) }

    private inner class Car(val mount: Mount, val t: Tilt = Tilt(), val noise: Double = 0.0) {
        var ms = 1_000_000L
        var kmh = 0.0
        val rnd = Random(1)
        /** [s] seconds of driving on a slope: a acceleration m/s², yaw deg/s + left, pitch + nose up, roll + right side lower. */
        fun drive(s: Double, a: Double = 0.0, yaw: Double = 0.0, pitch: Double = 0.0, roll: Double = 0.0, reverse: Boolean = false, silent: Boolean = false, yawKnown: Boolean = true) {
            repeat((s / 0.4).toInt().coerceAtLeast(1)) {
                val sign = if (reverse) -1 else 1
                val v0 = kmh / 3.6
                kmh = maxOf(0.0, kmh + a * 0.4 * 3.6)
                val lat = sign * (v0 + kmh / 3.6) / 2 * Math.toRadians(yaw)
                val p = Math.toRadians(pitch); val r = Math.toRadians(roll)
                // at rest it reads the ground's push: up, seen from a car nose up it leans forward, right side lower: to the left
                val f = G * sin(p) + sign * (kmh / 3.6 - v0) / 0.4
                val l = G * cos(p) * sin(r) + lat
                val u = G * cos(p) * cos(r)
                if (!silent) repeat(6) { t.sample(mount.of(f + n(), l + n(), u + n())) }
                ms += 400
                t.car(ms, kmh, if (yawKnown) yaw else null, reverse)
            }
        }
        /** The road shakes it; a standing car is quiet. */
        private fun n() = if (noise == 0.0 || kmh < 0.5) 0.0 else (rnd.nextDouble() - 0.5) * 2 * noise
        val at get() = t.angles(ms)
        fun level(): Car { drive(6.0); assertEquals(Tilt.Level.Done, t.level(ms)); return this }
    }
    private fun a(p: Int, r: Int) = Tilt.Angles(p, r)

    @Test fun everySideHasItsSign() {
        for (m in listOf(upright, leaned)) {
            val c = Car(m).level()
            assertEquals(a(0, 0), c.at)
            c.drive(12.0, pitch = 6.0); assertEquals("a climb is +", a(6, 0), c.at)
            c.drive(12.0, pitch = -10.0); assertEquals("a descent is -", a(-10, 0), c.at)
            c.drive(12.0, roll = 4.0); assertEquals("the right side lower is +", a(0, 4), c.at)
            c.drive(12.0, roll = -8.0); assertEquals("the left side lower is -", a(0, -8), c.at)
            c.drive(12.0, pitch = 5.0, roll = -3.0); assertEquals(a(5, -3), c.at)
        }
    }

    @Test fun thePictureLeansAsTheCar() {
        fun turn(p: Double, r: Double) = tiltFigures(mapOf(Sig.TILT_PITCH to p, Sig.TILT_ROLL to r)).let { it.first to it.second }
        turn(6.0, 4.0).let { (s, b) ->
            assertEquals("6°", s.degrees); assertEquals(-12f, s.turn, 0f)   // the nose is right: up is anticlockwise
            assertEquals("4°", b.degrees); assertEquals(8f, b.turn, 0f)      // from behind: right side down is clockwise
        }
        turn(-10.0, -8.0).let { (s, b) -> assertEquals("10°", s.degrees); assertEquals(20f, s.turn, 0f); assertEquals("8°", b.degrees); assertEquals(-16f, b.turn, 0f) }
        tiltFigures(emptyMap()).toList().forEach { assertEquals("—", it.degrees); assertEquals(0f, it.turn, 0f); assertEquals(false, it.known) }
        assertEquals("0°", turn(-0.0, 0.0).first.degrees)
    }

    @Test fun speedingUpBrakingAndTurnsAreNoSlope() {
        val c = Car(upright).level()
        c.drive(10.0, a = 2.5)
        assertEquals("speeding up", a(0, 0), c.at)
        c.drive(8.0, yaw = 12.0)                   // 90 km/h: 0.53 g
        assertEquals("a left turn", a(0, 0), c.at)
        c.drive(8.0, yaw = -12.0)
        assertEquals("a right turn", a(0, 0), c.at)
        c.drive(3.0, a = -7.0)
        assertEquals("braking", a(0, 0), c.at)
        c.drive(4.0, a = 1.0, reverse = true)
        assertEquals("backing away", a(0, 0), c.at)
        c.drive(9.0, a = 1.5, pitch = 5.0)
        assertEquals("speeding up a climb", a(5, 0), c.at)
    }

    @Test fun nothingWithoutTheZeroTheSensorOrTheBoard() {
        val c = Car(upright)
        c.drive(20.0, pitch = 6.0)
        assertNull("not levelled: no angle", c.at)
        c.level()
        assertNotNull(c.at)
        c.drive(4.0, silent = true)
        assertNull("the sensor is silent", c.at)
        assertEquals(Tilt.Level.NoData, c.t.level(c.ms))
        c.drive(6.0); assertNotNull(c.at)
        assertNull("the board is silent", c.t.angles(c.ms + 3_500))
        assertEquals(Tilt.Level.NoData, c.t.level(c.ms + 3_500))
        repeat(6) { c.ms += 1_000; c.t.sample(Vec(0.0, G, 0.0)); c.t.car(c.ms, null, null, false) }
        assertNull("the car's speed is not known", c.at)
        // a sensor that says zeros is no gravity
        val z = Car({ _, _, _ -> Vec.ZERO }).apply { drive(6.0) }
        assertEquals(Tilt.Level.NoData, z.t.level(z.ms)); assertNull(z.at)
    }

    @Test fun aTurnWithoutTheYawRateIsNoSlope() {
        val c = Car(upright).level()
        c.drive(10.0, a = 2.0)
        assertEquals(a(0, 0), c.at)
        c.drive(2.0, yaw = 15.0, yawKnown = false)      // 72 km/h: 0.5 g, 28 degrees if taken for a slope
        assertEquals("the angle before it stays", a(0, 0), c.at)
        c.drive(2.0, yaw = 15.0, yawKnown = false)
        assertNull("then there is none", c.at)
        c.drive(4.0, yaw = 15.0)
        assertEquals("the yaw rate is back", a(0, 0), c.at)
        // standing it is not needed
        val s = Car(upright)
        s.drive(6.0, yawKnown = false)
        assertEquals(Tilt.Level.Done, s.t.level(s.ms))
        s.drive(12.0, pitch = 4.0, yawKnown = false)
        assertEquals(a(4, 0), s.at)
    }

    @Test fun theZeroIsTakenOnlyStandingStill() {
        val c = Car(upright)
        c.drive(5.0, a = 1.0)
        assertEquals(Tilt.Level.Moving, c.t.level(c.ms))
        c.drive(5.0, a = -1.0); c.drive(0.4)
        assertEquals("just stopped", Tilt.Level.NoData, c.t.level(c.ms))
        repeat(8) { c.drive(0.4, pitch = if (it % 2 == 0) 4.0 else -4.0) }
        assertEquals(Tilt.Level.Shaking, c.t.level(c.ms))
    }

    /** A chip against the standard shows the wrong sign only until the driving has told where forward is. */
    @Test fun theDrivingFindsTheAxesOfAnyMounting() {
        for ((m, name) in listOf(turned to "turned", flat to "flat", upright to "upright", leaned to "leaned")) {
            val c = Car(m, noise = 1.0).level()
            if (m === flat) assertNull("flat: forward is not known, no angle", c.at)
            repeat(12) {
                c.drive(6.0, a = 1.5, pitch = 2.0); c.drive(4.0, yaw = 8.0); c.drive(4.0, yaw = -8.0, pitch = -2.0); c.drive(6.0, a = -1.5)
            }
            c.drive(12.0, pitch = 6.0)
            assertNear("$name: a climb", 6, 0, c.at)
            c.drive(12.0, roll = -5.0)
            assertNear("$name: the left side lower", 0, -5, c.at)
            // kept: the next start knows them at once
            val again = Car(m, Tilt(c.t.cal)).apply { drive(12.0, pitch = -4.0, roll = 3.0) }
            assertNear("$name: after a restart", -4, 3, again.at)
        }
    }
    private fun assertNear(what: String, p: Int, r: Int, got: Tilt.Angles?) =
        assertTrue("$what: $got", got != null && abs(got.pitch - p) <= 1 && abs(got.roll - r) <= 1)

    @Test fun aNumberDoesNotFlicker() {
        assertEquals(3, Tilt.step(3, 3.6)); assertEquals(4, Tilt.step(3, 3.75)); assertEquals(4, Tilt.step(4, 3.4)); assertEquals(4, Tilt.step(null, 3.6))
    }

    @Test fun theLogSaysWhetherReadingsCome() {
        assertEquals("sensor: «LIS3DH», vendor «ST», type 1 android.sensor.accelerometer", "sensor: " + TiltSensor.line("LIS3DH", "ST", 1, "android.sensor.accelerometer"))
        assertEquals("sensor check: accelerometer gave 80 readings in 5 s, the last 0.10 9.70 1.20", TiltSensor.probeLine("accelerometer", true, 80, floatArrayOf(0.1f, 9.7f, 1.2f)))
        assertEquals("sensor check: accelerometer gave NOTHING in 5 s", TiltSensor.probeLine("accelerometer", true, 0, null))
        assertEquals("sensor check: gyroscope refused to start", TiltSensor.probeLine("gyroscope", false, 0, null))
    }

    private companion object { const val G = 9.81 }
}
