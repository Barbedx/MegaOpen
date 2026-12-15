package ua.megaopen.companion.route

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import ua.megaopen.companion.service.AlertWindow
import ua.megaopen.companion.settings.Settings
import java.net.HttpURLConnection
import java.net.URL

/**
 * «Маршрут з телефону» (docs/design/share-route.md): a link shared on the owner's iPhone comes
 * through an ntfy topic ([NtfyInbox]) and opens in the chosen navigation app, no tap.
 *
 * [run] lives in CompanionService (the foreground service: DUDU kills background processes, so
 * nothing listens anywhere else); it listens while Settings `routeOn` is on and the topic is
 * valid, reconnects with a backoff ([Ntfy.backoffMs]) and at once when a network comes back.
 * Each message: fresh and not seen before ([Ntfy.fresh], the last ids kept), read
 * ([RouteLink.read], a short link resolved off the main thread), opened ([open]), and the
 * outcome kept as [last] (SharedPreferences `share_route`, so the page shows it after a restart).
 * The board's log gets one short `route:` line per step ([say]); logcat tag MegaOpen gets the same.
 * The topic is never logged: anyone who has it can send this head unit somewhere.
 */
class ShareRoute(private val ctx: Context, private val settings: Settings, private val say: (String) -> Unit) {
    /** The stream's state, for the page. */
    sealed interface Link {
        data object Off : Link
        data object Connecting : Link
        data object Listening : Link
        /** Lost; the next try at [at] (ms, wall clock), [why] the error. */
        data class Waiting(val at: Long, val why: String) : Link
    }

    /** What became of a message. */
    enum class Outcome { Opened, NotUnderstood, NoApp }

    /**
     * The last message: when ([at], ms), what came ([what]: the destination, or the reason it was
     * not understood), the [outcome] and its [detail] (the activity that took it, the host).
     */
    data class Last(val at: Long, val source: String, val what: String, val outcome: Outcome, val detail: String)

    private val prefs = ctx.applicationContext.getSharedPreferences("share_route", Context.MODE_PRIVATE)
    private val _link = MutableStateFlow<Link>(Link.Off)
    val link: StateFlow<Link> = _link
    private val _last = MutableStateFlow(loadLast())
    val last: StateFlow<Last?> = _last
    private val seen = ArrayDeque((prefs.getString(SEEN, "") ?: "").split(',').filter { it.isNotEmpty() })
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Listen while the setting says so. Cancelled with the service. */
    suspend fun run() {
        settings.values.map { s -> if (s.loaded && s.routeOn && Ntfy.valid(s.routeTopic)) s.routeTopic else null }
            .distinctUntilChanged()
            .collectLatest { topic ->
                if (topic == null) { _link.value = Link.Off; return@collectLatest }
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { wake.trySend(Unit) }
                }
                try { cm?.registerDefaultNetworkCallback(cb) } catch (_: Exception) {}
                try {
                    listen(NtfyInbox(topic))
                } finally {
                    try { cm?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
                    _link.value = Link.Off
                }
            }
    }

    private suspend fun listen(inbox: RouteInbox) {
        var fails = 0
        var first = true
        var lost = false   // the board's log hears the first loss of a streak and the recovery, not every retry
        while (true) {
            _link.value = Link.Connecting
            val why = try {
                inbox.listen(opened = {
                    _link.value = Link.Listening
                    fails = 0
                    if (first) line("route: listening on ntfy", board = true)
                    else if (lost) line("route: listening again", board = true)
                    first = false
                    lost = false
                }) { m -> handle(m) }
                "closed"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // switched off: the cancel closes the socket and the read fails first; not a loss
                currentCoroutineContext().ensureActive()
                e.javaClass.simpleName + (e.message?.let { ": " + it.take(60) } ?: "")
            }
            fails++
            val wait = Ntfy.backoffMs(fails)
            _link.value = Link.Waiting(System.currentTimeMillis() + wait, why)
            line("route: stream lost ($why), again in ${wait / 1000} s", board = !lost)
            lost = true
            wake.tryReceive()   // a network callback from before the loss is not news
            withTimeoutOrNull(wait) { wake.receive() }
        }
    }

