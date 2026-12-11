package ua.megaopen.companion.itpms

/**
 * Everything the owner may tune in the tyre check, one value, with its defaults.
 * Kept in the app's settings (Settings.Values.itpms, DataStore) and shown on the
 * Voice screen; the check itself ([ItpmsAuto], [TyreVoice], [ItpmsMonitor]) only
 * reads it. The measuring constants (window length, streak, the swap threshold)
 * are not settings: they are what the check is made of.
 */
data class ItpmsConfig(
    /** A wheel this much (%) faster than its normal, 3 windows running: yellow, check it. */
    val watchPct: Double = DEFAULT_WATCH_PCT,
    /** The same, orange: pressure is going down. */
    val lowPct: Double = DEFAULT_LOW_PCT,
    /** Steady driving to learn the normal from, km. */
    val learnKm: Int = DEFAULT_LEARN_KM,
    /** While a level holds, say it again after this many minutes. */
    val remindMin: Int = DEFAULT_REMIND_MIN,
    /** Say the levels out loud. The check and the car screen work either way. */
    val voice: Boolean = true,
) {
    /** In range, and orange never below yellow: what a stored or typed value turns into. */
    fun sane(): ItpmsConfig {
        val w = watchPct.coerceIn(WATCH_RANGE).round2()
        return copy(
            watchPct = w,
            lowPct = lowPct.coerceIn(WATCH_RANGE).round2().coerceAtLeast(w + STEP_PCT),
            learnKm = learnKm.coerceIn(LEARN_RANGE),
            remindMin = remindMin.coerceIn(REMIND_RANGE),
        )
    }

    private fun Double.round2() = Math.round(this * 100) / 100.0

    val learnM: Double get() = learnKm * 1000.0
    val remindMs: Long get() = remindMin * 60_000L

    companion object {
        const val DEFAULT_WATCH_PCT = 0.35
        const val DEFAULT_LOW_PCT = 0.7
        const val DEFAULT_LEARN_KM = 30
        const val DEFAULT_REMIND_MIN = 10
        const val STEP_PCT = 0.05
        val WATCH_RANGE = 0.1..3.0
        val LEARN_RANGE = 10..100
        val REMIND_RANGE = 1..60
    }
}
