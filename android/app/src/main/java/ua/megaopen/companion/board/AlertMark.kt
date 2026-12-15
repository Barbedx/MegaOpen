package ua.megaopen.companion.board

/**
 * Which of the board's alerts are new, one mark for every way in (USB,
 * Bluetooth, WiFi): the board sends the alerts of the last half minute again
 * after each (re)connect (src/app/CarTask.h `alertsReplayFrom`), so one that
 * rose while the link was down is heard, and the ones already said are
 * dropped here by their number. The board numbers them from 1 after each
 * boot: its `upMs` going down is a reboot, and the mark starts again.
 * Pure: unit-tested.
 */
class AlertMark(private val staleMs: Long) {
    var seq = 0L
        private set
    var up = 0L
        private set

    /** True when the alert [n] (shown [agoMs] ago on a board up [upMs]) is to be said. */
    @Synchronized
    fun take(n: Long, agoMs: Long, upMs: Long): Boolean {
        if (upMs < up) seq = 0
        up = upMs
        if (n <= seq) return false
        seq = n
        return agoMs < staleMs
    }

    /** Another board: its numbers are its own. */
    @Synchronized
    fun forget() {
        seq = 0
        up = 0
    }
}
