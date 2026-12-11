package ua.megaopen.companion.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import ua.megaopen.companion.App
import ua.megaopen.companion.R
import ua.megaopen.companion.alerts.Alert
import ua.megaopen.companion.alerts.Phrases
import ua.megaopen.companion.itpms.ItpmsMonitor
import ua.megaopen.companion.itpms.ItpmsStore
import ua.megaopen.companion.alerts.TyreAlerts
import ua.megaopen.companion.ui.stateText
import ua.megaopen.companion.ui.MainActivity

/**
 * The app at work while no screen is open: the connection to the board and
 * the voice. A foreground service of type connectedDevice (the board on USB,
 * Bluetooth or the network); its notification says which way the board is reached.
 */
class CompanionService : LifecycleService() {
    private val graph get() = (application as App).graph

    // Unplugged: Android says so here, the link closes at once.
    private val detach = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED) return
            graph.usb.close()
            IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)?.let { graph.usbSeen.detached(it) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW))
        }
        ServiceCompat.startForeground(this, NOTE_ID, note(getString(R.string.state_starting)),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        ContextCompat.registerReceiver(this, detach, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED),
            ContextCompat.RECEIVER_EXPORTED)

        graph.connection.start()
        graph.usbSeen.start()
        graph.media.refresh()
        graph.mediaSender.start()
        graph.snapshot.start()
        // The board's word for the screen (the dash dimmer, «Екран магнітоли за підсвіткою»).
        lifecycleScope.launch { graph.connection.bright.collect { graph.brightness.set(it) } }
        reminders = Reminders(this, lifecycleScope, graph.settings, graph.connection, { text -> speak(text) },
            local = { a -> TyreAlerts.holds(a, graph.tyres.value) })
        lifecycleScope.launch { graph.connection.alerts.collect { a -> announce(a) } }
        // The car: one stream for the app (CarFeed), run while the service lives.
        lifecycleScope.launch { graph.car.run() }
        // The door window and the tyre check, on each of its frames.
        lifecycleScope.launch {
            val itpms = ItpmsMonitor(itpmsStore.load(), graph.settings.values.value.itpms)
            this@CompanionService.itpms = itpms
            graph.tyres.value = itpms.view()
            var last = System.nanoTime()
            graph.car.frames.filterNotNull().collect { f ->
                // the tyre check on the real data only (the board's wheels), never the demo;
                // dt runs from the last board frame, so a long gap is the car having been off
                if (f.source.contains("board")) {
                    val now = System.nanoTime()
                    val st = graph.settings.values.value
                    if (itpms.config != st.itpms) itpms.config = st.itpms
                    val out = itpms.update(f.values, (now - last) / 1e9)
                    if (out.windowClosed) {
                        graph.tyres.value = out.view
                        itpmsStore.save(itpms.saved)
                    }
                    for (e in out.events) announce(TyreAlerts.alert(e))
                    last = now
                }
                if (DoorWindow.wanted(graph.settings.values.value.car.doorWindow, graph.carScreen.value || graph.appShown.value) && !panel.showing) doors.update(f.state) else doors.remove()
            }
        }
        // The side panel: on its half while it is chosen and the car screen is not showing the car.
        lifecycleScope.launch {
            graph.settings.values.combine(graph.carScreen) { s, cs -> s.car to cs }.collect { (l, cs) ->
                val side = SidePanelRules.side(l.sidePanel)
                if (side != null && SidePanelRules.shown(side, AlertWindow.allowed(this@CompanionService), cs)) panel.show(side, l)
                else panel.remove()
            }
        }
        lifecycleScope.launch {
            graph.connection.state.combine(graph.settings.values) { st, _ -> stateText(this@CompanionService, st) }
                .distinctUntilChanged()
                .collect { nm.notify(NOTE_ID, note(it)) }
        }
    }

    private var reminders: Reminders? = null
    private val itpmsStore by lazy { ItpmsStore(getSharedPreferences("itpms", MODE_PRIVATE)) }
    private var itpms: ItpmsMonitor? = null

    /** An alert, the board's or the tyre check's: the window, the voice, the notification and the repeat. Main thread. */
    private fun announce(a: Alert) {
        val s = graph.settings.values.value
        // Shown whether it is said or not: a gear is a window, not a phrase.
        if (s.window) Phrases.show(a, s)?.let { window.show(it) }
        val text = Phrases.say(a, s) ?: return
        speak(text)
        reminders?.onAlert(a, text)
    }
    private val window by lazy { AlertWindow(this) }
    private val doors by lazy { DoorWindow(this) { graph.settings.values.value.car } }
    private val panel by lazy { SidePanel(this, graph) }

    // Said only with the voice on; the notification goes either way.
    private fun speak(text: String) {
        val s = graph.settings.values.value
        if (!s.voiceOn) return
        graph.said(text)
        graph.speaker.say(text, s.voiceLang, s.volume)
    }

    // Started again (the board plugged in opened the app): look for it now.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TYRE_CHANGED) {
            // «Changed the tyre» on a tyre alert: the new normal is learned now
            itpms?.let { graph.tyres.value = it.changedTyre(); itpmsStore.save(it.saved) }
        }
        graph.connection.poke()
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        reminders?.stop()
        window.remove()
        doors.remove()
        panel.remove()
        graph.mediaSender.stop()
        graph.snapshot.stop()
        graph.brightness.stop()
        try { unregisterReceiver(detach) } catch (_: Exception) {}
        graph.connection.stop()
        super.onDestroy()
    }

    private fun note(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        const val ACTION_TYRE_CHANGED = "ua.megaopen.companion.TYRE_CHANGED"
        private const val CHANNEL = "board"
        private const val NOTE_ID = 1

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, CompanionService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, CompanionService::class.java))
    }
}
