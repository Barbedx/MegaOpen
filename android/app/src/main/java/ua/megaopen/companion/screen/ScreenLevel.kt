package ua.megaopen.companion.screen

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * What the head unit's screen brightness should be (Android's 1..255), pure: the times and the
 * readings come in ([ScreenBrightness] is the edge). By day the most, whatever the lamps; by night
 * by the dash dimmer; between them by the sun's height, so there is no edge to blink on.
 *
 * Day, by either of the two:
 *  - the climate's sun sensor sees light ([SUN_LIGHT], held [SUN_HOLD_MS]: a tunnel, a bridge);
 *  - the sun is up by the clock and the place ([sunElevation]).
 * The sensor alone cannot say "night": in all 21066 readings of mo-4580 (2026-12-15..31) it is 0
 * whenever the sun is under 8° and often up to 14°, so a dull winter day reads as the night does.
 * It never was anything but 0 by night.
 */
class ScreenLevel(knob: Int? = null) {
    enum class Mode { NoBoard, Unknown, Day, Dusk, Night, Hand, GaveUp }

    /** The dash dimmer's last raw value with the dash lit (0x645 b1). */
    var knob: Int? = knob
        private set
    var mode = Mode.NoBoard
        private set
    /** How much day it is, 0..1, at the last [step] that knew. */
    var day = 0.0
        private set

    private var boardAt = NEVER
    private var lostAt = NEVER
    private var lightAt = NEVER
    private var lightFrom = NEVER
    private var litAt = NEVER
    private var lampsAt = NEVER
    private var hand: Hand? = null
    private var gaveUp = false
    /** The levels the head unit wrote by itself at a lamp switch: one of them, alone, is its own again. */
    private val own = LinkedHashSet<Int>()
    private val foreignAt = ArrayDeque<Long>()
    private val againAt = ArrayDeque<Long>()

    private class Hand(val level: Int, val byDay: Boolean, val knob: Int?)

    /**
     * The level to have at [now], null: leave the screen as it is (no board, or nothing to tell the
     * day from the night by). [sun] W/m², [elevation] degrees, [dash] raw 0x645 b1 (255: unlit); null: not known.
     */
    fun step(now: Long, board: Boolean, sun: Double?, elevation: Double?, dash: Int?): Int? {
        if (!board) {
            if (boardAt != NEVER) { boardAt = NEVER; lostAt = now }
            mode = Mode.NoBoard
            return null
        }
        if (boardAt == NEVER) {
            boardAt = now
            // a new drive, not a hiccup of the link: the owner's own level and the quarrel are over
            if (now - lostAt > NEW_DRIVE_MS) { hand = null; gaveUp = false; againAt.clear() }
        }
        // two readings of the climate at least: one stray reply must not light the screen up at night
        if (sun != null && sun >= SUN_LIGHT) {
            if (lightFrom == NEVER) lightFrom = now
            if (now - lightFrom >= SUN_SURE_MS) lightAt = now
        } else lightFrom = NEVER
        dimmer(now, dash)
        val d = when {
            now - lightAt <= SUN_HOLD_MS -> 1.0
            elevation != null -> daylight(elevation)
            else -> null
        }
        if (d != null) day = d
        hand?.let { h ->
            val turned = h.knob != null && knob.let { it != null && abs(it - h.knob) > KNOB_TURNED }
            if ((d != null && h.byDay != (d >= 0.5)) || (d != null && d < 1.0 && turned)) hand = null
        }
        if (gaveUp) { mode = Mode.GaveUp; return null }
        hand?.let { mode = Mode.Hand; return it.level }
        val level = d?.let { level(it, knob) }
        mode = when {
            d == null || level == null -> Mode.Unknown
            d >= 1.0 -> Mode.Day
            d > 0.0 -> Mode.Dusk
            else -> Mode.Night
        }
        return level
    }

    // Each switching on of the lamps fades the dash from the top down to the dimmer's place in 1-2 s:
    // not the owner's hand. Unlit, or unknown: the last place stands.
    private fun dimmer(now: Long, dash: Int?) {
        if (dash == null) return
        if (dash !in 0..254) { litAt = NEVER; return }
        if (litAt == NEVER) litAt = now
        if (now - litAt >= FADE_MS || knob == null) knob = dash
    }

    /** The head unit switched its day/night (`car_mode`, by the position lamps): its own level follows in 3-4 s. */
    fun lamps(now: Long) { lampsAt = now }

    /**
     * Somebody else set the brightness to [value]. True: it is the owner's hand, and it stands until the
     * day turns to night (or back), the dimmer is turned at night, or the next drive. False: the head
     * unit's own (at a lamp switch, at its start, or its known level again), and ours comes back.
     */
    fun foreign(value: Int, now: Long): Boolean {
        foreignAt.addLast(now)
        while (now - foreignAt.first() > DRAG_MS) foreignAt.removeFirst()
        val drag = foreignAt.size >= 3      // a slider sends one every 10-30 ms, the head unit a single one
        val switching = now - lampsAt <= LAMPS_MS || boardAt == NEVER || now - boardAt <= START_MS
        if (!drag && (switching || value in own)) {
            if (switching) {
                own.remove(value); own += value
                if (own.size > 2) own.remove(own.first())
            } else {
                againAt.addLast(now)
                while (now - againAt.first() > 60_000) againAt.removeFirst()
                if (againAt.size > AGAIN_MAX) gaveUp = true
            }
            return false
        }
        hand = Hand(value, day >= 0.5, knob)
        return true
    }

