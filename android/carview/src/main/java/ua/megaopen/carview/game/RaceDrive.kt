package ua.megaopen.carview.game

import ua.megaopen.carview.CarState
import ua.megaopen.carview.Lamps
import ua.megaopen.carview.Pilot
import ua.megaopen.carview.Pose
import ua.megaopen.carview.world.Place
import kotlin.math.abs
import kotlin.math.atan2

/** A race driven by the player, as the view needs it. The pedals and the wheel are the screen's: [gas], [brake], [steer]. Pure. */
class RaceDrive(val race: Race, override val place: Place) : Pilot {
    /** The scene is dark: the headlamps are on. */
    var night = false
    /** 0..1. */
    var gas = 0f
    var brake = 0f
    /** -1 left .. 1 right: where the finger is; the wheel follows it. */
    var steer = 0f
    /** Before the start and out of sight: nothing moves. */
    var paused = true

    override val pose = Pose()
    override val others = race.entries.filter { it !== race.player }.map { Pose() }
    override var lean = 0f; private set

    private val input = Input()
    private val rivals = race.entries.filter { it !== race.player }

    init { show(0f) }

    override fun step(dt: Float): CarState {
        val d = dt.coerceIn(0f, 0.1f)
        val turn = (if (abs(steer) > abs(input.steer)) 4f else 7f) * d
        input.steer += (steer - input.steer).coerceIn(-turn, turn)
        input.throttle = gas; input.brake = brake
        if (!paused) race.step(d, input)
        show(d)
        val v = if (race.phase == Phase.RUN && !paused) race.player.car.speed else 0f
        return CarState(speedKmh = abs(v) * 3.6f, steeringDeg = -input.steer * 180f * 18f / (18f + abs(v)),
            lamps = Lamps(position = true, dipped = night, brake = brake > 0f && v > 0.5f, reverse = v < -0.3f))
    }

    private fun show(dt: Float) {
        put(pose, race.player.car)
        for ((i, e) in rivals.withIndex()) put(others[i], e.car)
        val c = race.player.car
        // behind in a bend, and along the way it slides
        val want = Math.toDegrees(-0.22 * c.yawRate + 0.6 * atan2(c.slip, 8f + abs(c.speed))).toFloat()
        lean += (want - lean) * (dt * 5).coerceAtMost(1f)
    }

    private fun put(p: Pose, c: RaceCar) {
        p.east = c.x + RaceWorld.MIDDLE; p.south = c.z + RaceWorld.MIDDLE; p.heading = RaceWorld.north(c.heading)
        p.speed = if (race.phase == Phase.RUN && !paused) c.speed else 0f
    }
}
