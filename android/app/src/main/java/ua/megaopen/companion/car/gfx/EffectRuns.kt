package ua.megaopen.companion.car.gfx

import org.json.JSONObject
import ua.megaopen.carview.gfx.Effect
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Small
import kotlin.math.abs

/** Two runs per effect, all from the same snapshot of the view before the first force. */
internal data class EffectRun(val effect: Effect, val off: GfxConfig, val on: GfxConfig)

internal fun effectRuns(params: GfxParams): List<EffectRun> {
    // GPU times round up to a display frame. At twice the scale more of the cost shows.
    val base = params.copy(fps = 30, scale = 2f, scene = "night")
    fun config(p: GfxParams) = GfxConfig(Preset.MID, p.scene, p.backend, GfxOver.fromJson(p.toJson()), Small.SAME)
    return Effect.READY.map { EffectRun(it, config(it.without(base)), config(it.with(base))) }
}

/** Fraction of pixels with a difference greater than 8 in at least one ARGB channel. */
internal fun changedShare(off: IntArray, on: IntArray): Double {
    require(off.size == on.size)
    if (off.isEmpty()) return 0.0
    var changed = 0
    for (i in off.indices) {
        for (shift in 0..24 step 8) {
            if (abs(((off[i] ushr shift) and 255) - ((on[i] ushr shift) and 255)) > 8) {
                changed++
                break
            }
        }
    }
    return changed.toDouble() / off.size
}

/** Mean of the measured frame times and of the per-second frame counts. Missing samples stay null. */
internal fun effectRow(effect: Effect, off: GfxTest.Run, on: GfxTest.Run, share: Double?): JSONObject {
    val a = off.frameMs.average()
    val b = on.frameMs.average()
    fun number(n: Double): Any = if (n.isFinite()) n else JSONObject.NULL
    return JSONObject().put("effect", effect.id)
        .put("offMsMean", number(a)).put("onMsMean", number(b)).put("deltaMs", number(b - a))
        .put("offMsP50", GfxTest.pct(off.frameMs, 0.5f)?.toDouble() ?: JSONObject.NULL)
        .put("onMsP50", GfxTest.pct(on.frameMs, 0.5f)?.toDouble() ?: JSONObject.NULL)
        .put("offFps", number(off.fpsSeconds.average())).put("onFps", number(on.fpsSeconds.average()))
        .put("changedShare", share ?: JSONObject.NULL)
        .put("offPicture", off.picture ?: JSONObject.NULL).put("onPicture", on.picture ?: JSONObject.NULL)
        .put("thermalMax", maxOf(off.thermalMax, on.thermalMax).id)
}
