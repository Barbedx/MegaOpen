package ua.megaopen.companion.screen

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import ua.megaopen.companion.board.BoardLog

/**
 * The head unit's screen brightness at the board's word (`{"t":"bright","v":0..100}`,
 * the dash dimmer: firmware src/app/HuBright.h). On a DUDU7 / FYT unit the
 * brightness belongs to `com.syu.ms`: it writes Android's SCREEN_BRIGHTNESS
 * itself, from a day and a night level picked by the lamp state, so a write
 * of ours there would last until its next one. Instead its toolkit service
 * (action `com.syu.ms.toolkit`, exported, no permission) sets the level:
 * module 0 ("main"), command 10 = the level of the mode the unit is in now
 * (decompiled `u0/i.java`, `u0/d.java` Q/V; 0..100 onto 155..255 of the
 * backlight). Hand-written binder calls, as the decompiled stubs make them
 * (`y/c.java`, `y/d.java`). Each step goes into the board's log.
 */
class MsBrightness(private val ctx: Context, private val log: BoardLog) {
    private var module: IBinder? = null
    private var binding = false
    private var pending = -1
    private var unbound = 0

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            module = service?.let { remoteModule(it) }
            log.say(if (module != null) "bright: com.syu.ms toolkit bound" else "bright: com.syu.ms toolkit gave no main module")
            if (pending >= 0) set(pending)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            module = null
            log.say("bright: com.syu.ms toolkit gone")
        }
    }

    /** The board's level, 0..100. On the main thread. */
    fun set(level: Int) {
        pending = level
        val m = module
        if (m == null) { bind(); return }
        val err = cmd(m, CMD_LEVEL, level)
        log.say(if (err == null) "bright: level $level" else "bright: level $level failed: $err")
    }

    fun stop() {
        if (binding) try { ctx.unbindService(conn) } catch (_: Exception) {}
        binding = false
        module = null
    }

    private fun bind() {
        if (binding) return
        binding = try {
            ctx.bindService(Intent(ACTION).setPackage(PKG), conn, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            false
        }
        if (!binding && unbound++ == 0) log.say("bright: no $PKG toolkit on this head unit")
    }

    // IRemoteToolkit tx 1: getRemoteModule(0) -> the main module's binder.
    private fun remoteModule(toolkit: IBinder): IBinder? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("com.syu.ipc.IRemoteToolkit")
            data.writeInt(MODULE_MAIN)
            toolkit.transact(1, data, reply, 0)
            reply.readException()
            reply.readStrongBinder()
        } catch (e: Exception) {
            log.say("bright: getRemoteModule failed: ${e.javaClass.simpleName} ${e.message}")
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    // IRemoteModule tx 1 (one-way): cmd(id, ints, floats, strings). null = sent.
    private fun cmd(m: IBinder, id: Int, v: Int): String? {
        val data = Parcel.obtain()
        return try {
            data.writeInterfaceToken("com.syu.ipc.IRemoteModule")
            data.writeInt(id)
            data.writeIntArray(intArrayOf(v))
            data.writeFloatArray(null)
            data.writeStringArray(null)
            if (m.transact(1, data, null, IBinder.FLAG_ONEWAY)) null else "not taken"
        } catch (e: Exception) {
            module = null
            "${e.javaClass.simpleName} ${e.message}"
        } finally {
            data.recycle()
        }
    }

    private companion object {
        const val PKG = "com.syu.ms"
        const val ACTION = "com.syu.ms.toolkit"
        const val MODULE_MAIN = 0
        const val CMD_LEVEL = 10
    }
}
