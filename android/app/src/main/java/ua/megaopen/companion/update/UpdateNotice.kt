package ua.megaopen.companion.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.MainActivity
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.SettingsPage

/**
 * The own check's offer ([UpdateRunner.offer]) as an Android notification as well as the
 * question in the app's screens (owner, 2026-12-15): seen over the car screen, the launcher or
 * any other app. A tap opens Settings › Updates; it goes when the offer is answered.
 */
object UpdateNotice {
    private const val CHANNEL = "updates"
    private const val ID = 4201

    fun start(ctx: Context, scope: CoroutineScope, offer: StateFlow<Releases.Plan?>) {
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, ctx.getString(R.string.channel_updates), NotificationManager.IMPORTANCE_DEFAULT))
        }
        scope.launch {
            offer.distinctUntilChanged { a, b -> a?.tag == b?.tag }.collect { p ->
                val nm = NotificationManagerCompat.from(ctx)
                if (p == null) { nm.cancel(ID); return@collect }
                val open = Intent(ctx, MainActivity::class.java)
                    .putExtras(extras())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val pi = PendingIntent.getActivity(ctx, ID, open,
                    PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
                val n = NotificationCompat.Builder(ctx, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(ctx.getString(R.string.update_offer_title, p.tag))
                    .setContentText(lines(p) { id, a -> ctx.getString(id, a) })
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .build()
                // POST_NOTIFICATIONS refused (Android 13+): the question in the app's screens still asks
                try { nm.notify(ID, n) } catch (_: SecurityException) {}
            }
        }
    }

    /** Where a tap leads: Settings › Updates, the menu even in the launcher's slot. Pure. */
    fun extras(): android.os.Bundle = android.os.Bundle().apply {
        putString(Dest.EXTRA, Dest.Settings(SettingsPage.Updates).path)
        putBoolean(MainActivity.MENU, true)
    }

    /** What an offer brings, one line each: the app's and the board's new versions. Pure. */
    fun lines(p: Releases.Plan, str: (Int, String) -> String): String = listOfNotNull(
        p.app?.let { str(R.string.update_will_app, it.tag) },
        p.board?.let { str(R.string.update_offer_board, it.tag) },
    ).joinToString("\n")

}
