package ua.megaopen.companion.ui.service.pages

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ua.megaopen.carview.CarModel
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.carview.gfx.Effect
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.gfx.FrameFeed
import ua.megaopen.companion.car.gfx.GfxTest
import ua.megaopen.companion.car.gfx.GfxUpload
import ua.megaopen.companion.cloud.Cloud
import ua.megaopen.companion.ui.settings.pages.cloudQueueLine
import ua.megaopen.companion.car.stage.LookApplier
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.gfx.effectName
import ua.megaopen.companion.ui.gfx.presetName
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Service › «Тест графіки» (docs/design/companion-graphics.md §7): runs [GfxTest] on
 * the page's own car view (the shell puts no stage here), shows the progress and each run's
 * result, and says where the report and the pictures went. Leaving the page stops the test.
 */
@Composable
fun GfxTestPage(graph: AppGraph) {
    val ctx = LocalContext.current
    val ctl = graph.gfx
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val cls by ctl.deviceClass.collectAsStateWithLifecycle()
    val handle = remember { ctl.view("test", Surface.FULL) }
    DisposableEffect(Unit) { onDispose { handle.close() } }
    val view = remember {
        FilamentCarView(ctx).apply {
            model = CarModel.load(ctx.assets, s.car.body)
            FrameFeed.attach(this, handle)
            LookApplier.apply(this, s.car, ctx.assets, handle.params)
            handle.onParams = { p -> LookApplier.gfx(this, p) }
        }
    }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf("") }
    var active by remember { mutableStateOf<GfxTest.Mode?>(null) }
    var result by remember { mutableStateOf<GfxTest.Result?>(null) }
    var error by remember { mutableStateOf("") }
    val names = Preset.entries.associateWith { stringResource(presetName(it)) }
    val effects = Effect.entries.associateWith { effectName(it) }
    val off = stringResource(R.string.gfx_v_off)
    val on = stringResource(R.string.gfx_v_on)
    val up by graph.gfxUpload.state.collectAsStateWithLifecycle()

    ServicePageColumn {
        Group(stringResource(R.string.gfxtest_page), first = true) {
            Line(stringResource(R.string.gfxtest_note))
            Line(cls?.let { stringResource(R.string.gfxtest_device, it.cls.id, it.renderer.ifEmpty { "?" }) }
                ?: stringResource(R.string.gfxtest_device_unknown), main = true)
            for (mode in GfxTest.Mode.entries) {
                val running = active == mode
                val label = if (mode == GfxTest.Mode.PRESETS) R.string.gfxtest_presets else R.string.gfxtest_effects
                ActionRow(stringResource(label), stringResource(if (running) R.string.gfxtest_stop else R.string.gfxtest_start),
                    note = if (running) progress else null, enabled = active == null || running) {
                    if (running) { job?.cancel(); return@ActionRow }
                    result = null; error = ""
                    active = mode
                    job = scope.launch {
                        try {
                            val test = GfxTest(ctx.applicationContext, ctl, graph.gfxUpload)
                            result = test.run(view, handle, ctx.activity()?.window, mode) { n, total, config, effect ->
                                val name = if (effect == null) names.getValue(config.preset) else effects.getValue(effect)
                                val detail = if (effect == null) config.scene else if (n % 2 == 1) off else on
                                progress = ctx.getString(R.string.gfxtest_progress, n, total, name, detail)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.toString()
                        } finally {
                            active = null
                            progress = ""
                        }
                    }
                }
            }
            AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth().height(PREVIEW_H.dp))
            if (error.isNotEmpty()) Line(stringResource(R.string.gfxtest_failed, error), main = true)
            result?.let {
                Line(stringResource(R.string.gfxtest_done, it.reportAt), main = true)
                Line(stringResource(R.string.gfxtest_pictures, it.pictures))
            }
            cloudLine(graph, up)?.let { Line(it) }
            result?.report?.let { report ->
                if (report.getString("mode") == GfxTest.Mode.EFFECTS.id) {
                    val rows = report.getJSONArray("effects")
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONObject(i)
                        val effect = Effect.entries.first { it.id == row.getString("effect") }
                        val delta = if (row.isNull("deltaMs")) "—" else String.format(Locale.getDefault(), "%+.1f", row.getDouble("deltaMs"))
                        val share = if (row.isNull("changedShare")) "—" else (100 * row.getDouble("changedShare")).roundToInt().toString()
                        Line(stringResource(R.string.gfxtest_effect_line, effectName(effect), delta, share))
                    }
                } else {
                    val runs = report.getJSONArray("runs")
                    for (i in 0 until runs.length()) {
                        val o = runs.getJSONObject(i)
                        val p = Preset.entries.first { it.id == o.getString("preset") }
                        Line(stringResource(R.string.gfxtest_line, names.getValue(p), o.getString("scene"),
                            o.opt("fpsP50").toString(), o.opt("fpsP90").toString(), o.getString("thermalMax")))
                    }
                }
            }
        }
    }
}

private const val PREVIEW_H = 280

/** Where the last run's report and pictures are on their way to the cloud; null before any run. */
@Composable
private fun cloudLine(graph: AppGraph, s: GfxUpload.State): String? =
    cloudQueueLine(graph, Cloud.Cat.Gfx) ?: if (s.stamp.isEmpty()) null else stringResource(R.string.gfxtest_cloud_sent, s.files, s.stamp)

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
