package ua.megaopen.companion.ui

import androidx.compose.ui.graphics.Color

/**
 * The colours the car screens draw with outside the Material theme (Theme.kt),
 * by meaning, written once. The status trio is shared by the car's chips, the
 * link badge and the CAN view; the telemetry's severity scale (TyresBlock's GOOD …
 * CRITICAL) is its own on purpose.
 */
object Palette {
    /** A state that is fine: the link fresh, a lamp on, a value that matches. */
    val Ok = Color(0xFF81C784)
    /** Worth a look: the link stale, fog lamps, a value still coming. */
    val Warn = Color(0xFFFFD54F)
    /** Wrong or open: the link gone, the handbrake, a door. */
    val Bad = Color(0xFFE57373)
    /** Warm and on: the heater, a mismatch in the CAN view. */
    val Hot = Color(0xFFFF8A65)

    /** Text over the dark glass. */
    val Ink = Color(0xFFD7DBE1)
    val InkDim = Color(0xFF8A919C)
    /** A note, a thing at rest (the heater at 0 W). */
    val Muted = Color(0xFF7D8490)

    /** The glass under the controls and the telemetry over the car. */
    val Glass = Color(0xD914161B)
    /** A chip or a badge over the car. */
    val GlassChip = Color(0xCC14161B)
    /** The settings sheet. */
    val Sheet = Color(0xF214161B)
    /** A page of the narrow window (its opacity is the setting's). */
    val Page = Color(0xFF14161B)
}
