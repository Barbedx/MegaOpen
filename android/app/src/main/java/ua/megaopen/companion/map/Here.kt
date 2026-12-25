package ua.megaopen.companion.map

import ua.megaopen.companion.gps.GpsTrack

/**
 * Where the car is, for the map: the receiver's last fix with a course that holds still on a stop
 * (a standing receiver's course is noise). Kept in memory only.
 */
data class Here(val lat: Double, val lon: Double, val course: Float, val speedMs: Float, val accuracy: Float, val at: Long) {
    /**
     * The place [ahead] seconds later on the same course: the camera takes a second to glide to each
     * fix, so it is sent to where the car will be by then.
     */
    fun ahead(ahead: Float): Pair<Double, Double> {
        val m = speedMs * ahead
        val c = Math.toRadians(course.toDouble())
        return lat + m * Math.cos(c) / 111_320.0 to lon + m * Math.sin(c) / (111_320.0 * Math.cos(Math.toRadians(lat)))
    }

    companion object {
        /** Slower than this the course is the last one. */
        const val MOVING_MS = 1.5f
        /** A fix older than this is no position any more. */
        const val STALE_MS = 15_000L

        fun of(f: GpsTrack.Fix, last: Here?): Here {
            val v = f.spd ?: 0f
            val course = f.brg?.takeIf { v >= MOVING_MS } ?: last?.course ?: f.brg ?: 0f
            return Here(f.lat, f.lon, course, if (v >= MOVING_MS) v else 0f, f.acc ?: 0f, f.t)
        }

        /** How close the map stands at this speed: a street in town, two junctions ahead on a motorway. */
        fun zoom(speedMs: Float, mini: Boolean): Double {
            val kmh = speedMs * 3.6f
            val z = when {
                kmh < 20f -> 16.6
                kmh < 60f -> 16.6 - (kmh - 20f) / 40f * 0.9
                kmh < 130f -> 15.7 - (kmh - 60f) / 70f * 1.7
                else -> 14.0
            }
            return if (mini) z - 0.9 else z
        }
    }
}
