package ua.megaopen.companion.car

import androidx.annotation.StringRes
import ua.megaopen.companion.R

/**
 * The measures the app graphs and shows as numbers, data only (no Compose).
 * Each has its own fixed range: a
 * graph never rescales mid-drive.
 */
data class Measure(
    /** The board's signal name ([Sig]), or the app's own ([Sig.WHEEL_SPREAD]). */
    val sig: String,
    @StringRes val title: Int,
    val unit: String,
    val min: Float,
    val max: Float,
    val decimals: Int = 0,
    /** The value as shown = the signal's × [scale]. */
    val scale: Float = 1f,
)

/** Every measure. [CarHistory] keeps a series of each. */
val MEASURES: List<Measure> = listOf(
    Measure(Sig.SPEED, R.string.tel_speed, "km/h", 0f, 160f),
    Measure(Sig.RPM, R.string.tel_rpm, "rpm", 0f, 7000f),
    Measure(Sig.THROTTLE, R.string.tel_throttle, "%", 0f, 100f),
    Measure(Sig.BOOST, R.string.tel_boost, "bar", -0.8f, 1.6f, 2),
    Measure(Sig.ENG_TEMP, R.string.tel_eng_temp, "°C", 20f, 120f),
    Measure(Sig.BATT_V, R.string.tel_batt, "V", 11f, 15f, 1),
    Measure(Sig.HEATER_W, R.string.tel_heater, "W", 0f, 1000f),
    Measure(Sig.CABIN_TEMP, R.string.tel_cabin, "°C", 0f, 50f, 1),
    Measure(Sig.CLIM_SET, R.string.tel_clim_set, "°C", 15f, 31f, 1),
    Measure(Sig.OUT_TEMP, R.string.tel_outside, "°C", -20f, 45f),
    Measure(Sig.CLIM_SUN, R.string.tel_sun, "W/m²", 0f, 765f),           // the sensor's whole range (a byte x 3)
    Measure(Sig.ACCEL_LAT, R.string.tel_accel_lat, "g", -1f, 1f, 2),
    Measure(Sig.YAW_RATE, R.string.tel_yaw, "°/s", -40f, 40f, 1),        // the ESP yaw sensor
    Measure(Sig.WHEEL_SPREAD, R.string.tel_spread, "%", 0f, 6f, 1),      // the ABS wheel speeds: fastest vs slowest
)

/** The measure of [sig]; throws for a name not in [MEASURES] (a programming error, caught by the tests). */
fun measure(sig: String): Measure = MEASURES.first { it.sig == sig }

/** The value [v] has for [m], as shown (scaled); null when the frame has none. */
fun valueOf(m: Measure, v: Map<String, Double>): Float? = v[m.sig]?.toFloat()?.times(m.scale)

/** Each wheel's speed against the four's mean, in %, order [Sig.WHEELS]; nulls when stopped or unknown. */
fun slips(v: Map<String, Double>): List<Double?> {
    val w = Sig.WHEELS.map { v[it] }
    if (w.any { it == null }) return listOf(null, null, null, null)
    val mean = w.sumOf { it!! } / 4
    if (mean < 50) return listOf(null, null, null, null)   // raw counts: a crawl reads as noise
    return w.map { (it!! - mean) / mean * 100 }
}

/** [v] plus [Sig.WHEEL_SPREAD]: the four wheels' fastest-to-slowest gap, % of the mean (the ABS's speeds). */
fun withDerived(v: Map<String, Double>): Map<String, Double> {
    val w = Sig.WHEELS.map { v[it] ?: return v }
    val mean = w.average()
    if (mean < 50) return v   // raw counts: a crawl reads as noise
    return v + (Sig.WHEEL_SPREAD to (w.max() - w.min()) / mean * 100)
}
