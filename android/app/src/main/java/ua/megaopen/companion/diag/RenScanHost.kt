package ua.megaopen.companion.diag

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import ua.megaopen.companion.ddt.WatchRow
import ua.megaopen.companion.ddt.WatchStore
import java.io.File
import java.io.FileOutputStream

/**
 * What the «Діагностика» tab's page (RenScan, `android/renscan`) gets from the app through
 * `window.MODiag` (docs/design/renscan-in-companion.md §2.1): whole requests to the car as the
 * tester of [DiagArbiter], the board's arm, the state the page shows, the car's file, and the
 * values to read constantly («Читати постійно»: [watch]). The
 * WebView part is ui/service/pages/RenScanPage.kt; this has no Android in it: RenScanHostTest.
 */
class RenScanHost(
    private val arbiter: DiagArbiter,
    private val board: BoardCall,
    private val linkUp: () -> Boolean,
    private val carFile: File,
    private val kickElm: () -> Unit,
    /** The values read constantly: the poller reads them, «Фонове читання» shows them. */
    private val watchRows: WatchStore,
    /** The poller's switch of those values on: a value asked for is read at once. */
    private val watchOn: () -> Unit = {},
    private val say: (String) -> Unit = {},
    /** What the app knows of each code of a faults reply (FaultWords.describe): the block's request id, the reply. */
    private val describe: (Int, ByteArray) -> org.json.JSONArray = { _, _ -> org.json.JSONArray() },
    /** A folder's own entries to the disk (after a rename in it). */
    private val syncDir: (File) -> Unit = {},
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
        if (!changeAllowed(id, bytes)) {
            say("renscan: $tx $hex refused: a change this version does not make")
            return JSONObject().put("st", "refused").put("code", "write_off")
        }
        return reply(bytes, arbiter.tab(DiagReq(id, bytes, timeoutMs.coerceIn(TIMEOUT_MIN, TIMEOUT_MAX))))
    }

    /** The steering lock's signs of the UCH, for its faults page ([LockSigns]): never the reply they came in. */
    suspend fun lockSigns(): JSONObject = LockSigns.json(arbiter.tab(LockSigns.REQ))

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
        put(carFile, json)
        _scanned.value = CarFile.parse(json) != null
    }

    private val keptFile = File(carFile.parentFile, KEPT)

    /** What blocks had before the first write (the page's diag/kept.ts), "" none; one that cannot be read is not "none". */
    fun loadKept(): String {
        val f = if (keptFile.exists()) keptFile else aside(keptFile)
        return if (!f.exists()) "" else runCatching { f.readText() }.getOrDefault("?")
    }

    /** True once it is on the disk: the page writes to a block only then. */
    fun saveKept(json: String): Boolean = put(keptFile, json)

    /** Where the old file stands for the moment of a rename that does not go over it. */
    private fun aside(file: File) = File(file.path + ".old")

    /**
     * Through to the disk, then over the old file: a power cut leaves the one or the other. The old one is never
     * deleted first: a rename that fails leaves it. The folder is synced too, or the rename itself may be lost.
     */
    private fun put(file: File, text: String): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(file)) {
            val old = aside(file)
            old.delete()
            check(file.renameTo(old)) { "rename" }
            if (!tmp.renameTo(file)) { old.renameTo(file); error("rename") }
            old.delete()
        }
        file.parentFile?.let(syncDir)
    }.onFailure { say("renscan: ${file.name} not saved: ${it.message}") }.isSuccess

    /**
     * «Читати постійно»: the value the page describes (WatchRow.from) joins the values the poller
     * reads, and their switch goes on. `{"st":"ok","name"}`, or `st` = `already`, `full`,
     * `not_read` (not a `21` or `22` request: nothing else is read in the background), `bad`.
     */
    fun watch(json: String): JSONObject {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return JSONObject().put("st", "bad")
        val row = when (val b = WatchRow.from(o, watchRows.rows().map { it.name })) {
            is WatchRow.Built.Ok -> b.row
            is WatchRow.Built.No -> return JSONObject().put("st", st(b.why))
        }
        watchRows.add(row)?.let { return JSONObject().put("st", st(it)) }
        watchOn()
        say("renscan: read constantly ${row.name} (${row.tx} ${row.req} byte ${row.byte} bit ${row.bit} len ${row.len}): ${row.label}")
        return JSONObject().put("st", "ok").put("name", row.name)
    }

    /** No longer read constantly; false: no such value. */
    fun unwatch(name: String): Boolean {
        if (watchRows.rows().none { it.name == name }) return false
        say("renscan: no longer read constantly $name")
        return watchRows.remove(name)
    }

    /** The values read constantly, for the page to mark them: `[{"name","tx","req","byte","bit","len"}]`. */
    fun watched(): String = org.json.JSONArray(watchRows.rows().map {
        JSONObject().put("name", it.name).put("tx", it.tx).put("req", it.req).put("byte", it.byte).put("bit", it.bit).put("len", it.len)
    }).toString()

    /** Each code of block [tx]'s faults reply [resp] (hex), as the app knows it: the page shows those pyren's base has not. */
    fun codes(tx: String, resp: String): String {
        val id = tx.toIntOrNull(16)
        val b = ObdReq.hexBytes(resp)
        return if (id == null || b == null) "[]" else describe(id, b).toString()
    }

    /** The codes' request of a block pyren reads by flags only, by its DDT file (the UCH: the poller's own), "" none. */
    fun codesRequest(tx: String): String = ua.megaopen.companion.diag.poll.Blocks.ALL.firstOrNull { it.tx == tx.toIntOrNull(16) }?.dtc.orEmpty()

    private fun st(w: WatchRow.Why) = when (w) {
        WatchRow.Why.Bad -> "bad"
        WatchRow.Why.NotRead -> "not_read"
        WatchRow.Why.Full -> "full"
        WatchRow.Why.Already -> "already"
    }

    fun log(line: String) = say("renscan: $line")

    companion object {
        /**
         * Are the commands offered in the tab? Of them only the safe (the owner, 2026-12-27, #661): the faults
         * cleared, the engine's learned values reset, the tests of the actuators. The board lets them out armed and
         * standing.
         */
        const val COMMANDS = true

        /** What only reads or keeps the session. */
        private val READS = setOf(0x01, 0x02, 0x03, 0x05, 0x06, 0x07, 0x09, 0x0A, 0x10, 0x12, 0x17, 0x18, 0x19, 0x1A, 0x21, 0x22, 0x23, 0x3E)
        private const val ENGINE = 0x7E0

        /** The faults cleared, whole and exact: another `14` of the base wipes what a gearbox has learned (diag/release.ts). */
        private val CLEAR = setOf("14FF00")
        private val CLEARS = mapOf(0x740 to CLEAR + "144000", 0x752 to CLEAR + "14FFFFFF")

        /**
         * The app's own door, whatever the page asks: a read, the faults cleared ([CLEARS]), the engine's `11 FF`, a test's
         * request byte for byte as the base has it ([RenScanTests]; the airbag has none). A write (`3B`, `2E`) or
         * another reset does not leave: the page's code for them is off (diag/release.ts, the same list;
         * docs/BACKLOG.md says what turning it on takes).
         */
        fun changeAllowed(tx: Int, req: ByteArray): Boolean {
            val s = req.firstOrNull()?.toInt()?.and(0xFF) ?: return false
            val r = req.joinToString("") { "%02X".format(it) }
            return s in READS || r in (CLEARS[tx] ?: CLEAR) || RenScanTests.BY_TX[tx]?.contains(r) == true ||
                (tx == ENGINE && s == 0x11 && req.size == 2 && req[1] == 0xFF.toByte())
        }

        /** The bridge's contract number; the page refuses another one. */
        const val VERSION = 7
        const val KEPT = "kept.json"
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
