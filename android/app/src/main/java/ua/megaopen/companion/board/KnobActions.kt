package ua.megaopen.companion.board

import ua.megaopen.companion.link.Mo
import ua.megaopen.companion.ui.shell.Dest

/**
 * What the app adds to a knob event (docs/design/mo-protocol-2.0.md §14). The board has already
 * acted on it ([Mo.KnobEv.action]); these are additions and never cancel that. Pure: KnobActionsTest.
 *
 * Today: a long hold of the left knob that the board did nothing for (action 0) opens the car;
 * the right knob's hold is the board's panel menu and stays the board's.
 */
object KnobActions {
    /** The screen to open for [e], or null: the app has nothing to add. */
    fun screenFor(e: Mo.KnobEv): Dest? = when {
        e.kind == Mo.KNOB_HOLD && e.knob == Mo.KNOB_LEFT && e.action == 0 -> Dest.Car
        else -> null
    }

    /** The first screen asked for in a frame's records, in order. */
    fun screenFor(batch: List<Mo.KnobEv>): Dest? = batch.firstNotNullOfOrNull { screenFor(it) }
}
