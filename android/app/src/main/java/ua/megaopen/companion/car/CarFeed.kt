package ua.megaopen.companion.car

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.carview.Lamps
import ua.megaopen.companion.board.Board

/**
 * The car's signals, by the board's names (src/vehicle/Signals.cpp), from two
 * sources: the head unit's canbox (SyuCanbus, no board needed) and the board
 * (`/api/map?live=1`, names from `?meta=1`). The canbox wins where both have a
 * value; the board gives what the canbox lacks (steering, fogs, brake, reverse,
 * handbrake ...). docs/design/pip-dashboard.md.
 */
object CarFrame {
    /** The signal names in the board's order, from `/api/map?meta=1`. */
    fun names(meta: JSONObject): List<String> {
        val a = meta.optJSONArray("meta") ?: return emptyList()
        return List(a.length()) { a.optJSONArray(it)?.optString(0).orEmpty() }
    }

    /** name → value, for the signals that have one, from `/api/map?live=1`. */
    fun values(names: List<String>, live: JSONObject): Map<String, Double> {
        val a = live.optJSONArray("sigs") ?: return emptyMap()
        val out = HashMap<String, Double>()
        for (i in 0 until minOf(a.length(), names.size)) {
            val row = a.optJSONArray(i) ?: continue
            if (row.isNull(0)) continue
            val v = row.optDouble(0)
            if (!v.isNaN()) out[names[i]] = v
        }
        return out
    }

    /** The head unit's canbox (SyuCanbus) as the board's signal names. */
    fun fromSyu(v: Map<Int, SyuCanbus.Value>): Map<String, Double> {
        val out = HashMap<String, Double>()
        fun put(name: String, code: Int) {
            val x = v[code]?.ints?.firstOrNull() ?: return
            out[name] = x.toDouble()
        }
        put("speed", SyuCanbus.SPEED_KMH)
        put("door_fl", SyuCanbus.DOOR_FL); put("door_fr", SyuCanbus.DOOR_FR)
        put("door_rl", SyuCanbus.DOOR_RL); put("door_rr", SyuCanbus.DOOR_RR)
        put("boot", SyuCanbus.DOOR_BOOT); put("bonnet", SyuCanbus.DOOR_BONNET)
        put("light_pos", SyuCanbus.LAMP_POS); put("light_dipped", SyuCanbus.LAMP_DIPPED)
        put("light_main", SyuCanbus.LAMP_MAIN)
        put("ind_left", SyuCanbus.IND_LEFT); put("ind_right", SyuCanbus.IND_RIGHT)
        return out
    }

    /** The canbox first; the board for what the canbox lacks. */
    fun merge(canbox: Map<String, Double>, board: Map<String, Double>): Map<String, Double> = board + canbox

    /** Which sources gave anything: "canbox", "board", "canbox+board" or "none". */
    fun source(canbox: Map<String, Double>, board: Map<String, Double>) = when {
        canbox.isNotEmpty() && board.isNotEmpty() -> "canbox+board"
        canbox.isNotEmpty() -> "canbox"
        board.isNotEmpty() -> "board"
        else -> "none"
    }

    /** Anything about the car at all (else the view stays still and says "no data"). */
    fun known(v: Map<String, Double>) = v.keys.any { it == "speed" || it.startsWith("door_") || it.startsWith("light_") || it.startsWith("ind_") }

    private fun on(v: Map<String, Double>, name: String) = (v[name] ?: 0.0) != 0.0

    /**
     * Reverse gear, from any of the board's three words for it: `reverse` (0x60D, the car's own line),
     * `reverse_upc` (0x215, the parking module's copy) or the derived `gear` = -1. UNVERIFIED: none of the
     * rows is measured on the car yet (docs/BACKLOG.md), so the chip shows what they say and nothing more.
     */
    fun reverse(v: Map<String, Double>) = on(v, "reverse") || on(v, "reverse_upc") || v["gear"] == -1.0

    /**
     * The CC's roof from the board's `roof_pos` (0x684 b1.0/3, a hypothesis not measured in
     * the car yet; the canbox has none): 0 closed, 1 stowed; 2 closing / 3 opening and the
     * rest leave it "not known", so the view keeps the model it has until the roof settles.
     */
    fun roofUp(v: Map<String, Double>): Boolean? = when (v["roof_pos"]?.toInt()) { 0 -> true; 1 -> false; else -> null }

    /**
     * What the view is told. [leftOn] / [rightOn]: the indicators after the
     * latch ([IndicatorLatch]); the signals themselves may be blink pulses.
     */
    fun state(v: Map<String, Double>, leftOn: Boolean, rightOn: Boolean): CarState {
        val doors = buildSet {
            if (on(v, "door_fl")) add(Door.FL); if (on(v, "door_fr")) add(Door.FR)
            if (on(v, "door_rl")) add(Door.RL); if (on(v, "door_rr")) add(Door.RR)
            if (on(v, "boot")) add(Door.BOOT)
        }
        val both = leftOn && rightOn
        return CarState(
            speedKmh = (v["speed"] ?: 0.0).toFloat(),
            steeringDeg = (v["steering"] ?: 0.0).toFloat(),
            doors = doors,
            lamps = Lamps(
                position = on(v, "light_pos"), dipped = on(v, "light_dipped"), main = on(v, "light_main"),
                fogFront = on(v, "fog_front"), fogRear = on(v, "fog_rear"),
                brake = on(v, "brake"), reverse = reverse(v),
            ),
            indicatorLeft = leftOn && !both, indicatorRight = rightOn && !both, hazard = both,
            roofUp = roofUp(v),
        )
    }
}

/**
 * An indicator is "on" while its signal was seen on in the last [holdMs]: the
 * canbox and the board may pass the blink itself (on/off at ~1.5 Hz); the view
 * wants the steady state and blinks by itself.
 */
