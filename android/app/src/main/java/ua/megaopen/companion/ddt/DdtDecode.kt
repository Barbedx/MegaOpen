package ua.megaopen.companion.ddt

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.round

/**
 * A raw reply cut and shown as DDT4all does (docs/design/can-architecture.md §2.5). Bits are DDT's:
 * byte 1 is the reply's first (the positive SID); a big-endian item's bit 0 is its first byte's
 * MSB, a little-endian item's bit 0 the LSB of its bytes taken in reverse (the UCH's flags: byte 6
 * bit 4 = mask 0x10, as the firmware's `decode2114`). value = (raw · step + offset) / divideby.
 * Pure: DdtDecodeTest.
 */
object DdtDecode {
    data class Value(val item: Ddt.Item, val text: String, val unit: String, val raw: Long?) {
        /** The reply was too short for it. */
        val missing get() = raw == null && text.isEmpty()
    }

    data class Dtc(val code: Int, val name: String?, val details: List<Value>, val raw: String) {
        /** "9101" (four hex digits, as DDT lists them). */
        val codeText get() = "%04X".format(code)
    }

    fun hex(b: ByteArray, sep: String = " "): String = b.joinToString(sep) { "%02X".format(it.toInt() and 0xFF) }

    fun parseHex(s: String): ByteArray? {
        val t = s.filter { !it.isWhitespace() }
        if (t.length % 2 != 0 || !t.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return ByteArray(t.length / 2) { t.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** The bytes an item spans, from its first byte. */
    fun span(item: Ddt.Item): Int = (item.bit + item.data.bits + 7) / 8

    /** The item's raw unsigned value (up to 56 bits), or null: the reply is too short or the item too wide. */
    fun raw(reply: ByteArray, item: Ddt.Item): Long? {
        val bits = item.data.bits
        if (bits < 1 || bits > 56 || item.byte < 1 || item.bit < 0) return null
        val n = span(item)
        val start = item.byte - 1
        if (n > 8 || start + n > reply.size) return null
        var v = 0L
        for (k in 0 until n) {
            val b = reply[if (item.little) start + n - 1 - k else start + k].toLong() and 0xFF
            v = v shl 8 or b
        }
        val mask = if (bits == 64) -1L else (1L shl bits) - 1
        val shift = if (item.little) item.bit else 8 * n - item.bit - bits
        return (v ushr shift) and mask
    }

    /** [raw] as two's complement of the item's width when the data is signed. */
    fun signedRaw(raw: Long, d: Ddt.Data): Long =
        if (d.signed && d.bits in 1..63 && (raw ushr (d.bits - 1)) and 1L == 1L) raw - (1L shl d.bits) else raw

    /** The decimals a number is shown with: the file's, or what its step needs (0..3). */
    fun decimals(d: Ddt.Data): Int {
        d.dec?.let { return it.coerceIn(0, 6) }
        val q = abs(d.step / d.div)
        val off = d.offset / d.div
        if (isInt(q) && isInt(off)) return 0
        if (q >= 1 || q == 0.0) return 1
        return ceil(-log10(q) - 1e-9).toInt().coerceIn(1, 3)
    }

    private fun isInt(x: Double) = abs(x - round(x)) < 1e-9

    fun number(raw: Long, d: Ddt.Data): Double = (signedRaw(raw, d) * d.step + d.offset) / d.div

    fun value(reply: ByteArray, item: Ddt.Item): Value {
        val d = item.data
        val byteWise = d.kind == Ddt.Kind.Ascii || (d.kind == Ddt.Kind.Hex && (d.bits > 56 || (d.bits % 8 == 0 && item.bit == 0 && d.bits > 8)))
        if (byteWise) {
            val n = (d.bits + 7) / 8
            val start = item.byte - 1
            if (start < 0 || start + n > reply.size) return Value(item, "", d.unit, null)
            val b = reply.copyOfRange(start, start + n)
            val text = if (d.kind == Ddt.Kind.Ascii)
                String(CharArray(b.size) { (b[it].toInt() and 0xFF).let { c -> if (c in 32..126) c.toChar() else '.' } }).trim()
            else hex(b)
            return Value(item, text, "", null)
        }
        val r = raw(reply, item) ?: return Value(item, "", d.unit, null)
        val text = when (d.kind) {
            Ddt.Kind.Number -> String.format(Locale.ROOT, "%.${decimals(d)}f", number(r, d))
            Ddt.Kind.Enum -> signedRaw(r, d).let { x -> d.enum[x] ?: x.toString() }
            Ddt.Kind.Binary -> java.lang.Long.toBinaryString(r).padStart(d.bits, '0')
            else -> "0x" + java.lang.Long.toHexString(r).uppercase().padStart((d.bits + 3) / 4, '0')
        }
        return Value(item, text, if (d.kind == Ddt.Kind.Number) d.unit else "", r)
    }

    fun decode(reply: ByteArray, req: Ddt.Request): List<Value> = req.items.map { value(reply, it) }

    /** Bytes per DTC in a `57` reply: the code (2) and its status (1), Renault's KWP. */
    const val DTC_SIZE = 3

    /**
     * A `17 FF 00` reply (`57 NN` then [DTC_SIZE] bytes each): each code with its name from the
     * file's `FirstDTC` list and the status items of the file's request (shifted per code). Null:
     * not a `57` reply. [req] null: the code and the status byte alone.
     */
    /** [code]'s name in [req]'s `FirstDTC` list (the 16-bit item at byte 3); null: not listed. */
    fun dtcName(req: Ddt.Request?, code: Int): String? =
        req?.items?.firstOrNull { it.byte == 3 && it.data.bits == 16 }?.data?.enum?.get(code.toLong())

    fun dtcs(reply: ByteArray, req: Ddt.Request?): List<Dtc>? {
        if (reply.size < 2 || reply[0].toInt() and 0xFF != 0x57) return null
        val want = reply[1].toInt() and 0xFF
        val codeItem = req?.items?.firstOrNull { it.byte == 3 && it.data.bits == 16 }
        val details = req?.items?.filter { it.byte >= 3 && it !== codeItem }.orEmpty()
        val out = ArrayList<Dtc>(want)
        for (i in 0 until want) {
            val at = 2 + DTC_SIZE * i
            if (at + DTC_SIZE > reply.size) break
            val code = (reply[at].toInt() and 0xFF) shl 8 or (reply[at + 1].toInt() and 0xFF)
            val name = codeItem?.data?.enum?.get(code.toLong())
            val shifted = details.map { value(reply, it.copy(byte = it.byte + DTC_SIZE * i)) }
            out += Dtc(code, name, shifted, hex(reply.copyOfRange(at, at + DTC_SIZE)))
        }
        return out
    }
}