    /** One message: fresh and new → read → opened. Off the main thread (the stream's). */
    private suspend fun handle(m: Incoming) {
        val now = System.currentTimeMillis() / 1000
        if (!Ntfy.fresh(m.time, now)) { line("route: old message (${now - m.time} s) skipped", board = true); return }
        synchronized(seen) {
            if (m.id.isNotEmpty() && m.id in seen) return
            seen.addLast(m.id); while (seen.size > 20) seen.removeFirst()
            prefs.edit().putString(SEEN, seen.joinToString(",")).apply()
        }
        when (val r = RouteLink.read(m.text, HttpResolver)) {
            is Parsed.Ok -> {
                val d = r.dest
                line("route: ${d.source.id} ${d.text().take(80)}", board = true)
                val choice = NavApp.of(settings.values.value.routeApp)
                val took = withContext(Dispatchers.Main) { open(ctx, d, choice) }
                if (took == null) {
                    line("route: no navigation app took it", board = true)
                    keep(Last(System.currentTimeMillis(), d.source.id, d.text(), Outcome.NoApp, ""))
                } else {
                    val bal = if (Build.VERSION.SDK_INT < 29) "" else if (AlertWindow.allowed(ctx)) " (overlay ok)" else " (no overlay: Android may block it)"
                    line("route: opened ${took.first.key} -> ${took.second}$bal", board = true)
                    keep(Last(System.currentTimeMillis(), d.source.id, d.text(), Outcome.Opened, took.second))
                }
            }
            is Parsed.Unknown -> {
                line("route: not understood (${r.why.id}) ${r.detail}".trim(), board = true)
                Log.i(TAG, "route: the message was: ${m.text.take(200)}")
                keep(Last(System.currentTimeMillis(), "", r.why.id, Outcome.NotUnderstood, r.detail))
            }
            is Parsed.Short -> {}   // read() never ends on a short link
        }
    }

    private fun line(s: String, board: Boolean) {
        Log.i(TAG, s)
        if (board) say(s)
    }

    private fun keep(l: Last) {
        _last.value = l
        prefs.edit().putString(LAST, JSONObject().put("at", l.at).put("source", l.source).put("what", l.what)
            .put("outcome", l.outcome.name).put("detail", l.detail).toString()).apply()
    }

    private fun loadLast(): Last? = try {
        prefs.getString(LAST, null)?.let { s ->
            val o = JSONObject(s)
            Last(o.getLong("at"), o.optString("source"), o.optString("what"), Outcome.valueOf(o.getString("outcome")), o.optString("detail"))
        }
    } catch (_: Exception) { null }

    companion object {
        private const val TAG = "MegaOpen"
        private const val LAST = "last"
        private const val SEEN = "seen"

        /** The navigation apps of [NavLaunch.KNOWN] this head unit has. */
        fun installed(ctx: Context): Set<String> = NavLaunch.KNOWN.filter { p ->
            try { ctx.packageManager.getPackageInfo(p, 0); true } catch (_: PackageManager.NameNotFoundException) { false }
        }.toSet()

        /**
         * [d] opened by the first of [NavLaunch.plan] some activity takes: (the app tried, the
         * activity as `package/class`), or null when none does. From the service, a background start:
         * Android 10+ lets it through because the app holds SYSTEM_ALERT_WINDOW (the overlay the door
         * window needs) — docs/design/share-route.md §3. A `geo:` with several takers would bring up
         * the chooser (a tap): the first taker that is not com.syu's NaviFilter is named instead.
         */
        fun open(ctx: Context, d: Destination, choice: NavApp): Pair<NavApp, String>? {
            val pm = ctx.packageManager
            val have = installed(ctx)
            for (a in NavLaunch.skipped(choice, have)) Log.i(TAG, "route: ${a.key} skipped (${a.pkg} not installed)")
            for (spec in NavLaunch.plan(choice, have, d)) {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(spec.uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                spec.pkg?.let { i.setPackage(it) }
                if (spec.pkg == null) {
                    val all = pm.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo }
                    Log.i(TAG, "route: ${spec.uri} takers: ${all.joinToString { it.packageName + "/" + it.name }.ifEmpty { "none" }}")
                    val pick = all.firstOrNull { !it.packageName.startsWith("com.syu") } ?: all.firstOrNull()
                    if (pick == null) continue
                    if (all.size > 1) i.setClassName(pick.packageName, pick.name)
                }
                val ri = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)
                if (ri == null) { Log.i(TAG, "route: nobody takes ${spec.uri} (${spec.pkg ?: "any"})"); continue }
                val who = ri.activityInfo.packageName + "/" + ri.activityInfo.name
                try {
                    ctx.startActivity(i)
                    Log.i(TAG, "route: started ${spec.uri} -> $who")
                    return spec.app to who
                } catch (e: ActivityNotFoundException) {
                    Log.w(TAG, "route: $who refused: $e")
                } catch (e: SecurityException) {
                    Log.w(TAG, "route: $who refused: $e")
                }
            }
            return null
        }
    }
}

/**
 * A short link's redirect (maps.app.goo.gl, goo.gl/maps, maps.apple/p): one GET that does not
 * follow, its Location made absolute; 5 s to connect, 5 s to answer. Blocking: called on the stream's IO thread.
 */
object HttpResolver : Resolver {
    override fun location(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 5_000
            c.readTimeout = 5_000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) MegaOpen-Companion")
            if (c.responseCode !in 300..399) null
            else c.getHeaderField("Location")?.let { URL(URL(url), it).toString() }
        } finally {
            c.disconnect()
        }
    }
}
