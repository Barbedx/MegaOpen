package ua.megaopen.companion.gps

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The head unit's GPS receiver into the [GpsTrack]: on while [allowed] says the location
 * permission is granted, off (and nothing asked, nothing thrown) while it is not. Fixes come
 * from the GPS provider about once a second; the track's [GpsTrack.Pace] thins them on a
 * stop. The log gets only state lines (on, off, the first fix's wait and accuracy, the
 * receiver switched off): never a coordinate.
 */
class GpsRecorder(private val ctx: Context, private val track: GpsTrack, private val say: (String) -> Unit,
                  /** Every fix, unthinned: the street map's position. */
                  private val seen: (GpsTrack.Fix) -> Unit = {}) {
    private val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    @Volatile private var onAt = 0L
    @Volatile private var fixed = false

    private val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            if (!fixed) {
                fixed = true
                say("gps: first fix after ${(SystemClock.elapsedRealtime() - onAt) / 1000} s" +
                    (if (l.hasAccuracy()) ", ±${l.accuracy.toInt()} m" else ""))
            }
            val f = fixOf(l)
            track.offer(f)
            seen(f)
        }
        // abstract before Android 10: every one is written out
        override fun onProviderEnabled(provider: String) = say("gps: receiver on")
        override fun onProviderDisabled(provider: String) = say("gps: receiver off in the system settings")
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    fun start(scope: CoroutineScope, allowed: Flow<Boolean>) {
        scope.launch(Dispatchers.Main) {
            allowed.distinctUntilChanged().collect { if (it) on() else off() }
        }
    }

    @SuppressLint("MissingPermission")   // [allowed] said yes; a refusal anyway is caught
    private fun on() {
        if (lm == null || LocationManager.GPS_PROVIDER !in lm.allProviders) {
            say("gps: this head unit has no GPS receiver: no track")
            return
        }
        try {
            onAt = SystemClock.elapsedRealtime()
            fixed = false
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, INTERVAL_MS, 0f, listener, Looper.getMainLooper())
            say("gps: track on (run ${track.run})" + if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) ", but the receiver is off in the system settings" else "")
        } catch (e: Exception) {
            say("gps: refused: ${e.javaClass.simpleName}: no track")
        }
    }

    private fun off() {
        try { lm?.removeUpdates(listener) } catch (_: Exception) {}
        say("gps: no location permission: no track")
    }

    companion object {
        const val INTERVAL_MS = 1000L

        /** The fix's time on this head unit's clock: now, less its age by the monotonic clock. */
        fun fixOf(l: Location, wallNow: Long = System.currentTimeMillis(), monoNowNs: Long = SystemClock.elapsedRealtimeNanos()) =
            GpsTrack.Fix(
                t = wallNow - (monoNowNs - l.elapsedRealtimeNanos) / 1_000_000,
                lat = l.latitude, lon = l.longitude,
                acc = if (l.hasAccuracy()) l.accuracy else null,
                spd = if (l.hasSpeed()) l.speed else null,
                brg = if (l.hasBearing()) l.bearing else null,
                alt = if (l.hasAltitude()) l.altitude else null,
                gpsT = l.time.takeIf { it > 0 },
            )
    }
}
