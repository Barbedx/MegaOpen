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
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.gfx.FrameFeed
import ua.megaopen.companion.car.gfx.GfxTest
import ua.megaopen.companion.car.gfx.GfxUpload
import ua.megaopen.companion.car.stage.LookApplier
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.gfx.presetName

/**
 * Service › «Тест графіки» (docs/design/companion-graphics.md §7): one button runs [GfxTest] on
 * the page's own car view (the shell puts no stage here), shows the progress and each run's
 * fps, and says where the report and the pictures went. Leaving the page stops the test.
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
    var lines by remember { mutableStateOf(listOf<String>()) }
    var result by remember { mutableStateOf<GfxTest.Result?>(null) }
    var error by remember { mutableStateOf("") }
    val names = ua.megaopen.carview.gfx.Preset.entries.associateWith { stringResource(presetName(it)) }
    val progressFmt = stringResource(R.string.gfxtest_progress)
    val lineFmt = stringResource(R.string.gfxtest_line)
    val up by graph.gfxUpload.state.collectAsStateWithLifecycle()

    ServicePageColumn {
        Group(stringResource(R.string.gfxtest_page), first = true) {
            Line(stringResource(R.string.gfxtest_note))
            Line(cls?.let { stringResource(R.string.gfxtest_device, it.cls.id, it.renderer.ifEmpty { "?" }) }
                ?: stringResource(R.string.gfxtest_device_unknown), main = true)
            val running = job?.isActive == true
            ActionRow(stringResource(R.string.gfxtest_run), stringResource(if (running) R.string.gfxtest_stop else R.string.gfxtest_start),
                note = progress.ifEmpty { null }) {
                if (running) { job?.cancel(); return@ActionRow }
                lines = emptyList(); result = null; error = ""
                job = scope.launch {
                    try {
                        val r = GfxTest(ctx.applicationContext, ctl, graph.gfxUpload).run(view, handle, ctx.activity()?.window) { done, total, p, sc ->
                            progress = String.format(java.util.Locale.getDefault(), progressFmt, (done + 1).coerceAtMost(total), total, names[p], sc)
                        }
                        val runs = r.report.getJSONArray("runs")
                        lines = (0 until runs.length()).map { i ->
                            val o = runs.getJSONObject(i)
                            val p = ua.megaopen.carview.gfx.Preset.entries.firstOrNull { it.id == o.optString("preset") }
                            String.format(java.util.Locale.getDefault(), lineFmt, p?.let { names[it] } ?: o.optString("preset"), o.optString("scene"),
                                o.opt("fpsP50")?.toString() ?: "-", o.opt("fpsP90")?.toString() ?: "-", o.optString("thermalMax"))
                        }
                        result = r
                        progress = ""
                    } catch (e: CancellationException) {
                        progress = ""
                        throw e
                    } catch (e: Exception) {
                        error = e.toString()
                        progress = ""
                    }
                }
            }
            AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth().height(PREVIEW_H.dp))
            if (error.isNotEmpty()) Line(stringResource(R.string.gfxtest_failed, error), main = true)
            result?.let {
                Line(stringResource(R.string.gfxtest_done, it.reportAt), main = true)
                Line(stringResource(R.string.gfxtest_pictures, it.pictures))
            }
            cloudLine(up)?.let { Line(it, main = up.pending > 0 && up.why != null) }
            for (l in lines) Line(l)
        }
    }
}

private const val PREVIEW_H = 280

/** Where the last run's report and pictures are on their way to the cloud; null before any run. */
@Composable
private fun cloudLine(s: GfxUpload.State): String? {
    if (s.stamp.isEmpty() && s.pending == 0) return null
    if (s.pending == 0) return stringResource(R.string.gfxtest_cloud_sent, s.sent, s.stamp)
    return when (s.why) {
        null -> stringResource(R.string.gfxtest_cloud_sending, s.pending)
        GfxUpload.Why.NoBoard -> stringResource(R.string.gfxtest_cloud_no_board, s.pending)
        GfxUpload.Why.LogsOff -> stringResource(R.string.gfxtest_cloud_logs_off, s.pending)
        GfxUpload.Why.NoToken -> stringResource(R.string.gfxtest_cloud_no_token, s.pending)
        GfxUpload.Why.BoardBusy -> stringResource(R.string.gfxtest_cloud_busy, s.pending)
        GfxUpload.Why.OldBoard -> stringResource(R.string.gfxtest_cloud_old, s.pending)
        GfxUpload.Why.Error -> stringResource(R.string.gfxtest_cloud_error, s.pending, s.code)
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
