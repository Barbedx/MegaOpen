package ua.megaopen.companion.car

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.carview.Lamps
import ua.megaopen.companion.board.Board
import java.io.IOException

/**
 * The car's signals, by the board's names (src/vehicle/Signals.cpp), from the
 * board alone (`/api/live?names=`, Sig.FEED). The head unit's canbox (com.syu.ms)
 * is not a source: it only echoes what the board sends it over the UART
 * (owner, 2026-12-12); the CAN screen still shows it beside the board's frames.
 * docs/design/pip-dashboard.md.
 */
object CarFrame {
    /** name → value, for the signals that have one, from `/api/live`: `{"v":{"speed":[value|null, ageMs|null]}}`. */
    fun live(j: JSONObject): Map<String, Double> {
        val v = j.optJSONObject("v") ?: return emptyMap()
        val out = HashMap<String, Double>()
        for (name in v.keys()) {
            val row = v.optJSONArray(name) ?: continue
            if (row.isNull(0)) continue
            val x = row.optDouble(0)
            if (!x.isNaN()) out[name] = x
        }
        return out
    }

    /** The query the feed asks with. */
    fun query(names: List<String> = Sig.FEED) = "/api/live?names=" + names.joinToString(",")

    /** Anything about the car at all (else the view stays still and says "no data"). */
    fun known(v: Map<String, Double>) = v.keys.any { it == Sig.SPEED || it.startsWith("door_") || it.startsWith("light_") || it.startsWith("ind_") }

    private fun on(v: Map<String, Double>, name: String) = (v[name] ?: 0.0) != 0.0

    /**
     * Reverse gear, from any of the board's three words for it: `reverse` (0x60D, the car's own line),
     * `reverse_upc` (0x215, the parking module's copy) or the derived `gear` = -1. UNVERIFIED: none of the
     * rows is measured on the car yet (docs/BACKLOG.md), so the chip shows what they say and nothing more.
     */
    fun reverse(v: Map<String, Double>) = on(v, Sig.REVERSE) || on(v, Sig.REVERSE_UPC) || v[Sig.GEAR] == -1.0

    /**
     * The CC's roof from the board's `roof_pos` (0x684 b1.0/3, a hypothesis not measured in
     * the car yet): 0 closed, 1 stowed; 2 closing / 3 opening and the
     * rest leave it "not known", so the view keeps the model it has until the roof settles.
     */
    fun roofUp(v: Map<String, Double>): Boolean? = Sig.roofUp(v[Sig.ROOF_POS])

    /**
     * What the view is told. [leftOn] / [rightOn]: the indicators after the
     * latch ([IndicatorLatch]); the signals themselves may be blink pulses.
     */
    fun state(v: Map<String, Double>, leftOn: Boolean, rightOn: Boolean): CarState {
        val doors = buildSet {
            if (on(v, Sig.DOOR_FL)) add(Door.FL); if (on(v, Sig.DOOR_FR)) add(Door.FR)
            if (on(v, Sig.DOOR_RL)) add(Door.RL); if (on(v, Sig.DOOR_RR)) add(Door.RR)
            if (on(v, Sig.BOOT)) add(Door.BOOT)
        }
        val both = leftOn && rightOn
        return CarState(
            speedKmh = (v[Sig.SPEED] ?: 0.0).toFloat(),
            steeringDeg = Sig.steeringDeg(v[Sig.STEERING]),
            doors = doors,
            lamps = Lamps(
                position = on(v, Sig.LIGHT_POS), dipped = on(v, Sig.LIGHT_DIP), main = on(v, Sig.LIGHT_MAIN),
                fogFront = on(v, Sig.FOG_FRONT), fogRear = on(v, Sig.FOG_REAR),
                brake = on(v, Sig.BRAKE), reverse = reverse(v),
            ),
            indicatorLeft = leftOn && !both, indicatorRight = rightOn && !both, hazard = both,
            roofUp = roofUp(v),
        )
    }
}

/**
 * An indicator is "on" while its signal was seen on in the last [holdMs]: the
 * board may pass the blink itself (on/off at ~1.5 Hz); the view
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
 * The car, one stream for the whole app: the board's signals ([Sig.FEED]),
 * made into a [Frame] every [run] period. The service runs it
 * (CompanionService); the car screen, PiP, the door window, the tyre check and
 * the reminders read [frames]. Built once, in AppGraph.
 *
 * [demo]: while it says so, made-up driving (CarDemo) instead of the board.
 */
