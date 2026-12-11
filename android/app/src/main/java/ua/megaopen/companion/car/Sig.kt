package ua.megaopen.companion.car

import kotlin.math.roundToInt

/**
 * The board's signal names (src/vehicle/Signals.cpp) the app reads in more
 * than one place, and what those values mean, written once: the car view,
 * the telemetry, the tyre check and the CAN view all read them through here.
 */
object Sig {
    const val ROOF_POS = "roof_pos"
    const val STEERING = "steering"
    /** The dipped beam: "light_dip" on the board (not "light_dipped"). */
    const val LIGHT_DIP = "light_dip"
    const val HEATER_W = "heater_w"
    const val WHEEL_SPREAD = "wheel_spread"
    /** The ABS's four wheel speeds, in the order FL, FR, RL, RR (the tyre check's wheel 0…3). */
    val WHEELS = listOf("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr")

    /**
     * `roof_pos` as the car view takes it: where the roof is going. 0 up (closed) and 2 closing: up;
     * 1 stowed and 3 opening: stowed; null: unknown. The moving states start the view's fold at once
     * (the owner, rc3: it only began at "stowed"); the car's own start-of-fold bit is still to be found.
     */
    fun roofUp(v: Double?): Boolean? = when (v?.toInt()) { 0, 2 -> true; 1, 3 -> false; else -> null }

    /**
     * The board's `steering` (0x0C2, degrees) as the car view takes it: the board's is negative to the
     * left (test_decode: 10 deg left = -10.0), the view's positive to the left (CarState, the Raise
     * convention), so it is turned over here, once. The owner, rc3: the wheels turned the wrong way.
     */
    fun steeringDeg(v: Double?): Float = -(v ?: 0.0).toFloat()

    /** The PTC heater's watts, 0..3000; null when there is none or the UCH says "invalid" (3100 = 31 x 100). */
    fun heaterW(v: Double?): Int? = v?.roundToInt()?.takeIf { it in 0..3000 }
}
