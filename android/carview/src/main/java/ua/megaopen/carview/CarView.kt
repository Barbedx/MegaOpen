package ua.megaopen.carview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import org.json.JSONObject

/**
 * The 3D car in a WebView: the page assets/carview/view (three.js), drawing the same [CarModel]
 * (carview/models.json, the same .glb files) from the same [CarState] as [FilamentCarView]; only
 * the drawing differs. No data source of its own: the host calls [set]; the view sends the state
 * to the page's `window.HU.update`. Overlays (icons, figures) are the host's views on top.
 *
 *     val car = CarView(context)
 *     car.set(CarState(speedKmh = 50f, doors = setOf(Door.FL)))
 *     car.paint(Color.rgb(32, 64, 122), Finish.METALLIC)
 *     car.quality = Quality.LOW        // weak head units: no shadows or bloom, pixel ratio 1
 */
@SuppressLint("SetJavaScriptEnabled")
class CarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs), CarDisplay {

    override val view: android.view.View get() = this


    override var quality: Quality = Quality.MID
        set(v) { field = v; js("window.HU&&HU.setGraphics('${graphicsMode(v)}')") }

    /** Frames drawn in the last second, each second while the view is shown. */
    override var onFps: ((Int) -> Unit)? = null

    /** Called with a message when the page cannot run (no WebGL, a script error). */
    override var onError: ((String) -> Unit)? = null

    override var model: CarModel = CarModel.load(context.assets, "estate", webView = true)
        set(v) {
            // a Filament-only body (the paid CC: its licence forbids WebGL) is shown by its fallback here
            val m = if (v.filamentOnly) CarModel.load(context.assets, v.id, webView = true) else v
            if (m.id == field.id) return
            field = m; ready = false; web.loadUrl(pageUrl())
        }

    private fun pageUrl() = "https://$HOST/carview/view/index.html?ui=0&scene=night&body=${model.id}"

    private val web = WebView(context)
    private val main = Handler(Looper.getMainLooper())
    private var ready = false
    private var state = CarState()
    private var lastFrames = -1L

    init {
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = true
        web.setBackgroundColor(Color.BLACK)
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                if (req.url.host != HOST) return null
                val path = req.url.path.orEmpty().trimStart('/')
                if (!path.startsWith("carview/")) return null
                // the page never gets a Filament-only body's file, whatever it asks for
                if (path.substringAfterLast('/') in CarModel.filamentOnlyFiles(context.assets))
                    return WebResourceResponse("text/plain", "utf-8", 403, "Filament only", emptyMap(), "".byteInputStream())
                return try {
                    WebResourceResponse(mime(path), if (mime(path).startsWith("text")) "utf-8" else null, context.assets.open(path))
                } catch (e: Exception) {
                    WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), "".byteInputStream())
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                ready = true
                js("window.HU&&HU.setGraphics('${graphicsMode(quality)}')")
                plate?.let { plate(it) }
                road(roadId)
                push()
            }

            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest) = true
        }
        addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        web.loadUrl(pageUrl())
    }

    /** The car's news. Cheap: call it as often as the source gives data. */
    override fun set(s: CarState) {
        if (s == state) return
        state = s
        push()
    }

    /** Body colour and finish, wheels (by brightness: silver, graphite, black). Reloads the page's look. */
    override fun paint(color: Int, finish: Finish, rims: Int) {
        val rim = Color.red(rims) + Color.green(rims) + Color.blue(rims)
        val look = JSONObject()
            .put("hex", String.format("#%06x", color and 0xFFFFFF))
            .put("name", "")
            .put("fin", finish.name.lowercase())
            .put("rim", when { rim > 450 -> "silver"; rim > 150 -> "graphite"; else -> "black" })
        setLook("megane-look", look)
    }

    private var roadId: String? = null

    override fun road(style: String?) {
        roadId = style
        js("window.HU&&HU.road&&HU.road(${org.json.JSONObject.quote(style ?: "")})")
    }

    override fun plate(p: Plate) {
        val o = JSONObject().put("text", p.text).put("country", p.country)
        js("window.HU&&HU.plate&&HU.plate($o)")
        plate = p
    }
    private var plate: Plate? = null

    override fun lampTint(head: LampTint, position: LampTint) {
        val t = { l: LampTint -> if (l == LampTint.COLD) "cold" else "warm" }
        setLook("megane-lamp-colors", JSONObject().put("low", t(head)).put("fog", t(head)).put("position", t(position)))
    }

    /** The camera home (a double tap on the car does it too). */
    override fun resetView() = js("window.HU&&HU.resetView()")

    override fun lookFrom(yawDeg: Float, pitchDeg: Float, distance: Float) = js("window.HU&&HU.lookFrom($yawDeg,$pitchDeg,$distance)")

    private fun setLook(key: String, v: JSONObject) {
        val s = JSONObject.quote(v.toString())
        js("(function(){var o=localStorage.getItem('$key');if(o!==$s){localStorage.setItem('$key',$s);location.reload();}})()")
    }

    // --- the page ---

    private fun push() {
        if (!ready) return
        js("window.HU&&HU.update(${stateJson(state)})")
    }

    private val fpsTick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            if (ready) web.evaluateJavascript("window.HU?JSON.stringify(HU.stats()):''") { r ->
                // r is a JSON string literal holding the stats object
                val frames = try { JSONObject(org.json.JSONArray("[$r]").getString(0)).optLong("frames", -1) } catch (e: Exception) { -1L }
                if (frames >= 0 && lastFrames >= 0) onFps?.invoke((frames - lastFrames).toInt().coerceAtLeast(0))
                lastFrames = frames
            }
            main.postDelayed(this, 1000)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        main.post(fpsTick)
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacks(fpsTick)
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        js("window.HU&&HU.setActive(${visibility == VISIBLE})")
        if (visibility == VISIBLE) web.onResume() else web.onPause()
    }

    /** Frees the WebView; the view is not usable after it. */
    fun destroy() { web.destroy() }

    private fun js(code: String) { if (ready) web.evaluateJavascript(code, null) }

    companion object {
        private const val HOST = "appassets.carview"

        internal fun graphicsMode(q: Quality) = when (q) {
            Quality.LOW -> "eco"; Quality.MID -> "standard"; Quality.HIGH -> "high"
        }

        internal fun mime(path: String) = when (path.substringAfterLast('.')) {
            "html" -> "text/html"; "js" -> "text/javascript"; "glb" -> "model/gltf-binary"
            "png" -> "image/png"; "json" -> "application/json"; else -> "application/octet-stream"
        }

        /** The state as the page reads it (carview/view: HU.update): indicators as "on", the page blinks them. */
        fun stateJson(s: CarState): JSONObject {
            val l = s.lamps
            return JSONObject()
                .put("speed", s.speedKmh.toDouble()).put("steer", s.steeringDeg.toDouble())
                .put("doors", JSONObject().apply { for (d in Door.entries) put(d.name, d in s.doors) })
                .put("lamps", JSONObject().put("position", l.position).put("dipped", l.dipped).put("main", l.main)
                    .put("fogFront", l.fogFront).put("fogRear", l.fogRear).put("brake", l.brake).put("reverse", l.reverse)
                    .put("left", s.indicatorLeft).put("right", s.indicatorRight).put("hazard", s.hazard))
                .apply { s.roofUp?.let { put("roofUp", it) } }
                .put("windows", JSONObject().apply { for ((w, down) in s.windows) put(w.name, down) })
        }
    }
}
