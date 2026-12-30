package ua.megaopen.companion.car

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * [Tilt] on this head unit: its accelerometer and the board's answers, run by the service. Says in
 * the app's log which sensors the head unit has and whether their readings come (the firmware
 * has the driver, which does not prove the chip is on the board: docs/BACKLOG.md, 2026-12-30), then a line a minute while the car drives.
 * Main thread.
 */
class TiltSensor(ctx: Context, private val feed: CarFeed, private val say: (String) -> Unit) {
    /** [sensor]: the head unit has an accelerometer; [comes]: its readings arrive; [level]: «Тут рівно» was pressed. */
    data class View(val sensor: Boolean = false, val comes: Boolean = false, val level: Boolean = false)

    private val sm: SensorManager? = ctx.getSystemService(SensorManager::class.java)
    private val prefs = ctx.getSharedPreferences("tilt", Context.MODE_PRIVATE)
    private val acc: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val tilt = Tilt(Tilt.Cal(vec("up"), vec("fwd"), vec("left")))
    private val _view = MutableStateFlow(View(acc != null, level = tilt.cal.up != null))
    val view: StateFlow<View> = _view

    @Volatile private var out: Pair<Tilt.Angles, Long>? = null
    private var last = Vec.ZERO
    private var lastAt = 0L
    private var askedAt = 0L
    private var jobs: List<Job> = emptyList()

    /** The angles for the car's frames ([CarFeed]'s own values): nothing without a true one. Any thread. */
    fun values(): Map<String, Double> {
        val (a, at) = out ?: return emptyMap()
        if (SystemClock.elapsedRealtime() - at > Tilt.FRESH_MS) return emptyMap()
        return mapOf(Sig.TILT_PITCH to a.pitch.toDouble(), Sig.TILT_ROLL to a.roll.toDouble())
    }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            last = Vec(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
            lastAt = SystemClock.elapsedRealtime()
            tilt.sample(last)
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    fun start(scope: CoroutineScope) {
        val all = sm?.getSensorList(Sensor.TYPE_ALL).orEmpty()
        say("sensors: ${all.size} on this head unit" + if (acc == null) ", no accelerometer: no tilt" else "")
        for (s in all) say("sensor: " + line(s.name, s.vendor, s.type, s.stringType))
        ask()
        jobs = listOf(
            scope.launch { probe() },
            scope.launch { feed.answers.filterNotNull().collect { onCar(it.values) } },
        )
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        sm?.unregisterListener(listener)
        out = null
    }

    private fun ask() {
        askedAt = SystemClock.elapsedRealtime()
        if (acc == null) return
        sm?.unregisterListener(listener)
        if (sm?.registerListener(listener, acc, SensorManager.SENSOR_DELAY_UI) != true) say("tilt: the accelerometer refused to start")
    }

    /** Do readings come from the sensors the tilt could use: 5 s of each, one line each. */
    private suspend fun probe() {
        val counts = HashMap<Int, Int>()
        val lasts = HashMap<Int, FloatArray>()
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { counts.merge(e.sensor.type, 1, Int::plus); lasts[e.sensor.type] = e.values.clone() }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        val found = PROBED.mapNotNull { (t, name) -> sm?.getDefaultSensor(t)?.let { Triple(t, name, sm.registerListener(l, it, SensorManager.SENSOR_DELAY_UI)) } }
        try { delay(PROBE_MS) } finally { sm?.unregisterListener(l) }
        for ((t, name, ok) in found) say(probeLine(name, ok, counts[t] ?: 0, lasts[t]))
    }

    private var minuteAt = 0L
    private fun onCar(v: Map<String, Double>) {
        val now = SystemClock.elapsedRealtime()
        val was = tilt.cal
        tilt.car(now, v[Sig.SPEED], v[Sig.YAW_RATE], CarFrame.reverse(v))
        if (tilt.cal != was) {
            keep()
            say("tilt: the car's axes from the driving: forward ${text(tilt.cal.fwd)}, left ${text(tilt.cal.left)}")
        }
        val a = tilt.angles(now)
        out = a?.let { it to now }
        val comes = lastAt != 0L && now - lastAt < Tilt.FRESH_MS
        val next = View(acc != null, comes, tilt.cal.up != null)
        if (next != _view.value) {
            if (next.comes != _view.value.comes) say("tilt: the accelerometer's readings " + if (comes) "come: ${text(last)}" else "stopped")
            _view.value = next
        }
        // a head unit back from sleep may have dropped the listener
        if (!comes && now - askedAt > RETRY_MS) ask()
        if (comes && now - minuteAt >= 60_000 && (v[Sig.SPEED] ?: 0.0) > 5) {
            minuteAt = now
            say("tilt: " + (a?.let { "pitch ${it.pitch}, roll ${it.roll}" } ?: "no angle") + "; sensor ${text(last)}, speed ${v[Sig.SPEED]}")
        }
    }

    /** «Тут рівно». */
    fun level(): Tilt.Level {
        val r = if (_view.value.comes) tilt.level(SystemClock.elapsedRealtime()) else Tilt.Level.NoData
        say("tilt: level here: $r" + if (r == Tilt.Level.Done) ", up ${text(tilt.cal.up)}" else "")
        if (r == Tilt.Level.Done) { keep(); _view.value = _view.value.copy(level = true) }
        return r
    }

    private fun vec(k: String): Vec? = prefs.getString(k, null)?.split(' ')?.mapNotNull { it.toDoubleOrNull() }
        ?.takeIf { it.size == 3 }?.let { Vec(it[0], it[1], it[2]) }
    private fun keep() = prefs.edit {
        for ((k, v) in listOf("up" to tilt.cal.up, "fwd" to tilt.cal.fwd, "left" to tilt.cal.left)) if (v != null) putString(k, "${v.x} ${v.y} ${v.z}")
    }

    companion object {
        private const val PROBE_MS = 5_000L
        private const val RETRY_MS = 60_000L
        private val PROBED = listOf(Sensor.TYPE_ACCELEROMETER to "accelerometer", Sensor.TYPE_GRAVITY to "gravity", Sensor.TYPE_GYROSCOPE to "gyroscope")

        internal fun line(name: String, vendor: String, type: Int, kind: String?) = "«$name», vendor «$vendor», type $type ${kind.orEmpty()}".trim()
        internal fun probeLine(name: String, started: Boolean, n: Int, last: FloatArray?) = "sensor check: $name " + when {
            !started -> "refused to start"
            n == 0 -> "gave NOTHING in 5 s"
            else -> "gave $n readings in 5 s, the last " + last!!.take(3).joinToString(" ") { "%.2f".format(Locale.ROOT, it) }
        }
        internal fun text(v: Vec?) = v?.let { "%.2f %.2f %.2f".format(Locale.ROOT, it.x, it.y, it.z) } ?: "not known"
    }
}
