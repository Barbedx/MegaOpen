package ua.megaopen.companion.diag

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/**
 * What the «Діагностика» tab's page (RenScan, `android/renscan`) gets from the app through
 * `window.MODiag` (docs/design/renscan-in-companion.md §2.1): whole requests to the car as the
 * tester of [DiagArbiter], the board's arm, the state the page shows, and the car's file. The
 * WebView part is ui/service/pages/RenScanPage.kt; this has no Android in it: RenScanHostTest.
 */
class RenScanHost(
    private val arbiter: DiagArbiter,
    private val board: BoardCall,
    private val linkUp: () -> Boolean,
    private val carFile: File,
    private val kickElm: () -> Unit,
    private val say: (String) -> Unit = {},
) {
    @Volatile private var obd: JSONObject? = null

    /** The block (request id, "7E0") the page opens when it starts next: set by who leads the person to it. */
    @Volatile var target: String = ""

    /** [target], once. */
    fun takeTarget(): String = target.also { target = "" }

    private val _scanned = MutableStateFlow(CarFile.parse(loadCar()) != null)
    /** The car is scanned (its file holds a car): the poller reads its blocks, Overview stops asking for a scan. */
    val scanned: StateFlow<Boolean> = _scanned

    /** One request of the page: `tx` and the bytes in hex. The reply as the page takes it. */
    suspend fun request(tx: String, hex: String, timeoutMs: Int): JSONObject {
        val id = tx.toIntOrNull(16)
        val bytes = ObdReq.hexBytes(hex)
        if (id == null || bytes == null) return JSONObject().put("st", "refused").put("code", "obd_param")
        return reply(bytes, arbiter.tab(DiagReq(id, bytes, timeoutMs.coerceIn(TIMEOUT_MIN, TIMEOUT_MAX))))
    }

    /**
     * The board's modify tier armed (10 min, the board checks standing itself). It needs the
     * adapter's switch on, so that goes with it.
     */
    suspend fun arm(): JSONObject {
        val r = try {
            board.call("POST", OBD, JSONObject().put("on", true).put("arm", true).toString())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return JSONObject().put("st", "lost").put("code", "no_link")
        }
        refresh()
        return if (r.code == 200) JSONObject().put("st", "ok")
        else JSONObject().put("st", "refused").put("code", r.text().trim().take(40))
    }

    /** The board's word on the arm and standing, asked again (the page's status reads the last one). */
    suspend fun refresh() {
        obd = try {
            board.call("GET", OBD, null).takeIf { it.code == 200 }?.let { JSONObject(it.text()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** What the page shows about the board: never waits. */
    fun status(): JSONObject {
        val o = obd
        return JSONObject()
            .put("link", linkUp())
            .put("armed", o?.optBoolean("armed") ?: false)
            .put("armLeftS", o?.optInt("armLeftS") ?: 0)
            .put("standing", if (o == null || o.isNull("standing")) JSONObject.NULL else o.optBoolean("standing"))
            .put("holder", arbiter.holder)
    }

    fun scan(on: Boolean) {
        arbiter.scan(on)
        say("renscan: scan " + if (on) "starts" else "ends")
    }

    fun kick() = kickElm()

    /** The car the page scanned (its blocks, what it read from them), "" none. */
    fun loadCar(): String = runCatching { carFile.readText() }.getOrDefault("")

    fun saveCar(json: String) {
        runCatching {
            carFile.parentFile?.mkdirs()
            val tmp = File(carFile.path + ".tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(carFile)) { carFile.delete(); tmp.renameTo(carFile) }
        }.onFailure { say("renscan: the car not saved: ${it.message}") }
        _scanned.value = CarFile.parse(json) != null
    }

    fun log(line: String) = say("renscan: $line")

    companion object {
        /**
         * Are commands offered in the tab (actuator tests, resets of adaptations, configuration,
         * the VIN write)? Off: the tab reads, and clears faults, and has no menu item and no button
         * for the rest (the owner, 2026-12-15, for 2.0.2). The page's code for them stays; this is
         * the one switch (the page asks it: MODiag.commands, android/renscan/src/diag/offer.ts).
         */
        const val COMMANDS = false

        /** The bridge's contract number; the page refuses another one. */
        const val VERSION = 1
        const val OBD = "/api/obd"
        const val TIMEOUT_MIN = 100
        const val TIMEOUT_MAX = 5000

        fun reply(req: ByteArray, r: DiagReply): JSONObject = when (r) {
            is DiagReply.Ok -> JSONObject().put("st", "ok").put("resp", hex(r.bytes))
            is DiagReply.Negative -> JSONObject().put("st", "negative").put("resp", "7F%02X%02X".format(req[0].toInt() and 0xFF, r.nrc))
            DiagReply.Timeout -> JSONObject().put("st", "timeout")
            DiagReply.Bad -> JSONObject().put("st", "bad")
            is DiagReply.Refused -> JSONObject().put("st", "refused").put("code", r.name)
            is DiagReply.Lost -> JSONObject().put("st", "lost").put("code", r.why)
        }

        private fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
    }
}
