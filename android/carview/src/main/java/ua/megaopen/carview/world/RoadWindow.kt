package ua.megaopen.carview.world

import java.util.TreeMap
import kotlin.math.floor

/**
 * The segments round the car as it goes: made one by one ahead (and behind, when it reverses), dropped once
 * they are far. The car is at 0, segment i begins [start] m ahead of it. Pure.
 */
class RoadWindow(seed: Long) {
    private val gen = RoadGen(seed)
    private val segments = TreeMap<Int, Segment>()
    /** Metres gone since the start. */
    private var gone = 0.0
    private var travel = Float.NaN

    val all: Collection<Segment> get() = segments.values
    /** The segment under the car. */
    val here: Segment? get() = segments[floor(gone / RoadGen.LENGTH).toInt()]

    /** The road's [travel], which begins again every [wrap] m. */
    fun move(travel: Float, wrap: Float) {
        var d = if (this.travel.isNaN()) 0f else travel - this.travel
        if (d > wrap / 2) d -= wrap else if (d < -wrap / 2) d += wrap
        this.travel = travel
        gone += d
    }

    fun start(index: Int): Float = (index * RoadGen.LENGTH.toDouble() - gone).toFloat()

    /**
     * Fill the road from [behind] to [ahead] m; [ctx]: what it is like so many metres ahead. The segments
     * that are new, nearest first; what is out of reach is gone from [all].
     */
    fun fill(behind: Float, ahead: Float, ctx: (Float) -> RoadContext): List<Segment> {
        val low = floor((gone - behind) / RoadGen.LENGTH).toInt()
        val high = floor((gone + ahead) / RoadGen.LENGTH).toInt()
        segments.keys.removeAll { it < low - 1 || it > high + 1 }
        val made = ArrayList<Segment>()
        fun make(i: Int, prev: Segment?) {
            if (i in segments) return
            val s = gen.next(prev, i, ctx(start(i).coerceAtLeast(0f)))
            segments[i] = s
            made += s
        }
        val mid = floor(gone / RoadGen.LENGTH).toInt()
        for (i in mid..high) make(i, segments[i - 1])
        for (i in mid - 1 downTo low) make(i, segments[i + 1])
        return made
    }

    fun clear() = segments.clear()
}
