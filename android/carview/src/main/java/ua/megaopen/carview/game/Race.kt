package ua.megaopen.carview.game

import kotlin.math.*

enum class Phase { COUNTDOWN, RUN, FINISHED }

/** Times in seconds. The first lap includes the run from the grid. */
class Entry(val car: RaceCar, val id: Int, grid: Float) {
    val s get() = car.s
    var progress = grid
        internal set
    var lap = 1
        internal set
    var position = id+1
        internal set
    var currentLap = 0f
        internal set
    var bestLap = 0f
        internal set
    var total = 0f
        internal set
    var finishedTime: Float? = null
        internal set
    var estimated = false
        internal set
    internal var checkpoint = 1
    internal var lapStart = 0
    internal var backwards = 0
    val wrongWay get() = backwards > 240
}

data class Result(val id: Int, val position: Int, val time: Float, val bestLap: Float, val estimated: Boolean)

class Race(val track: Track, seed: Long, val laps: Int = 3, rivals: Int = 3) {
    init { require(laps > 0 && rivals in 0..3) }

    val entries = List(rivals+1) { i ->
        val s = -5f-6f*i
        Entry(RaceCar(track,s,if (i%2 == 0) -2f else 2f),i,s)
    }
    val player = entries.last()
    private val cars = entries.map { it.car }
    private val dice = Dice(seed)
    private val drivers = List(rivals) { Rival(cars[it],dice.next(),seed+it) }
    private val controls = Array(cars.size) { Input() }
    private val before = FloatArray(cars.size)
    private var remainder = 0.0
    private var ticks = -360
    val countdown get() = max(0,-ticks)/120f
    var phase = Phase.COUNTDOWN
        private set

    fun step(dt: Float, input: Input) {
        if (phase == Phase.FINISHED) return
        remainder += dt.coerceIn(0f,.1f)*120.0
        while (remainder >= 1 && phase != Phase.FINISHED) {
            remainder--
            if (++ticks <= 0) {
                if (ticks == 0) phase = Phase.RUN
                continue
            }
            for (e in entries) {
                before[e.id] = e.s
                controls[e.id] = if (e === player) input else
                    drivers[e.id].drive(cars,player.progress-e.progress)
            }
            for (e in entries) if (e.finishedTime == null) e.car.step(controls[e.id])
            for (i in cars.indices) for (j in i+1 until cars.size)
                if (entries[i].finishedTime == null && entries[j].finishedTime == null)
                    collide(cars[i],cars[j])
            for (e in entries) if (e.finishedTime == null) advance(e)
            if (player.finishedTime != null) {
                phase = Phase.FINISHED
                for (e in entries) if (e.finishedTime == null) {
                    e.estimated = true
                    e.finishedTime = e.total * laps * track.length / e.progress.coerceIn(1f,laps*track.length)
                }
            }
            for (e in entries) {
                e.position = 1
                for (other in entries) if (ahead(other,e)) e.position++
            }
        }
    }

    private fun ahead(a: Entry,b: Entry): Boolean {
        val x = a.finishedTime ?: Float.MAX_VALUE
        val y = b.finishedTime ?: Float.MAX_VALUE
        if (x != y) return x < y
        if (a.progress != b.progress) return a.progress > b.progress
        return a.id < b.id
    }

    private fun advance(e: Entry) {
        val ds = track.delta(e.s-before[e.id])
        e.progress += ds
        e.backwards = if (ds < -.001f) e.backwards+1 else 0
        e.total = ticks/120f
        e.currentLap = (ticks-e.lapStart)/120f
        // Only a forward crossing of the next gate can advance the lap.
        val gate = e.checkpoint*track.length/4
        val distance = track.delta(gate-before[e.id])
        if (distance <= 0 || distance > ds) return
        if (++e.checkpoint <= 4) return
        e.checkpoint = 1
        if (e.bestLap == 0f || e.currentLap < e.bestLap) e.bestLap = e.currentLap
        if (e.lap == laps) e.finishedTime = e.total
        else {
            e.lap++
            e.lapStart = ticks
            e.currentLap = 0f
        }
    }

    fun reset(car: RaceCar) {
        val e = entries.first { it.car === car }
        if (phase == Phase.RUN && e.finishedTime == null) {
            car.place(car.s,0f)
            e.backwards = 0
        }
    }

    /** In finishing order. Project the remaining distance at the car's average pace. */
    fun result(): List<Result> {
        check(phase == Phase.FINISHED)
        return entries.sortedBy { it.position }.map {
            Result(it.id,it.position,checkNotNull(it.finishedTime),it.bestLap,it.estimated)
        }
    }

    // Three overlapping discs cover each 4.3 by 1.8 m body.
    private fun collide(a: RaceCar,b: RaceCar) {
        if (abs(a.x-b.x) > 4.3f || abs(a.z-b.z) > 4.3f) return
        var hit = false
        for (i in -1..1) for (j in -1..1) {
            val dx = a.x-b.x+1.25f*(i*cos(a.heading)-j*cos(b.heading))
            val dz = a.z-b.z+1.25f*(i*sin(a.heading)-j*sin(b.heading))
            val d = sqrt(dx*dx+dz*dz)
            if (d >= 1.8f) continue
            val push = (1.8f-d)*.5f
            val x = if (d == 0f) -sin(a.heading)*push else dx/d*push
            val z = if (d == 0f) cos(a.heading)*push else dz/d*push
            a.x += x; a.z += z
            b.x -= x; b.z -= z
            hit = true
        }
        if (hit) {
            val mean = (a.speed+b.speed)*.49f
            a.speed = mean
            b.speed = mean
            a.constrain()
            b.constrain()
        }
    }
}
