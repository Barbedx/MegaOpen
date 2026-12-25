package ua.megaopen.companion.ui.shell

/**
 * Where the shell puts the one 3D scene of MainActivity (architecture §3.3), from the
 * address and the frame. The section's screen draws only its own part (the rest of the
 * content area) and never touches the scene, so one view never has two parents while
 * NavHost cross-fades two screens. [None]: no scene, its drawing loop stands still.
 *
 * The rule: overview — [Side] (scene on the left, cards on the right) on a rail, [Under] on a
 * bar; car — [Full]; car › compare — [None] (its tiles are its own views), car › map — [None]; Settings ›
 * car look, graphics and graphics › manual — [Side] on the right on a rail, [Top] on a bar (the
 * graphics pages' live preview, surface `side`); Service › car by hand — [Top]; every other page — [None].
 *
 * Fractions are the scene's share of the content area (the window less the rail or the bar).
 * Pure: StageSlotTest.
 */
sealed interface StageSlot {
    /** No scene on this page. */
    data object None : StageSlot

    /** The scene fills the content area; the screen is drawn over it (the «Машинка» section's buttons). */
    data object Full : StageSlot

    /**
     * The scene under the screen: the overview in portrait (owner, 2026-12-12; architecture
     * §3.3, §3.4, mockup 2). The scene and the screen both fill the content area; the screen
     * draws only narrow boxes at the right edge (CompactOverview; owner, 2026-12-16), so the car
     * and CarHud stay clear. Off those boxes touches reach the scene (the car turns); on them
     * they stay there (the cards swipe sets).
     */
    data object Under : StageSlot

    /** Beside the screen (landscape): [fraction] of the width, at the start (left) or the end (right). */
    data class Side(val fraction: Float, val atStart: Boolean) : StageSlot

    /** Above the screen: [fraction] of the height. */
    data class Top(val fraction: Float) : StageSlot

    companion object {
        /** The overview in landscape: the scene ~60 % in the middle, the blocks on the right. */
        const val OVERVIEW_SIDE = 0.6f
        /** Settings › car look in landscape: the scene on the right of the page (the list is hidden). */
        const val LOOK_SIDE = 0.45f
        /** Settings › car look in portrait: the scene over the page, a third of the height. */
        const val LOOK_TOP = 0.33f
        /** Service › car by hand: the scene over the chips. */
        const val MANUAL_TOP = 0.5f
        const val MANUAL_TOP_TALL = 0.4f

        fun of(dest: Dest, layout: OverviewLayout): StageSlot = when (dest) {
            Dest.Overview -> if (layout == OverviewLayout.Rail) Side(OVERVIEW_SIDE, atStart = true) else Under
            Dest.Car -> Full
            Dest.CarCompare, Dest.CarMap, Dest.Game -> None
            is Dest.Settings -> when (dest.page) {
                SettingsPage.CarLook, SettingsPage.Graphics, SettingsPage.GraphicsManual ->
                    if (layout == OverviewLayout.Rail) Side(LOOK_SIDE, atStart = false) else Top(LOOK_TOP)
                else -> None
            }
            is Dest.Service -> when (dest.page) {
                ServicePage.Manual -> Top(if (layout == OverviewLayout.Rail) MANUAL_TOP else MANUAL_TOP_TALL)
                else -> None
            }
        }
    }
}
