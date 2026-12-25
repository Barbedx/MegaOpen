package ua.megaopen.companion.ui.gfx

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.Ao
import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.Detail
import ua.megaopen.carview.gfx.Effect
import ua.megaopen.carview.gfx.Fog
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Ibl
import ua.megaopen.carview.gfx.Lamps
import ua.megaopen.carview.gfx.Noise
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Reflect
import ua.megaopen.carview.gfx.Shadows
import ua.megaopen.carview.gfx.Small
import ua.megaopen.carview.gfx.Switch
import ua.megaopen.carview.gfx.Thermal
import ua.megaopen.carview.gfx.Tone
import ua.megaopen.carview.gfx.World
import ua.megaopen.companion.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * The graphics pages' words for the gfx ids (strings_gfx.xml). One place, so «Графіка», its
 * manual page, the car look's link and the scene chip say a value the same way.
 */

/** A preset after «на основі» (genitive in Ukrainian). */
@Composable
fun presetOf(p: Preset): String = stringResource(when (p) {
    Preset.LOW -> R.string.gfx_of_low
    Preset.HIGH -> R.string.gfx_of_high
    Preset.ULTRA -> R.string.gfx_of_ultra
    else -> R.string.gfx_of_mid
})

/** The quality as a title: the preset's name, or «Свій (на основі …)» when anything is pinned. */
@Composable
fun qualityName(c: GfxConfig): String =
    if (c.custom) stringResource(R.string.gfx_custom, presetOf(c.preset)) else stringResource(presetName(c.preset))

/** A scene's name: the known ids have words, anything else (a scene added to scenes.json later) its id. */
@Composable
fun sceneName(id: String): String = when (id) {
    "studio" -> stringResource(R.string.gfx_scene_studio)
    "day" -> stringResource(R.string.gfx_scene_day)
    "dusk" -> stringResource(R.string.gfx_scene_dusk)
    "night" -> stringResource(R.string.gfx_scene_night)
    "rain" -> stringResource(R.string.gfx_scene_rain)
    "quay" -> stringResource(R.string.gfx_scene_quay)
    "tunnel" -> stringResource(R.string.gfx_scene_tunnel)
    "synth" -> stringResource(R.string.gfx_scene_synth)
    "winter" -> stringResource(R.string.gfx_scene_winter)
    "garage" -> stringResource(R.string.gfx_scene_garage)
    GfxConfig.AUTO_SCENE -> stringResource(R.string.gfx_scene_auto)
    else -> id.replaceFirstChar { it.uppercase() }
}

@Composable
fun backendName(b: Backend): String =
    stringResource(if (b == Backend.VULKAN) R.string.gfx_engine_vulkan else R.string.gfx_engine_gles)

@Composable
fun smallName(s: Small): String = stringResource(if (s == Small.SAME) R.string.gfx_small_same else R.string.gfx_small_eco)

@Composable
fun className(c: GpuClass): String = if (c == GpuClass.UNKNOWN) stringResource(R.string.gfx_class_unknown) else c.id

/** The heat in words; null for none (nothing to say). */
@Composable
fun heatName(t: Thermal): String? = when {
    t >= Thermal.CRITICAL -> stringResource(R.string.gfx_heat_critical)
    t >= Thermal.SEVERE -> stringResource(R.string.gfx_heat_severe)
    t >= Thermal.MODERATE -> stringResource(R.string.gfx_heat_moderate)
    t >= Thermal.LIGHT -> stringResource(R.string.gfx_heat_light)
    else -> null
}

/** The values of the manual page's chips. */
@Composable
fun aaName(a: Aa): String = when (a) {
    Aa.OFF -> stringResource(R.string.gfx_v_off)
    Aa.FXAA -> "FXAA"
    Aa.MSAA2 -> "MSAA 2x"
    Aa.MSAA4 -> "MSAA 4x"
    Aa.MSAA4_FXAA -> "MSAA 4x + FXAA"
    Aa.TAA -> "TAA"
    Aa.ADAPTIVE -> stringResource(R.string.gfx_v_adaptive)
}

@Composable
fun shadowsName(s: Shadows): String = stringResource(when (s) {
    Shadows.OFF -> R.string.gfx_v_off
    Shadows.BLOB -> R.string.gfx_v_blob
    Shadows.HARD -> R.string.gfx_v_hard
    Shadows.SOFT -> R.string.gfx_v_soft
})

@Composable
fun aoName(a: Ao): String = stringResource(when (a) {
    Ao.OFF -> R.string.gfx_v_off
    Ao.LOW -> R.string.gfx_v_low
    Ao.HIGH -> R.string.gfx_v_high
})

@Composable
fun toneName(t: Tone): String = when (t) {
    Tone.ACES -> "ACES"
    Tone.FILMIC -> "Filmic"
    Tone.AGX -> "AgX"
    Tone.NEUTRAL -> stringResource(R.string.gfx_v_neutral)
}

@Composable
fun reflectName(r: Reflect): String = when (r) {
    Reflect.OFF -> stringResource(R.string.gfx_v_off)
    Reflect.FLOOR -> stringResource(R.string.gfx_v_floor)
    Reflect.PLANAR -> stringResource(R.string.gfx_v_planar)
    Reflect.SSR -> stringResource(R.string.gfx_v_planar_ssr)
}

@Composable
fun noiseName(n: Noise): String = stringResource(when (n) {
    Noise.OFF -> R.string.gfx_v_off
    Noise.LOW -> R.string.gfx_v_low
    Noise.HIGH -> R.string.gfx_v_high
})

