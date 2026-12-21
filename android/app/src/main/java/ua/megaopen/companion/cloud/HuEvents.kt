package ua.megaopen.companion.cloud

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.board.DeviceInfo
import ua.megaopen.companion.link.Mo
import ua.megaopen.companion.link.MoUp
import ua.megaopen.companion.link.UsbLink
import ua.megaopen.companion.link.UsbSeen
import kotlinx.coroutines.flow.Flow

/**
 * What goes into the app's own log ([HuLog]) besides the lines the app says anyway: the start
 * (this app, this head unit, «Хмара»'s state), every USB device that comes or goes, the USB
 * link's steps, the way to the board, each board's HELLO, the network, and why the cloud waits.
 * The formatting is pure ([Companion]); [start] wires it to Android and the app's flows.
 */
object HuEvents {
    /** This head unit's folder: kept once made ("hu-id" in «Хмара»'s notes), from ANDROID_ID. */
    @SuppressLint("HardwareIds")
    fun device(ctx: Context, cloud: Cloud): String {
        cloud.note(NOTE_ID).takeIf { it.startsWith("hu-") }?.let { return it }
        val id = try { Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) } catch (_: Exception) { null }
        val d = HuLog.deviceOf(id?.takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString())
        cloud.setNote(NOTE_ID, d)
        return d
    }

    fun start(ctx: Context, scope: CoroutineScope, log: HuLog, cloud: Cloud, outbox: Outbox, usbSeen: UsbSeen,
              usb: UsbLink, connection: BoardConnection, mo: Flow<MoUp?>) {
        val say = log::line
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> log.crash(t.name, e); prev?.uncaughtException(t, e) }
        val pm = ctx.packageManager
        val me = try { pm.getPackageInfo(ctx.packageName, 0) } catch (_: Exception) { null }
        say(startLine(BuildConfig.VERSION_NAME, me?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 0L,
            BuildConfig.DEBUG, log.device, log.run))
        scope.launch(Dispatchers.IO) { DeviceInfo.lines(ctx).forEach(say) }
        // why the run before ended (21.12 19:30:25: a second start 76 s after the first, no crash line)
        lastExit(ctx)?.let(say)
        say(cloudLine(cloud.config))
        log.flushSoon()

        val repeats = Repeats()
        val waits = Waits()            // this start's own: nothing carried over from an earlier one
        usbSeen.onEvent = { e ->
            say(usbLine(e, e.came && usbSeen.permitted(e.dev.key)))
            log.flushSoon()
        }
        usb.say = { l -> say(l); log.flushSoon() }
        scope.launch {
            usb.state.collect { s -> linkLine(s).let { if (repeats.fresh(it, System.currentTimeMillis())) say(it) } }
        }
        scope.launch {
            connection.state.map(::connLine).distinctUntilChanged().collect { l ->
                if (repeats.fresh(l, System.currentTimeMillis())) say(l)
            }
        }
        scope.launch {
            mo.distinctUntilChanged { a, b -> a?.session === b?.session }.collect { up ->
                if (up != null) { say(helloLine(up.hello)); log.flushSoon() }
            }
        }
        scope.launch {
            cloud.state.map { st -> st.cats.mapValues { (_, c) -> waitText(c) } }.distinctUntilChanged()
                .collect { now -> waits.next(now).forEach(say) }
        }
        scope.launch { cloud.state.map { it.config }.distinctUntilChanged().drop(1).collect { say(cloudLine(it)) } }
        watchNet(ctx, say) { outbox.kick(); log.flushSoon() }
    }

    private fun watchNet(ctx: Context, say: (String) -> Unit, up: () -> Unit) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return say("net: no ConnectivityManager")
        var last = ""
        fun tell(l: String, online: Boolean) {
            synchronized(this) { if (l == last) return; last = l }
            say(l)
            if (online) up()
        }
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
                    val t = buildList {
                        if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("wifi")
                        if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("cellular")
                        if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("ethernet")
                        if (c.hasTransport(NetworkCapabilities.TRANSPORT_USB)) add("usb")
                        if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("vpn")
                    }
                    val ok = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    tell(netLine(t, c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET), ok), ok)
                }
                override fun onLost(n: Network) = tell(netLine(emptyList(), false, false), false)
            })
        } catch (e: Exception) {
            say("net: cannot watch the network: ${e.javaClass.simpleName}")
        }
    }

    // ---- the lines (pure) -------------------------------------------------------------------

    const val NOTE_ID = "hu-id"

    /** The system's word on how this app's last process ended (Android 11+), or null. */
    fun lastExit(ctx: Context): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        return try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val e = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 1).firstOrNull() ?: return null
            exitLine(e.timestamp, e.reason, e.status, e.importance, e.pss, e.description)
        } catch (e: Exception) { null }
    }

    /** One line for [lastExit]. Pure. [reason] ApplicationExitInfo.REASON_*. */
    fun exitLine(at: Long, reason: Int, status: Int, importance: Int, pssKb: Long, description: String?): String {
        val why = EXIT_REASONS.getOrElse(reason) { "reason $reason" }
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(at))
        return "app: the run before ended $stamp: $why, status $status, importance $importance, memory ${pssKb / 1024} MB" +
            (description?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
    }

    /** ApplicationExitInfo.REASON_* 0..14 in words. */
    val EXIT_REASONS = listOf("unknown", "exit itself", "a signal", "low memory (killed by the system)", "a crash", "a native crash",
        "not responding (ANR)", "initialisation failure", "a permission changed", "excessive resource use", "the user asked",
        "the user stopped it", "a dependency died", "other", "frozen")

    fun startLine(version: String, code: Long, debug: Boolean, device: String, run: String) =
        "companion $version (code $code${if (debug) ", debug" else ""}) started: log $device/$run, " +
            "Android ${Build.VERSION.RELEASE} sdk ${Build.VERSION.SDK_INT}"

    /** «Хмара» as it is: the repository, whether a token is there (never the token), the switches. */
    fun cloudLine(c: Cloud.Config) =
        "cloud: repo ${c.repo}, " + (if (c.hasToken) "a token is set" else "NO TOKEN (nothing reaches GitHub until one is entered in «Хмара»)") +
            ", on: " + c.on.joinToString(" ") { it.id } + ", board folder " + c.device.ifEmpty { "none met yet" }

    fun usbLine(e: UsbSeen.Event, permitted: Boolean): String {
        val d = e.dev
        val what = when {
            d.ours -> ", the board"
            d.rom -> ", an ESP32-S3 on its ROM USB (the firmware's own USB did not come up)"
            else -> ""
        }
        return "usb: ${if (e.came) "came" else "went"} ${d.id} \"${d.name}\" classes ${d.classText.ifEmpty { "-" }} at ${d.key}$what" +
            if (e.came) ", permission ${if (permitted) "yes" else "no"}" else ""
    }

    fun linkLine(s: UsbLink.State): String = "usb link: " + when (s) {
        UsbLink.State.Unplugged -> "no board on USB"
        UsbLink.State.NoPermission -> "Android did not give the permission for the board"
        UsbLink.State.Connecting -> "connecting"
        is UsbLink.State.Up -> "up, HELLO ${s.hello.optString("name")} fw ${s.hello.optString("fw")} image ${s.hello.optString("image")}"
        is UsbLink.State.Failed -> "failed: ${s.why}"
    }

    fun connLine(s: BoardConnection.State): String = "board: " + when (s) {
        BoardConnection.State.Starting -> "starting"
        is BoardConnection.State.Usb -> "on USB, ${s.name} fw ${s.fw}"
        BoardConnection.State.Waiting -> "waiting (no board on USB, or it does not answer yet)"
    }

    fun helloLine(h: Mo.Hello) =
        "board HELLO: ${h.name} fw ${h.fw}${if (h.tag.isNotEmpty()) " (${h.tag})" else ""} build ${h.build}, image ${h.image}" +
            (if (h.recovery) " why ${h.why}, main valid ${h.mainValid}" else "") +
            ", boot ${h.boot}, reset ${h.reset}, crashes ${h.crashes}, proto ${h.proto}"

    fun netLine(transports: List<String>, internet: Boolean, validated: Boolean) =
        if (transports.isEmpty() && !internet) "net: none"
        else "net: ${transports.joinToString("+").ifEmpty { "other" }}" +
            (if (validated) ", internet works" else if (internet) ", internet not validated" else ", no internet")

    /** A category's wait as one word with its code, "" when it is not waiting. */
    fun waitText(c: Cloud.CatState): String =
        c.why?.let { w -> "$w" + (if (c.code != 0) " ${c.code}" else "") + (if (c.text.isNotEmpty()) " ${c.text}" else "") } ?: ""

    /** The categories whose wait changed since the last [next]: "cloud: logs waits: NoToken" / "cloud: logs sends again". One per [start]. */
    class Waits {
        private var last: Map<Cloud.Cat, String> = emptyMap()
        @Synchronized
        fun next(now: Map<Cloud.Cat, String>): List<String> {
            val out = changes(last, now)
            last = now
            return out
        }
    }

    fun changes(before: Map<Cloud.Cat, String>, now: Map<Cloud.Cat, String>): List<String> =
        Cloud.Cat.entries.mapNotNull { c ->
            val a = before[c].orEmpty()
            val b = now[c].orEmpty()
            when {
                a == b -> null
                b.isEmpty() -> "cloud: ${c.id} sends again"
                else -> "cloud: ${c.id} waits: $b"
            }
        }

    /** The same line again within [windowMs] is not said again (a link retrying every few seconds). */
    class Repeats(private val windowMs: Long = 60_000L) {
        private val at = HashMap<String, Long>()
        @Synchronized
        fun fresh(line: String, nowMs: Long): Boolean {
            val t = at[line]
            if (t != null && nowMs - t < windowMs) return false
            at[line] = nowMs
            if (at.size > 64) at.entries.removeAll { nowMs - it.value >= windowMs }
            return true
        }
    }
}
