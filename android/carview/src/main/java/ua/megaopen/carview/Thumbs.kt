package ua.megaopen.carview

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.google.android.filament.RenderTarget
import com.google.android.filament.Texture
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.Ibl
import ua.megaopen.carview.gfx.Reflect
import java.io.File
import java.nio.ByteBuffer

/**
 * The compare grid's pictures (docs/design/companion-graphics.md §4): the car drawn off screen
 * into a [RenderTarget], [W] x [H] px, one picture at a time, between [CompareView]'s frames, by
 * the same engine and model (a third [Tile], made while pictures are wanted and freed after, so
 * its IBL is not kept). The camera is the default angle ([Orbit]'s home), whatever the tiles
 * show; the adaptive AA draws its parked SSAA frame, TAA and SSR a few frames so their history
 * settles; the environment is the 256 px cube ([drawn]). The pixels come back through [com.google.android.filament.Renderer.readPixels].
 */
internal class Thumbs(private val assets: AssetManager) {
    private class Job(val p: GfxParams, val done: (Bitmap?) -> Unit)

    private val jobs = ArrayDeque<Job>()
    private var sc: CarScene? = null
    private var changed: (() -> Unit)? = null
    private var tile: Tile? = null
    private var texture: Texture? = null
    private var target: RenderTarget? = null
    private var cur: Job? = null
    private var drawn = 0
    private var since = 0L
    private val main = Handler(Looper.getMainLooper())

    val pending: Int get() = jobs.size + (if (cur != null) 1 else 0)

    fun add(p: GfxParams, done: (Bitmap?) -> Unit) { jobs.addLast(Job(p, done)) }

    fun cancel() { jobs.clear(); cur = null }

    /** The thumbnail view's mirror bit while it shows the floor's reflection. */
    fun mirrorBits(): Int = tile?.mirrorBits() ?: 0

    /** The car's scene is up; [changed] is called when the thumbnail's mirror bit may have changed. */
    fun attach(sc: CarScene, changed: () -> Unit) { this.sc = sc; this.changed = changed }

    /** The scene goes: the picture being drawn waits for the next attach with the rest. */
    fun detach() {
        cur?.let { jobs.addFirst(it) }
        cur = null
        free()
        sc = null
    }

    /** Each loop step: picks the next job, swaps its scene in; true while there is work. */
    fun step(): Boolean {
        val s = sc ?: return false
        if (cur == null) {
            val j = jobs.removeFirstOrNull()
            if (j == null) {
                if (tile != null) { free(); changed?.invoke() }
                return false
            }
            cur = j; drawn = 0; since = SystemClock.elapsedRealtime()
            val p = drawn(j.p)
            val t = tile ?: build(s, p)
            if (t !== tile) tile = t else t.apply(p)
            t.still(true)
            changed?.invoke()
        } else if (tile?.step() == true) {
            tile?.still(true)
            changed?.invoke()
        }
        return true
    }

    /** Within the frame, after the tiles: one more frame of the picture; the last one is read back. */
    fun render() {
        val j = cur ?: return
        val t = tile ?: return
        val s = sc ?: return
        val rt = target ?: return
        // its scene still decoding: wait (a failed decode keeps the old one: drawn after WAIT_MS)
        if ((t.waiting || t.pending) && SystemClock.elapsedRealtime() - since < WAIT_MS) return
        t.render()
        if (++drawn < frames(j.p)) return
        cur = null
        val buf = ByteBuffer.allocateDirect(W * H * 4)
        try {
            s.renderer.readPixels(rt, 0, 0, W, H,
                Texture.PixelBufferDescriptor(buf, Texture.Format.RGBA, Texture.Type.UBYTE, 1, 0, 0, W, main) {
                    val bytes = ByteArray(W * H * 4)
                    buf.rewind(); buf.get(bytes)
                    j.done(runCatching { bitmap(opaque(bytes), W, H) }.getOrNull())
                })
        } catch (e: Throwable) {
            Log.w(TAG, "thumb ${j.p.scene}: ${e.message}")
            j.done(null)
        }
    }

