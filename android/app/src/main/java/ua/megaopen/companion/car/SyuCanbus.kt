package ua.megaopen.companion.car

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The head unit's canbox data, from its own canbus service (`com.syu.ms`, FYT
 * family: DUDU and the like). No root: the service `com.syu.ms.toolkit` is open
 * to any app. The canbox's decoder (docs/hu-decoder.md) turns the UART bytes
 * into *update codes*; this registers for a range of them on the CANBUS module
 * and keeps the last value of each.
 *
 * The codes are the Raise RAV4 profile's (protocol 112, `k0.a3` in com.syu.ms
 * 260929, docs/hu-decoder.md §2b): see [CODES] and CarFrame.fromSyu.
 * Steering has no update code (it goes to the reversing lines only): the board's.
 *
 * The IPC is com.syu.ipc's AIDL (IRemoteToolkit / IRemoteModule /
 * IModuleCallback), written out by hand: the descriptors and transaction codes
 * must stay as they are in com.syu.ms.
 */
class SyuCanbus(private val ctx: Context) {

    data class Value(val code: Int, val ints: IntArray?, val flts: FloatArray?, val strs: Array<String>?,
                     val atMs: Long, val count: Int) {
        fun text(): String = buildString {
            ints?.takeIf { it.isNotEmpty() }?.let { append(it.joinToString(",", "[", "]")) }
            flts?.takeIf { it.isNotEmpty() }?.let { append(" f").append(it.joinToString(",", "[", "]")) }
            strs?.takeIf { it.isNotEmpty() }?.let { append(" s").append(it.joinToString(",", "[", "]")) }
        }
    }

    enum class State { Off, NoService, Binding, Connected, Failed }

    private val _state = MutableStateFlow(State.Off)
    val state: StateFlow<State> = _state

    private val _values = MutableStateFlow<Map<Int, Value>>(emptyMap())
    /** code → its last update. */
    val values: StateFlow<Map<Int, Value>> = _values

    private val _dash = MutableStateFlow<Map<Int, Int>>(emptyMap())
    /** Update code 1049 (the DUDU dashboard): index → its last value. */
    val dash: StateFlow<Map<Int, Int>> = _dash

    private val lock = Any()
    private var module: IBinder? = null
    private var bound = false

    private val callback = object : Binder() {
        init { attachInterface(null, CALLBACK) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) { reply?.writeString(CALLBACK); return true }
            if (code != 1) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(CALLBACK)
            val updateCode = data.readInt()
            val ints = data.createIntArray()
            val flts = data.createFloatArray()
            val strs = data.createStringArray()
            synchronized(lock) {
                val old = _values.value[updateCode]
                _values.value = _values.value + (updateCode to
                    Value(updateCode, ints, flts, strs, SystemClock.elapsedRealtime(), (old?.count ?: 0) + 1))
            }
            if (updateCode == DASH) _dash.value = ua.megaopen.companion.canview.HuCompare.dash(_dash.value, ints)
            if (LOG) Log.d(TAG, "u $updateCode ${ints?.contentToString()} ${flts?.contentToString()} ${strs?.contentToString()}")
            return true
        }
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            try {
                val m = toolkitModule(service, MODULE_CANBUS) ?: throw IllegalStateException("no module")
                synchronized(lock) { module = m }
                for (c in CODES) register(m, c)
                _state.value = State.Connected
                Log.i(TAG, "connected, registered ${CODES.count()} codes")
            } catch (e: Exception) {
                Log.w(TAG, "toolkit: $e")
                _state.value = State.Failed
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            synchronized(lock) { module = null }
            _state.value = State.Binding   // Android binds again when the service comes back
        }
    }

    /** Binds; false when the head unit has no com.syu.ms (not an FYT unit). */
    fun start(): Boolean {
        if (bound) return true
        val i = Intent(ACTION).setPackage(PACKAGE)
        _state.value = State.Binding
        bound = try { ctx.bindService(i, conn, Context.BIND_AUTO_CREATE) } catch (e: SecurityException) { false }
        if (!bound) _state.value = State.NoService
        return bound
    }

    fun stop() {
        val m = synchronized(lock) { module.also { module = null } }
        if (m != null) for (c in CODES) unregister(m, c)
        if (bound) try { ctx.unbindService(conn) } catch (e: IllegalArgumentException) { }
        bound = false
        _state.value = State.Off
    }

    // --- com.syu.ipc by hand ---------------------------------------------------

    private fun toolkitModule(toolkit: IBinder, moduleCode: Int): IBinder? {
        val d = Parcel.obtain(); val r = Parcel.obtain()
        try {
            d.writeInterfaceToken(TOOLKIT)
            d.writeInt(moduleCode)
            toolkit.transact(1, d, r, 0)
            r.readException()
            return r.readStrongBinder()
        } finally { r.recycle(); d.recycle() }
    }

    private fun register(m: IBinder, code: Int) = moduleCall(m, 3) {
        it.writeStrongBinder(callback); it.writeInt(code); it.writeInt(1)
    }

    private fun unregister(m: IBinder, code: Int) = moduleCall(m, 4) {
        it.writeStrongBinder(callback); it.writeInt(code)
    }

    private inline fun moduleCall(m: IBinder, tx: Int, args: (Parcel) -> Unit) {
        val d = Parcel.obtain()
        try {
            d.writeInterfaceToken(MODULE)
            args(d)
            m.transact(tx, d, null, IBinder.FLAG_ONEWAY)
        } catch (e: Exception) {
            Log.w(TAG, "module tx $tx: $e")
        } finally { d.recycle() }
    }

    companion object {
        private const val TAG = "syu"
        private const val LOG = false
        const val PACKAGE = "com.syu.ms"
        private const val ACTION = "com.syu.ms.toolkit"
        private const val TOOLKIT = "com.syu.ipc.IRemoteToolkit"
        private const val MODULE = "com.syu.ipc.IRemoteModule"
        private const val CALLBACK = "com.syu.ipc.IModuleCallback"
        /** FinalMainServer.MODULE_CODE_CANBUS. */
        private const val MODULE_CANBUS = 7
        // Update codes (FinalCanbus U_DOOR_*, k0.a3 for 0x7D 01 / 0x7D 03).
        const val DOOR_BONNET = 0
        const val DOOR_FL = 1
        const val DOOR_FR = 2
        const val DOOR_RL = 3
        const val DOOR_RR = 4
        const val DOOR_BOOT = 5
        const val LAMP_DIPPED = 135   // 0x7D 01 b6
        const val LAMP_MAIN = 136     // b5
        const val LAMP_POS = 137      // b7
        const val IND_RIGHT = 140     // b3
        const val IND_LEFT = 141      // b4
        const val LAMP_B1 = 143       // b1: free in our mask (fog later?)
        const val LAMP_B2 = 144       // b2: free
        const val SPEED_KMH = 1031    // km/h, whole
        const val DASH = 1049         // {index, value}: the DUDU dashboard (docs/hu-decoder.md §1)
        const val CANBUS_ID = 1000    // the canbus profile id

        val CODES: List<Int> = listOf(DOOR_BONNET, DOOR_FL, DOOR_FR, DOOR_RL, DOOR_RR, DOOR_BOOT,
            LAMP_DIPPED, LAMP_MAIN, LAMP_POS, IND_RIGHT, IND_LEFT, LAMP_B1, LAMP_B2, SPEED_KMH,
            // only for the CAN view (diagnosis): the car-info codes and the dashboard
            97, 153, 154, CANBUS_ID, DASH)
    }
}
