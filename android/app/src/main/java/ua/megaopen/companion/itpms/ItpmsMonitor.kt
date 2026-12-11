package ua.megaopen.companion.itpms

/**
 * The tyre check as one box, no Android: a frame of the car's signals in, a level
 * per wheel and the things to say out ([ItpmsAuto] measures and learns,
 * [TyreVoice] decides when to speak). The service owns the clock, the saving
 * ([ItpmsStore]) and the speaking.
 */
class ItpmsMonitor(saved: ItpmsAuto.Saved = ItpmsAuto.Saved(), config: ItpmsConfig = ItpmsConfig()) {
    /** What one frame changed. */
    data class Output(
        val view: ItpmsAuto.View,
        /** A 2 km window closed: the view changed and the learned data moved, save it. */
        val windowClosed: Boolean,
        /** Levels to say now (empty while voice is off). */
        val say: List<TyreVoice.Say>,
    )

    private val auto = ItpmsAuto(saved, config.sane())
    private val voice = TyreVoice(config.remindMs)

    var config: ItpmsConfig = config.sane()
        set(v) {
            field = v.sane()
            auto.config = field
            voice.remindMs = field.remindMs
        }

    val saved: ItpmsAuto.Saved get() = auto.saveState
    fun view(): ItpmsAuto.View = auto.view()

    /**
     * [values]: the signals by the board's names (wheel_fl … wheel_rr raw, speed,
     * steering, brake, throttle); [dtS] seconds since the last frame; [nowMs] a
     * monotonic clock for the reminders. The voice is followed even while it is
     * off, so switching it on never replays a level as news.
     */
    fun update(values: Map<String, Double>, dtS: Double, nowMs: Long): Output {
        val closed = auto.update(values, dtS)
        val view = auto.view()
        val said = voice.update(view.state, nowMs)
        return Output(view, closed, if (config.voice) said else emptyList())
    }
}
