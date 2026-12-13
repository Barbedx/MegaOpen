package ua.megaopen.companion.car

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The last [n] samples of each measure ([MEASURES], [withDerived] included), newest last;
 * NaN where a sample had none. One for the app, in AppGraph.history: the service adds a
 * sample every [PERIOD_MS] (a frame comes only on a change, so the graphs keep their own
 * clock); screens read [series] and redraw on [version]. Main thread for [add].
 * Moved here from the old car/Telemetry.kt (its History).
 */
class CarHistory(private val n: Int = SAMPLES) {
    private val data = HashMap<String, FloatArray>()
    private var at = 0
    /** Samples added since the start. */
    var count = 0; private set

    private val _version = MutableStateFlow(0L)
    /** Changes on every [add]: collect it to redraw a graph. Equals [count]. */
    val version: StateFlow<Long> = _version

    fun add(v0: Map<String, Double>) {
        val v = withDerived(v0)
        for (m in MEASURES) {
            val a = data.getOrPut(m.sig) { FloatArray(n) { Float.NaN } }
            a[at] = valueOf(m, v) ?: Float.NaN
        }
        at = (at + 1) % n
        count++
        _version.value = count.toLong()
    }

    /** Oldest to newest, [n] long once anything was added; empty before, or for a name not in [MEASURES]. */
    fun series(sig: String): FloatArray {
        val a = data[sig] ?: return FloatArray(0)
        return FloatArray(n) { a[(at + it) % n] }
    }

    companion object {
        /** 150 samples of [PERIOD_MS]: 15 s on a graph. */
        const val SAMPLES = 150
        const val PERIOD_MS = 100L
    }
}
