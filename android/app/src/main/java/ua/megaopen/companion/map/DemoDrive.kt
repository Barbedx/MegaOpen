package ua.megaopen.companion.map

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

/**
 * The demo's place on the map: round and round ten kilometres of Warsaw's middle (aleja Jana Pawła II and
 * back, along the map's own lines), so the map moves with the made-up driving (CarDemo) and with no receiver.
 */
class DemoDrive {
    private var metres = 0.0

    /** Drives [here] once a second until cancelled; then the car is nowhere until the receiver's first fix, not where the demo left it. */
    suspend fun run(here: MutableStateFlow<Here?>, speedMs: () -> Float) {
        try {
            while (true) { here.value = step(speedMs(), 1f, System.currentTimeMillis()); delay(1000) }
        } finally { here.value = null }
    }

    /** The place after [dt] more seconds at [speedMs]. */
    fun step(speedMs: Float, dt: Float, now: Long): Here {
        metres += speedMs * dt
        val at = metres % LENGTH.last()
        val i = LENGTH.indexOfLast { it <= at }.coerceIn(0, WAY.size - 2)
        val t = (at - LENGTH[i]) / (LENGTH[i + 1] - LENGTH[i])
        val (a, b) = WAY[i] to WAY[i + 1]
        val course = Math.toDegrees(atan2((b.second - a.second) * cos(Math.toRadians(a.first)), b.first - a.first))
        return Here(a.first + (b.first - a.first) * t, a.second + (b.second - a.second) * t, ((course + 360) % 360).toFloat(), speedMs, 4f, now)
    }

    private companion object {
        val WAY = listOf(
            52.22776 to 21.00205, 52.22961 to 21.00086, 52.23018 to 21.00045, 52.23043 to 21.00030, 52.23187 to 20.99932, 52.23248 to 20.99899,
            52.23302 to 20.99883, 52.23325 to 20.99872, 52.23352 to 20.99847, 52.23427 to 20.99795, 52.23780 to 20.99649, 52.23823 to 20.99636,
            52.23884 to 20.99611, 52.23911 to 20.99595, 52.23970 to 20.99569, 52.24371 to 20.99224, 52.24475 to 20.99133, 52.24518 to 20.99088,
            52.24719 to 20.98915, 52.24757 to 20.98880, 52.25179 to 20.98514, 52.25243 to 20.98469, 52.25421 to 20.98314, 52.25432 to 20.98309,
            52.25442 to 20.98310, 52.25461 to 20.98326, 52.25474 to 20.98326, 52.25496 to 20.98319, 52.25510 to 20.98300, 52.25517 to 20.98285,
            52.25523 to 20.98259, 52.25524 to 20.98241, 52.25522 to 20.98222, 52.25517 to 20.98203, 52.25504 to 20.98179, 52.25485 to 20.98163,
            52.25467 to 20.98162, 52.25452 to 20.98168, 52.25432 to 20.98194, 52.25429 to 20.98203, 52.25423 to 20.98228, 52.25422 to 20.98243,
            52.25415 to 20.98265, 52.25409 to 20.98274, 52.25220 to 20.98440, 52.25182 to 20.98481, 52.25062 to 20.98588, 52.24804 to 20.98810,
            52.24567 to 20.99017, 52.24503 to 20.99071, 52.24454 to 20.99108, 52.24190 to 20.99336, 52.24146 to 20.99212, 52.24075 to 20.98993,
            52.24044 to 20.98897, 52.24009 to 20.98776, 52.23985 to 20.98706, 52.23719 to 20.98918, 52.23224 to 20.99229, 52.23198 to 20.99237,
            52.23181 to 20.99249, 52.23246 to 20.99562, 52.23272 to 20.99706, 52.23279 to 20.99757, 52.23279 to 20.99804, 52.23267 to 20.99823,
            52.23243 to 20.99852, 52.23197 to 20.99894, 52.23117 to 20.99946, 52.22954 to 21.00061, 52.22770 to 21.00179, 52.22584 to 21.00298,
            52.22515 to 21.00335, 52.22311 to 21.00459, 52.22288 to 21.00464, 52.22129 to 21.00473, 52.22102 to 21.00471, 52.21815 to 21.00487,
            52.21748 to 21.00485, 52.21727 to 21.00508, 52.21747 to 21.00521, 52.21777 to 21.00514, 52.21994 to 21.00505, 52.22100 to 21.00496,
            52.22291 to 21.00490, 52.22321 to 21.00483, 52.22471 to 21.00387, 52.22533 to 21.00356, 52.22590 to 21.00323, 52.22776 to 21.00205)
        /** Metres from the start to each point. */
        val LENGTH = WAY.zipWithNext { a, b -> hypot((b.first - a.first) * 111_320, (b.second - a.second) * 111_320 * cos(Math.toRadians(a.first))) }
            .runningFold(0.0, Double::plus)
    }
}
