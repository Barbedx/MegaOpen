package ua.megaopen.companion.car

import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.carview.Lamps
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
     * lamps: pos, dipped, main, fogf, fogr, brake, rev, left, right, hazard.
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