class IndicatorLatch(private val holdMs: Long = 800) {
    private var lastOn = Long.MIN_VALUE / 2
    fun update(signal: Boolean, nowMs: Long): Boolean {
        if (signal) lastOn = nowMs
        return nowMs - lastOn <= holdMs
    }
}

/**
 * The car, one stream for the whole app: the canbox and, when there is one, the
 * board, merged into a [Frame] every [run] period. The service runs it
 * (CompanionService); the car screen, PiP, the door window and the tyre check
 * read [frames]. Built once, in AppGraph.
 *
 * [demo]: while it says so, made-up driving (CarDemo) instead of the sources.
 */
class CarFeed(private val canbox: SyuCanbus, private val board: StateFlow<Board?>, private val demo: () -> Boolean = { false }) {
    /**
     * The way to the board and when it last answered: [via] null = no board;
     * [lastMs] (System.currentTimeMillis) 0 = no answer yet on this way.
     */
    data class Link(val via: Board.Via? = null, val lastMs: Long = 0)

    /**
     * [state]: what the car view shows; [values]: the signals as they came
     * (never the hand's); [source]: "canbox", "board", "canbox+board", "demo"
     * or "none"; [byHand]: [state] is the car screen's controls ([manual]);
     * [atMs]: when it was made (each frame differs, so a StateFlow passes them all).
     */
    data class Frame(val state: CarState, val values: Map<String, Double>, val source: String,
                     val byHand: Boolean = false, val link: Link = Link(), val atMs: Long = 0)

    private val _frames = MutableStateFlow<Frame?>(null)
    /** The latest frame; null while the feed is not running. */
    val frames: StateFlow<Frame?> = _frames

    /** The car screen's controls (and its adb test intent): while set, every frame shows this state. */
    val manual = MutableStateFlow<CarState?>(null)

    /**
     * The board's last `/api/map?live=1` answer as it came, with the `?meta=1`
     * it is read by and when it came: the CAN view and the reminders read it
     * instead of asking the board again (its httpd is small). Null: no answer
     * from [board] now.
     */
    data class BoardLive(val board: Board, val meta: JSONObject, val live: JSONObject, val atMs: Long)

    private val _boardLive = MutableStateFlow<BoardLive?>(null)
    val boardLive: StateFlow<BoardLive?> = _boardLive

    @Volatile private var fromBoard: Map<String, Double> = emptyMap()
    @Volatile private var link = Link()

    suspend fun run(periodMs: Long = 100, boardEveryMs: Long = 400) {
        canbox.start()
        val left = IndicatorLatch()
        val right = IndicatorLatch()
        try {
            coroutineScope {
                // The board on its own pace: a slow answer never holds the canbox back.
                launch {
                    var names: List<String> = emptyList()
                    var meta = JSONObject()
                    var namesOf: Board? = null
                    while (true) {
                        val b = board.value
                        if (b?.via != link.via) link = Link(b?.via)
                        fromBoard = if (b == null) emptyMap() else try {
                            if (namesOf !== b || names.isEmpty()) {
                                meta = b.json("/api/map?meta=1")
                                names = CarFrame.names(meta)
                                namesOf = b
                            }
                            val live = b.json("/api/map?live=1")
                            val now = System.currentTimeMillis()
                            _boardLive.value = BoardLive(b, meta, live, now)
                            CarFrame.values(names, live).also { link = Link(b.via, now) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            names = emptyList()
                            emptyMap()
                        }
                        if (fromBoard.isEmpty()) _boardLive.value = null
                        delay(if (fromBoard.isEmpty()) 3_000 else boardEveryMs)
                    }
                }
                val t0 = System.currentTimeMillis()
                while (true) {
                    val now = System.currentTimeMillis()
                    val base = if (demo()) {
                        val t = (now - t0) / 1000.0
                        Frame(CarDemo.state(t), CarDemo.values(t), "demo")
                    } else {
                        val b = fromBoard
                        val c = CarFrame.fromSyu(canbox.values.value)
                        val v = CarFrame.merge(c, b)
                        val l = left.update((v["ind_left"] ?: 0.0) != 0.0, now)
                        val r = right.update((v["ind_right"] ?: 0.0) != 0.0, now)
                        Frame(CarFrame.state(v, l, r), v, CarFrame.source(c, b))
                    }
                    _frames.value = byHand(base, manual.value).copy(link = link, atMs = now)
                    delay(periodMs)
                }
            }
        } finally {
            _frames.value = null
            _boardLive.value = null
            canbox.stop()
        }
    }

    companion object {
        /** The hand's state over the sources' while there is one. */
        fun byHand(f: Frame, hand: CarState?) = if (hand == null) f else f.copy(state = hand, byHand = true)

        /** How old a [BoardLive] may be to stand in for a GET of its own: about two of the feed's rounds. */
        const val FRESH_MS = 1_500L

        /** [l] when it is [board]'s and younger than [FRESH_MS] at [nowMs], else null: ask the board. */
        fun fresh(l: BoardLive?, board: Board?, nowMs: Long): BoardLive? =
            l?.takeIf { board != null && it.board === board && nowMs - it.atMs in 0..FRESH_MS }

        /**
         * Is [sig] on (has a value, not 0) in [l], the way `/api/signal` says it:
         * a signal with no value, or a name the board does not have, is off.
         */
        fun on(l: BoardLive, sig: String): Boolean {
            val i = CarFrame.names(l.meta).indexOf(sig)
            if (i < 0) return false
            val row = l.live.optJSONArray("sigs")?.optJSONArray(i) ?: return false
            if (row.isNull(0)) return false
            val v = row.optDouble(0)
            return !v.isNaN() && v != 0.0
        }
    }
}
