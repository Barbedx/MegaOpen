package ua.megaopen.companion.board

import ua.megaopen.companion.alerts.Alert
import ua.megaopen.companion.alerts.TyreAlerts
import ua.megaopen.companion.link.Mo

/**
 * How the knob rings show an alert (LEDS, docs/design/mo-protocol-2.0.md §14): a colour, solid,
 * blinking or pulsing, for [ms], on both rings; then the board's own state returns by itself.
 * Pure: RingLookTest.
 */
object RingLook {
    const val RED = 0xFF0000
    const val AMBER = 0xFF9000

    data class Look(val mode: Int, val rgb: Int, val ms: Int) {
        /** The LEDS payload for both rings. */
        fun payload(): ByteArray = Mo.leds(Mo.LEDS_RIGHT or Mo.LEDS_LEFT, mode, ms, rgb)
    }

    /** The look of [a]; null for one that does not touch the rings. */
    fun of(a: Alert): Look? = when (a.sig) {
        TyreAlerts.LOW -> Look(Mo.LED_BLINK, RED, 10_000)
        TyreAlerts.WATCH, "drive_handbrake", "drive_no_lights" -> Look(Mo.LED_PULSE, AMBER, 6_000)
        "fuel_low" -> Look(Mo.LED_SOLID, AMBER, 6_000)
        TyreAlerts.CHANGED, TyreAlerts.ASK -> null
        else -> Look(Mo.LED_PULSE, AMBER, 4_000)
    }

}
