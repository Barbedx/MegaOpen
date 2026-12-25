package ua.megaopen.companion.ui.gfx

import org.json.JSONObject
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.Ao
import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.Effect
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Reflect
import ua.megaopen.carview.gfx.Shadows
import ua.megaopen.carview.gfx.Tone
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * «Склад пресета» (docs/design/companion-graphics.md §5): what a frame really turns on, said
 * part by part from the [GfxParams] it draws with, so the grey line under the preset can never
 * differ from the picture. Pure: [describe] gives the parts, [words] (GfxWords.kt) says them.
 */
sealed interface Desc {
    data class Engine(val backend: Backend) : Desc
    /** Render scale in percent; [fsr]: under 100 % with the upscaler. */
    data class Scale(val pct: Int, val fsr: Boolean) : Desc
    data class Fps(val fps: Int) : Desc
    data class Smooth(val aa: Aa) : Desc
    /** [res]: the shadow map, only for [Shadows.HARD] and [Shadows.SOFT]. */
    data class Shade(val shadows: Shadows, val res: Int?) : Desc
    data class Occlusion(val ao: Ao) : Desc
    data class Bloom(val pct: Int) : Desc
    /** The tone mapper and the user's exposure shift (0: none). */
    data class Tonemap(val tone: Tone, val ev: Float) : Desc
    /** The lighting [scene] (a scenes.json id) and its environment cube, px. */
    data class Light(val scene: String, val px: Int) : Desc
    data class Mirror(val reflect: Reflect) : Desc
    /** A surface effect that is on (noise, normal map, roughness map, scattering, caustics, rim). */
    data class Extra(val effect: Effect) : Desc
    data class Triangles(val count: Int) : Desc
    /** The scene draws only while something moves (every scene but one with falling rain). */
    data object Sleeps : Desc
}

/** What [describe] needs of the car model: its triangle count (null: unknown, left out). */
data class ModelInfo(val triangles: Int?)

/**
 * The parts of [p], in the reference's order: engine, resolution, fps, anti-aliasing, shadows,
 * AO, bloom, tone, light, reflections, triangles, sleep. Off things are left out (no AO, no
 * bloom, no reflection), except shadows: «без тіней» is worth saying. A scene that [rains] never sleeps.
 */
fun describe(p: GfxParams, model: ModelInfo?, rains: Boolean = false): List<Desc> = buildList {
    add(Desc.Engine(p.backend))
    val pct = (p.scale * 100).roundToInt()
    add(Desc.Scale(pct, pct < 100))
    add(Desc.Fps(p.fps))
    add(Desc.Smooth(p.aa))
    add(Desc.Shade(p.shadows, if (p.shadows == Shadows.HARD || p.shadows == Shadows.SOFT) p.shadowRes else null))
    if (p.ao != Ao.OFF) add(Desc.Occlusion(p.ao))
    if (p.bloom > 0f) add(Desc.Bloom((p.bloom * 100).roundToInt().coerceAtLeast(1)))
    add(Desc.Tonemap(p.tone, p.ev))
    add(Desc.Light(p.scene, p.ibl.px))
    if (p.reflect != Reflect.OFF) add(Desc.Mirror(p.reflect))
    for (e in SURFACE_EFFECTS) if (e.without(p) != p) add(Desc.Extra(e))
    model?.triangles?.takeIf { it > 0 }?.let { add(Desc.Triangles(it)) }
    if (!rains) add(Desc.Sleeps)
}

/** The effects [describe] says as [Desc.Extra]; the others have parts of their own. */
private val SURFACE_EFFECTS = listOf(Effect.NOISE, Effect.NORMAL, Effect.ROUGH, Effect.SSS, Effect.CAUSTICS, Effect.RIM, Effect.LAMPS, Effect.WORLD)

/** How many keys the user pinned by hand. */
fun pinnedCount(o: GfxOver): Int = o.toJson().length()

/** A count said with thin groups: 148000 → "148 000". */
fun groupThousands(n: Int): String = n.toString().reversed().chunked(3).joinToString(" ").reversed()

/**
 * Triangles of a .glb, from its JSON chunk only (the binary is not read): for every node with a
 * mesh, each triangle primitive's index count / 3 (or its positions / 3 when unindexed). Null:
 * not a glb, or no mesh found.
 */
object GlbTris {
    fun count(input: InputStream): Int? = try {
        val head = ByteArray(20)
        if (input.readNBytesCompat(head) < 20) null else {
            val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            val magic = b.getInt(0)
            val len = b.getInt(12)
            val type = b.getInt(16)
            if (magic != 0x46546C67 || type != 0x4E4F534A || len <= 0 || len > MAX_JSON) null else {
                val json = ByteArray(len)
                if (input.readNBytesCompat(json) < len) null else countJson(JSONObject(String(json, Charsets.UTF_8)))
            }
        }
    } catch (_: Exception) { null }

    /** [count] on a parsed glTF JSON. */
    fun countJson(g: JSONObject): Int? {
        val accessors = g.optJSONArray("accessors") ?: return null
        val meshes = g.optJSONArray("meshes") ?: return null
        val perMesh = IntArray(meshes.length()) { m ->
            val prims = meshes.getJSONObject(m).optJSONArray("primitives") ?: return@IntArray 0
            var t = 0
            for (i in 0 until prims.length()) {
                val pr = prims.getJSONObject(i)
                if (pr.optInt("mode", 4) != 4) continue
                val acc = if (pr.has("indices")) pr.getInt("indices")
                    else pr.optJSONObject("attributes")?.optInt("POSITION", -1) ?: -1
                if (acc in 0 until accessors.length()) t += accessors.getJSONObject(acc).optInt("count") / 3
            }
            t
        }
        val nodes = g.optJSONArray("nodes")
        var total = 0
        if (nodes != null) for (i in 0 until nodes.length()) {
            val m = nodes.getJSONObject(i).optInt("mesh", -1)
            if (m in perMesh.indices) total += perMesh[m]
        }
        if (total == 0) total = perMesh.sum()
        return total.takeIf { it > 0 }
    }

    private const val MAX_JSON = 32 * 1024 * 1024

    private fun InputStream.readNBytesCompat(into: ByteArray): Int {
        var n = 0
        while (n < into.size) {
            val r = read(into, n, into.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }
}
