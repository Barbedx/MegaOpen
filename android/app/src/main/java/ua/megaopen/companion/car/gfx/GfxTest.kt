package ua.megaopen.companion.car.gfx

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.PixelCopy
import android.view.Window
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Thermal
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.car.CarDemo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Service › «Тест графіки» (docs/design/companion-graphics.md §7, «Тест графіки на пристрої»):
 * the demo drive through every preset × scene, [RUN_MS] each after [WARM_MS] to settle, on the
 * test page's own view. Writes `gfx-report.json` (the device, GL_RENDERER, the class, per run
 * fps p50/p90 and frame time p50/p90, the thermal status) and a picture of each run:
 *
 * - pictures: `Pictures/MegaOpen/gfx/<stamp>/<preset>_<scene>.png` (API 29+; older: the app's
 *   own Pictures folder, `Android/data/<app>/files/Pictures/MegaOpen/gfx/<stamp>/`);
 * - the report: `Download/MegaOpen/gfx/gfx-report-<stamp>.json` (API 29+; older: beside the
 *   pictures) and the latest in the app's files, [latest] (for the settings snapshot);
 * - to the cloud, by itself ([upload], [GfxUpload]): the report and one picture per preset (its
 *   first scene, as JPEG), through the app's Outbox to `<repo>/mo-XXXX/gfx/<stamp>/`.
 */
class GfxTest(private val ctx: Context, private val ctl: GfxController, private val upload: GfxUpload? = null) {
    /** One run's numbers. */
    data class Run(
        val preset: Preset,
        val scene: String,
        /** Frames drawn in each second of the run. */
        val fpsSeconds: List<Int>,
        /** Each drawn frame's time, ms (the GPU's: [FrameFeed.SOURCE]). */
        val frameMs: List<Float>,
        val thermal: Thermal,
        val thermalMax: Thermal,
        /** The picture's file name, or null (none taken). */
        val picture: String?,
    ) {
        fun toJson(): JSONObject = JSONObject().put("preset", preset.id).put("scene", scene)
            .put("fpsP50", pct(fpsSeconds.map { it.toFloat() }, 0.5f)?.toDouble() ?: JSONObject.NULL)
            // p90 of the fps: the rate 90 % of the seconds reach (the 10th percentile of the counts)
            .put("fpsP90", pct(fpsSeconds.map { it.toFloat() }, 0.1f)?.toDouble() ?: JSONObject.NULL)
            .put("frameMsP50", pct(frameMs, 0.5f)?.toDouble() ?: JSONObject.NULL)
            .put("frameMsP90", pct(frameMs, 0.9f)?.toDouble() ?: JSONObject.NULL)
            .put("seconds", JSONArray(fpsSeconds)).put("thermal", thermal.id).put("thermalMax", thermalMax.id)
            .put("picture", picture ?: JSONObject.NULL)
    }

    /** What a finished test left: the report and where it went. */
    data class Result(val report: JSONObject, val pictures: String, val reportAt: String)

