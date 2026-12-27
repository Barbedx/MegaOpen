package ua.megaopen.companion.car.gfx

import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.FrameWindow
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Governor
import ua.megaopen.carview.gfx.Ladder
import ua.megaopen.carview.gfx.Learned
import ua.megaopen.carview.gfx.PaceWindow
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Presets
import ua.megaopen.carview.gfx.Resolve
import ua.megaopen.carview.gfx.Scenes
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.carview.gfx.Thermal
import java.util.Locale

/**
 * One car view's graphics, pure (docs/design/companion-graphics.md §3): its frame window, its
 * governor, and the params [Resolve] gives for the inputs it was last told ([update]).
 * [GfxController] owns one per live view and feeds it; GfxTunerTest replays frame series
 * through it (the `gfxLoad` check without a device).
 *
 * The small windows have another way down than the big ones (the eco caps), so each kind has a
 * governor of its own; it starts where [learned] says this unit held, else where its class does.
 */
class GfxTuner(private val t: Presets, private val scenes: Scenes, private val learned: (Surface) -> Learned.At? = { null }) {
    /** What the params depend on, besides the governor's level. */
    data class Inputs(
        val config: GfxConfig,
        val cls: GpuClass,
        /** The surface drawn on now (the view's own, or [Surface.SMALL] while another view has the finger). */
        val surface: Surface,
        val night: Boolean = false,
        val thermal: Thermal = Thermal.NONE,
    )

    private val window = FrameWindow(t.governor.windowS)
    private val pace = PaceWindow(t.governor.windowS)
    private var governor = Governor(t.governor, 0)
    /** By «small or not»; both are of the config now. */
    private val governors = HashMap<Boolean, Governor>()
    private var way = Ladder.Way(emptyList(), 0)
    private var inputs: Inputs? = null
    private var lastSample = Long.MIN_VALUE / 2

    /** The params to draw (the defaults until the first [update]). */
    var params: GfxParams = GfxParams()
        private set

    private val governed: Boolean get() = inputs?.let { Resolve.governed(it.config, it.thermal) } ?: false

    /** The governor's level now (0: «Висока») and its top (0: by hand, or too hot to choose). */
    val level: Int get() = if (governed) governor.level else 0
    val maxLevel: Int get() = if (governed) governor.maxLevel else 0
    /** The notches of [level] that are for the heat. */
    val heat: Int get() = if (governed) governor.heat else 0
    /** What this view found out about the unit on its surface; null while nothing new. */
    val found: Learned.At? get() = governor.takeIf { governed && it.found }?.let { Learned.At(it.home, it.maxLevel, it.pinned || learned(surface)?.pinned == true) }
    /** The surface the last [update] was for. */
    val surface: Surface get() = inputs?.surface ?: Surface.FULL
    /** The preset drawn. */
    val preset: Preset get() = inputs?.let { if (governed) way.presetAt(level) else Resolve.preset(t, scenes, it.config, it.cls, thermal = it.thermal) } ?: Preset.MID
    /** The level is pinned for the session (three swings). */
    val pinned: Boolean get() = governor.pinned

    /** When the last frame was drawn, ms; [Long.MIN_VALUE]/2 before any. */
    var lastFrameAt: Long = Long.MIN_VALUE / 2
        private set

    /** The p90 frame time of the window, ms; null with too few frames. */
    fun p90(): Float? = window.p90()

    /** What the governor goes by, ms ([FrameWindow.judged]: the p90, or at a few fps the fastest frame); null: nothing yet. */
    fun judged(): Float? = window.judged()

    /**
     * New inputs: the params resolved again. Another config, or the class measured only now, is a
     * new session for the governor (its notches were counted on the old ladder). True when the
     * params changed.
     */
    fun update(i: Inputs): Boolean {
        val was = inputs
        if (was?.config != i.config || was.cls != i.cls) governors.clear()
        inputs = i
        if (i.config.preset == Preset.AUTO) {
            way = Resolve.way(t, scenes, i.config, i.cls, i.surface, i.night)
            val g = governors.getOrPut(i.surface == Surface.SMALL) {
                val at = learned(i.surface)?.takeIf { it.of == way.size }
                Governor(t.governor, way.size, at?.level ?: way.levelOf(t.classes.start(i.cls)), triedBefore = at?.pinned == true)
            }
            g.maxLevel = way.size
            if (g !== governor) { governor = g; window.clear(); pace.clear() }
        } else { window.clear(); pace.clear() }
        val p = Resolve.resolve(t, scenes, i.config, i.cls, i.surface, governor.level, i.night, i.thermal)
        if (p == params) return false
        params = p
        return true
    }

