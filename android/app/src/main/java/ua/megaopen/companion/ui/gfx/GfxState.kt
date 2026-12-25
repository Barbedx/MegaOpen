package ua.megaopen.companion.ui.gfx

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.AssetManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ua.megaopen.carview.CarModel
import ua.megaopen.carview.gfx.Detail
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Presets
import ua.megaopen.carview.gfx.Resolve
import ua.megaopen.carview.gfx.Scenes
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.carview.gfx.Thermal
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.car.gfx.GfxController
import ua.megaopen.companion.ui.settings.pages.save

/** gfx.json and scenes.json, read once a process (both small). */
class GfxTables(val presets: Presets, val scenes: Scenes) {
    companion object {
        @Volatile private var cached: GfxTables? = null

        fun get(a: AssetManager): GfxTables = cached ?: GfxTables(Presets.load(a), Scenes.load(a)).also { cached = it }
    }
}

/**
 * What the graphics pages show, from the stored config (Settings.gfx), the measured class
 * (Settings.gfxClass), the heat and the lamps («Як надворі»). What a live view draws comes from
 * GfxController.now ([live]: the governor's level, the frame time, the backend); with no live
 * full-screen view, [params] and [drawn] are resolved here for the full screen at the level Auto
 * starts from (what it found on this unit, else the class's), the way the renderer does ([Resolve]).
 */
data class GfxNow(
    val config: GfxConfig,
    val cls: GpuClass,
    /** The class was measured (Settings.gfxClass is there). */
    val measured: Boolean,
    val thermal: Thermal,
    /** The preset drawn (never Auto): «зараз: Висока». */
    val drawn: Preset,
    /** What a full-screen frame draws. */
    val params: GfxParams,
    /** The same without the pinned keys: the manual page's «Пресет: …». */
    val bare: GfxParams,
    /**
     * The view the status line speaks for: the preview beside the page (surface `side`), else the
     * full-screen one; null while neither draws (the line then shows the resolved preset only).
     */
    val live: GfxController.Now? = null,
)

@Composable
fun rememberGfxTables(): GfxTables? {
    val ctx = LocalContext.current
    return remember { runCatching { GfxTables.get(ctx.assets) }.getOrNull() }
}

/** [GfxNow] for the pages; null until the tables are read. */
@Composable
fun rememberGfxNow(graph: AppGraph): GfxNow? {
    val t = rememberGfxTables() ?: return null
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val thermal by rememberThermal()
    val night by graph.gfx.night.collectAsStateWithLifecycle()
    val cls = s.gfxClass?.cls ?: GpuClass.UNKNOWN
    val c = s.gfx
    val full by graph.gfx.now(Surface.FULL).collectAsStateWithLifecycle()
    val side by graph.gfx.now(Surface.SIDE).collectAsStateWithLifecycle()
    return remember(c, cls, thermal, night, t, full, side) {
        val th = full?.thermal ?: thermal
        val level = graph.gfx.autoAt(Surface.FULL)?.level
        GfxNow(
            config = c, cls = full?.cls ?: cls, measured = s.gfxClass != null, thermal = th,
            drawn = full?.preset ?: Resolve.preset(t.presets, t.scenes, c, cls, Surface.FULL, level, th),
            params = full?.params ?: Resolve.resolve(t.presets, t.scenes, c, cls, Surface.FULL, level, night, th),
            bare = Resolve.resolve(t.presets, t.scenes, c.copy(over = GfxOver()), cls, Surface.FULL, level, night, th),
            live = side ?: full,
        )
    }
}

/** PowerManager's thermal status, read every 5 s (API 29+; before it: none). */
@Composable
fun rememberThermal(): State<Thermal> {
    val ctx = LocalContext.current
    return produceState(Thermal.NONE) {
        if (Build.VERSION.SDK_INT < 29) return@produceState
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return@produceState
        while (true) {
            value = Thermal.of(pm.currentThermalStatus)
            delay(5_000)
        }
    }
}

/** The battery's temperature, °C, every 5 s; null: no battery (most head units) or no reading. */
@Composable
fun rememberTempC(): State<Int?> {
    val ctx = LocalContext.current
    return produceState<Int?>(null) {
        while (true) {
            val i: Intent? = runCatching {
                ContextCompat.registerReceiver(ctx, null, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            }.getOrNull()
            val tenth = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            value = if (tenth > 0) (tenth + 5) / 10 else null
            delay(5_000)
        }
    }
}

/** The triangles of the mesh [body] draws at [detail] (the .glb's JSON chunk, off the main thread); null: unknown. */
@Composable
fun rememberModelInfo(body: String, detail: Detail): ModelInfo? {
    val ctx = LocalContext.current
    val key = "$body/${detail.id}"
    val tris by produceState<Int?>(TRIS[key], key) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val path = CarModel.load(ctx.assets, body).file(detail)
                ctx.assets.open(path).use { GlbTris.count(it) }
            }.getOrNull()
        }?.also { TRIS[key] = it }
    }
    return tris?.let { ModelInfo(it) }
}

private val TRIS = java.util.concurrent.ConcurrentHashMap<String, Int>()

/**
 * A change of the stored config, written at once (Settings.setGfx, in the app's scope): [f] gets
 * the config as stored when the write runs, so two quick taps never undo each other.
 */
fun AppGraph.editGfx(f: (GfxConfig) -> GfxConfig) = save { setGfx(f(values.value.gfx)) }
