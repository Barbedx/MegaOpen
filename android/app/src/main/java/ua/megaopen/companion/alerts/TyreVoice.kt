package ua.megaopen.companion.alerts

import ua.megaopen.companion.car.ItpmsAuto

/**
 * When to say a tyre warning (the words only, no Android): once when a wheel goes
 * up a level (to yellow = check it, to orange = going down), then again every
 * [remindMs] while the level holds. Going down a level (orange to yellow) says
 * nothing and starts that level's reminder clock; back to normal clears the wheel.
 * Feed it the four states on every sample; it returns what to say now.
 */
class TyreVoice(private val remindMs: Long = REMIND_MS) {
    /** The wheel (0 FL, 1 FR, 2 RL, 3 RR) and its level (WATCH or LOW). */
    data class Say(val wheel: Int, val level: ItpmsAuto.State)

    private val level = Array(4) { ItpmsAuto.State.OK }
    private val spokeAt = LongArray(4)

    fun update(states: List<ItpmsAuto.State>, nowMs: Long): List<Say> {
        val out = ArrayList<Say>()
        for (i in 0 until 4) {
            val s = states.getOrNull(i) ?: continue
            val was = level[i]
            val lvl = if (s == ItpmsAuto.State.WATCH || s == ItpmsAuto.State.LOW) s else ItpmsAuto.State.OK
            level[i] = lvl
            if (lvl == ItpmsAuto.State.OK) continue
            if (rank(lvl) > rank(was)) {
                out += Say(i, lvl); spokeAt[i] = nowMs
            } else if (lvl != was) {
                spokeAt[i] = nowMs                     // down a level: quiet, the clock restarts
            } else if (nowMs - spokeAt[i] >= remindMs) {
                out += Say(i, lvl); spokeAt[i] = nowMs
            }
        }
        return out
    }

    private fun rank(s: ItpmsAuto.State) = when (s) {
        ItpmsAuto.State.WATCH -> 1
        ItpmsAuto.State.LOW -> 2
        else -> 0
    }

    companion object {
        const val REMIND_MS = 10 * 60_000L

        private val UK = listOf("ліве переднє", "праве переднє", "ліве заднє", "праве заднє")
        private val EN = listOf("front left", "front right", "rear left", "rear right")

        /** [lang]: "uk", "en" or "" (the system's: Ukrainian, the car's own language). */
        fun text(s: Say, lang: String): String {
            val low = s.level == ItpmsAuto.State.LOW
            return if (lang == "en") "${EN[s.wheel].replaceFirstChar { it.uppercase() }} tyre: " +
                (if (low) "pressure is dropping, stop and check" else "check the pressure")
            else "Увага, ${UK[s.wheel]} колесо: " + (if (low) "тиск падає, зупиніться й перевірте" else "перевірте тиск")
        }
    }
}
