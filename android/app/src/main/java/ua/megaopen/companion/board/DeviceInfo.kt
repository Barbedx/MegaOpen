package ua.megaopen.companion.board

import android.content.Context
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import ua.megaopen.companion.BuildConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What this head unit is, told to the board once per connection through
 * [BoardLog] (one `[app]` line each): which firmware the head unit runs
 * decides how it reads the canbox protocol (docs/hu-decoder.md is one build's
 * decoder). A board from before 1.12.9 answers 404; nothing is lost.
 */
object DeviceInfo {
    /** The head unit's own apps: the launcher, the canbox decoder, its screens, the 360 camera. */
    val PACKAGES = listOf("com.dudu.autoui", "com.syu.ms", "com.syu.canbus", "com.syu.fourcamera2")

    fun device(displayW: Int, displayH: Int): String {
        val built = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(Build.TIME))
        return "tablet: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), Android ${Build.VERSION.RELEASE} sdk ${Build.VERSION.SDK_INT}, " +
            "build ${Build.DISPLAY} of $built, screen ${displayW}x$displayH, companion ${BuildConfig.VERSION_NAME}"
    }

    fun apps(versions: List<Pair<String, String?>>): String =
        "tablet apps: " + versions.joinToString(", ") { (p, v) -> "$p ${v ?: "absent"}" }

    fun lines(ctx: Context): List<String> {
        val dm = ctx.resources.displayMetrics
        val pm = ctx.packageManager
        val versions = PACKAGES.map { p ->
            p to try {
                val i = pm.getPackageInfo(p, 0)
                "${i.versionName} (${PackageInfoCompat.getLongVersionCode(i)})"
            } catch (e: Exception) {
                null
            }
        }
        return listOf(device(dm.widthPixels, dm.heightPixels), apps(versions), "tablet fingerprint: ${Build.FINGERPRINT}")
    }
}
