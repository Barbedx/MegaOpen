package ua.megaopen.companion.diag

import org.json.JSONArray
import org.json.JSONObject
import ua.megaopen.companion.update.Releases

/**
 * The steering lock's eight fault signs (owner, 2026-12-29, form #721), read to see what stands behind
 * the UCH's one code for all its flags, 9500 «UCH DTC unique»: the other 51 signs are in `21 14`.
 *
 * They are in the UCH's `21 AA` «Trame AA: CAN UCH et Verrou colonne», beside the lock's code (bytes
 * 19-20), which is a key secret ([KeySecrets]). So the reply never leaves [MoDiagPort]: it asks [REQ],
 * and only that very object, cuts the reply down to the signs ([cut]) and wipes the rest. Everybody
 * above the port gets `61 AA <length> <signs>`. A `21 AA` of anybody else is refused as before.
 * On the board the reply is blanked in every record of the bus (src/rings/SecretMask.h, since
 * [BOARD_MIN]); an older board is not asked.
 *
 * The bytes are by DDT: the same in every UCH_84* file (LockSignsTest), and pyren's DF002 (10058)
 * reads the same bits but 25.0, which only DDT names. This car's UCH (soft 0322, version 0460) is in
 * UCH_84_J84_05_00's list, but no reply of it was ever seen: the layout is NOT confirmed on the car
 * and whoever shows the signs says so. Pure: LockSignsTest.
 */
object LockSigns {
    /** Byte (1 = the reply's `61`) and bit (0 = the lowest) by DDT; 1 is a fault. */
    class Sign(val byte: Int, val bit: Int, val ddt: String, val uk: String, val en: String)

    val SIGNS = listOf(
        Sign(23, 2, "Position verrou indéfinie_84", "Положення замка керма невідоме", "lock position unknown"),
        Sign(23, 5, "Antiscan verrou actif", "Спрацював захист від перебору коду замка (Antiscan)", "antiscan active"),
        Sign(23, 6, "Code verrou mauvais", "Замок і UCH не впізнали одне одного: код замка не той", "wrong lock code"),
        Sign(24, 1, "Défaut majeur interne verrou", "Серйозна внутрішня несправність замка", "major internal fault"),
        Sign(24, 2, "Défaut actionneur verrou", "Несправність приводу замка", "actuator fault"),
        Sign(24, 6, "Défaut mineur interne verrou", "Незначна внутрішня несправність замка", "minor internal fault"),
        Sign(25, 0, "Tension verrou hors limites", "Напруга живлення замка поза межами", "voltage out of limits"),
        Sign(25, 3, "Incohérence Message UCH vers verrou", "Неузгоджене повідомлення від UCH до замка", "inconsistent UCH message"),
    )

    /** The code these signs may stand behind. */
    const val CODE = "9500"
    /** The request as the poller's block names it. */
    const val HEX = "21AA"
    /** The one request [MoDiagPort] lets through: compared by identity, a copy of it is refused. */
    val REQ = DiagReq(KeySecrets.UCH_TX, byteArrayOf(0x21, 0xAA.toByte()), 1000)

    /** The reply's length by DDT: only then are the bytes where [SIGNS] says. */
    const val LENGTH = 26
    const val BOARD_MIN = "2.0.4"
    /** The refusal's name for a board that would record the reply whole. */
    const val OLD_BOARD = "old_board"

    fun boardMasks(fw: String): Boolean = Releases.order(fw)?.let { Releases.compare(it, Releases.order(BOARD_MIN)!!) >= 0 } ?: false

    /**
     * The raw reply cut down to `61 AA <length>` and, when the length is DDT's, one byte with a bit for
     * each of [SIGNS]. Of another length nothing but the length is told: a bit there may be the code's.
     */
    fun cut(raw: ByteArray): ByteArray? {
        if (raw.size < 2 || raw[0] != 0x61.toByte() || raw[1] != 0xAA.toByte()) return null
        val head = byteArrayOf(raw[0], raw[1], minOf(raw.size, 0xFF).toByte())
        if (raw.size != LENGTH) return head
        var signs = 0
        SIGNS.forEachIndexed { i, s -> if (raw[s.byte - 1].toInt() shr s.bit and 1 == 1) signs = signs or (1 shl i) }
        return head + signs.toByte()
    }

    /** What the port gave: the signs set, or null for a reply of a length DDT does not know. */
    class Read(val length: Int, val set: List<Sign>?)

    fun read(cut: ByteArray): Read = Read(
        cut[2].toInt() and 0xFF,
        if (cut.size < 4) null else SIGNS.filterIndexed { i, _ -> cut[3].toInt() shr i and 1 == 1 },
    )

    /** The app's log: the signs' names and nothing else of the reply. */
    fun line(cut: ByteArray?, why: String): String = "lock signs (by DDT, layout not confirmed): " + when (val r = cut?.let(::read)) {
        null -> "not read, $why"
        else -> r.set?.joinToString(", ") { it.en }?.ifEmpty { "none of ${SIGNS.size}" } ?: "not known, a reply of ${r.length} bytes, not $LENGTH"
    }

    /** For the «Діагностика» page: `{"st":"ok","length":26,"signs":[{"name","on"}]}`, no `signs` for another length. */
    fun json(r: DiagReply): JSONObject {
        if (r !is DiagReply.Ok) return RenScanHost.reply(REQ.bytes, r)
        val read = read(r.bytes)
        val o = JSONObject().put("st", "ok").put("length", read.length)
        read.set?.let { set -> o.put("signs", JSONArray(SIGNS.map { JSONObject().put("name", it.uk).put("on", it in set) })) }
        return o
    }
}
