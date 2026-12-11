package ua.megaopen.companion.alerts

import ua.megaopen.companion.itpms.ItpmsAuto
import ua.megaopen.companion.itpms.ItpmsMonitor
import java.util.Locale

/**
 * The bridge from the tyre check (itpms/) to the app's alert system: an event is
 * an [Alert] like the board's, `tyre_watch` or `tyre_low`, the wheel in
 * [Alert.value] (1 FL, 2 FR, 3 RL, 4 RR). It then goes the same way as every other
 * (window, voice, notification, repeat) with the same Voice settings. Pure.
 */
object TyreAlerts {
    const val WATCH = "tyre_watch"
    const val LOW = "tyre_low"
    /** Said once: a tyre looks changed, the check learned it again. */
    const val CHANGED = "tyre_new"
    /** Asked, with a «Yes» action: a wheel stayed faster after a stop; a new tyre, or a low one? */
    const val ASK = "tyre_ask"

    fun alert(e: ItpmsMonitor.Event): Alert = Alert(0, when (e.kind) {
        ItpmsMonitor.Kind.LOW -> LOW
        ItpmsMonitor.Kind.WATCH -> WATCH
        ItpmsMonitor.Kind.CHANGED -> CHANGED
        ItpmsMonitor.Kind.ASK -> ASK
    }, e.wheel + 1L, "")

    /** The alerts that carry the «Changed the tyre» action (the owner's way to relearn at once). */
    fun hasChangedAction(a: Alert) = a.sig == WATCH || a.sig == LOW || a.sig == ASK

    /**
     * Does the alert's condition still hold on this view? Null: not a tyre alert
     * (ask the board). Used by the repeat, which stops when it is false: the wheel
     * is back to normal, or went up (then its own alert repeats) or down.
     */
    fun holds(a: Alert, view: ItpmsAuto.View?): Boolean? {
        val level = when (a.sig) {
            WATCH -> ItpmsAuto.State.WATCH
            LOW -> ItpmsAuto.State.LOW
            else -> return null
        }
        return view?.state?.getOrNull(a.value.toInt() - 1) == level
    }

    private val UK = listOf("ліве переднє", "праве переднє", "ліве заднє", "праве заднє")
    private val EN = listOf("front left", "front right", "rear left", "rear right")

    /** [value] 1…4; anything else gives "". [lang]: "uk", "en" or "" (the system's). */
    fun wheelName(value: Long, lang: String): String {
        val i = value.toInt() - 1
        val uk = lang.ifEmpty { Locale.getDefault().language } in setOf("uk", "ru")
        return (if (uk) UK else EN).getOrNull(i).orEmpty()
    }
}
