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
import android.view.TextureView
import android.view.Window
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ua.megaopen.carview.CarState
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.carview.gfx.Effect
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
 * the demo drive through every preset × scene or each effect off and on, each in the scene and from the side where it shows ([shotOf]).
 *
 * - pictures: PNGs in `Pictures/MegaOpen/gfx/<stamp>/` (API 29+; older: the app's Pictures);
 * - the report: `Download/MegaOpen/gfx/gfx-report-<stamp>.json` (API 29+; older: beside the
 *   pictures) and the latest in the app's files, [latest] (for the settings snapshot);
 * - to the cloud, by itself ([upload], [GfxUpload]): the report and JPEGs (the first scene per
 *   preset or both pictures per effect), through the app's Outbox to `<repo>/mo-XXXX/gfx/<stamp>/`.
 *
 * A run is about 5 minutes, and until 2.0.19 only a finished one left a report: leaving the page lost every number
 * (2026-12-25, none ever came from the car). Now [latest] is written after every row; a stopped run is
 * saved and sent as it stands ([State.STOPPED]), one the app died in is sent at the next start ([recover]).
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

    /** The report's `state`: how much of the run it holds. */
    enum class State(val id: String) { RUNNING("running"), DONE("done"), STOPPED("stopped"), KILLED("killed") }

    enum class Mode(val id: String, val warmMs: Long, val runMs: Long) {
        PRESETS("presets", WARM_MS, RUN_MS),
        EFFECTS("effects", 1_000L, 4_000L)
    }

    /** [progress] gets the one-based run number, total and the preset or effect being drawn. */
    suspend fun run(
        view: FilamentCarView,
        handle: GfxController.View,
        window: Window?,
        mode: Mode,
        progress: (Int, Int, GfxConfig, Effect?) -> Unit,
    ): Result = coroutineScope {
        val stamp = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())
        val presets = listOf(Preset.LOW, Preset.MID, Preset.HIGH, Preset.ULTRA)
        val scenes = ctl.scenes.ids
        val effects = mode == Mode.EFFECTS
        val pairs = if (effects) effectRuns(handle.params) else emptyList()
        val total = if (effects) pairs.size * 2 else presets.size * scenes.size
        val rows = JSONArray()
        val picks = ArrayList<Pair<String, ByteArray>>()
        var parked = CarState()
        var index = 0

        suspend fun measure(config: GfxConfig, name: String, effect: Effect? = null): Pair<Run, Bitmap?> {
            progress(++index, total, config, effect)
            handle.force(config)
            if (effects) view.set(parked.copy(hazard = true))
            delay(mode.warmMs)
            val frames = ArrayList<Float>()
            val seconds = ArrayList<Int>()
            var tMax = ctl.thermal.value
            handle.onFrame = { frames += it }
            handle.onSecond = { seconds += it; tMax = maxOf(tMax, ctl.thermal.value) }
            delay(mode.runMs)
            handle.onFrame = null; handle.onSecond = null
            val thermal = ctl.thermal.value
            val bmp = if (effects) {
                view.set(parked)
                delay(700)
                // The whole preview, even if the page is scrolled. TextureView also works on API 24–25.
                (view.getChildAt(0) as? TextureView)?.bitmap
            } else window?.let { picture(view, it) }
            val pic = if (bmp != null && savePicture(bmp, stamp, "$name.png")) "$name.png" else null
            if (bmp != null && (effects || config.scene == scenes.first())) {
                val jpg = "$name.jpg"
                upload?.encode(jpg, bmp)?.let { picks += jpg to it }
            }
            return Run(config.preset, config.scene, seconds, frames, thermal, maxOf(tMax, thermal), pic) to bmp
        }

        val t0 = System.nanoTime()
        val drive = if (effects) null else launch {
            while (isActive) {
                view.set(CarDemo.state((System.nanoTime() - t0) / 1e9))
                delay(DRIVE_STEP_MS)
            }
        }
        fun text(state: State) = report(stamp, mode).put("state", state.id).put("total", if (effects) pairs.size else total)
            .put(if (effects) "effects" else "runs", rows)
        suspend fun keep() = withContext(Dispatchers.IO) { writeLatest(text(State.RUNNING).toString()) }
        var done = false
        note("gfx test: start, ${mode.id}, $total runs ($stamp)")
        view.keepScreenOn = true
        try {
            if (effects) {
                for ((effect, off, on, shot) in pairs) {
                    parked = CarState(lamps = shot.lamps)
                    view.lookFrom(shot.yaw, shot.pitch, shot.dist)
                    val (a, first) = measure(off, "${effect.id}_off", effect)
                    val (b, second) = measure(on, "${effect.id}_on", effect)
                    val share = if (first != null && second != null && first.width == second.width && first.height == second.height)
                        withContext(Dispatchers.Default) { changedShare(first.pixels(), second.pixels()) }
                    else null
                    val row = effectRow(effect, a, b, share)
                    rows.put(row)
                    keep()
                    note("gfx test: ${effect.id} ms ${row.opt("offMsMean")} -> ${row.opt("onMsMean")} changed=${row.opt("changedShare")} thermal=${row.opt("thermalMax")}")
                }
            } else {
                for (p in presets) for (sc in scenes) {
                    val config = GfxConfig(preset = p, scene = sc, backend = ctl.configBackend())
                    val row = measure(config, "${p.id}_$sc").first.toJson()
                    rows.put(row)
                    keep()
                    note("gfx test: ${p.id}/$sc fps p50=${row.opt("fpsP50")} p90=${row.opt("fpsP90")} ms p50=${row.opt("frameMsP50")} p90=${row.opt("frameMsP90")} thermal=${row.opt("thermalMax")}")
                }
            }
            val report = text(State.DONE)
            val text = report.toString(2)
            val at = withContext(Dispatchers.IO) { saveReport(text, stamp) }
            done = true
            note("gfx test: done, report $at")
            upload?.add(stamp, text, picks)
            Result(report, picturesDir(stamp), at)
        } finally {
            drive?.cancel()
            handle.onFrame = null; handle.onSecond = null
            handle.force(null)
            view.keepScreenOn = false
            view.set(CarState())
            view.resetView()
            if (!done) withContext(NonCancellable) {
                note("gfx test: stopped, ${rows.length()} row(s) measured ($stamp)")
                if (rows.length() > 0) {
                    val text = text(State.STOPPED).toString(2)
                    withContext(Dispatchers.IO) { saveReport(text, stamp) }
                    upload?.add(stamp, text, picks)
                }
            }
        }
    }

    /** To the app's log (it reaches the cloud), not only logcat. */
    private fun note(line: String) { upload?.note(line) ?: Log.i(TAG, line) }

    private fun writeLatest(text: String) = latest(ctx).apply { parentFile?.mkdirs() }.writeText(text)

    private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    private fun report(stamp: String, mode: Mode): JSONObject {
        val c = ctl.deviceClass.value
        return JSONObject().put("v", 1).put("at", stamp)
            .put("app", BuildConfig.VERSION_NAME)
            .put("device", JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
                .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT).put("fingerprint", Build.FINGERPRINT))
            .put("gl", c?.renderer ?: JSONObject.NULL)
            .put("class", c?.cls?.id ?: "unknown")
            .put("frameSource", FrameFeed.SOURCE)
            .put("mode", mode.id).put("runMs", mode.runMs)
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
        writeLatest(text)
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

        /** At the app's start: a run the app died in is sent with what it had (its pictures stay on the unit). */
        fun recover(ctx: Context, upload: GfxUpload) =
            recover(latest(ctx), { latest(ctx).writeText(it) }, upload::note) { at, text -> upload.add(at, text, emptyList()) }

        /** The same on a file. Never throws: a full storage must not end the app at its start (the report is sent all the same). */
        internal fun recover(f: File, write: (String) -> Unit, note: (String) -> Unit, send: (at: String, text: String) -> Unit) {
            val r = killed(try { if (f.exists()) f.readText() else return } catch (_: Exception) { return }) ?: return
            val at = r.optString("at")
            val text = r.toString(2)
            try { write(text) } catch (e: Exception) { note("gfx test: the report is not marked as ended: $e") }
            note("gfx test: the app ended during $at, sending what it measured")
            send(at, text)
        }

        /** [text] marked [State.KILLED] when its run was still going; null: finished, stopped, sent before, or not a report. Pure. */
        internal fun killed(text: String): JSONObject? {
            val r = try { JSONObject(text) } catch (_: Exception) { return null }
            return if (r.optString("state") == State.RUNNING.id) r.put("state", State.KILLED.id) else null
        }

        /** The [q] quantile of [v] (nearest rank, as FrameWindow's p90); null when empty. Pure. */
        fun pct(v: List<Float>, q: Float): Float? {
            if (v.isEmpty()) return null
            val s = v.sorted()
            return s[((s.size - 1) * q).toInt()]
        }
    }
}
