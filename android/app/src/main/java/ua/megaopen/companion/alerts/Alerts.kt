package ua.megaopen.companion.alerts

import androidx.annotation.StringRes
import ua.megaopen.companion.R
import ua.megaopen.companion.settings.Settings
import java.util.Locale

/** An alert the board raised (src/app/CarTask.cpp's ring, /api/alerts or a link event). */
data class Alert(val seq: Long, val sig: String, val value: Long, val text: String, val agoMs: Long = 0)

/**
 * The alerts the board raises by itself (src/vehicle/Rules.cpp RuleSet::factory())
 * and what to say for each. Pure but for the label resource: unit-tested.
 */
object Phrases {
    /** [repeatS]: the default seconds between repeats while it lasts; 0 = once. */
    class Kind(val sig: String, @StringRes val label: Int, private val uk: String, private val en: String,
               val repeatS: Int = 0,
               /** One alert per [Alert.value] (a wheel): each its own repeat and notification. */
               val perValue: Boolean = false,
               /** Its notification stays until dismissed or answered (a question), not a minute. */
               val sticky: Boolean = false) {
        fun default(lang: String): String = when (lang.ifEmpty { Locale.getDefault().language }) {
            "uk", "ru" -> uk
            else -> en
        }
    }

    val KNOWN = listOf(
        Kind("drive_no_lights", R.string.alert_lights, "Увімкніть фари", "Turn the headlights on", repeatS = 30),
        Kind("drive_handbrake", R.string.alert_handbrake, "Зніміть з ручника", "Release the handbrake", repeatS = 30),
        Kind("fuel_low", R.string.alert_fuel, "Мало пального", "Fuel is low"),
        // The app's own tyre check (itpms/): {w} is the wheel in [Alert.value] (1 FL … 4 RR); said again every 10 min while it lasts.
        Kind(TyreAlerts.WATCH, R.string.alert_tyre_watch, "Увага, {w} колесо: перевірте тиск", "Check the pressure, {w} tyre",
            repeatS = 600, perValue = true),
        Kind(TyreAlerts.LOW, R.string.alert_tyre_low, "Увага, {w} колесо: тиск падає, зупиніться й перевірте", "{w} tyre: pressure is dropping, stop and check",
            repeatS = 600, perValue = true),
        Kind(TyreAlerts.CHANGED, R.string.alert_tyre_new, "Схоже, змінили шину: {w} — перевчаюсь", "Looks like the {w} tyre was changed: learning it again",
            perValue = true),
        Kind(TyreAlerts.ASK, R.string.alert_tyre_ask, "Змінили шину? {w} колесо тримається швидшим", "Was the {w} tyre changed? It stays faster than the others",
            perValue = true, sticky = true),
    )

    private fun fill(text: String, a: Alert, s: Settings.Values): String? =
        text.replace("{v}", a.value.toString()).replace("{w}", TyreAlerts.wheelName(a.value, s.voiceLang)).trim().ifEmpty { null }

    fun kind(sig: String): Kind? = KNOWN.firstOrNull { it.sig == sig }

    /**
     * What to show for this alert, or null: nothing. A rule of the owner's is
     * always shown with the board's text (a gear on every shift), said or not;
     * one of the three warnings unless it is switched off.
     */
    fun show(a: Alert, s: Settings.Values): String? {
        val k = kind(a.sig)
        val text = when {
            k == null -> a.text
            k.sig in s.off -> return null
            else -> s.phrases[k.sig] ?: k.default(s.voiceLang)
        }
        return fill(text, a, s)
    }

    /** What to say for this alert with these settings, or null: nothing. */
    fun say(a: Alert, s: Settings.Values): String? {
        val k = kind(a.sig)
        val text = when {
            k != null -> if (k.sig in s.off) return null else s.phrases[k.sig] ?: k.default(s.voiceLang)
            s.others -> a.text
            else -> return null
        }
        return fill(text, a, s)
    }
}
