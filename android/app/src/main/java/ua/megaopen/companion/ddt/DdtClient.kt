package ua.megaopen.companion.ddt

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import ua.megaopen.companion.diag.BoardCall
import ua.megaopen.companion.diag.ObdReq
import ua.megaopen.companion.link.HttpWire

/**
 * What the «Діагностика» page does with the board (docs/design/can-architecture.md §2.5), apart
 * from drawing: identify an ECU and pick its DDT file, read one request and decode it, read the
 * codes, take an item into the app's DDT watch ([WatchStore], polled by the app's poller), switch
 * the watch or the board's adapter on. Every request goes through [ObdReq] (the board checks it);
 * nothing here holds a session. Call off the main thread. Pure over [BoardCall], [DdtStore] and
 * [WatchStore]: DdtClientTest.
 */
class DdtClient(
    private val board: BoardCall,
    private val obd: ObdReq,
    private val store: DdtStore,
    private val watch: WatchStore,
    /** The watch's switch: its state now, and turning it on. */
    private val watchSwitch: WatchSwitch,
) {
    interface WatchSwitch {
        val on: Boolean
        fun setOn(): Boolean
    }
    /** A read's outcome: [Ok] with whether `10 C0` went first, or the board's / the ECU's [Fail]. */
    sealed interface Got<out T> {
        data class Ok<T>(val v: T, val session: Boolean) : Got<T>
        data class Fail(val r: ObdReq.Result) : Got<Nothing>
    }

    data class Ident(val pick: DdtIdent.Pick, val ecu: Ddt.Ecu?)

    /** A decoded reply: the raw bytes, the request's items, and for `17 FF 00` the codes. */
    class Reply(val resp: ByteArray, val values: List<DdtDecode.Value>, val dtcs: List<DdtDecode.Dtc>?)

    /** The file named for [slot] (the car's own), before or without an identification. */
    fun fallback(slot: DdtIdent.Slot): Ddt.Ecu? = store.ecu(slot.file)

    /** `21 80` to [slot]'s ECU and the file its reply picks; a reply no file knows: the slot's own. */
    suspend fun identify(slot: DdtIdent.Slot): Got<Ident> {
        val rd = obd.read(slot.tx, DdtIdent.REQUEST, session = false)
        val r = rd.result as? ObdReq.Result.Ok ?: return Got.Fail(rd.result)
        val pick = DdtIdent.pick(store.heads(), slot.tx, DdtIdent.parse(r.resp), slot.file)
        return Got.Ok(Ident(pick, store.ecu(pick.file)), rd.session)
    }

    /** [req] of [ecu] once (`10 C0` first when the file asks for a session), decoded. */
    suspend fun read(ecu: Ddt.Ecu, req: Ddt.Request): Got<Reply> {
        val rd = obd.read(ecu.head.tx, req.bytes, req.session)
        val r = rd.result as? ObdReq.Result.Ok ?: return Got.Fail(rd.result)
        val dtcs = if (req.isDtc) DdtDecode.dtcs(r.resp, req) else null
        return Got.Ok(Reply(r.resp, DdtDecode.decode(r.resp, req), dtcs), rd.session)
    }

    /** The codes: the file's `17 FF 00` (its items name them), or a bare one when the file has none. */
    suspend fun codes(ecu: Ddt.Ecu): Got<Reply> = read(ecu, ecu.dtcRequest ?: Ddt.Request(DTC, DTC, false, emptyList()))

    sealed interface Take {
        /** Saved in the app's watch; [watchOn]: its switch was already on. */
        data class Ok(val row: WatchRow.Row, val watchOn: Boolean) : Take
        /** The item cannot be a row, or the set is full. */
        data class No(val why: WatchRow.Why) : Take
        /** The row could not be saved. */
        data class Refused(val why: String) : Take
    }

    /** [item] of [req] at [tx] as a watch row: added to the app's rows. */
    fun take(tx: String, req: Ddt.Request, item: Ddt.Item): Take {
        val cur = watch.json()
        val row = when (val b = WatchRow.build(tx, req, item, cur.map { it.optString("name") })) {
            is WatchRow.Built.Ok -> b.row
            is WatchRow.Built.No -> return Take.No(b.why)
        }
        val (body, no) = WatchRow.append(cur, row)
        if (body == null) return Take.No(no ?: WatchRow.Why.Full)
        if (!watch.save(body)) return Take.Refused(NOT_SAVED)
        return Take.Ok(row, watchSwitch.on)
    }

    /** The app's watch on: null, or the reason. */
    fun watchOn(): String? = if (watchSwitch.setOn()) null else NOT_SAVED

    /** The board's adapter switch on (`POST /api/obd {"on":true}`), asked after an `obd_off`: null, or the reason. */
    suspend fun adapterOn(): String? = post(OBD, JSONObject().put("on", true))

    private suspend fun post(path: String, body: JSONObject): String? {
        val r = call("POST", path, body.toString()) ?: return NO_LINK
        return if (r.code == 200) null else why(r)
    }

    private suspend fun call(method: String, path: String, body: String?): HttpWire.Response? =
        try {
            board.call(method, path, body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    /** The board's words for a refusal: its plain text (`watch: name`), else the status. */
    private fun why(r: HttpWire.Response): String = r.text().trim().take(80).ifEmpty { "HTTP ${r.code}" }

    companion object {
        const val DTC = "17FF00"
        const val OBD = "/api/obd"
        const val NO_LINK = "no_link"
        const val NOT_SAVED = "not_saved"
        /** The refusal that the adapter's switch answers. */
        const val OBD_OFF = "obd_off"
    }
}
