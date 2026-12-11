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

    /** Anything about the car at all (else the view stays still and says "no data"). */
    fun known(v: Map<String, Double>) = v.keys.any { it == "speed" || it.startsWith("door_") || it.startsWith("light_") || it.startsWith("ind_") }

    private fun on(v: Map<String, Double>, name: String) = (v[name] ?: 0.0) != 0.0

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
                brake = on(v, "brake"), reverse = on(v, "reverse"),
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
 * While the car view is on screen: the canbox and, when there is one, the board;
 * each [Frame] to [send], every [periodMs].
 */
class CarFeed(private val canbox: SyuCanbus, private val board: StateFlow<Board?>) {
    data class Frame(val state: CarState, val values: Map<String, Double>, val source: String)

    private val _source = MutableStateFlow("none")
    /** "canbox", "board", "canbox+board", "demo" or "none". */
    val source: StateFlow<String> = _source

    @Volatile private var fromBoard: Map<String, Double> = emptyMap()

    /**
     * [demo]: while it says so, made-up driving (CarDemo) instead of the sources.
     */
    suspend fun run(periodMs: Long = 100, boardEveryMs: Long = 400, demo: () -> Boolean = { false }, send: (Frame) -> Unit) {
        canbox.start()
        val left = IndicatorLatch()
        val right = IndicatorLatch()
        try {
            coroutineScope {
                // The board on its own pace: a slow answer never holds the canbox back.
                launch {
                    var names: List<String> = emptyList()
                    var namesOf: Board? = null
                    while (true) {
                        val b = board.value
                        fromBoard = if (b == null) emptyMap() else try {
                            if (namesOf !== b || names.isEmpty()) {
                                names = CarFrame.names(b.json("/api/map?meta=1"))
                                namesOf = b
                            }
                            CarFrame.values(names, b.json("/api/map?live=1"))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            names = emptyList()
                            emptyMap()
                        }
                        delay(if (fromBoard.isEmpty()) 3_000 else boardEveryMs)
                    }
                }
                val t0 = System.currentTimeMillis()
                while (true) {
                    if (demo()) {
                        _source.value = "demo"
                        val t = (System.currentTimeMillis() - t0) / 1000.0
                        send(Frame(CarDemo.state(t), CarDemo.values(t), "demo"))
                        delay(periodMs)
                        continue
                    }
                    val b = fromBoard
                    val c = CarFrame.fromSyu(canbox.values.value)
                    val src = when {
                        c.isNotEmpty() && b.isNotEmpty() -> "canbox+board"
                        c.isNotEmpty() -> "canbox"
                        b.isNotEmpty() -> "board"
                        else -> "none"
                    }
                    _source.value = src
                    val v = CarFrame.merge(c, b)
                    val now = System.currentTimeMillis()
                    val l = left.update((v["ind_left"] ?: 0.0) != 0.0, now)
                    val r = right.update((v["ind_right"] ?: 0.0) != 0.0, now)
                    send(Frame(CarFrame.state(v, l, r), v, src))
                    delay(periodMs)
                }
            }
        } finally {
            canbox.stop()
        }
    }
}
