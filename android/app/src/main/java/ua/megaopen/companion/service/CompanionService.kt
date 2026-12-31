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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ua.megaopen.companion.App
import ua.megaopen.companion.R
import ua.megaopen.companion.alerts.Alert
import ua.megaopen.companion.alerts.Phrases
import ua.megaopen.companion.alerts.TyreAlerts
import ua.megaopen.companion.car.CarHistory
import ua.megaopen.companion.itpms.ItpmsMonitor
import ua.megaopen.companion.itpms.ItpmsStore
import ua.megaopen.companion.journal.Entry
import ua.megaopen.companion.journal.Kind
import ua.megaopen.companion.screen.ScreenBrightness
import ua.megaopen.companion.ui.MainActivity
import ua.megaopen.companion.ui.service.pages.kindName
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.ServicePage
import ua.megaopen.companion.ui.stateText

/**
 * The app at work while no screen is open: the connection to the board and
 * the voice. A foreground service of type connectedDevice (the board on
 * USB); its notification says whether the board is reached.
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
        foreground(getString(R.string.state_starting))
        ContextCompat.registerReceiver(this, detach, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED),
            ContextCompat.RECEIVER_EXPORTED)

        graph.connection.start()
        graph.usbSeen.start()
        graph.media.refresh()
        graph.mediaSender.start()
        graph.beatSender.start()
        graph.snapshot.start()
        // The screen's brightness: the app's own (day, night, the dash dimmer), or until that is on and
        // permitted the board's word («Екран ГУ за реостатом приладів», off by default): one of the two, never both.
        lifecycleScope.launch { graph.screen.run() }
        lifecycleScope.launch { graph.connection.bright.collect { if (ScreenBrightness.boardRules(graph.settings.values) { android.provider.Settings.System.canWrite(this@CompanionService) }) graph.brightness.set(it) } }
        reminders = Reminders(this, lifecycleScope, graph.settings, { text -> speak(text) },
            local = { a -> TyreAlerts.holds(a, graph.tyres.value) }, frame = { graph.car.frames.value })
        lifecycleScope.launch { graph.connection.alerts.collect { a -> announce(a) } }
        // The knob rings take the alert's colour (LEDS); the knobs' events run for the app's own actions.
        lifecycleScope.launch { graph.connection.alerts.collect { a -> graph.knobs.ring(a, graph.moUp.value?.session) } }
        lifecycleScope.launch { graph.knobs.runKnobs() }
        // The car: one stream for the app (CarFeed), run while the service lives.
        lifecycleScope.launch { graph.car.run() }
        graph.tilt.start(lifecycleScope)
        // Routes shared from the phone (ntfy): listened to here only, the foreground service DUDU leaves alive.
        lifecycleScope.launch { graph.route.run() }
        // «OBD-міст»: the ELM server on 127.0.0.1:35000 while the setting is on; closed with the service.
        lifecycleScope.launch { graph.obd.run(graph.settings.values.map { s -> s.loaded && s.obdOn }) }
        // The poller (diag/poll): climate, indicators, engine watch, the blocks, the DDT watch, while a board is up.
        lifecycleScope.launch { graph.poller.run(graph.moUp.map { it?.session }) }
        // The graphs' samples on their own clock (a frame comes only on a change), one history for the app.
        lifecycleScope.launch {
            while (true) {
                graph.car.frames.value?.let { graph.history.add(it.values) }
                delay(CarHistory.PERIOD_MS)
            }
        }
        // The door window and the tyre check, on each of its frames.
        lifecycleScope.launch {
            val itpms = ItpmsMonitor(itpmsStore.load(), graph.settings.values.value.itpms)
            this@CompanionService.itpms = itpms
            graph.tyres.value = itpms.view()
            var last = System.nanoTime()
            graph.journal.onFound = ::found
            graph.car.frames.filterNotNull().collect { f ->
                graph.journal.onFrame(f)
                // the tyre check on the real data only (the board's wheels), never the demo;
                // dt runs from the last board frame, so a long gap is the car having been off
                if (f.source == "board") {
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
                val mode = graph.settings.values.value.car.doorWhen
                val shownCar = graph.presence.any
                if (mode == "off") doors.remove()
                else {
                    doors.prewarm()
                    // the demo's and the car screen's controls' doors are not the car's: no popup for them
                    val real = f.source != "demo" && !f.byHand
                    if (real && DoorWindow.wanted(mode, shownCar, f.state.speedKmh)) doors.update(f.state) else doors.dismiss()
                }
                // Why it would not come up, said once per change into the board's log: the record that
                // leaves the car.
                val why = DoorWindow.whyNot(mode, AlertWindow.allowed(this@CompanionService),
                    f.source != "demo" && !f.byHand, shownCar, f.state.speedKmh)
                if (why != doorWhy) {
                    doorWhy = why
                    val line = "door window: " + (why?.let { "not shown: $it" } ?: "ready")
                    android.util.Log.i("MegaOpen", line)
                    graph.boardLog.say(line)
                }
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

    /** An entry the journal found: a refuel in its own window, a tap opens its card; the rest as an alert. Main thread. */
    private fun found(e: Entry) {
        val text = getString(R.string.journal_found_window, getString(kindName(e.kind)))
        if (e.kind != Kind.Refuel) { window.show(text); return }
        val up = refuel.show(text, under = window.bottomPx) {
            graph.boardLog.say("journal: ${e.id} window tapped")
            graph.journal.focus.ask(e.id)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(Dest.EXTRA, Dest.Service(ServicePage.Journal).path))
        }
        graph.boardLog.say("journal: ${e.id} window " + if (up) "shown" else "not shown")
    }
    private var doorWhy: String? = "start"
    private val window by lazy { AlertWindow(this).also { w -> w.onBottom = { refuel.moveUnder(it) } } }
    private val refuel by lazy { AlertWindow.refuel(this) }
    private val doors by lazy { DoorWindow(this) { graph.settings.values.value.car } }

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
        if (intent?.action == ACTION_TYPES) foreground(stateText(this, graph.connection.state.value))
        graph.connection.poke()
        super.onStartCommand(intent, flags, startId)
        // Brought back after the process dies: the door window and the alerts run with it.
        return START_STICKY
    }

    override fun onDestroy() {
        reminders?.stop()
        window.remove()
        refuel.remove()
        doors.remove()
        graph.mediaSender.stop()
        graph.beatSender.stop()
        graph.snapshot.stop()
        graph.brightness.stop()
        graph.tilt.stop()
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

        /** A permission was just granted or the app came on screen: the service takes the types it now may (microphone, location). */
        const val ACTION_TYPES = "ua.megaopen.companion.TYPES"

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, CompanionService::class.java))
        fun retype(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, CompanionService::class.java).setAction(ACTION_TYPES))
    }

    /**
     * Foreground as a connected device, plus every type whose permission is granted:
     * the microphone (Android 11+ gives a background app's Visualizer only silence
     * otherwise, and there is no beat) and the location (the GPS track, gps/GpsRecorder: a while-in-use grant
     * reaches a service only through this type). Android 14 refuses these types from
     * the background (a boot start): then the widest set it takes, down to the
     * connected device alone, until [retype] (the app on screen, a grant).
     */
    private fun foreground(text: String) {
        val dev = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val mic = if (Build.VERSION.SDK_INT >= 30 && granted(android.Manifest.permission.RECORD_AUDIO)) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val loc = if (Build.VERSION.SDK_INT >= 29 && granted(android.Manifest.permission.ACCESS_FINE_LOCATION)) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        val note = note(text)
        for (extra in listOf(mic or loc, mic, loc).filter { it != 0 }.distinct()) {
            try {
                ServiceCompat.startForeground(this, NOTE_ID, note, dev or extra)
                return
            } catch (e: Exception) {
                graph.boardLog.say("service: no ${typeName(extra)} service type: ${e.javaClass.simpleName}")
            }
        }
        ServiceCompat.startForeground(this, NOTE_ID, note, dev)
    }

    private fun typeName(t: Int) = listOfNotNull(
        "microphone".takeIf { t and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0 },
        "location".takeIf { t and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION != 0 },
    ).joinToString("+")
}
