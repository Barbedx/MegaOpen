package ua.megaopen.carview

/** What the host tells the view about the car. Any source: a canbox, a board, a serial line. */
data class CarState(
    /** km/h; drives the lane marks and the wheels. */
    val speedKmh: Float = 0f,
    /** The steering wheel in degrees, positive = left (the Raise convention). Bends the road, turns the front wheels. */
    val steeringDeg: Float = 0f,
    val doors: Set<Door> = emptySet(),
    val lamps: Lamps = Lamps(),
    /** Indicators as "on": the view blinks them itself. A source that sends the blink pulses should latch them first. */
    val indicatorLeft: Boolean = false,
    val indicatorRight: Boolean = false,
    val hazard: Boolean = false,
    /** The CC's roof: true up (closed), false stowed, null not known. The host picks the model by it (the roof does not fold in the view yet). */
    val roofUp: Boolean? = null,
    /** Side glass: true down, false up; a window not here goes with the roof (down while it folds or is stowed). */
    val windows: Map<Window, Boolean> = emptyMap(),
)

enum class Door { FL, FR, RL, RR, BOOT, HOOD }

/** Side glass that slides (the CC: all four). */
enum class Window { FL, FR, RL, RR }

data class Lamps(
    val position: Boolean = false,
    val dipped: Boolean = false,
    val main: Boolean = false,
    val fogFront: Boolean = false,
    val fogRear: Boolean = false,
    val brake: Boolean = false,
    val reverse: Boolean = false,
)

/** The body colour's finish. */
enum class Finish(val metallic: Float, val roughness: Float) {
    METALLIC(0.65f, 0.28f), PEARL(0.45f, 0.20f), SOLID(0.0f, 0.32f), MATTE(0.1f, 0.75f)
}

/** The headlamps' colour; its RGB is models.json "light.tints" (CarModel.light). */
enum class LampTint { WARM, COLD }

/**
 * Render cost: LOW for weak head units (no shadows, bloom, MSAA). Nothing draws below the
 * screen's size: an upscaled picture undid the MSAA and every edge of the car was a staircase
 * (owner, on the HDR studio, 2026-12-12). MAX supersamples: drawn at 2x each way (Filament's
 * cap) with MSAA 4x, then filtered down, for the model's many small triangles and the chrome.
 */
enum class Quality(val scale: Float, val fps: Int, val shadows: Boolean, val bloom: Boolean, val msaa: Boolean) {
    LOW(1.0f, 30, false, false, false),
    MID(1.0f, 30, true, true, true),
    HIGH(1.0f, 60, true, true, true),
    MAX(2.0f, 30, true, true, true),
}
