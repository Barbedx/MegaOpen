package ua.megaopen.companion.itpms

/**
 * The tyre check as one box, no Android: a frame of the car's signals in, a level
 * per wheel and the events out ([ItpmsAuto] measures and learns). It never says
 * anything: an event is handed to the app's alert system (alerts/TyreAlerts),
 * which owns on/off, the phrase and the repeat like for every other signal.
 * The service keeps the clock, the saving ([ItpmsStore]) and the hand-over.
 */
class ItpmsMonitor(saved: ItpmsAuto.Saved = ItpmsAuto.Saved(), config: ItpmsConfig = ItpmsConfig()) {
    enum class Kind { WATCH, LOW, CHANGED, ASK }

    /**
     * A wheel (0 FL, 1 FR, 2 RL, 3 RR) went up to yellow or orange, or was taken
     * for a changed tyre and learned again ([Kind.CHANGED], quietly, once), or stayed faster
     * after a stop and is to be asked about ([Kind.ASK]: a new tyre, or a low one?).
     */
    data class Event(val wheel: Int, val kind: Kind)

    /** What one frame changed. */
    data class Output(
        val view: ItpmsAuto.View,
        /** A 2 km window closed: the view changed and the learned data moved, save it. */
        val windowClosed: Boolean,
        /** Wheels that just went up a level (yellow, or yellow to orange), or a changed tyre. Going down is no event. */
        val events: List<Event>,
    )

    private val auto = ItpmsAuto(saved, config.sane())
    // What was last announced per wheel: from the saved levels, so a restart does not announce them again.
    private val last = Array(4) { i ->
        saved.levels?.getOrNull(i)?.takeIf { it == ItpmsAuto.State.WATCH || it == ItpmsAuto.State.LOW } ?: ItpmsAuto.State.OK
    }

    var config: ItpmsConfig = config.sane()
        set(v) {
            field = v.sane()
            auto.config = field
        }

    val saved: ItpmsAuto.Saved get() = auto.saveState
    fun view(): ItpmsAuto.View = auto.view()

    /**
     * [values]: the signals by the board's names (wheel_fl … wheel_rr raw, speed,
     * steering, brake, throttle); [dtS] seconds since the last board frame (a long
     * gap is the car having been off).
     */
    fun update(values: Map<String, Double>, dtS: Double): Output {
        val closed = auto.update(values, dtS)
        val view = auto.view()
        val events = ArrayList<Event>()
        for (i in 0 until 4) {
            val now = view.state[i]
            val lvl = if (now == ItpmsAuto.State.WATCH || now == ItpmsAuto.State.LOW) now else ItpmsAuto.State.OK
            if (rank(lvl) > rank(last[i])) events += Event(i, if (lvl == ItpmsAuto.State.LOW) Kind.LOW else Kind.WATCH)
            last[i] = lvl
        }
        auto.takeChangedWheel()?.let { events += Event(it, Kind.CHANGED) }
        auto.takeAskedWheel()?.let { events += Event(it, Kind.ASK) }
        return Output(view, closed, events)
    }

    /** The owner says a tyre was changed (the action on the tyre alert): learn again now. Save [saved] after. */
    fun changedTyre(): ItpmsAuto.View {
        auto.changedTyre()
        last.fill(ItpmsAuto.State.OK)
        return auto.view()
    }

    private fun rank(s: ItpmsAuto.State) = when (s) {
        ItpmsAuto.State.WATCH -> 1
        ItpmsAuto.State.LOW -> 2
        else -> 0
    }
}