@Composable
fun switchName(s: Switch): String = stringResource(if (s == Switch.ON) R.string.gfx_v_on else R.string.gfx_v_off)

@Composable
fun fogName(f: Fog): String = stringResource(when (f) {
    Fog.OFF -> R.string.gfx_v_off
    Fog.SIMPLE -> R.string.gfx_v_fog_simple
    Fog.CONES -> R.string.gfx_v_fog_cones
    Fog.RAY -> R.string.gfx_v_fog_ray
})

@Composable
fun lampsName(l: Lamps): String = stringResource(if (l == Lamps.FULL) R.string.gfx_v_lamps_full else R.string.gfx_v_lamps_simple)

@Composable
fun worldName(w: World): String = stringResource(when (w) {
    World.OFF -> R.string.gfx_v_off
    World.NEAR -> R.string.gfx_v_world_near
    World.FAR -> R.string.gfx_v_world_far
})

/** An effect's name: its row on the manual page, its run in «Тест графіки». */
@Composable
fun effectName(e: Effect): String = stringResource(when (e) {
    Effect.NOISE -> R.string.gfx_e_noise
    Effect.NORMAL -> R.string.gfx_e_normal
    Effect.ROUGH -> R.string.gfx_e_rough
    Effect.AO -> R.string.gfx_k_ao
    Effect.SHADOWS -> R.string.gfx_e_shadows
    Effect.SSS -> R.string.gfx_e_sss
    Effect.REFLECT -> R.string.gfx_k_reflect
    Effect.CAUSTICS -> R.string.gfx_e_caustics
    Effect.RIM -> R.string.gfx_e_rim
    Effect.FOG -> R.string.gfx_e_fog
    Effect.BLOOM -> R.string.gfx_k_bloom
    Effect.ACES -> R.string.gfx_e_aces
    Effect.LAMPS -> R.string.gfx_e_lamps
    Effect.WORLD -> R.string.gfx_e_world
})

@Composable
fun iblName(i: Ibl): String = stringResource(R.string.gfx_v_px, i.px.toString())

@Composable
fun detailName(d: Detail): String = stringResource(if (d == Detail.FULL) R.string.gfx_v_detail_full else R.string.gfx_v_detail_mid)

@Composable
fun pctName(f: Float): String = stringResource(R.string.gfx_v_pct, (f * 100).roundToInt().toString())

@Composable
fun evName(ev: Float): String = stringResource(R.string.gfx_v_ev, signed(ev))

/** An exposure shift with its sign: "+0.5", "−1", "0". */
fun signed(ev: Float): String {
    if (abs(ev) < 0.005f) return "0"
    val r = (ev * 10).roundToInt() / 10f
    val t = if (r == r.roundToInt().toFloat()) r.roundToInt().let { abs(it).toString() } else String.format(Locale.ROOT, "%.1f", abs(r))
    return (if (r > 0) "+" else "−") + t
}

/** One part of «склад пресета» in words. */
@Composable
fun descWord(d: Desc): String = when (d) {
    is Desc.Engine -> backendName(d.backend)
    is Desc.Scale -> stringResource(if (d.fsr) R.string.gfx_d_scale_fsr else R.string.gfx_d_scale, d.pct.toString())
    is Desc.Fps -> stringResource(R.string.gfx_d_fps, d.fps.toString())
    is Desc.Smooth -> when (d.aa) {
        Aa.OFF -> stringResource(R.string.gfx_d_aa_off)
        Aa.TAA -> stringResource(R.string.gfx_d_aa_taa)
        Aa.ADAPTIVE -> stringResource(R.string.gfx_d_aa_adaptive)
        else -> aaName(d.aa)
    }
    is Desc.Shade -> when (d.shadows) {
        Shadows.OFF -> stringResource(R.string.gfx_d_sh_off)
        Shadows.BLOB -> stringResource(R.string.gfx_d_sh_blob)
        Shadows.HARD -> stringResource(R.string.gfx_d_sh_hard, (d.res ?: 0).toString())
        Shadows.SOFT -> stringResource(R.string.gfx_d_sh_soft, (d.res ?: 0).toString())
    }
    is Desc.Occlusion -> stringResource(if (d.ao == Ao.HIGH) R.string.gfx_d_ao_high else R.string.gfx_d_ao_low)
    is Desc.Bloom -> stringResource(R.string.gfx_d_bloom, d.pct.toString())
    is Desc.Tonemap -> if (abs(d.ev) < 0.005f) stringResource(R.string.gfx_d_tone, toneName(d.tone))
        else stringResource(R.string.gfx_d_tone_ev, toneName(d.tone), signed(d.ev))
    is Desc.Light -> stringResource(R.string.gfx_d_light, sceneName(d.scene), d.px.toString())
    is Desc.Mirror -> stringResource(when (d.reflect) { Reflect.SSR -> R.string.gfx_d_ssr; Reflect.PLANAR -> R.string.gfx_d_planar; else -> R.string.gfx_d_floor })
    is Desc.Extra -> effectName(d.effect)
    is Desc.Triangles -> stringResource(R.string.gfx_d_tris, groupThousands(d.count))
    Desc.Sleeps -> stringResource(R.string.gfx_d_sleeps)
}

/** The whole grey line. */
@Composable
fun descLine(parts: List<Desc>): String = parts.map { descWord(it) }.joinToString(" · ")
