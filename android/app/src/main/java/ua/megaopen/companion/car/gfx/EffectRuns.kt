package ua.megaopen.companion.car.gfx

import org.json.JSONObject
import ua.megaopen.carview.Lamps
import ua.megaopen.carview.gfx.Effect
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Small
import kotlin.math.abs

/** Two runs per effect, all from the same snapshot of the view before the first force, seen as [shot] says. */
internal data class EffectRun(val effect: Effect, val off: GfxConfig, val on: GfxConfig, val shot: Shot)

/** Where an effect shows best: the scene, the camera around the car (FilamentCarView.lookFrom) and the lamps lit. */
internal class Shot(val scene: String, val yaw: Float, val pitch: Float, val dist: Float, val lamps: Lamps = Lamps(dipped = true))

/**
 * One view for all twelve hid half of them (2026-12-25: the glow and the shadows' softness could
 * not be told apart in the pictures). No scene with rain: the drops would count as the change.
 */
internal fun shotOf(e: Effect): Shot = when (e) {
    Effect.NORMAL -> Shot("dusk", 195f, 10f, 6f, Lamps())
    Effect.NOISE, Effect.ROUGH -> Shot("night", 330f, 14f, 6f)
    Effect.AO -> Shot("garage", 35f, 5f, 4.2f, Lamps())
    Effect.SHADOWS -> Shot("day", 100f, 28f, 5f, Lamps())
    Effect.SSS -> Shot("dusk", 195f, 6f, 4.2f, Lamps(position = true, brake = true))
    Effect.REFLECT -> Shot("dusk", 60f, 8f, 5.5f)
    Effect.CAUSTICS -> Shot("quay", 60f, 8f, 6f, Lamps())
    Effect.RIM -> Shot("dusk", 60f, 8f, 5f, Lamps())
    Effect.FOG -> Shot("night", 60f, 8f, 8f, Lamps(dipped = true, main = true))
    Effect.BLOOM -> Shot("night", 200f, 8f, 4.8f, Lamps(position = true, brake = true))
    Effect.ACES -> Shot("day", 310f, 8f, 7f)
    Effect.LAMPS -> Shot("night", 120f, 14f, 7.5f, Lamps(dipped = true, brake = true))
    // its world stands while the car does
    Effect.WORLD -> Shot("synth", 150f, 7f, 8f)
}

internal fun effectRuns(params: GfxParams): List<EffectRun> {
    // GPU times round up to a display frame. At twice the scale more of the cost shows.
    // As soft as a shadow gets: the pair is hard against soft.
    val snap = params.copy(fps = 30, scale = 2f, shadowSoft = 1f)
    fun config(p: GfxParams) = GfxConfig(Preset.MID, p.scene, p.backend, GfxOver.fromJson(p.toJson()), Small.SAME)
    return Effect.entries.map {
        val shot = shotOf(it)
        val base = snap.copy(scene = shot.scene)
        EffectRun(it, config(it.without(base)), config(it.with(base)), shot)
    }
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
