package ua.megaopen.companion.board

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import ua.megaopen.companion.alerts.Alert
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.Mo

/**
 * The knobs and the rings over the MO link (docs/design/mo-protocol-2.0.md §14): the knob events
 * of whichever session is up become the app's own actions ([KnobActions]: [screens]), and an
 * alert recolours the rings ([RingLook]). The board acts on its knobs with or without the app;
 * nothing here cancels that, and when the link drops the rings return to the board's state by themselves.
 */
class KnobLink(private val sessions: Flow<LinkSession?>, private val say: (String) -> Unit) {
    private val _screens = MutableSharedFlow<ua.megaopen.companion.ui.shell.Dest>(extraBufferCapacity = 4)
    /** Screens a knob gesture asks the app to open. */
    val screens: SharedFlow<ua.megaopen.companion.ui.shell.Dest> = _screens

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun runKnobs() {
        sessions.flatMapLatest { it?.knobs ?: emptyFlow() }.collect { batch ->
            KnobActions.screenFor(batch)?.let { _screens.tryEmit(it) }
        }
    }

    /** One LEDS for [a] on the session up now; nothing when none is up or the alert has no look. */
    suspend fun ring(a: Alert, session: LinkSession?) {
        val look = RingLook.of(a) ?: return
        val s = session ?: return
        try {
            s.call(Frames.LEDS, look.payload(), 3_000) { f ->
                val r = Mo.result(f.payload)
                if (r != null && !r.ok) say("knobs: LEDS ${r.name}")
                true
            }
        } catch (e: java.io.IOException) {
            say("knobs: LEDS not sent: ${e.message}")
        }
    }
}
