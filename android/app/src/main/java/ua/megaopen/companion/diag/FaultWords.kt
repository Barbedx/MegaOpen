package ua.megaopen.companion.diag

import org.json.JSONArray
import org.json.JSONObject
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.ddt.DdtIdent
import ua.megaopen.companion.diag.poll.CarReads

/**
 * What the app says of a fault code beside its number: a short name for the overview's line, the
 * status' failure type by the block's DDT file, and the two codes that are no fault as they stand.
 * Pure: FaultWordsTest.
 */
object FaultWords {
    private const val ENGINE = 0x7E0
    private const val UPC = 0x74D

    /**
     * `2502` «Alternateur» present with the engine not running: the alternator does not turn, the
     * UPC sends its DF byte (0x215) as FF, and the engine's ECU sets the code within 15 s of every
     * stop (docs/BACKLOG.md, 2026-12-21; the stops of 2026-12-22 20:12, 20:52, 21:09). Only this
     * code, only with the engine stopped: running, it is a real sign.
     */
    fun atRest(tx: Int, code: String, engineStopped: Boolean): Boolean = engineStopped && tx == ENGINE && code == "2502"

    /** `920F` of the UPC: DDT `UPC_84_(v4.1)` FirstDTC «NOT a default : bad WakeUp $920F». */
    fun noFault(tx: Int, code: String): Boolean = tx == UPC && code == "920F"

    /** The names the overview's line has room for: this car's codes. */
    private val SHORT = mapOf(
        (ENGINE to "2502") to ("генератор" to "alternator"),
        (ENGINE to "0638") to ("дросельна заслінка" to "throttle"),
        (UPC to "920F") to ("не несправність" to "not a fault"),
    )
    private val DF = Regex("""^DF\d+\s+""")

    /** [code]'s name for one line: ours, else [name] (the car file's or DDT's) without the dealer's number; "" none. */
    fun short(tx: Int, code: String, name: String, uk: Boolean): String {
        SHORT[tx to code]?.let { return if (uk) it.first else it.second }
        val n = name.replace(DF, "").trim()
        return if (n == n.uppercase()) n.lowercase() else n
    }

    fun note(tx: Int, code: String, present: Boolean, engineStopped: Boolean, uk: Boolean): String = when {
        noFault(tx, code) -> if (uk) "Це не несправність: блок запобіжників позначає так хибне пробудження (база Renault DDT: «NOT a default: bad WakeUp»)."
            else "Not a fault: the fuse box marks a false wake-up with it (Renault's DDT base: «NOT a default: bad WakeUp»)."
        present && atRest(tx, code, engineStopped) -> if (uk) "Мотор заглушено: так і має бути. Генератор не крутиться, тож його сигналу немає."
            else "The engine is stopped: as it should be. The alternator does not turn, so it gives no signal."
        else -> ""
    }

    private val STATE = Regex("""^panne (présente et mémorisée|présente|mémorisée)\s*""", RegexOption.IGNORE_CASE)
    private val KINDS = mapOf("Network anomaly" to "збій мережі", "No signal" to "немає сигналу")

    /** The failure type in [status] by [req]'s (`17FF00`) items of the first record's status, byte 5; "" none. */
    fun kind(req: Ddt.Request?, status: Int, uk: Boolean): String {
        val items = req?.items?.filter { it.byte == 5 && it.data.enum.isNotEmpty() } ?: return ""
        val five = items.filter { it.bit == 3 && it.data.bits == 5 }
        val item = items.firstOrNull { it.bit == 0 && it.data.bits == 8 }
            ?: five.firstOrNull { it.name.contains("specific", true) == (status and 0x80 != 0) } ?: return ""
        val text = item.data.enum[(if (item.data.bits == 8) status else status and 0x1F).toLong()].orEmpty().replace(STATE, "").trim()
        return if (uk) KINDS[text] ?: text else text
    }

    /**
     * Each record of a faults [reply] of block [tx], in its order, for «Діагностика»
     * (`MODiag.codes`): `[{"code","name","kind","note"}]`; empty for anything else.
     */
    fun describe(tx: Int, reply: ByteArray, name: (String) -> String?, req: Ddt.Request?, engineStopped: Boolean, uk: Boolean): JSONArray {
        val out = JSONArray()
        val codes = CarReads.dtcCodes(reply) ?: return out
        val statuses = CarReads.dtcStatuses(reply).orEmpty()
        val uds = (reply[0].toInt() and 0xFF) == 0x59
        for ((i, c) in codes.withIndex()) {
            val st = statuses[i]
            val ours = SHORT[tx to c]?.let { if (uk) it.first else it.second }?.replaceFirstChar { it.uppercase() }
            out.put(JSONObject().put("code", c).put("name", ours ?: name(c).orEmpty()).put("kind", if (uds) "" else kind(req, st, uk))
                .put("note", note(tx, c, CarReads.dtcPresent(st, uds), engineStopped, uk)))
        }
        return out
    }
}

/** The blocks' `17 FF 00` by their DDT files ([DdtIdent.CODES]), each kept once read: the names of the codes pyren's base lacks. */
class DdtCodes(private val ecu: (String) -> Ddt.Ecu?) {
    private val kept = HashMap<Int, Ddt.Request>()
    /** Failures to open a block's file: after [TRIES] it is left alone (a parse takes ~0.5 s and the names are asked every second). */
    private val failed = HashMap<Int, Int>()

    @Synchronized
    fun request(tx: Int): Ddt.Request? {
        kept[tx]?.let { return it }
        val file = DdtIdent.CODES[tx] ?: return null
        if ((failed[tx] ?: 0) >= TRIES) return null
        val q = runCatching { ecu(file) }.getOrNull()?.dtcRequest
        if (q != null) kept[tx] = q else failed.merge(tx, 1, Int::plus)
        return q
    }

    /** [code]'s name in block [tx]'s file; null: the file does not list it, or did not open. */
    fun name(tx: Int, code: String): String? = code.toIntOrNull(16)?.let { DdtDecode.dtcName(request(tx), it) }?.trim()?.ifEmpty { null }

    private companion object { const val TRIES = 3 }
}
