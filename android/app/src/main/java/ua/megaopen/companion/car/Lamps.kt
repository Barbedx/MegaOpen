package ua.megaopen.companion.car

import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * The warning-lamp symbols of the status chips, drawn here (24 x 24 outlines in the style of the
 * ISO 2575 dashboard symbols: the headlight "D" with its rays, the fog lamp's wavy line, the
 * handbrake's circle, ...). Original vector paths, no third-party artwork. Stroke only, so an
 * Icon's tint colours them.
 */
internal object Lamps {
    private fun icon(name: String, vararg paths: String): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in paths) b.addPath(
            PathParser().parsePathString(d).toNodes(), stroke = SolidColor(Color.White), strokeLineWidth = 1.7f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
        return b.build()
    }

    /** The headlight's body: a "D" with its flat side to the right (x 11). */
    private const val LAMP = "M11 5 C6.5 5 4 8.5 4 12 C4 15.5 6.5 19 11 19 Z"

    /** Dipped beam: rays slanting down. */
    val dipped = icon("dipped", LAMP, "M14 7 L21 10 M14 11 L21 14 M14 15 L21 18")

    /** Main beam: rays level. */
    val main = icon("main", LAMP, "M14 6.5 H21 M14 10 H21 M14 14 H21 M14 17.5 H21")

    /** Position lights: two half-lamps back to back. */
    val position = icon("position", "M10.5 6 C7 6 4.5 8.5 4.5 12 C4.5 15.5 7 18 10.5 18 Z", "M13.5 6 C17 6 19.5 8.5 19.5 12 C19.5 15.5 17 18 13.5 18 Z")

    /** Front fog: the lamp, level rays and the wavy line through them. */
    val fogFront = icon("fogFront", LAMP, "M14 6.5 H21 M14 17.5 H21", "M17 5 q-2.5 2.3 0 4.6 t0 4.6 t0 4.6")

    /** Rear fog: the same, the lamp on the right. */
    val fogRear = icon("fogRear", "M13 5 C17.5 5 20 8.5 20 12 C20 15.5 17.5 19 13 19 Z", "M10 6.5 H3 M10 17.5 H3", "M7 5 q-2.5 2.3 0 4.6 t0 4.6 t0 4.6")

    /** Handbrake: the circle with its "!" and the two outer arcs. */
    val handbrake = icon("handbrake", "M12 4.5 a7.5 7.5 0 1 0 0.01 0 Z", "M12 8.5 V13 M12 15.5 V16", "M4.6 8 a9 9 0 0 0 0 8 M19.4 8 a9 9 0 0 1 0 8")

    /** A door open: the car from above, the left door swung out. */
    val door = icon("door", "M9 3 H15 Q17 3 17 6 V18 Q17 21 15 21 H9 Q7 21 7 18 V6 Q7 3 9 3 Z", "M7 9 L2.5 12.5 L7 14.5")

    /** The boot open: the car from above, the lid raised behind. */
    val boot = icon("boot", "M9 2.5 H15 Q17 2.5 17 5.5 V15.5 Q17 17.5 15 17.5 H9 Q7 17.5 7 15.5 V5.5 Q7 2.5 9 2.5 Z", "M8 17.5 L6 22 H18 L16 17.5")

    /** Reverse: an "R" in a ring. */
    val reverse = icon("reverse", "M12 3.5 a8.5 8.5 0 1 0 0.01 0 Z", "M9.8 7.8 V16.2 M9.8 7.8 H13 A2.3 2.3 0 0 1 13 12.4 H9.8 M13 12.4 L15 16.2")

    /** The A/C compressor: its pulley with the hub, the body behind. */
    val compressor = icon("compressor", "M8.5 6 a6 6 0 1 0 0.01 0 Z", "M8.5 10.3 a1.7 1.7 0 1 0 0.01 0 Z", "M13 7.5 H19 Q21 7.5 21 9.5 V14.5 Q21 16.5 19 16.5 H13")

    /** The PTC heater: three heat waves over a plate. */
    val heater = icon("heater", "M7 17 q-2 -3 0 -5.5 t0 -5.5", "M12 17 q-2 -3 0 -5.5 t0 -5.5", "M17 17 q-2 -3 0 -5.5 t0 -5.5", "M4.5 20.5 H19.5")
}
