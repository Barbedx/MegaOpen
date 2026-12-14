package ua.megaopen.companion.ddt

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import ua.megaopen.companion.diag.BoardCall
import ua.megaopen.companion.diag.ObdReq
import ua.megaopen.companion.link.HttpWire

/**
 * What the «Діагностика» page does with the board (docs/design/can-architecture.md §2.5), apart
 * from drawing: identify an ECU and pick its DDT file, read one request and decode it, read the
 * codes, take an item into the board's watch, switch the adapter or the watch on. Every request
 * goes through [ObdReq] (the board checks it: read tier only); nothing here holds a session.
 * Call off the main thread. Pure over [BoardCall] and [DdtStore]: DdtClientTest.
 */
class DdtClient(private val board: BoardCall, private val obd: ObdReq, private val store: DdtStore) {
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
        /** Saved on the board; [watchOn]: its switch was already on. */
        data class Ok(val row: WatchRow.Row, val watchOn: Boolean) : Take
        /** The item cannot be a row, or the set is full. */
        data class No(val why: WatchRow.Why) : Take
        /** The board said no (its text, `watch: name`) or could not be reached. */
        data class Refused(val why: String) : Take
    }

    /** [item] of [req] at [tx] as a watch row: the board's rows read, this one added, the set sent back. */
    suspend fun take(tx: String, req: Ddt.Request, item: Ddt.Item): Take {
        val got = call("GET", WatchRow.PATH, null) ?: return Take.Refused(NO_LINK)
        if (got.code != 200) return Take.Refused(why(got))
        val watch = runCatching { JSONObject(got.text()) }.getOrNull() ?: return Take.Refused("bad_json")
        val cur = WatchRow.rowsOf(watch)
        val row = when (val b = WatchRow.build(tx, req, item, cur.map { it.optString("name") })) {
            is WatchRow.Built.Ok -> b.row
            is WatchRow.Built.No -> return Take.No(b.why)
        }
        val (body, no) = WatchRow.append(cur, row)
        if (body == null) return Take.No(no ?: WatchRow.Why.Full)
        val put = call("POST", WatchRow.PATH, body.toString()) ?: return Take.Refused(NO_LINK)
        if (put.code != 200) return Take.Refused(why(put))
        return Take.Ok(row, watch.optBoolean("on", false))
    }

    /** `ddt_watch` on (`POST /api/sources`): null, or the board's reason. */
    suspend fun watchOn(): String? = post(SOURCES, JSONObject().put("id", WatchRow.SOURCE).put("on", true))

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
        const val SOURCES = "/api/sources"
        const val OBD = "/api/obd"
        const val NO_LINK = "no_link"
        /** The refusal that the adapter's switch answers. */
        const val OBD_OFF = "obd_off"
    }
}
