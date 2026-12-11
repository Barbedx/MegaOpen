package ua.megaopen.companion.car

import kotlin.math.roundToInt

/**
 * The board's signal names (src/vehicle/Signals.cpp) the app reads in more
 * than one place, and what those values mean, written once: the car view,
 * the telemetry, the tyre check and the CAN view all read them through here.
 */
object Sig {
    const val ROOF_POS = "roof_pos"
    /** The dipped beam: "light_dip" on the board (not "light_dipped"). */
    const val LIGHT_DIP = "light_dip"
    const val HEATER_W = "heater_w"
    const val WHEEL_SPREAD = "wheel_spread"
    /** The ABS's four wheel speeds, in the order FL, FR, RL, RR (the tyre check's wheel 0…3). */
    val WHEELS = listOf("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr")

    /** `roof_pos` as the car view takes it: 0 the roof is up (closed), 1 stowed; null: unknown. */
    fun roofUp(v: Double?): Boolean? = when (v?.toInt()) { 0 -> true; 1 -> false; else -> null }

    /** The PTC heater's watts, 0..3000; null when there is none or the UCH says "invalid" (3100 = 31 x 100). */
    fun heaterW(v: Double?): Int? = v?.roundToInt()?.takeIf { it in 0..3000 }
}
