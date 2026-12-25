package ua.megaopen.carview.game

import kotlin.math.*

/** A driver. The caller passes the returned pedals and wheel to the car. */
class Rival(private val car: RaceCar, skill: Float, seed: Long) {
    private val t = car.track
    private val pace = .82f + .15f*skill.coerceIn(0f,1f)
    private val dice = Dice(seed)
    private val input = Input()
    private val line = FloatArray(t.points.x.size)
    private val speeds = FloatArray(line.size)
    private var ticks = 0
    private var error = 0f
    private var dodge = 0f

    init {
        // Average a car's next and last 30 m. Aim outside before turn-in.
        fun bend(s: Float): Float {
            var sum = 0f
            for (j in -7..7) sum += t.curvature(s+j*t.spacing)
            return (sum*3.5f).coerceIn(-1f,1f)
        }
        for (i in line.indices) {
            val s = i*t.spacing
            line[i] = 3.2f*bend(s)-1.9f*bend(s+48)-1.3f*bend(s-48)
            speeds[i] = sqrt(RaceCar.GRIP/max(.003f,abs(t.curvature(s))))
        }
    }

    /** Positive gap when the player is ahead, in metres. */
    fun drive(traffic: List<RaceCar> = emptyList(), gap: Float = 0f): Input {
        if (ticks-- <= 0) {
            ticks = 360 + (dice.next()*600).toInt()
            error = dice.next()-.5f
        }
        var avoid = 0f
        var nearest = 16f
        for (other in traffic) {
            if (other === car) continue
            val ahead = t.delta(other.s-car.s)
            if (ahead in -2f..nearest && abs(other.side-car.side) < 3) {
                nearest = ahead
                avoid = if (other.side > car.side || other.side == car.side && other.side > 0) -3f else 3f
            }
        }
        dodge += .035f*(avoid-dodge)
        val v = max(0f,car.speed)
        val look = 7f+.34f*v
        val s = car.s+look
        val u = t.wrap(s)/t.spacing
        val i = u.toInt()%line.size
        val aim = line[i]+(u-u.toInt())*(line[(i+1)%line.size]-line[i])
        val p = t.at(s,(aim+error+dodge).coerceIn(-4f,4f))
        val dx = p.x-car.x
        val dz = p.z-car.z
        val curve = 2*(dz*cos(car.heading)-dx*sin(car.heading))/max(1f,dx*dx+dz*dz)
        input.steer = (curve/RaceCar.lock(v)).coerceIn(-1f,1f)

        // v² = corner speed² + 2 * braking * distance. Leave room to turn in.
        var target = 59.72f*pace
        val traction = car.grip/RaceCar.GRIP
        val from = (car.s/t.spacing).toInt()
        for (j in 0..60) {
            val corner = speeds[(from+j)%line.size]*pace
            val allowed = traction*(corner*corner + 15f*max(0f,j*t.spacing-12))
            if (allowed < target*target) target = sqrt(allowed)
        }
        val gain = (gap*.0006f).coerceIn(-.06f,.06f)
        input.throttle = min(.94f+gain, .00129f*v*v/4.6f + .7f*(target-v)).coerceIn(0f,1f)
        input.brake = ((v-target)*.8f).coerceIn(0f,1f)
        return input
    }
}
