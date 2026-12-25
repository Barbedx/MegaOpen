package ua.megaopen.companion.ui.settings.pages

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.Ao
import ua.megaopen.carview.gfx.Effect
import ua.megaopen.carview.gfx.Fog
import ua.megaopen.carview.gfx.Detail
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.Ibl
import ua.megaopen.carview.gfx.Lamps
import ua.megaopen.carview.gfx.Noise
import ua.megaopen.carview.gfx.Reflect
import ua.megaopen.carview.gfx.Shadows
import ua.megaopen.carview.gfx.Switch
import ua.megaopen.carview.gfx.Tone
import ua.megaopen.carview.gfx.World
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.gfx.GfxChoiceRowBy
import ua.megaopen.companion.ui.gfx.GfxStatusLine
import ua.megaopen.companion.ui.gfx.aaName
import ua.megaopen.companion.ui.gfx.aoName
import ua.megaopen.companion.ui.gfx.descLine
import ua.megaopen.companion.ui.gfx.detailName
import ua.megaopen.companion.ui.gfx.describe
import ua.megaopen.companion.ui.gfx.editGfx
import ua.megaopen.companion.ui.gfx.effectName
import ua.megaopen.companion.ui.gfx.evName
import ua.megaopen.companion.ui.gfx.fogName
import ua.megaopen.companion.ui.gfx.iblName
import ua.megaopen.companion.ui.gfx.lampsName
import ua.megaopen.companion.ui.gfx.noiseName
import ua.megaopen.companion.ui.gfx.pctName
import ua.megaopen.companion.ui.gfx.reflectName
import ua.megaopen.companion.ui.gfx.rememberGfxNow
import ua.megaopen.companion.ui.gfx.rememberModelInfo
import ua.megaopen.companion.ui.gfx.shadowsName
import ua.megaopen.companion.ui.gfx.switchName
import ua.megaopen.companion.ui.gfx.worldName
import ua.megaopen.companion.ui.gfx.toneName

/**
 * Settings › Графіка › «Ручні параметри» (`settings/graphics/manual`): every GfxParams key of
 * §2.1 (the backend and the scene are on «Графіка»). Each row's first chip is «Пресет: …» (not
 * pinned, the preset's value); any other pins that value into GfxConfig.over, which makes the
 * quality «Свій (на основі …)»; «Скинути до пресета» drops them all. The scene beside it.
 */
