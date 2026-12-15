package ua.megaopen.companion.itpms

/**
 * What the owner may tune in the tyre check, one value, with its defaults. Kept
 * in the app's settings (Settings.Values.itpms, DataStore) and shown on the Voice
 * screen; the check ([ItpmsAuto], [ItpmsMonitor]) only reads it. Whether and how
 * a level is said is not here: the check raises alerts like any signal and the
 * alert settings (Voice › What to say) own on/off, the phrase and the repeat.
 * The measuring constants (window length, streak, the swap threshold) are not
 * settings: they are what the check is made of.
 */
data class ItpmsConfig(
    /** A wheel this much (%) faster than its normal, 6 windows (6 km) running: yellow, check it. */
    val watchPct: Double = DEFAULT_WATCH_PCT,
    /** The same, orange: pressure is going down. */
    val lowPct: Double = DEFAULT_LOW_PCT,
    /** Steady driving to learn the normal from, km. */
    val learnKm: Int = DEFAULT_LEARN_KM,
) {
    /** In range, and orange never below yellow: what a stored or typed value turns into. */
    fun sane(): ItpmsConfig {
        val w = watchPct.coerceIn(WATCH_RANGE).round2()
        return copy(
            watchPct = w,
            lowPct = lowPct.coerceIn(WATCH_RANGE).round2().coerceAtLeast(w + STEP_PCT),
            learnKm = learnKm.coerceIn(LEARN_RANGE),
        )
    }

    private fun Double.round2() = Math.round(this * 100) / 100.0

    val learnM: Double get() = learnKm * 1000.0

    companion object {
        const val DEFAULT_WATCH_PCT = 0.35
        const val DEFAULT_LOW_PCT = 0.7
        const val DEFAULT_LEARN_KM = 5
        /** The default before 2.0 (the range started at 10): a stored or filed 10 is the old default and moves to 5, once. */
        const val OLD_DEFAULT_LEARN_KM = 10
        const val STEP_PCT = 0.05
        val WATCH_RANGE = 0.1..3.0
        val LEARN_RANGE = 5..100
    }
}
