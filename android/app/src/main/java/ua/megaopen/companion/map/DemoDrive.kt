package ua.megaopen.companion.map

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/**
 * The demo's place on the map: up and down one long street in Warsaw's middle (aleja Jana Pawła II, off
 * the map's own lines), so the map moves with the made-up driving (CarDemo) and with no receiver.
 */
class DemoDrive {
    private var metres = 0.0

    /** The place after [dt] more seconds at [speedMs]. */
    fun step(speedMs: Float, dt: Float, now: Long): Here {
        metres += speedMs * dt
        val total = LENGTH.last()
        val m = metres % (2 * total)
        val back = m > total
        val at = if (back) 2 * total - m else m
        val i = LENGTH.indexOfLast { it <= at }.coerceIn(0, WAY.size - 2)
        val t = (at - LENGTH[i]) / (LENGTH[i + 1] - LENGTH[i])
        val (a, b) = WAY[i] to WAY[i + 1]
        val course = Math.toDegrees(atan2((b.second - a.second) * cos(Math.toRadians(a.first)), b.first - a.first)) + if (back) 180 else 0
        return Here(a.first + (b.first - a.first) * t, a.second + (b.second - a.second) * t, ((course + 360) % 360).toFloat(), speedMs, 4f, now)
    }

    private companion object {
        val WAY = listOf(52.22770 to 21.00179, 52.22954 to 21.00061, 52.23117 to 20.99946, 52.23231 to 20.99865, 52.23324 to 20.99771,
            52.23443 to 20.99763, 52.23581 to 20.99707, 52.23784 to 20.99622, 52.23930 to 20.99560, 52.24012 to 20.99489, 52.24186 to 20.99384,
            52.24285 to 20.99298, 52.24475 to 20.99133, 52.24719 to 20.98915, 52.24995 to 20.98674, 52.25179 to 20.98514, 52.25421 to 20.98314)
        /** Metres from the start to each point. */
        val LENGTH = WAY.zipWithNext { a, b -> hypot((b.first - a.first) * 111_320, (b.second - a.second) * 111_320 * cos(Math.toRadians(a.first))) }
            .runningFold(0.0, Double::plus)
    }
}
