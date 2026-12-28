package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtDecode

/**
 * The replies the poller turns into the board's signals. The climate's and the UCH's are cut by the
 * DDT file's own items (byte, bit, scale: [ua.megaopen.companion.ddt.DdtIdent], the asset), found by
 * their names here; no byte number is written in the code. Pure: CarReadsTest.
 */
object CarReads {
    private fun u(r: ByteArray, i: Int) = r[i].toInt() and 0xFF

    /** [reads]' own request [bytes] (`21C1`), null when the file has none. */
    fun request(reads: List<Ddt.Request>, bytes: String): Ddt.Request? = reads.firstOrNull { it.bytes.equals(bytes, ignoreCase = true) }

    /** The positive reply to [q]'s two bytes. */
    private fun answers(r: ByteArray, q: Ddt.Request) = r.size >= 2 && u(r, 0) == 0x61 && "21%02X".format(u(r, 1)).equals(q.bytes, ignoreCase = true)

    private fun item(q: Ddt.Request, name: String) = q.items.firstOrNull { EngineWatchClient.fold(it.name) == name }

    /** The item [name] (folded: no accents, lower case) as the ECU sent it; null: a short reply, or no such item. */
    private fun raw(r: ByteArray, q: Ddt.Request, name: String): Int? = item(q, name)?.let { DdtDecode.raw(r, it) }?.toInt()

    /** The item [name] in DDT's unit, times [k]. */
    private fun scaled(r: ByteArray, q: Ddt.Request, name: String, k: Int): Int? {
        val i = item(q, name) ?: return null
        return DdtDecode.raw(r, i)?.let { Math.round(DdtDecode.number(it, i.data) * k).toInt() }
    }

    /**
     * `61 C1`: the cabin as °C x10, the sun in W/m². A temperature byte of 0xFF is the ECU's
     * "no value" (seen with the ignition just on): null, never 87.5 °C.
     */
    data class Clim(val cabinX10: Int?, val sunWm2: Int)

    fun clim21C1(r: ByteArray, q: Ddt.Request): Clim? {
        if (!answers(r, q)) return null
        val cabin = raw(r, q, "temperature interieure") ?: return null
        val sun = scaled(r, q, "sonde d'ensoleillement", 1) ?: return null
        return Clim(cabinX10 = if (cabin == 0xFF) null else scaled(r, q, "temperature interieure", 10), sunWm2 = sun)
    }

    /** `61 90` (in the `10 C0` session): the panel; the setpoint as °C x10, the rest DDT's lists' numbers. */
    data class Panel(val setX10: Int, val recirc: Int, val dist: Int, val blower: Int, val ac: Int, val clear: Int)

    fun clim2190(r: ByteArray, q: Ddt.Request): Panel? {
        if (!answers(r, q)) return null
        return Panel(
            setX10 = scaled(r, q, "depba consigne temperature", 10) ?: return null,
            recirc = raw(r, q, "depba mode recirculation") ?: return null,
            dist = raw(r, q, "depba distribution") ?: return null,
            blower = raw(r, q, "depba niveau pulseur") ?: return null,
            ac = raw(r, q, "depba demande ac") ?: return null,
            clear = raw(r, q, "depba mode voir clair") ?: return null,
        )
    }

    /**
     * `61 14` from the UCH: the indicators' faults there now («PP», not the stored «MP»).
     * [left] / [right]: bit 0 open/short, bit 1 lamp out (`ind_fault_*`).
     */
    data class Indicators(val left: Int, val right: Int)

    fun uch2114(r: ByteArray, q: Ddt.Request): Indicators? {
        if (!answers(r, q)) return null
        fun side(open: String, lamp: String): Int? {
            val o = raw(r, q, open) ?: return null
            val l = raw(r, q, lamp) ?: return null
            return o or (l shl 1)
        }
        return Indicators(
            left = side("pp_co ou cc clignos gauches", "pp_1 lampe hs a gauche") ?: return null,
            right = side("pp_co ou cc clignos droits", "pp_1 lampe hs a droite") ?: return null,
        )
    }

    /**
     * `61 15`: the left and the right indicator's current, raw counts (DDT gives no unit).
     * The sides are crossed against DDT's names: on the owner's car (UCH J84_05_00, soft 0322,
     * version 0460) DDT's «gauche» (bytes 2-3, from 0) carries the right lamps and «droite»
     * (bytes 4-5) the left, in all 18 non-zero replies beside 0x60D's blink bits (2026-12-16, -22).
     */
    fun uch2115(r: ByteArray, q: Ddt.Request): Pair<Int, Int>? {
        if (!answers(r, q)) return null
        val left = raw(r, q, "relecture courant clignotant a droite") ?: return null
        val right = raw(r, q, "relecture courant clignotant a gauche") ?: return null
        return left to right
    }

    /**
     * The codes of a faults reply, four hex digits each: `57 N` then N x (code, status) for
     * `17 FF 00` (pyren's STD_A); `59 02 mask` then (code, type, status) each for `19 02 AF`
     * (STD_B, UDS). null: not such a reply, or records promised and none whole (never "no codes").
     */
    fun dtcCodes(r: ByteArray): List<String>? {
        val (at, size) = when {
            r.size >= 2 && u(r, 0) == 0x57 -> 2 to 3
            r.size >= 3 && u(r, 0) == 0x59 -> 3 to 4
            else -> return null
        }
        val n = if (u(r, 0) == 0x57) u(r, 1) else (r.size - at) / size
        return (0 until n).mapNotNull { i ->
            val p = at + size * i
            if (p + size > r.size) null else "%02X%02X".format(u(r, p), u(r, p + 1))
        }.takeIf { it.isNotEmpty() || n == 0 && (size == 3 || r.size == at) }
    }

    /**
     * Each record's status byte, in [dtcCodes]' order. null: not such a reply.
     */
    fun dtcStatuses(r: ByteArray): List<Int>? {
        val (at, size) = when {
            r.size >= 2 && u(r, 0) == 0x57 -> 2 to 3
            r.size >= 3 && u(r, 0) == 0x59 -> 3 to 4
            else -> return null
        }
        val n = if (u(r, 0) == 0x57) u(r, 1) else (r.size - at) / size
        return (0 until n).mapNotNull { i -> val p = at + size * i; if (p + size > r.size) null else u(r, p + size - 1) }
    }

    /**
     * A record's fault is there now. `57` (KWP, Renault's StatusDTC, DDT S3000_A791 and every X84
     * file): bit 0x20 «panne présente», 0x40 «panne mémorisée», both 0x60 (0x21..0x36, 0x41..,
     * 0x61.., and with 0x80 the extended A1/C1/E1..). `59` (UDS, ISO 14229-1): bit 0x01 testFailed.
     */
    fun dtcPresent(status: Int, uds: Boolean): Boolean = if (uds) status and 0x01 != 0 else status and 0x20 != 0

    /** `57 N ...`: the record count N (one code may have several records), or null (not a `17 FF 00` reply). */
    fun dtcCount(r: ByteArray): Int? = if (r.size >= 2 && u(r, 0) == 0x57) u(r, 1) else null
}