    companion object {
        /** Far in the past of any clock, and safe to subtract. */
        private const val NEVER = Long.MIN_VALUE / 4

        const val DAY = 255
        /** The night's top, with the dimmer turned all the way up: a quarter. */
        const val NIGHT = 64
        /** The dimmer's raw ends in the car: 0x0C..0x0D and 0xF1..0xF6 (its noise is 2-3). */
        const val KNOB_LOW = 14
        const val KNOB_HIGH = 240

        /** The sensor's first step over 0 (a byte x 3 W/m²). */
        const val SUN_LIGHT = 3.0
        const val SUN_HOLD_MS = 5 * 60_000L
        const val SUN_SURE_MS = 5_000L
        /** Day from the first of them up, night from the second down. At -4.9° and -6° the owner pulled the slider down by hand (24 and 28.12). */
        const val SUN_UP = 0.0
        const val SUN_DOWN = -5.0

        const val FADE_MS = 2_500L
        const val KNOB_TURNED = 8
        const val LAMPS_MS = 8_000L
        const val START_MS = 20_000L
        const val DRAG_MS = 1_500L
        const val NEW_DRIVE_MS = 60_000L
        /** The head unit's level put back over ours more than this in a minute, with no lamp switch: ours gives way for the drive. */
        const val AGAIN_MAX = 5

        fun daylight(elevation: Double): Double = ((elevation - SUN_DOWN) / (SUN_UP - SUN_DOWN)).coerceIn(0.0, 1.0)

        /** The dimmer's place to the night's level, 1..[NIGHT]; squared: the eye sees the low steps finer. */
        fun night(knob: Int): Double {
            val k = ((knob - KNOB_LOW).toDouble() / (KNOB_HIGH - KNOB_LOW)).coerceIn(0.0, 1.0)
            return 1 + (NIGHT - 1) * k * k
        }

        /** Between the night and the day in even steps for the eye (the logarithm). Null: not day, and the dimmer never seen. */
        fun level(day: Double, knob: Int?): Int? {
            if (day >= 1.0) return DAY
            val n = ln(night(knob ?: return null))
            return exp(n + (ln(DAY.toDouble()) - n) * day).roundToInt()
        }

        /** The sun's height over the horizon, degrees, at [ms] (UTC) and the place: the almanac's short formula, good to 0.1°. */
        fun sunElevation(ms: Long, lat: Double, lon: Double): Double {
            val r = Math.PI / 180
            val d = ms / 86_400_000.0 - 10_957.5            // days from J2000
            val g = (357.529 + 0.98560028 * d) * r
            val l = (280.459 + 0.98564736 * d + 1.915 * sin(g) + 0.020 * sin(2 * g)) * r
            val e = (23.439 - 0.00000036 * d) * r
            val ra = atan2(cos(e) * sin(l), cos(l))
            val dec = asin(sin(e) * sin(l))
            val hour = ((18.697374558 + 24.06570982441908 * d) % 24 * 15 + lon) * r - ra
            return asin(sin(lat * r) * sin(dec) + cos(lat * r) * cos(dec) * cos(hour)) / r
        }
    }
}

/**
 * From the level that is to the level wanted without a jump: the whole range in about 2 s, in even
 * steps for the eye. A change of the wish too small to see (the dimmer's noise) is not followed. Pure.
 */
class ScreenGlide(at: Int) {
    private var shown = at.toDouble().coerceAtLeast(1.0)
    var goal = at.coerceAtLeast(1)
        private set

    private var again = false

    /** The owner's hand put the screen at [level]: it is where we are and all we want. */
    fun hand(level: Int) { shown = level.toDouble().coerceAtLeast(1.0); goal = level.coerceAtLeast(1); again = false }

    /** The head unit wrote over us: the next tick puts back what was, at once. */
    fun again() { again = true }

    /** A tick ([TICK_MS]) with the wish [want]: the level to write, null: nothing to do. */
    fun next(want: Int): Int? {
        val end = want == 1 || want == ScreenLevel.DAY
        if ((end && want != goal) || abs(want - goal) >= max(2, goal / 20)) goal = want
        val was = shown.roundToInt()
        if (was == goal) return if (again) { again = false; goal } else null
        val left = ln(goal.toDouble()) - ln(shown)
        shown = if (abs(left) <= STEP) goal.toDouble() else exp(ln(shown) + if (left > 0) STEP else -STEP)
        return shown.roundToInt().takeIf { it != was || again }.also { again = false }
    }

    companion object {
        const val TICK_MS = 250L
        /** ln(255) in eight ticks. */
        private const val STEP = 0.7
    }
}
