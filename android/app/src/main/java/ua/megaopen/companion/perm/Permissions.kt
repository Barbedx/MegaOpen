package ua.megaopen.companion.perm

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.annotation.StringRes
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ua.megaopen.companion.R
import ua.megaopen.companion.media.MediaListener
import ua.megaopen.companion.service.AlertWindow
import ua.megaopen.companion.service.CompanionService

/**
 * Every Android permission the app needs, in one place (architecture §4.6): whether it is
 * granted ([status]) and how to ask for it ([runtime] or [open]). Settings › Permissions is
 * the only screen with the buttons (through [rememberPermissionRequest]); everything else
 * links to `settings/permissions`.
 *
 * [status] is read again by [refresh]: MainActivity calls it in onResume (back from a
 * system screen), [rememberPermissionRequest] after a runtime answer.
 */
class Permissions(private val app: Application) {
    /** The seven, in the page's order. [title]: its name; [why]: what it is for, one line. */
    enum class Kind(@StringRes val title: Int, @StringRes val why: Int) {
        /** The service's notification and the alerts' (Android 13+ asks at run time). */
        Notifications(R.string.perm_notifications, R.string.perm_notifications_why),
        /** «Доступ до сповіщень» for media/MediaListener: what plays, to the board. */
        MediaAccess(R.string.perm_media, R.string.perm_media_why),
        /** «Поверх інших апок»: the door window and the alert window. */
        Overlay(R.string.perm_overlay, R.string.perm_overlay_why),
        /** RECORD_AUDIO: the Visualizer hears the music (the beat on the board). */
        Mic(R.string.perm_mic, R.string.perm_mic_why),
        /** Installing the app's own update (canRequestPackageInstalls). */
        Install(R.string.perm_install, R.string.perm_install_why),
        /** ACCESS_FINE_LOCATION: the GPS track next to the app's log (gps/GpsRecorder). */
        Location(R.string.perm_location, R.string.perm_location_why),
        /** «Змінювати системні налаштування»: the screen's brightness (screen/ScreenBrightness). */
        WriteSettings(R.string.perm_write_settings, R.string.perm_write_settings_why),
    }

    /**
     * What is granted. [unavailable]: kinds this Android cannot give at all (the overlay
     * before Android 8): no button, and never an overview action line. Pure data: tests
     * build it directly.
     */
    data class Status(val granted: Set<Kind>, val unavailable: Set<Kind> = emptySet()) {
        fun has(k: Kind) = k in granted
        /** Not granted and could be. */
        val missing: List<Kind> get() = Kind.entries.filter { it !in granted && it !in unavailable }

        companion object {
            /** Everything granted (tests, previews). */
            val ALL = Status(Kind.entries.toSet())
        }
    }

    private val _status = MutableStateFlow(read())
    val status: StateFlow<Status> = _status

    /** Read every permission again. Main thread. */
    fun refresh() { _status.value = read() }

    private fun read(): Status {
        val g = HashSet<Kind>()
        val un = HashSet<Kind>()
        if (NotificationManagerCompat.from(app).areNotificationsEnabled()) g += Kind.Notifications
        if (app.packageName in NotificationManagerCompat.getEnabledListenerPackages(app)) g += Kind.MediaAccess
        if (Build.VERSION.SDK_INT < 26) un += Kind.Overlay else if (AlertWindow.allowed(app)) g += Kind.Overlay
        if (has(Manifest.permission.RECORD_AUDIO)) g += Kind.Mic
        if (Build.VERSION.SDK_INT < 26 || app.packageManager.canRequestPackageInstalls()) g += Kind.Install
        if (has(Manifest.permission.ACCESS_FINE_LOCATION)) g += Kind.Location
        if (SystemSettings.System.canWrite(app)) g += Kind.WriteSettings
        return Status(g, un)
    }

    private fun has(p: String) = ContextCompat.checkSelfPermission(app, p) == PackageManager.PERMISSION_GRANTED

    /**
     * The run-time permissions to ask for [k] (the system's dialog); empty: [k] is granted on a
     * system screen instead ([open]). Notifications are run-time from Android 13 only.
     */
    fun runtime(k: Kind): Array<String> = when (k) {
        Kind.Notifications -> if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
        Kind.Mic -> arrayOf(Manifest.permission.RECORD_AUDIO)
        Kind.Location -> LOCATION
        else -> emptyArray()
    }

    /**
     * The system screens that grant [k], best first (the next is tried when one does not
     * exist on this head unit); the app's info page is always last.
     */
    fun intents(k: Kind): List<Intent> {
        val pkg = Uri.parse("package:" + app.packageName)
        val details = Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        val own: List<Intent> = when (k) {
            Kind.Notifications -> if (Build.VERSION.SDK_INT >= 26)
                listOf(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(SystemSettings.EXTRA_APP_PACKAGE, app.packageName))
            else emptyList()
            Kind.MediaAccess -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 30) Intent(SystemSettings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(SystemSettings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        android.content.ComponentName(app, MediaListener::class.java).flattenToString())
                else null,
                Intent(SystemSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
            )
            Kind.Overlay -> listOf(Intent(SystemSettings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg))
            Kind.Install -> if (Build.VERSION.SDK_INT >= 26) listOf(Intent(SystemSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkg)) else emptyList()
            Kind.WriteSettings -> listOf(Intent(SystemSettings.ACTION_MANAGE_WRITE_SETTINGS, pkg))
            Kind.Mic, Kind.Location -> emptyList()
        }
        return own + details
    }

    /** Opens the first of [intents] that exists, from [ctx] (an activity, or any context: a new task then). False: none did. */
    fun open(ctx: Context, k: Kind): Boolean {
        for (i in intents(k)) {
            try {
                if (ctx !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
                return true
            } catch (e: Exception) {
                // not on this head unit: the next one
            }
        }
        return false
    }

    /**
     * A run-time answer came for [k]: read again; the microphone or the location granted also
     * gives the service that type (the beat, the GPS track; CompanionService.retype).
     */
    fun answered(ctx: Context, k: Kind) {
        refresh()
        if ((k == Kind.Mic || k == Kind.Location) && status.value.has(k)) CompanionService.retype(ctx)
    }

    companion object {
        /** What the GPS track asks for: fine, and coarse with it (Android 12+ refuses fine asked alone). */
        val LOCATION = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

        /**
         * What MainActivity asks at start, in one dialog: the notifications while [notifications]
         * (missing), the location while [location] (missing) and never [locationAsked] before.
         * Empty: nothing. Pure.
         */
        fun firstAsk(notifications: Boolean, location: Boolean, locationAsked: Boolean): Array<String> =
            (if (notifications) listOf("android.permission.POST_NOTIFICATIONS") else emptyList<String>()).plus(
                if (location && !locationAsked) LOCATION.toList() else emptyList(),
            ).toTypedArray()
    }
}
