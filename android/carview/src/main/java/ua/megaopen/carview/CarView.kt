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
 * The 3D car: BoardLauncher's three.js page (assets/carview/web, its author's,
 * with his permission) in a WebView. No data source of its own: the host calls
 * [set] with a [CarState] from whatever it reads; the view turns it into the
 * page's `window.HU.update`. Overlays (icons, figures) are the host's views on top.
 *
 *     val car = CarView(context)
 *     car.set(CarState(speedKmh = 50f, doors = setOf(Door.FL)))
 *     car.paint(Color.rgb(32, 64, 122), Finish.METALLIC)
 *     car.quality = Quality.LOW        // weak head units: the page's lighter model and 20 fps
 *
 * [FilamentCarView] is the same API on Filament (experimental).
 *
 * [cc] = true shows the bought Mégane CC instead (assets/carview/cc: the same `window.HU` calls,
 * its hinges, roof fold and lamps from carview/megane_cc.json, as [FilamentCarView] reads them).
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

    /** The CC page (assets/carview/cc) instead of BoardLauncher's; its .glb must be in the APK ([CarModel.cc]). */
    var cc: Boolean = false
        set(v) { if (v == field) return; field = v; ready = false; web.loadUrl(pageUrl()) }

    private fun pageUrl() = if (cc) "https://$HOST/carview/cc/index.html?ui=0&scene=night" else "https://$HOST/carview/web/index.html"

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
                if (!path.startsWith("carview/web/") && !path.startsWith("carview/cc/") && !path.startsWith("carview/megane_cc.")) return null
                return try {
                    WebResourceResponse(mime(path), if (mime(path).startsWith("text")) "utf-8" else null, context.assets.open(path))
                } catch (e: Exception) {
                    WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), "".byteInputStream())
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                ready = true
                js("window.HU&&HU.setGraphics('${graphicsMode(quality)}')")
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

    override fun lampTint(head: LampTint, position: LampTint) {
        val t = { l: LampTint -> if (l == LampTint.COLD) "cold" else "warm" }
        setLook("megane-lamp-colors", JSONObject().put("low", t(head)).put("fog", t(head)).put("position", t(position)))
    }

    /** The camera home (a double tap on the car does it too). */
    override fun resetView() = js("window.HU&&HU.resetView()")

    /** The page keeps its own camera: back to its home view. */
    override fun lookFrom(yawDeg: Float, pitchDeg: Float, distance: Float) = resetView()

    private fun setLook(key: String, v: JSONObject) {
        val s = JSONObject.quote(v.toString())
        js("(function(){var o=localStorage.getItem('$key');if(o!==$s){localStorage.setItem('$key',$s);location.reload();}})()")
    }

    // --- the page ---

    private fun push() {
        if (!ready) return
        val s = state
        val o = JSONObject()
        o.put("demo", false)
        o.put("speed", s.speedKmh.toDouble())
        // the page's steer: tenths of a degree of the steering wheel
        o.put("steer", (s.steeringDeg * 10f).toDouble())
        o.put("doors", JSONObject().put("FL", Door.FL in s.doors).put("FR", Door.FR in s.doors)
            .put("RL", Door.RL in s.doors).put("RR", Door.RR in s.doors).put("TG", Door.BOOT in s.doors)
            .put("HOOD", Door.HOOD in s.doors))
        // the CC page reads these (BoardLauncher's ignores them): every lamp, the indicators as "on", the roof
        val l = s.lamps
        o.put("lamps", JSONObject().put("position", l.position).put("dipped", l.dipped).put("main", l.main)
            .put("fogFront", l.fogFront).put("fogRear", l.fogRear).put("brake", l.brake).put("reverse", l.reverse)
            .put("left", s.indicatorLeft).put("right", s.indicatorRight).put("hazard", s.hazard))
        s.roofUp?.let { o.put("roofUp", it) }
        o.put("lampMask", lampMask(s, blinkOn))
        o.put("lampKnown", 127)
        js("window.HU&&HU.update($o)")
        blinking = !cc && (s.indicatorLeft || s.indicatorRight || s.hazard)   // the CC page blinks itself
        if (blinking) scheduleBlink()
    }

    // The page shows the indicators as they are given: the blink is ours.
    private var blinkOn = true
    private var blinking = false
    private var blinkPosted = false
    private val blink = Runnable {
        blinkPosted = false
        if (!blinking) { blinkOn = true; return@Runnable }
        blinkOn = !blinkOn
        push()
    }

    private fun scheduleBlink() {
        if (blinkPosted) return
        blinkPosted = true
        main.postDelayed(blink, 330)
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
        main.removeCallbacks(fpsTick); main.removeCallbacks(blink)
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

        /** The page's lampMask: 1 left, 2 right, 4 position, 8 dipped, 16 main, 32 fog, 64 brake. */
        fun lampMask(s: CarState, blinkOn: Boolean): Int {
            var m = 0
            if (blinkOn && (s.indicatorLeft || s.hazard)) m = m or 1
            if (blinkOn && (s.indicatorRight || s.hazard)) m = m or 2
            if (s.lamps.position) m = m or 4
            if (s.lamps.dipped) m = m or 8
            if (s.lamps.main) m = m or 16
            if (s.lamps.fogFront || s.lamps.fogRear) m = m or 32
            if (s.lamps.brake) m = m or 64
            return m
        }
    }
}
