package ua.megaopen.companion.screen

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings.System
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import ua.megaopen.companion.car.CarFeed
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.map.Here
import ua.megaopen.companion.settings.Settings
import kotlin.math.roundToInt

/**
 * «Яскравість екрана» (owner, form #742): the head unit's screen by the light outside and the dash
 * dimmer ([ScreenLevel] says what it should be), run by the service. It writes Android's own
 * `screen_brightness`, which is what DUDU7 writes too, at each switch of the position lamps, by day
 * as well (232 unlit, 1 lit in December 2026); so ours is put back after it. Needs «Змінювати
 * системні налаштування» (WRITE_SETTINGS). While there is no board, no permission or the switch is
 * off, nothing is written and the head unit does as it always did.
 *
 * The place is needed to a degree only (the sun's height): the last fix is kept rounded to one, on this device.
 */
class ScreenBrightness(
    private val ctx: Context,
    private val frames: StateFlow<CarFeed.Frame?>,
    private val here: StateFlow<Here?>,
    /** The switch, once the settings are read. */
    private val on: () -> Boolean,
    /** The climate's sun sensor, W/m², only while it is being read (Poller.sun): the board keeps the last value for minutes. */
    private val light: () -> Double?,
    private val say: (String) -> Unit,
) {
    /** What it does now, for its page. [level]: the brightness 1..255. */
    data class Now(val mode: ScreenLevel.Mode? = null, val level: Int = 0, val allowed: Boolean = true)

    private val _now = MutableStateFlow(Now())
    val now: StateFlow<Now> = _now

    private val prefs = ctx.getSharedPreferences("screen", Context.MODE_PRIVATE)
    private val logic = ScreenLevel(prefs.getInt(KNOB, -1).takeIf { it >= 0 })
    private var glide: ScreenGlide? = null
    /** What we wrote lately and when: its echo is not somebody else's. */
    private val wrote = ArrayDeque<Pair<Int, Long>>()
    private var seen = -1

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            when (uri?.lastPathSegment) {
                CAR_MODE -> logic.lamps(clock())
                System.SCREEN_BRIGHTNESS -> changed(read() ?: return)
            }
        }
    }

    private fun clock() = SystemClock.elapsedRealtime()
    private fun read(): Int? = System.getInt(ctx.contentResolver, System.SCREEN_BRIGHTNESS, -1).takeIf { it >= 0 }

    /** Is [level] our own write of the last seconds? Main thread (SettingsSnapshot leaves those out of the log). */
    fun ours(level: Int): Boolean = wrote.any { it.first == level && clock() - it.second < ECHO_MS }

    private fun changed(level: Int) {
        if (level == seen || ours(level)) { seen = level; return }
        seen = level
        val g = glide ?: return             // not at work: whatever it is, it is not over ours
        if (logic.foreign(level, clock())) g.hand(level) else g.again()
    }

    /** For as long as the service lives. Main thread. */
    suspend fun run() {
        for (k in listOf(CAR_MODE, System.SCREEN_BRIGHTNESS)) ctx.contentResolver.registerContentObserver(System.getUriFor(k), false, observer)
        try {
            var place = prefs.getInt(LAT, NO_PLACE) to prefs.getInt(LON, NO_PLACE)
            var saidMode: ScreenLevel.Mode? = null
            var saidGoal = -1
            var saidAt = 0L
            while (true) {
                if (!on() || !System.canWrite(ctx)) {
                    if (glide != null) say("screen: " + if (on()) "no permission to change the brightness" else "off")
                    glide = null; saidMode = null
                    _now.value = Now(allowed = System.canWrite(ctx))
                    delay(IDLE_MS)
                    continue
                }
                val f = frames.value?.takeIf { it.source == "board" || it.source == "held" }
                // with the real car only: the demo drives on the map too
                if (f != null) here.value?.let { h ->
                    val p = h.lat.roundToInt() to h.lon.roundToInt()
                    if (p != place) { place = p; prefs.edit().putInt(LAT, p.first).putInt(LON, p.second).apply() }
                }
                val v = f?.values ?: emptyMap()
                val wall = java.lang.System.currentTimeMillis()
                val sun = if (place.first == NO_PLACE || wall < CLOCK_SET) null
                    else ScreenLevel.sunElevation(wall, place.first.toDouble(), place.second.toDouble())
                val was = logic.knob
                val watts = light()
                val want = logic.step(clock(), f != null, watts, sun, v[Sig.BACKLIGHT]?.toInt())
                logic.knob?.let { k -> if (was == null || kotlin.math.abs(k - prefs.getInt(KNOB, -100)) > ScreenLevel.KNOB_TURNED) prefs.edit().putInt(KNOB, k).apply() }
                if (want == null) glide = null
                else {
                    val g = glide ?: ScreenGlide(read() ?: ScreenLevel.DAY).also { glide = it; seen = it.goal }
                    g.next(want)?.let(::write)
                }
                val goal = glide?.goal ?: read() ?: 0
                _now.value = Now(logic.mode, goal)
                val t = clock()
                if (logic.mode != saidMode || (goal != saidGoal && t - saidAt >= SAY_MS)) {
                    saidMode = logic.mode; saidGoal = goal; saidAt = t
                    say("screen: ${logic.mode.name.lowercase()}, level $goal; sensor ${watts?.toInt() ?: "-"} W/m2, " +
                        "sun ${sun?.roundToInt() ?: "-"} deg, dimmer ${logic.knob ?: "-"}, dash ${v[Sig.BACKLIGHT]?.toInt() ?: "-"}")
                }
                delay(ScreenGlide.TICK_MS)
            }
        } finally {
            ctx.contentResolver.unregisterContentObserver(observer)
            glide = null
            _now.value = Now()
        }
    }

    private fun write(level: Int) {
        wrote.addLast(level to clock())
        if (wrote.size > 16) wrote.removeFirst()
        try {
            System.putInt(ctx.contentResolver, System.SCREEN_BRIGHTNESS, level)
        } catch (e: Exception) {
            say("screen: level $level not written: ${e.javaClass.simpleName} ${e.message ?: ""}")
        }
    }

    companion object {
        /**
         * Is the board's word («Екран ГУ за реостатом приладів») to be followed? Yes until this one works: its
         * switch on and the permission given ([allowed]). Waits for the settings: the board says its level
         * once, right after the HELLO, and a word lost there comes again only with a turn of the dimmer.
         */
        suspend fun boardRules(settings: Flow<Settings.Values>, allowed: () -> Boolean): Boolean =
            !(settings.first { it.loaded }.screenAuto && allowed())

        /** DUDU7's own row: 1 with the position lamps lit. */
        private const val CAR_MODE = "car_mode"
        private const val KNOB = "knob"
        private const val LAT = "lat"
        private const val LON = "lon"
        private const val NO_PLACE = 999
        private const val ECHO_MS = 3_000L
        private const val IDLE_MS = 2_000L
        private const val SAY_MS = 60_000L
        /** 2026-01-01: a head unit's clock before it is not set yet. */
        private const val CLOCK_SET = 1_767_225_600_000L
    }
}