@Composable
fun GraphicsManualPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val now = rememberGfxNow(graph)
    val model = rememberModelInfo(s.car.body, now?.params?.detail ?: Detail.MID)
    val o = s.gfx.over
    val set = { f: (GfxOver) -> GfxOver -> graph.editGfx { it.copy(over = f(it.over)) } }

    SettingsColumn {
        if (now != null) {
            val b = now.bare
            GfxStatusLine(now)
            PageNote(stringResource(R.string.gfx_manual_head))
            ResetRow(graph)
            Text(descLine(describe(now.params, model, graph.gfx.scenes[now.params.scene].alive)), color = Palette.Muted, fontSize = Dimens.Label,
                modifier = Modifier.padding(vertical = Dimens.Gap))

            GroupTitle(R.string.gfx_g_picture)
            PinRow(stringResource(R.string.gfx_k_scale), listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f), o.scale, b.scale, { pctName(it) }) { v ->
                set { it.copy(scale = v) }
            }
            PinRow(stringResource(R.string.gfx_k_fps), listOf(30, 60), o.fps, b.fps, { stringResource(R.string.gfx_d_fps, it.toString()) }) { v ->
                set { it.copy(fps = v) }
            }
            PinRow(stringResource(R.string.gfx_k_aa), Aa.entries, o.aa, b.aa, { aaName(it) }) { v -> set { it.copy(aa = v) } }
            PinRow(stringResource(R.string.gfx_k_tone), Tone.entries, o.tone, b.tone, { toneName(it) }) { v -> set { it.copy(tone = v) } }
            PinRow(stringResource(R.string.gfx_k_ev), listOf(-2f, -1f, -0.5f, 0f, 0.5f, 1f, 2f), o.ev, b.ev, { evName(it) }) { v ->
                set { it.copy(ev = v) }
            }
            PinRow(stringResource(R.string.gfx_k_detail), Detail.entries, o.detail, b.detail, { detailName(it) }) { v -> set { it.copy(detail = v) } }
            GroupTitle(R.string.gfx_g_light)
            PinRow(stringResource(R.string.gfx_k_shadows), Shadows.entries, o.shadows, b.shadows, { shadowsName(it) }) { v ->
                set { it.copy(shadows = v) }
            }
            PinRow(stringResource(R.string.gfx_k_shadow_res), listOf(1024, 2048, 4096), o.shadowRes, b.shadowRes,
                { stringResource(R.string.gfx_v_px, it.toString()) }) { v -> set { it.copy(shadowRes = v) } }
            PinRow(stringResource(R.string.gfx_k_shadow_soft), listOf(0f, 0.25f, 0.5f, 0.75f, 1f), o.shadowSoft, b.shadowSoft, { pctName(it) }) { v ->
                set { it.copy(shadowSoft = v) }
            }
            PinRow(stringResource(R.string.gfx_k_ao), Ao.entries, o.ao, b.ao, { aoName(it) }) { v -> set { it.copy(ao = v) } }
            PinRow(stringResource(R.string.gfx_k_ibl), Ibl.entries, o.ibl, b.ibl, { iblName(it) }) { v -> set { it.copy(ibl = v) } }
            PinRow(effectName(Effect.RIM), Switch.entries, o.rim, b.rim, { switchName(it) }) { v -> set { it.copy(rim = v) } }
            PinRow(effectName(Effect.LAMPS), Lamps.entries, o.lamps, b.lamps, { lampsName(it) }) { v -> set { it.copy(lamps = v) } }
            PinRow(effectName(Effect.WORLD), World.entries, o.world, b.world, { worldName(it) }) { v -> set { it.copy(world = v) } }
            GroupTitle(R.string.gfx_g_surface)
            PinRow(effectName(Effect.NOISE), Noise.entries, o.noise, b.noise, { noiseName(it) }) { v -> set { it.copy(noise = v) } }
            PinRow(effectName(Effect.NORMAL), Switch.entries, o.normal, b.normal, { switchName(it) }) { v -> set { it.copy(normal = v) } }
            PinRow(effectName(Effect.ROUGH), Switch.entries, o.rough, b.rough, { switchName(it) }) { v -> set { it.copy(rough = v) } }
            PinRow(effectName(Effect.SSS), Switch.entries, o.sss, b.sss, { switchName(it) }) { v -> set { it.copy(sss = v) } }
            GroupTitle(R.string.gfx_g_water)
            PinRow(stringResource(R.string.gfx_k_reflect), Reflect.entries, o.reflect, b.reflect, { reflectName(it) }) { v ->
                set { it.copy(reflect = v) }
            }
            PinRow(effectName(Effect.CAUSTICS), Switch.entries, o.caustics, b.caustics, { switchName(it) }) { v -> set { it.copy(caustics = v) } }
            GroupTitle(R.string.gfx_g_glow)
            PinRow(effectName(Effect.FOG), Fog.entries, o.fog, b.fog, { fogName(it) }) { v -> set { it.copy(fog = v) } }
            PinRow(stringResource(R.string.gfx_k_bloom), listOf(0f, 0.06f, 0.12f, 0.15f, 0.25f), o.bloom, b.bloom,
                { if (it <= 0f) stringResource(R.string.gfx_v_off) else pctName(it) }) { v -> set { it.copy(bloom = v) } }
        }
    }
}

@Composable
private fun GroupTitle(@StringRes title: Int) =
    Text(stringResource(title), color = Palette.InkDim, fontSize = Dimens.Label, modifier = Modifier.padding(top = Dimens.Pad))

/**
 * One key: «Пресет: [preset]» (null, not pinned) and each of [values] (pinned). The chip on is
 * the pinned value, or the preset's chip when nothing is pinned.
 */
@Composable
private fun <T : Any> PinRow(label: String, values: List<T>, pinned: T?, preset: T, name: @Composable (T) -> String, set: (T?) -> Unit) {
    GfxChoiceRowBy(label, listOf<T?>(null) + values, { it == pinned },
        { v -> if (v == null) stringResource(R.string.gfx_from_preset, name(preset)) else name(v) }) { set(it) }
}
