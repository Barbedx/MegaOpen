package ua.megaopen.companion.car

import kotlin.math.roundToInt

/**
 * The board's signal names (src/vehicle/Signals.cpp) the app reads, and what
 * those values mean, written once: the car view, the telemetry, the tyre check,
 * the reminders and the CAN view read them through here. SigTest checks every
 * name against the board's table.
 */
object Sig {
    const val SPEED = "speed"
    const val RPM = "rpm"
    const val ROOF_POS = "roof_pos"
    const val STEERING = "steering"
    const val DOOR_FL = "door_fl"
    const val DOOR_FR = "door_fr"
    const val DOOR_RL = "door_rl"
    const val DOOR_RR = "door_rr"
    const val BOOT = "boot"
    const val BONNET = "bonnet"
    const val LIGHT_POS = "light_pos"
    /** The dipped beam: "light_dip" on the board (not "light_dipped"). */
    const val LIGHT_DIP = "light_dip"
    const val LIGHT_MAIN = "light_main"
    const val FOG_FRONT = "fog_front"
    const val FOG_REAR = "fog_rear"
    const val BRAKE = "brake"
    const val IND_LEFT = "ind_left"
    const val IND_RIGHT = "ind_right"
    const val REVERSE = "reverse"
    const val REVERSE_UPC = "reverse_upc"
    const val GEAR = "gear"
    const val HANDBRAKE = "handbrake"
    const val THROTTLE = "throttle"
    const val ENG_TEMP = "eng_temp"
    const val BATT_V = "batt_v"
    /** The climate's: the cabin (the climate ECU's `21 C1`, °C) and outside (`0x60D`, °C). */
    const val CABIN_TEMP = "cabin_temp"
    const val OUT_TEMP = "out_temp"
    /** The sun sensor (the same `21 C1`, byte 10 x 3, W/m²) and the panel's setpoint (`21 90`, °C). */
    const val CLIM_SUN = "clim_sun"
    const val CLIM_SET = "clim_set"
    /** The compact overview's extra pages: the intake air (°C), the fuel flow (L/h), the trip computer's. */
    const val INTAKE_TEMP = "intake_temp"
    const val FUEL_RATE = "fuel_rate"
    const val CONS_INST = "cons_inst"
    const val CONS_AVG = "cons_avg"
    const val AVG_SPEED = "avg_speed"
    const val TRIP_MIN = "trip_min"
    const val ACCEL_LAT = "accel_lat"
    const val YAW_RATE = "yaw_rate"
    const val HEATER_W = "heater_w"
    /** The board's reminders (factory formula rows), read for the voice's repeat. */
    const val DRIVE_NO_LIGHTS = "drive_no_lights"
    const val DRIVE_HANDBRAKE = "drive_handbrake"
    const val FUEL_LOW = "fuel_low"
    /** The car journal's (journal/Detector): the tank, the range, the cluster's oil level, the km to the service, the odometers. */
    const val FUEL_LEVEL = "fuel_level"
    const val RANGE = "range"
    const val OIL_LEVEL = "oil_level"
    const val SERVICE_KM = "service_km"
    const val ODO_CLUSTER = "odo_cluster"
    const val ODOMETER = "odometer"
    /** The boost over the atmosphere, bar: the app's engine watch reads it (`21 A0`) and sets the board's `boost`. */
    const val BOOST = "boost"
    /** The A/C asked for: the UCH's request to the engine (0x35D) and the climate panel's (0x374). */
    const val AC_REQUEST = "ac_request"
    const val CLIM_AC_SEL = "clim_ac_sel"
    /** The A/C compressor switched on, the UPC's word (0x625), not a clutch sensor; `ac_compressor` is the panel's lamp. */
    const val AC_COMP = "ac_comp_upc"
    /**
     * The evaporator, °C (0x374 byte 3): the climate unit sends it by itself, no poll. With the compressor
     * on for half a minute it stands near 3; without it, a cold day alone may bring it there.
     */
    const val CLIM_EVAP = "clim_evap"
    /** The dash's light (0x645 b1): the dimmer's place while the dash is lit, 255 unlit. */
    const val BACKLIGHT = "backlight"
    /** The app's own: the A/C gas pressure, bar (the engine watch's `21 A0`), never asked of the board: it has no such signal. */
    const val AC_PRESS = "ac_press"
    /** The app's own: the tilt by the head unit's accelerometer, whole degrees (+ nose up, + the right side lower; [TiltSensor]), never asked of the board. */
    const val TILT_PITCH = "tilt_pitch"
    const val TILT_ROLL = "tilt_roll"
    /** The app's own: the four wheels' spread ([withDerived] in Measures.kt), never asked of the board. */
    const val WHEEL_SPREAD = "wheel_spread"
    /** The ABS's four wheel speeds, in the order FL, FR, RL, RR (the tyre check's wheel 0…3). */
    val WHEELS = listOf("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr")

