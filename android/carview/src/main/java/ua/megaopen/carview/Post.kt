package ua.megaopen.carview

import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.ToneMapper
import com.google.android.filament.View
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.Ao
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.SceneDef
import ua.megaopen.carview.gfx.Shadows
import ua.megaopen.carview.gfx.Tone
import kotlin.math.pow

/**
 * [GfxParams] onto a Filament [View]: resolution scale, anti-aliasing, shadows, AO, bloom, tone
 * mapping, exposure (docs/design/companion-graphics.md §2.1, §6). Moved out of CarScene.quality()
 * by G0 without changing the look: «Середня» draws what Quality.MID drew.
 *
 * G0 maps only what the old code did; the rest is G1's (left as the nearest old behaviour):
 * [Aa.TAA] and [Aa.ADAPTIVE] draw as [Aa.MSAA4_FXAA] (the 8 settle frames, the SSAA still frame),
 * [Shadows.BLOB] draws none, [Shadows.SOFT] as [Shadows.HARD], [GfxParams.shadowRes] and
 * [GfxParams.shadowSoft] are not on the light yet, [Ao.HIGH] is [Ao.LOW], `ssr` is the floor.
 */
internal class Post(private val engine: Engine, private val view: View, private val camera: Camera) {
    private var grading: ColorGrading? = null
    private var tone: Tone? = null

    fun apply(p: GfxParams, scene: SceneDef) {
        view.dynamicResolutionOptions = View.DynamicResolutionOptions().apply {
            enabled = p.scale != 1f; minScale = p.scale; maxScale = p.scale
            // below 1: FSR's upscaler (quality MEDIUM and up), else the edges turn to steps
            if (p.scale < 1f) quality = View.QualityLevel.MEDIUM
        }
        view.setShadowingEnabled(p.shadows >= Shadows.HARD)
        view.bloomOptions = view.bloomOptions.apply { enabled = p.bloom > 0f; strength = p.bloom; threshold = true }
        // FXAA with MSAA: MSAA smooths the geometry's edges, FXAA the thin highlights the studio
        // draws inside the paint and chrome, which MSAA does not touch. No TAA yet: the view stops
        // drawing a few frames after the car stands still, so its history would never settle (G1).
        val (fxaa, samples) = when (p.aa) {
            Aa.OFF -> false to 0
            Aa.FXAA -> true to 0
            Aa.MSAA2 -> false to 2
            Aa.MSAA4 -> false to 4
            Aa.MSAA4_FXAA, Aa.TAA, Aa.ADAPTIVE -> true to 4
        }
        view.antiAliasing = if (fxaa) View.AntiAliasing.FXAA else View.AntiAliasing.NONE
        view.multiSampleAntiAliasingOptions = View.MultiSampleAntiAliasingOptions().apply {
            enabled = samples > 0; sampleCount = if (samples > 0) samples else 4
        }
        view.ambientOcclusionOptions = view.ambientOcclusionOptions.apply {
            enabled = p.ao != Ao.OFF; radius = 0.35f; intensity = 1.1f; power = 1.2f
        }
        if (p.tone != tone) {
            val g = ColorGrading.Builder().toneMapper(mapper(p.tone)).build(engine)
            view.colorGrading = g
            grading?.let { engine.destroyColorGrading(it) }
            grading = g; tone = p.tone
        }
        camera.setExposure(scene.exposure * 2f.pow(p.ev))
    }

    private fun mapper(t: Tone): ToneMapper = when (t) {
        Tone.ACES -> ToneMapper.ACESLegacy()
        Tone.FILMIC -> ToneMapper.Filmic()
        Tone.AGX -> ToneMapper.Agx()
        Tone.NEUTRAL -> ToneMapper.PBRNeutralToneMapper()
    }

    fun destroy() {
        grading?.let { engine.destroyColorGrading(it) }
        grading = null
    }
}