    private fun build(s: CarScene, p: GfxParams): Tile {
        val e = s.engine
        val tex = Texture.Builder().width(W).height(H).levels(1).sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.RGBA8)
            .usage(Texture.Usage.COLOR_ATTACHMENT or Texture.Usage.SAMPLEABLE or Texture.Usage.BLIT_SRC)
            .build(e)
        val rt = RenderTarget.Builder().texture(RenderTarget.AttachmentPoint.COLOR, tex).build(e)
        texture = tex; target = rt
        val t = Tile(s, assets, p, BIT, rt)
        t.place(0, 0, W, H)
        val c = s.model.center
        val eye = Orbit().eye(c)
        t.camera.lookAt(eye[0].toDouble(), eye[1].toDouble(), eye[2].toDouble(), c[0].toDouble(), c[1].toDouble(), c[2].toDouble(), 0.0, 1.0, 0.0)
        Log.i(TAG, "thumbs: off-screen view up (${W}x$H)")
        return t
    }

    private fun free() {
        val s = sc
        tile?.destroy()
        tile = null
        if (s != null) {
            target?.let { s.engine.destroyRenderTarget(it) }
            texture?.let { s.engine.destroyTexture(it) }
        }
        target = null; texture = null
    }

    companion object {
        private const val TAG = "carview"
        /** The picture's size, px (§4: 320 x 200). */
        const val W = 320
        const val H = 200
        /** The thumbnail view's mirror layer bit (A's is [CarScene.MIRROR_BIT], B's [Tiles.BIT_B]). */
        const val BIT = 8
        /** How long a picture waits for its scene's decode before it is drawn with what is there. */
        const val WAIT_MS = 5_000L

        /**
         * What a picture is drawn with: [p] with the 256 px environment, whatever its [GfxParams.ibl]
         * (at 320 x 200 the reflections look the same, and each scene is decoded once, not once
         * per cube size: half the decodes and the smaller cube in memory while pictures are drawn).
         */
        fun drawn(p: GfxParams): GfxParams = p.copy(ibl = Ibl.LOW)

        /** Frames drawn before the read: TAA's history needs its settle frames, SSR the frame before. */
        fun frames(p: GfxParams): Int = when {
            p.aa == Aa.TAA -> 8
            p.reflect == Reflect.SSR -> 3
            else -> 2
        }

        /**
         * readPixels' RGBA from the render target, opaque: the view's alpha is not the picture's.
         * The rows come top row first already (a render target, unlike the swap chain: seen on
         * the emulator's GLES, 2026-12-13), so they are kept as they are.
         */
        fun opaque(src: ByteArray): ByteArray {
            val out = src.copyOf()
            for (i in 3 until out.size step 4) out[i] = 0xFF.toByte()
            return out
        }

        private fun bitmap(rgba: ByteArray, w: Int, h: Int): Bitmap =
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(ByteBuffer.wrap(rgba)) }
    }
}

/**
 * The compare grid's pictures on disk: `cacheDir/gfx-thumbs/<install>/<key>.png`, the key from
 * what the picture shows (the body, its colour, finish and rims, the params, scene included).
 * A new install (new assets, new presets) starts an empty folder and drops the old ones. Disk
 * work: call it off the main thread.
 */
class ThumbCache(val dir: File) {
    fun file(key: String) = File(dir, "$key.png")

    fun get(key: String): Bitmap? = file(key).takeIf { it.isFile }?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() }

    fun put(key: String, b: Bitmap) {
        dir.mkdirs()
        val tmp = File(dir, "$key.tmp")
        runCatching {
            tmp.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (!tmp.renameTo(file(key))) tmp.delete()
        }.onFailure { tmp.delete() }
    }

    companion object {
        const val DIR = "gfx-thumbs"

        /** The picture's key: the body, paint, finish and rims (ARGB), and the params (a hash of their JSON). */
        fun key(body: String, paint: Int, finish: String, rims: Int, p: GfxParams): String {
            val safe = Regex("[^a-z0-9]")
            return listOf(body.lowercase().replace(safe, ""), hex(paint), finish.lowercase().replace(safe, ""), hex(rims),
                p.scene.replace(safe, ""), hex(p.toJson().toString().hashCode())).joinToString("_")
        }

        private fun hex(v: Int) = String.format(java.util.Locale.US, "%08x", v)

        /** This install's folder under [Context.getCacheDir]; the other installs' folders are deleted. */
        fun open(context: Context): ThumbCache {
            val root = File(context.cacheDir, DIR)
            val stamp = runCatching { File(context.applicationInfo.sourceDir).lastModified() }.getOrDefault(0L)   // the installed APK
            val name = java.lang.Long.toHexString(stamp)
            root.listFiles()?.filter { it.name != name }?.forEach { it.deleteRecursively() }
            return ThumbCache(File(root, name))
        }
    }
}
