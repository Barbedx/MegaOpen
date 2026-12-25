package ua.megaopen.companion.car.gfx

import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.FrameWindow
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Governor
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
 */
class GfxTuner(private val t: Presets, private val scenes: Scenes) {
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
    private val governor = Governor(t.governor, 0)
    private var inputs: Inputs? = null
    private var lastSample = Long.MIN_VALUE / 2

    /** The params to draw (the defaults until the first [update]). */
    var params: GfxParams = GfxParams()
        private set

    /** The governor's level now (0: the params as resolved) and its top. */
    val level: Int get() = governor.level
    val maxLevel: Int get() = governor.maxLevel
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
     * New inputs: the params resolved again. Another config is a new session for the
     * governor (its notches were counted on the old ladder). True when the params changed.
     */
    fun update(i: Inputs): Boolean {
        if (inputs?.config != i.config) { governor.reset(); window.clear() }
        inputs = i
        governor.maxLevel = Resolve.maxLevel(t, scenes, i.config, i.cls, i.surface, i.night, i.thermal)
        val p = Resolve.resolve(t, scenes, i.config, i.cls, i.surface, governor.level, i.night, i.thermal)
        if (p == params) return false
        params = p
        return true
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
        if (i.config.preset != Preset.AUTO || nowMs - lastSample < SAMPLE_MS) return false
        lastSample = nowMs
        val judgedMs = window.judged() ?: return false
        val before = governor.level
        return governor.sample(nowMs, judgedMs, params.budgetMs, i.thermal) != before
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
            return "gfx level=${tuner.level}/${tuner.maxLevel}${if (tuner.pinned) "(pinned)" else ""} fps=$fps/${p.fps} p90=$p90 " +
                "scale=${String.format(Locale.US, "%.2f", p.scale)} thermal=${thermal.id} view=$name surface=${surface.id} " +
                "preset=${preset.id} scene=${p.scene} backend=${backend?.id ?: "-"} frameSource=${FrameFeed.SOURCE}" +
                if (loadMs > 0) " load=$loadMs" else ""
        }
    }
}
