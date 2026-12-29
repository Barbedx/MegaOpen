package ua.megaopen.companion.ui.service.pages

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.diag.RenScanHost
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette

/**
 * «Діагностика»: RenScan (`android/renscan`, pyren in TypeScript) from the app's assets in a
 * WebView (docs/design/renscan-in-companion.md). The page reaches the car only through
 * `window.MODiag` ([RenScanHost]); it has no network: every GET of its one origin is an asset,
 * anything else is refused.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun RenScanPage(graph: AppGraph) {
    val io = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    var web by remember { mutableStateOf<WebView?>(null) }
    // How deep the page is in its own screens (1: its home): Android's Back leads back inside it first.
    var depth by remember { mutableIntStateOf(1) }
    BackHandler(enabled = depth > 1) { web?.evaluateJavascript("window.__moBack && window.__moBack()", null) }
    DisposableEffect(Unit) {
        onDispose {
            graph.renscan.scan(false)   // a scan the page did not end does not hold the polls
            io.cancel()
            web?.destroy()
        }
    }
    // The arm and standing are the board's word: asked while the tab is on show.
    LaunchedEffect(Unit) { while (true) { graph.renscan.refresh(); delay(STATUS_MS) } }

    // The page draws with the app's own colours and a driver's sizes (its style.css variables).
    val scheme = MaterialTheme.colorScheme
    val theme = remember(scheme) {
        JSONObject()
            .put("bg", css(scheme.background)).put("card", css(scheme.surface)).put("field", css(scheme.surfaceVariant))
            .put("line", css(scheme.surfaceVariant)).put("edge", css(scheme.surfaceVariant))
            .put("text", css(scheme.onBackground)).put("muted", css(Palette.InkDim)).put("accent", css(scheme.primary))
            .put("ok", css(Palette.Ok)).put("warn", css(Palette.Warn)).put("bad", css(Palette.Bad))
            .put("row", "${Dimens.Row.value.toInt()}px")
            .toString()
    }

    AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
        WebView(c).apply {
            // The page fills its viewport (height: 100%): a WebView left to wrap its content has none.
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            addJavascriptInterface(Bridge(graph.renscan, io, theme, { n -> post { depth = n } }) { code -> post { evaluateJavascript(code, null) } }, "MODiag")
            webViewClient = Assets(c)
            loadUrl("http://$HOST/")
            web = this
        }
    })
}

private fun css(c: Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)

private const val HOST = "renscan.app"
private const val DIR = "renscan"
private const val STATUS_MS = 2_000L

/** The page's files, from assets/renscan; nothing else loads. */
private class Assets(private val ctx: Context) : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse {
        val path = req.url.encodedPath.orEmpty().trimStart('/').ifEmpty { "index.html" }
        if (req.url.host != HOST || req.method != "GET" || ".." in path) return refused()
        return try {
            WebResourceResponse(mime(path), null, 200, "OK", mapOf("Cache-Control" to "no-store"), ctx.assets.open("$DIR/$path"))
        } catch (e: java.io.IOException) {
            WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArray(0).inputStream())
        }
    }

    override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean = req.url.host != HOST

    private fun refused() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArray(0).inputStream())

    private fun mime(path: String) = when (path.substringAfterLast('.', "")) {
        "html" -> "text/html"
        "js" -> "text/javascript"
        "css" -> "text/css"
        "json" -> "application/json"
        else -> "application/octet-stream"
    }
}

/** `window.MODiag` (the contract: `android/renscan/src/transport/companionBridge.ts`). Called on WebView's own thread. */
private class Bridge(
    private val host: RenScanHost, private val io: CoroutineScope, private val theme: String,
    private val onDepth: (Int) -> Unit, private val js: (String) -> Unit,
) {
    private fun answer(id: Int, o: JSONObject) = js("window.__moDiag($id,${JSONObject.quote(o.toString())})")

    @JavascriptInterface fun version(): Int = RenScanHost.VERSION

    @JavascriptInterface
    fun request(id: Int, tx: String, hex: String, timeoutMs: Int) {
        io.launch { answer(id, host.request(tx, hex, timeoutMs)) }
    }

    @JavascriptInterface
    fun lockSigns(id: Int) {
        io.launch { answer(id, host.lockSigns()) }
    }

    @JavascriptInterface
    fun arm(id: Int) {
        io.launch { answer(id, host.arm()) }
    }

    @JavascriptInterface fun status(): String = host.status().toString()
    @JavascriptInterface fun scan(on: Boolean) = host.scan(on)
    @JavascriptInterface fun kick() = host.kick()
    @JavascriptInterface fun loadCar(): String = host.loadCar()
    @JavascriptInterface fun saveCar(json: String) = host.saveCar(json)
    @JavascriptInterface fun loadKept(): String = host.loadKept()
    @JavascriptInterface fun saveKept(json: String): Boolean = host.saveKept(json)
    @JavascriptInterface fun nav(depth: Int) = onDepth(depth)
    @JavascriptInterface fun theme(): String = theme
    @JavascriptInterface fun commands(): Boolean = RenScanHost.COMMANDS
    @JavascriptInterface fun target(): String = host.takeTarget()
    @JavascriptInterface fun watch(json: String): String = host.watch(json).toString()
    @JavascriptInterface fun unwatch(name: String): Boolean = host.unwatch(name)
    @JavascriptInterface fun watched(): String = host.watched()
    @JavascriptInterface fun codes(tx: String, resp: String): String = host.codes(tx, resp)
    @JavascriptInterface fun codesRequest(tx: String): String = host.codesRequest(tx)
    @JavascriptInterface
    fun log(line: String) {
        // Debug builds: the page's log in logcat too (tag MoRenScan), as the bench's MoBench.
        if (BuildConfig.DEBUG) Log.i("MoRenScan", line)
        host.log(line)
    }
}
