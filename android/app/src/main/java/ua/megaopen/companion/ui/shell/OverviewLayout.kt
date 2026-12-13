package ua.megaopen.companion.ui.shell

/**
 * The shell's frame for a window size (architecture §3.2): a rail on the left of a wide
 * window (the head unit), a bar at the bottom of a tall one. The small embedded windows
 * (PiP, the launcher's slot) are not MainActivity's: CarActivity shows the car alone there.
 * Pure: OverviewLayoutTest.
 */
enum class OverviewLayout {
    /** Wider than tall and at least [RAIL_MIN_WIDTH_DP]: the rail; the overview puts the scene and the blocks side by side. */
    Rail,
    /** Anything else (portrait, square, a narrow landscape): the bottom bar; the blocks above the scene. */
    Bar;

    companion object {
        const val RAIL_MIN_WIDTH_DP = 600

        fun of(widthDp: Int, heightDp: Int): OverviewLayout =
            if (widthDp > heightDp && widthDp >= RAIL_MIN_WIDTH_DP) Rail else Bar
    }
}
