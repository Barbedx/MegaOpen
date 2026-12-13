package ua.megaopen.companion.car

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Who really shows the car now (architecture §4.3): the door window's «Auto» stays away
 * while [any]. Each host says so itself:
 *  - [Host.Main]: MainActivity, while resumed and its scene has a place on the page
 *    (StageSlot is not None);
 *  - [Host.CarScreen]: CarActivity, while resumed, or in PiP and not stashed at the edge.
 * Replaces the old AppGraph flag of the car screen being shown. Pure: CarPresenceTest.
 */
class CarPresence {
    enum class Host { Main, CarScreen }

    private val _shown = MutableStateFlow<Set<Host>>(emptySet())
    /** The hosts showing the car now. */
    val shown: StateFlow<Set<Host>> = _shown

    fun set(host: Host, visible: Boolean) = _shown.update { if (visible) it + host else it - host }

    /** Any host shows the car. */
    val any: Boolean get() = _shown.value.isNotEmpty()
}