    /** 0x60D's key: ignition on, accessories on (src/vehicle/Signals.cpp `key_on`, `key_acc`). */
    const val KEY_ON = "key_on"
    const val KEY_ACC = "key_acc"
    /** 0x60D: 0 unlocked, 3 the doors and the boot locked (1, 2 in between). */
    const val LOCKED = "locked"

    /** Both known and both 0: the car is off and the polls send nothing. Pure. */
    fun keyOff(v: Map<String, Double>): Boolean = v[KEY_ON] == 0.0 && v[KEY_ACC] == 0.0

    /**
     * What the live feed asks the board for (`/api/live?names=`): every board signal the app reads.
     * The board's server takes a URI of at most 512 characters (CarFrameTest).
     */
    val FEED: List<String> = listOf(
        SPEED, RPM, STEERING, DOOR_FL, DOOR_FR, DOOR_RL, DOOR_RR, BOOT, BONNET,
        LIGHT_POS, LIGHT_DIP, LIGHT_MAIN, FOG_FRONT, FOG_REAR, BRAKE, IND_LEFT, IND_RIGHT,
        REVERSE, REVERSE_UPC, GEAR, HANDBRAKE, ROOF_POS, THROTTLE, ENG_TEMP, BATT_V, CABIN_TEMP, OUT_TEMP, CLIM_SUN, CLIM_SET,
        INTAKE_TEMP, FUEL_RATE, CONS_INST, CONS_AVG, AVG_SPEED, TRIP_MIN,
        ACCEL_LAT, YAW_RATE, HEATER_W, DRIVE_NO_LIGHTS, DRIVE_HANDBRAKE, FUEL_LOW,
        FUEL_LEVEL, RANGE, OIL_LEVEL, SERVICE_KM, ODO_CLUSTER, ODOMETER, KEY_ON, KEY_ACC,
    ) + WHEELS + BOOST

    /** The feed's second request: [FEED] fills the 512 characters of one. */
    val FEED_AC: List<String> = listOf(AC_REQUEST, CLIM_AC_SEL, AC_COMP, CLIM_EVAP, BACKLIGHT)

    /** Names in [FEED] that are not in the board's table by design (none now): SigTest lets them through. */
    val NOT_BOARD = emptySet<String>()

    /**
     * `roof_pos` as the car view takes it: where the roof is going. 0 up (closed) and 2 closing: up;
     * 1 stowed and 3 opening: stowed; null: unknown. The moving states start the view's fold at once
     * (waiting for "stowed" would be late); the car's own start-of-fold bit is still to be found.
     */
    fun roofUp(v: Double?): Boolean? = when (v?.toInt()) { 0, 2 -> true; 1, 3 -> false; else -> null }

    /**
     * The board's `steering` (0x0C2, degrees) as the car view takes it: the board's is negative to the
     * left (test_decode: 10 deg left = -10.0), the view's positive to the left (CarState, the Raise
     * convention), so it is turned over here, once.
     */
    fun steeringDeg(v: Double?): Float = -(v ?: 0.0).toFloat()

    /** The PTC heater's watts, 0..3000; null when there is none or the UCH says "invalid" (3100 = 31 x 100). */
    fun heaterW(v: Double?): Int? = v?.roundToInt()?.takeIf { it in 0..3000 }
}
