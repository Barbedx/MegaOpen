package ua.megaopen.companion.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import ua.megaopen.companion.BuildConfig
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The app updates itself from the same GitHub releases as the board. Android
 * asks the owner to confirm each install (InstallReceiver starts that
 * screen); no root, no silent update.
 */
class Updater(private val ctx: Context) {
    private val api = "https://api.github.com/repos/${BuildConfig.RELEASES_REPO}"

    /** What the board runs: [tag] "" when unknown (its recovery image: any release is newer). */
    class BoardIs(val tag: String, val env: String)

    companion object {
        /** The one build 2.0 has (megaopen-2.0.md: t2can only); the HELLO does not name it. */
        const val ENV = "t2can"

        /**
         * The board as its HELLO says: main on its release `tag` (an rc's `fw` is its final's
         * version, so "v<fw>" would read rc1 as the final and never offer rc2), "v<fw>" for a local
         * build (no tag), or the recovery image.
         */
        fun boardIs(h: ua.megaopen.companion.link.Mo.Hello): BoardIs = BoardIs(when {
            h.recovery -> ""
            Releases.order(h.tag) != null -> h.tag
            Releases.order(h.fw) != null -> "v" + h.fw
            else -> ""
        }, ENV)
    }

    /**
     * One look at GitHub for both: the newest release (an rc with [pre]) and
     * what of it is newer than this app ([appMine]) and the board ([board],
     * null when none is connected). The board's image is the one for the
     * build it names itself (/api/fw `env`), as its own GitHub update does.
     */
    suspend fun plan(pre: Boolean, appMine: List<Int>?, board: BoardIs?): Releases.Plan? = withContext(Dispatchers.IO) {
        Releases.plan(JSONArray(text("$api/releases?per_page=10")), pre, appMine, board?.env ?: "", board?.tag)
    }

    /**
     * Download, check against SHA256SUMS, hand to the system installer.
     * [progress] gets 0..100. Returns when the system has taken it.
     */
    suspend fun install(r: Releases.Release, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        val f = fetch(r.apkUrl, r.apkName, r.sumsUrl, progress)

        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            f.inputStream().use { inp ->
                s.openWrite("apk", 0, f.length()).use { out ->
                    inp.copyTo(out)
                    s.fsync(out)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val done = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags)
            s.commit(done.intentSender)
        }
        f.delete()
    }

    /**
     * The board's image, downloaded and checked against SHA256SUMS. The board
     * in a car has too little memory left for the TLS download (docs/BACKLOG.md,
     * 2026-11-25); this device has plenty, and hands the file over the link.
     * [progress] gets 0..100.
     */
    suspend fun firmwareBytes(f: Releases.Firmware, progress: (Int) -> Unit): ByteArray = withContext(Dispatchers.IO) {
        val file = fetch(f.url, f.name, f.sumsUrl, progress)
        try { file.readBytes() } finally { file.delete() }
    }

    /** Download [name] into the cache and check it against the release's SHA256SUMS. */
    private fun fetch(url: String, name: String, sums: String?, progress: (Int) -> Unit): File {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, name)
        val md = MessageDigest.getInstance("SHA-256")
        val c = open(url, "application/octet-stream")
        try {
            val total = c.contentLengthLong
            var got = 0L
            c.inputStream.use { inp ->
                f.outputStream().use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        got += n
                        if (total > 0) progress((got * 100 / total).toInt())
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        val have = md.digest().joinToString("") { "%02x".format(it) }
        val sumsUrl = sums ?: throw IOException("no SHA256SUMS in the release")
        val want = Releases.sumFor(text(sumsUrl), name) ?: throw IOException("SHA256SUMS has no line for $name")
        if (want != have) {
            f.delete()
            throw IOException("SHA-256 does not match")
        }
        return f
    }

    private fun open(url: String, accept: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "MegaOpen-Companion/" + BuildConfig.VERSION_NAME)
        c.setRequestProperty("Accept", accept)
        c.instanceFollowRedirects = true
        if (c.responseCode !in 200..299) {
            val code = c.responseCode
            c.disconnect()
            throw IOException("GitHub said $code")
        }
        return c
    }

    private fun text(url: String): String {
        val c = open(url, "application/vnd.github+json")
        try {
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
