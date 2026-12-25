package ua.megaopen.carview.game

import kotlin.math.*

data class Input(var throttle: Float = 0f, var brake: Float = 0f, var steer: Float = 0f)

/** Body speeds in m/s. One tick per step, including when driven by a rival. */
class RaceCar(val track: Track, start: Float = 0f, offset: Float = 0f) {
    companion object {
        const val STEP = 1f/120
        internal const val GRIP = 11.28f
        internal fun lock(speed: Float) = 18f/(85f+speed*speed)
    }

    private val location = Location()
    val s get() = location.s
    val side get() = location.side
    var x = 0f
    var z = 0f
    var heading = 0f
    var speed = 0f
    var slip = 0f
    var yawRate = 0f
    internal val grip get() = if (abs(side) > track.width/2) GRIP*.55f else GRIP

    init { place(start, offset) }

    internal fun place(s: Float, side: Float) {
        val p = track.at(s,side)
        x = p.x
        z = p.z
        heading = track.heading(s)
        speed = 0f
        slip = 0f
        yawRate = 0f
        location.s = track.wrap(s)
        location.side = side
    }

    fun step(input: Input) {
        val gas = input.throttle.coerceIn(0f,1f)
        val brake = input.brake.coerceIn(0f,1f)
        val steer = input.steer.coerceIn(-1f,1f)
        val v = abs(speed)
        val drag = .00129f*v + (if (grip < GRIP) .254f else 0f)
        val drive = if (speed > 0) gas*4.6f - brake*10f else gas*4.6f - brake*3f
        speed = (speed + STEP*(drive-speed*drag)).coerceAtLeast(-6.944f)

        val demand = speed*lock(speed)*steer
        val limit = grip/max(1f,abs(speed))
        val excess = (abs(demand)/limit-1).coerceIn(0f,1f)
        yawRate += (demand.coerceIn(-limit,limit)-yawRate)*STEP*12
        // The barrier stops the tail sliding out while the nose turns away.
        val room = (11f-abs(side)).coerceIn(0f,1f)
        val drift = -steer*min(1f,v/12)*(4f*excess+3.5f*brake)*room
        slip += (drift-slip)*STEP*5
        heading = angle(heading+yawRate*STEP)
        x += STEP*(speed*cos(heading)-slip*sin(heading))
        z += STEP*(speed*sin(heading)+slip*cos(heading))
        constrain()
    }

    internal fun constrain() {
        track.locate(x,z,s,location)
        if (abs(side) <= 11) return
        val h = track.heading(s)
        val over = side - sign(side)*11
        x += over*sin(h)
        z -= over*cos(h)
        location.side -= over
        val diff = angle(heading-h)
        // Lose the normal component on impact. Scrubbing along the wall costs speed per second.
        speed *= (1f-.18f*STEP)*abs(cos(diff))
        heading = if (cos(diff) >= 0) h else angle(h+PI.toFloat())
        slip = 0f
        yawRate = 0f
    }
}