class CarFeed(private val board: StateFlow<Board?>, private val demo: () -> Boolean = { false }) {
    /**
     * The board and when it last answered: [up] false = no board;
     * [lastMs] (System.currentTimeMillis) 0 = no answer yet.
     */
    data class Link(val up: Boolean = false, val lastMs: Long = 0)

    /**
     * [state]: what the car view shows; [values]: the signals as they came
     * (never the hand's); [source]: "board", "demo" or "none" (no answer for
     * [FRESH_MS]); [byHand]: [state] is the car screen's controls ([manual]).
     * Compared by content: [frames] passes a frame only when something in it
     * changed, so a parked car costs the screens nothing.
     */
    data class Frame(val state: CarState, val values: Map<String, Double>, val source: String,
                     val byHand: Boolean = false)

    private val _frames = MutableStateFlow<Frame?>(null)
    /** The latest frame, a new one only on a change; null while the feed is not running. */
    val frames: StateFlow<Frame?> = _frames

    private val _links = MutableStateFlow(Link())
    /** The board and when it last answered the feed (the link badge). */
    val links: StateFlow<Link> = _links

    /** The car screen's controls (and its adb test intent): while set, every frame shows this state. */
    val manual = MutableStateFlow<CarState?>(null)

    @Volatile private var fromBoard: Map<String, Double> = emptyMap()

    suspend fun run(periodMs: Long = 100, boardEveryMs: Long = 400) {
        val left = IndicatorLatch()
        val right = IndicatorLatch()
        try {
            coroutineScope {
                // The board on its own pace: a slow answer never holds the frames back.
                launch {
                    val path = CarFrame.query()
                    while (true) {
                        val b = board.value
                        if ((b != null) != _links.value.up) _links.value = Link(b != null)
                        val got = if (b == null) null else try {
                            val r = b.request("GET", path, timeoutMs = LIVE_TIMEOUT_MS)
                            if (r.code != 200) throw IOException("HTTP ${r.code}")
                            withContext(Dispatchers.Default) { CarFrame.live(JSONObject(r.text())) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                        if (got != null) { fromBoard = got; _links.value = Link(true, System.currentTimeMillis()) }
                        delay(if (got == null) 1_000 else boardEveryMs)
                    }
                }
                val t0 = System.currentTimeMillis()
                while (true) {
                    val now = System.currentTimeMillis()
                    val base = if (demo()) {
                        val t = (now - t0) / 1000.0
                        Frame(CarDemo.state(t), CarDemo.values(t), "demo")
                    } else {
                        // the board's last answer, while it is fresh; older is no data, not the last values
                        val last = _links.value.lastMs
                        val fresh = last != 0L && now - last <= FRESH_MS
                        val v = if (fresh) fromBoard else emptyMap()
                        val l = left.update((v[Sig.IND_LEFT] ?: 0.0) != 0.0, now)
                        val r = right.update((v[Sig.IND_RIGHT] ?: 0.0) != 0.0, now)
                        Frame(CarFrame.state(v, l, r), v, if (fresh) "board" else "none")
                    }
                    _frames.value = byHand(base, manual.value)
                    delay(periodMs)
                }
            }
        } finally {
            _frames.value = null
            _links.value = Link()
        }
    }

    companion object {
        /** The hand's state over the sources' while there is one. */
        fun byHand(f: Frame, hand: CarState?) = if (hand == null) f else f.copy(state = hand, byHand = true)

        /** How old the board's last answer may be and still be shown: about three of the feed's rounds. */
        const val FRESH_MS = 1_500L
        /** A live request that takes longer is given up (the next round asks again). */
        const val LIVE_TIMEOUT_MS = 2_000L

        /**
         * Night for the «Як надворі» scene (position or dipped lamps on); null when [f] says nothing
         * about the lamps: no frame, or a board answer older than [FRESH_MS] (source "none", its values
         * empty). The scene keeps the last known value then: on a late answer the empty frame read as
         * "lamps off" and the scene went day for a moment (owner, 2026-12-15, boot 2151: "мигає").
         */
        fun night(f: Frame?): Boolean? =
            if (f == null || (f.source == "none" && !f.byHand)) null else f.state.lamps.let { it.dipped || it.position }

        /** Is [sig] on (has a value, not 0) in a board frame; null when [f] is not a fresh board frame (can't tell now). */
        fun boardOn(f: Frame?, sig: String): Boolean? =
            if (f == null || f.source != "board") null else (f.values[sig] ?: 0.0) != 0.0
    }
}
