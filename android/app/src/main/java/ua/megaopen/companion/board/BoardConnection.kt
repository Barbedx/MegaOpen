package ua.megaopen.companion.board

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import ua.megaopen.companion.alerts.Alert
import ua.megaopen.companion.link.UsbLink

/**
 * The board on the head unit's USB, the one way in since 2.0 (docs/design/megaopen-2.0.md
 * §14, decision 3: no WiFi and no Bluetooth in the main image). The screens and the voice
 * read [state], [board] and [alerts]; while the link is not up, [state] is [State.Waiting]
 * and [UsbLink.state] says why.
 *
 * Alerts come as the link's events (src/app/CarTask.h `alertJson`); one [AlertMark] says
 * which are new, so an alert that rose while the link was down is said once it is back (the
 * board sends the last half minute again), and none is said twice.
 */
class BoardConnection(private val scope: CoroutineScope, val usb: UsbLink) {
    sealed interface State {
        data object Starting : State
        data class Usb(val name: String, val fw: String) : State
        /** No board on USB, or it does not answer yet ([UsbLink.state] says which). */
        data object Waiting : State
    }

    private val _state = MutableStateFlow<State>(State.Starting)
    val state: StateFlow<State> = _state
    private val _board = MutableStateFlow<Board?>(null)
    val board: StateFlow<Board?> = _board
    private val _alerts = MutableSharedFlow<Alert>(extraBufferCapacity = 16)
    val alerts: SharedFlow<Alert> = _alerts
    private val _bright = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    /** The board's screen level for the head unit, 0..100 (an EVENT `{"t":"bright","v":n}`). */
    val bright: SharedFlow<Int> = _bright
    private val kicks = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch {
            launch {
                usb.events.collect { j ->
                    when (j.optString("t")) {
                        "alert" -> offer(j, j.optLong("upMs"))
                        "bright" -> j.optInt("v", -1).takeIf { it in 0..100 }?.let { _bright.emit(it) }
                    }
                }
            }
            loop()
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        _board.value = null
        _state.value = State.Starting
    }

    /** Something changed outside (the board plugged in): look again now, not after the pause. */
    fun poke() { kicks.tryEmit(Unit) }

    private val mark = AlertMark(STALE_MS)

    private suspend fun offer(j: JSONObject, upMs: Long) {
        val ago = j.optLong("agoMs")
        if (mark.take(j.optLong("seq"), ago, upMs))
            _alerts.emit(Alert(j.optLong("seq"), j.optString("sig"), j.optLong("value"), j.optString("text"), ago))
    }

    private suspend fun loop() {
        while (scope.isActive) {
            if (usb.up || (usb.plugged() && usb.connect())) {
                onLink()
                delay(1_000)
                continue
            }
            // Plugged in but not answering: a passing hold (the head unit's own USB scanner
            // takes the interface for a moment, the board is busy) clears in a second or two.
            _board.value = null
            _state.value = State.Waiting
            withTimeoutOrNull(RETRY_MS) { kicks.first() }
        }
    }

    private fun onLink() {
        val hello = usb.hello
        val name = hello?.optString("name").orEmpty().ifEmpty { "MegaOpen" }
        val fw = hello?.optString("fw").orEmpty()
        val cur = _board.value
        if (cur !is LinkBoard || cur.label != name || cur.fw != fw) _board.value = LinkBoard(usb, name, fw)
        _state.value = State.Usb(name, fw)
    }

    private companion object {
        /** Between attempts while no board answers on USB. */
        const val RETRY_MS = 2_000L
        /** An alert older than this (we were away) is not said. */
        const val STALE_MS = 30_000L
    }
}
