package ua.megaopen.companion.car

import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.carview.Lamps
import ua.megaopen.carview.Window
import kotlin.math.sin

/**
 * A 40 s loop of made-up driving, for the emulator and for a car with no data:
 * pull away to 90, weave, indicate, main beam, fogs, brake, hazards and stop,
 * a door, the boot, reverse.
 */
object CarDemo {
    const val PERIOD = 40.0

    /**
     * A fixed state for tests (adb: am start ... --es test "speed=40,steer=200,lamps=pos+dipped+brake+left,doors=FL+BOOT").
     * lamps: pos, dipped, main, fogf, fogr, brake, rev, left, right, hazard. doors: FL, FR, RL, RR, BOOT, HOOD. roof: up, down.
     */
    fun parse(spec: String): CarState {
        val m = spec.split(',').mapNotNull { it.split('=', limit = 2).takeIf { p -> p.size == 2 } }.associate { it[0].trim() to it[1].trim() }
        val lamps = m["lamps"].orEmpty().split('+').toSet()
        return CarState(
            speedKmh = m["speed"]?.toFloatOrNull() ?: 0f,
            steeringDeg = m["steer"]?.toFloatOrNull() ?: 0f,
            doors = m["doors"].orEmpty().split('+').mapNotNull { d -> Door.entries.firstOrNull { it.name == d } }.toSet(),
            lamps = Lamps(position = "pos" in lamps, dipped = "dipped" in lamps, main = "main" in lamps, fogFront = "fogf" in lamps,
                fogRear = "fogr" in lamps, brake = "brake" in lamps, reverse = "rev" in lamps),
            indicatorLeft = "left" in lamps, indicatorRight = "right" in lamps, hazard = "hazard" in lamps,
            roofUp = when (m["roof"]) { "up" -> true; "down" -> false; else -> null },
            // win=FL+RR down, winup=FL up; the rest with the roof
            windows = m["win"].orEmpty().split('+').mapNotNull { w -> Window.entries.firstOrNull { it.name == w } }.associateWith { true } +
                m["winup"].orEmpty().split('+').mapNotNull { w -> Window.entries.firstOrNull { it.name == w } }.associateWith { false },
        )
    }

    /**
     * Made-up telemetry for the same loop: rpm, throttle, a boost, temperatures,
     * the battery, the lateral g, the wheels' raw speeds (the front left spins a
     * little pulling away) and the tyres (the rear right a bit soft).
     */
    fun values(tSeconds: Double): Map<String, Double> {
        val t = tSeconds % PERIOD
        val s = state(tSeconds)
        val v = s.speedKmh.toDouble()
        val gear = when { v < 15 -> 1; v < 30 -> 2; v < 50 -> 3; v < 70 -> 4; else -> 5 }
        val ratio = doubleArrayOf(0.0, 8.2, 14.5, 21.0, 28.5, 36.0)[gear]
        val pulling = t < 10 || (t in 10.0..25.0 && sin(t * 1.7) > 0.3)
        val throttle = when { t < 10 -> 70.0; t < 25 -> if (pulling) 45.0 else 18.0; t < 32 -> 0.0; else -> 8.0 }
        val wheel = v * 31.0
        val spin = if (t in 0.6..2.2) 1.09 else 1.0
        return mapOf(
            "speed" to v, "rpm" to maxOf(850.0, v / ratio * 1000), "throttle" to throttle,
            "boost" to (throttle / 100 * 1.25 - 0.55 + if (t < 10) 0.25 else 0.0),
            "eng_temp" to 89.0, "heater_w" to if (t < 10) 600.0 else 0.0, "batt_v" to 14.1, "tilt_pitch" to Math.round(6 * sin(t / PERIOD * 2 * Math.PI)).toDouble(), "tilt_roll" to Math.round(4 * sin(t / PERIOD * 4 * Math.PI)).toDouble(),
            "accel_lat" to s.steeringDeg / 540.0 * v / 160.0 * 1.4,
            "wheel_fl" to wheel * spin, "wheel_fr" to wheel, "wheel_rl" to wheel * 0.998, "wheel_rr" to wheel * 1.004,
        )
    }

    fun state(tSeconds: Double): CarState {
        val t = tSeconds % PERIOD
        val speed = when {
            t < 10 -> 9.0 * t
            t < 25 -> 90.0
            t < 32 -> 90.0 * (32 - t) / 7
            t >= 36 -> 5.0
            else -> 0.0
        }
        val steer = if (t in 10.0..25.0) 400.0 * sin((t - 10) / 15 * 2 * Math.PI) else 0.0
        val braking = t in 25.0..32.0
        return CarState(
            speedKmh = speed.toFloat(),
            steeringDeg = steer.toFloat(),
            doors = buildSet {
                if (t in 33.5..36.0) add(Door.FL)
                if (t in 34.5..36.0) add(Door.BOOT)
            },
            lamps = Lamps(
                position = true, dipped = true, main = t in 12.0..18.0,
                fogFront = t in 26.0..31.0, fogRear = t in 27.0..31.0,
                brake = braking || t in 32.0..33.0, reverse = t >= 36,
            ),
            indicatorLeft = t in 6.0..10.0,
            indicatorRight = t in 19.0..23.0,
            hazard = t in 29.0..33.5,
        )
    }
}