    /** A frame drawn at [nowMs] came in time, or [late]. */
    fun pace(nowMs: Long, late: Boolean) = pace.add(nowMs, late)

    /** Forgets [pace]: what was told no longer speaks for the frames to come. */
    fun clearPace() = pace.clear()

    /** The late frames of the last seconds, of how many (`3/58`), for the log. */
    val late: String get() = "${pace.late}/${pace.size}"

    /**
     * What the governor is told: [ms] when frames come late, but never as room for more: a busy CPU makes
     * them late with a quick GPU. With no pace told, [ms] alone. While they come in time nothing is
     * over, whatever [ms] says; and below «Середня» the notch above is worth a try, for a time that holds
     * the pipeline's wait would never allow one. A try that fails is a swing: three, and the level stays.
     * A few frames now and then (a still scene that wakes) are no reason to try.
     */
    private fun told(ms: Float): Float = when {
        pace.size == 0 -> ms
        !pace.kept -> maxOf(ms, params.budgetMs)
        governor.level > way.mid && pace.size >= FrameWindow.MIN_FRAMES -> 0f
        else -> minOf(ms, params.budgetMs)
    }

    /**
     * A frame drawn at [nowMs] that took [ms]. The governor is asked at most every [SAMPLE_MS]
     * and only in «Авто» (by hand it changes nothing, §3), on [judged]: at a few fps the window
     * never holds the p90's 8 frames, and a unit that slow needs Auto most. True when it moved the level: call
     * [update] again (with the same inputs) for the new params.
     */
    fun frame(nowMs: Long, ms: Float): Boolean {
        lastFrameAt = nowMs
        window.add(nowMs, ms)
        val i = inputs ?: return false
        if (!governed || nowMs - lastSample < SAMPLE_MS) return false
        lastSample = nowMs
        val judgedMs = told(window.judged() ?: return false)
        val before = governor.level
        // the notch above may be the one to 60 fps: then half the time has to do
        val up = if (before > 0 && way.notches[before - 1] == Ladder.Notch.FPS30) 1000f / 60 else params.budgetMs
        return governor.sample(nowMs, judgedMs, params.budgetMs, i.thermal, up) != before
    }

    /** Drew within the last [LIVE_MS]. */
    fun live(nowMs: Long): Boolean = nowMs - lastFrameAt < LIVE_MS

    companion object {
        const val SAMPLE_MS = 250L
        /** Drew within this: live. 3 s, not less: at a few fps (emulator) a shorter one flips the others' surface. */
        const val LIVE_MS = 3_000L

        /**
         * The surface a view draws on (§3 «Бюджет малих вікон»): with more than one live view,
         * every one but the [focused] (the finger's, else the biggest) takes the small budget;
         * a compare tile keeps its own.
         */
        fun surfaceOf(own: Surface, othersLive: Boolean, focused: Boolean): Surface =
            if (othersLive && !focused && own != Surface.TILE) Surface.SMALL else own

        /** First live sample, then at most once a minute (elapsed time, ms). */
        fun logDue(now: Long, last: Long?): Boolean = last == null || now - last >= 60_000L

        /** The log line every 5 s: `gfx level= fps= p90= scale= thermal=` and then who it is. */
        fun logLine(name: String, tuner: GfxTuner, fps: Int, surface: Surface, thermal: Thermal, preset: Preset, loadMs: Int, backend: Backend?): String {
            val p = tuner.params
            val p90 = tuner.p90()?.let { String.format(Locale.US, "%.1f", it) } ?: "-"
            return "gfx level=${tuner.level}/${tuner.maxLevel}${if (tuner.pinned) "(pinned)" else ""}${if (tuner.heat > 0) " heat=${tuner.heat}" else ""} fps=$fps/${p.fps} p90=$p90 " +
                "scale=${String.format(Locale.US, "%.2f", p.scale)} thermal=${thermal.id} view=$name surface=${surface.id} " +
                "preset=${preset.id} scene=${p.scene} backend=${backend?.id ?: "-"} frameSource=${FrameFeed.SOURCE} late=${tuner.late}" +
                if (loadMs > 0) " load=$loadMs" else ""
        }
    }
}
