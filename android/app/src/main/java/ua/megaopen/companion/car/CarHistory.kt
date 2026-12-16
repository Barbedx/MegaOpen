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

    /**
     * The newest [last] samples (at most [n]), oldest to newest, once anything was added; empty
     * before, or for a name not in [MEASURES].
     */
    fun series(sig: String, last: Int = n): FloatArray {
        val a = data[sig] ?: return FloatArray(0)
        val k = last.coerceIn(0, n)
        return FloatArray(k) { a[(at + n - k + it) % n] }
    }

    companion object {
        /** 300 samples of [PERIOD_MS]: 30 s, the car screen's boost graph (pip-dashboard.md, Speed and boost). */
        const val SAMPLES = 300
        /** 150 samples: the 15 s the overview's and the manual page's small graphs show. */
        const val SPARK = 150
        const val PERIOD_MS = 100L
    }
}