    /**
     * Runs every preset × scene on [view] (its [handle] forced to each config), [window] for
     * the pictures; [progress] gets (done, total, the run just finished or null at a run's
     * start). Cancel to stop: the handle goes back to the stored config either way.
     */
    suspend fun run(
        view: FilamentCarView,
        handle: GfxController.View,
        window: Window?,
        progress: (Int, Int, Preset, String) -> Unit,
    ): Result = coroutineScope {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())
        val presets = listOf(Preset.LOW, Preset.MID, Preset.HIGH, Preset.ULTRA)
        val scenes = ctl.scenes.ids
        val total = presets.size * scenes.size
        val runs = ArrayList<Run>()
        // one picture per preset (its first scene) for the cloud
        val picks = ArrayList<Pair<String, Bitmap>>()
        val t0 = System.nanoTime()
        // the demo drive on the test view only (not the app's car stream)
        val drive = launch {
            while (isActive) {
                view.set(CarDemo.state((System.nanoTime() - t0) / 1e9))
                delay(DRIVE_STEP_MS)
            }
        }
        Log.i(TAG, "gfx test: start, $total runs ($stamp)")
        try {
            for (p in presets) for (sc in scenes) {
                progress(runs.size, total, p, sc)
                handle.force(GfxConfig(preset = p, scene = sc, backend = ctl.configBackend()))
                delay(WARM_MS)
                val frames = ArrayList<Float>()
                val seconds = ArrayList<Int>()
                var tMax = ctl.thermal.value
                handle.onFrame = { frames += it }
                handle.onSecond = { seconds += it; if (ctl.thermal.value > tMax) tMax = ctl.thermal.value }
                delay(RUN_MS)
                handle.onFrame = null; handle.onSecond = null
                val name = "${p.id}_$sc.png"
                val bmp = window?.let { w -> picture(view, w) }
                val pic = bmp?.let { if (savePicture(it, stamp, name)) name else null }
                if (bmp != null && sc == scenes.first()) picks += "${p.id}_$sc.jpg" to bmp
                val r = Run(p, sc, seconds.toList(), frames.toList(), ctl.thermal.value, maxOf(tMax, ctl.thermal.value), pic)
                runs += r
                Log.i(TAG, "gfx test: ${p.id}/$sc fps p50=${r.toJson().opt("fpsP50")} p90=${r.toJson().opt("fpsP90")} thermal=${r.thermalMax.id}")
            }
            progress(runs.size, total, presets.last(), scenes.last())
            val report = report(ctl, stamp, runs)
            val text = report.toString(2)
            val at = withContext(Dispatchers.IO) { saveReport(text, stamp) }
            Log.i(TAG, "gfx test: done, report $at")
            upload?.add(stamp, text, picks)
            Result(report, picturesDir(stamp), at)
        } finally {
            drive.cancel()
            handle.onFrame = null; handle.onSecond = null
            handle.force(null)
        }
    }

    private fun report(ctl: GfxController, stamp: String, runs: List<Run>): JSONObject {
        val c = ctl.deviceClass.value
        return JSONObject().put("v", 1).put("at", stamp)
            .put("app", BuildConfig.VERSION_NAME)
            .put("device", JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
                .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT).put("fingerprint", Build.FINGERPRINT))
            .put("gl", c?.renderer ?: JSONObject.NULL)
            .put("class", c?.cls?.id ?: "unknown")
            .put("frameSource", FrameFeed.SOURCE)
            .put("runMs", RUN_MS)
            .put("runs", JSONArray(runs.map { it.toJson() }))
    }

    /** The view's pixels from the window (the TextureView's frame is in it); null below API 26 or on a failure. */
    private suspend fun picture(view: FilamentCarView, window: Window): Bitmap? {
        if (Build.VERSION.SDK_INT < 26 || view.width <= 0 || view.height <= 0) return null
        return copy(view, window)
    }

    @RequiresApi(26)
    private suspend fun copy(view: FilamentCarView, window: Window): Bitmap? {
        val xy = IntArray(2).also { view.getLocationInWindow(it) }
        val rect = android.graphics.Rect(xy[0], xy[1], xy[0] + view.width, xy[1] + view.height)
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        return suspendCancellableCoroutine { k ->
            try {
                PixelCopy.request(window, rect, bmp, { r -> k.resume(if (r == PixelCopy.SUCCESS) bmp else null) }, Handler(Looper.getMainLooper()))
            } catch (e: IllegalArgumentException) {
                k.resume(null)
            }
        }
    }

    private suspend fun savePicture(bmp: Bitmap, stamp: String, name: String): Boolean = withContext(Dispatchers.IO) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$SUB/$stamp")
                }
                val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return@withContext false
                ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: return@withContext false
            } else {
                val d = File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "$SUB/$stamp").apply { mkdirs() }
                File(d, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "gfx test: picture $name not saved: $e")
            false
        }
    }

    /** Writes the report; returns where the owner finds it. */
    private fun saveReport(text: String, stamp: String): String {
        latest(ctx).apply { parentFile?.mkdirs() }.writeText(text)
        val name = "gfx-report-$stamp.json"
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$SUB")
                }
                val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("no Downloads")
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: error("no stream")
                "${Environment.DIRECTORY_DOWNLOADS}/$SUB/$name"
            } else {
                val d = File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "$SUB/$stamp").apply { mkdirs() }
                File(d, "gfx-report.json").also { it.writeText(text) }.absolutePath
            }
        } catch (e: Exception) {
            Log.w(TAG, "gfx test: report not in Downloads: $e")
            latest(ctx).absolutePath
        }
    }

    private fun picturesDir(stamp: String): String =
        if (Build.VERSION.SDK_INT >= 29) "${Environment.DIRECTORY_PICTURES}/$SUB/$stamp"
        else File(ctx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "$SUB/$stamp").absolutePath

    companion object {
        private const val TAG = "MegaOpen"
        const val WARM_MS = 1_500L
        const val RUN_MS = 10_000L
        private const val DRIVE_STEP_MS = 33L
        private const val SUB = "MegaOpen/gfx"

        /** The last report, in the app's files (the settings snapshot can read it). */
        fun latest(ctx: Context): File = File(ctx.filesDir, "gfx/gfx-report.json")

        /** The [q] quantile of [v] (nearest rank, as FrameWindow's p90); null when empty. Pure. */
        fun pct(v: List<Float>, q: Float): Float? {
            if (v.isEmpty()) return null
            val s = v.sorted()
            return s[((s.size - 1) * q).toInt()]
        }
    }
}
