package ua.megaopen.companion.link

import android.content.Context
import android.util.Log
import ua.megaopen.companion.BuildConfig

/**
 * The bench's target for [UsbLink.bench], kept across the app's restarts (debug
 * builds only; docs/design/bench-avd.md). Set by MainActivity's debug extra
 * `bench` (`adb shell am start ... --es bench 10.0.2.2:7780`, "off" to clear).
 */
object Bench {
    const val TAG = "MoBench"
    private const val FILE = "bench"
    private const val KEY = "target"

    fun load(ctx: Context): TcpPipe.Target? =
        if (!BuildConfig.DEBUG) null
        else TcpPipe.Target.parse(ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null))

    /** [s] as the extra gives it: the target, or "off". The target now. */
    fun set(ctx: Context, usb: UsbLink, s: String?): TcpPipe.Target? {
        if (!BuildConfig.DEBUG) return null
        val t = TcpPipe.Target.parse(s)
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, t?.toString()).apply()
        Log.i(TAG, "target ${t ?: "off"}")
        usb.bench = t
        return t
    }
}
