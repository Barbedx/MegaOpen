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
 * (Settings.gfxClass), the heat and the lamps («Як надворі»), resolved for the full screen the
 * way the renderer does ([Resolve]). The governor's level is G3's (GfxController): until it
 * gives one, level 0, i.e. the preset Auto starts from.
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
    val frame by graph.car.frames.collectAsStateWithLifecycle()
    val thermal by rememberThermal()
    val night = frame?.state?.lamps?.let { it.dipped || it.position } ?: false
    val cls = s.gfxClass?.cls ?: GpuClass.UNKNOWN
    val c = s.gfx
    return remember(c, cls, thermal, night, t) {
        GfxNow(
            config = c, cls = cls, measured = s.gfxClass != null, thermal = thermal,
            drawn = Resolve.preset(t.presets, c, cls, thermal),
            params = Resolve.resolve(t.presets, t.scenes, c, cls, Surface.FULL, 0, night, thermal),
            bare = Resolve.resolve(t.presets, t.scenes, c.copy(over = GfxOver()), cls, Surface.FULL, 0, night, thermal),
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

/** The triangles of the model [body] draws (the .glb's JSON chunk, off the main thread); null: unknown. */
@Composable
fun rememberModelInfo(body: String): ModelInfo? {
    val ctx = LocalContext.current
    val tris by produceState<Int?>(TRIS[body], body) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val path = CarModel.load(ctx.assets, body).car
                ctx.assets.open(path).use { GlbTris.count(it) }
            }.getOrNull()
        }?.also { TRIS[body] = it }
    }
    return tris?.let { ModelInfo(it) }
}

private val TRIS = java.util.concurrent.ConcurrentHashMap<String, Int>()

/**
 * A change of the stored config, written at once (Settings.setGfx, in the app's scope): [f] gets
 * the config as stored when the write runs, so two quick taps never undo each other.
 */
fun AppGraph.editGfx(f: (GfxConfig) -> GfxConfig) = save { setGfx(f(values.value.gfx)) }
