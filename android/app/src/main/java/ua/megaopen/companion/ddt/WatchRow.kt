package ua.megaopen.companion.ddt

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.text.Normalizer

/**
 * «Взяти в спостереження» (docs/design/can-architecture.md §2.5): a DDT item as a row of the
 * app's DDT watch ([WatchStore], polled by diag/poll/DdtWatchClient; the board's DdtWatch before
 * 2.0), its value pushed to the board as a signal (SIG_SET). Bits are cut big-endian,
 * DDT's way (byte 1 = the positive SID, bit 0 = the MSB, up to 32 bits), and a signal is kept as a
 * scaled integer: value · 10^dec = raw · mul / div + add, all int32. So only a linear item fits;
 * text, hex blocks over 32 bits and multi-byte little-endian items are refused. Pure: WatchRowTest.
 */
object WatchRow {
    const val MAX_ROWS = 6
    const val MAX_REQ = 7
    const val NAME_LEN = 23
    const val INTERVAL_MS = 1000
    const val UNIT_LEN = 7

    data class Row(
        val tx: String, val req: String, val ms: Int,
        val byte: Int, val bit: Int, val len: Int, val signed: Boolean,
        val mul: Long, val div: Long, val add: Long,
        val name: String, val unit: String, val dec: Int,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("tx", tx).put("req", req).put("ms", ms)
            .put("byte", byte).put("bit", bit).put("len", len).put("signed", signed)
            .put("mul", mul).put("div", div).put("add", add)
            .put("name", name).put("unit", unit).put("dec", dec)
    }

    /** Why an item cannot be watched. */
    enum class Why { Text, Wide, LittleEndian, Request, Scale, Full, Taken, Already }

    sealed interface Built {
        data class Ok(val row: Row) : Built
        data class No(val why: Why) : Built
    }

    /**
     * The row for [item] of [req] sent to [tx], named after the item and unique among [taken] (the
     * rows the board has now). Refused: [Why].
     */
    fun build(tx: String, req: Ddt.Request, item: Ddt.Item, taken: Collection<String> = emptyList()): Built {
        val d = item.data
        if (d.kind == Ddt.Kind.Ascii) return Built.No(Why.Text)
        if (d.bits < 1 || d.bits > 32) return Built.No(Why.Wide)
        if (req.bytes.length / 2 > MAX_REQ || req.bytes.length < 2) return Built.No(Why.Request)
        // the board's bits: MSB-first in big-endian order
        val bit: Int = if (item.little) {
            if (item.bit + d.bits > 8) return Built.No(Why.LittleEndian)
            8 - item.bit - d.bits
        } else item.bit
        if (bit !in 0..7) return Built.No(Why.Wide)
        val sc = scale(d) ?: return Built.No(Why.Scale)
        val name = name(item.name, taken) ?: return Built.No(Why.Taken)
        return Built.Ok(Row(
            tx = tx.uppercase(), req = req.bytes.uppercase(), ms = INTERVAL_MS,
            byte = item.byte, bit = bit, len = d.bits, signed = d.signed && d.kind != Ddt.Kind.Hex,
            mul = sc.mul, div = sc.div, add = sc.add,
            name = name, unit = unit(d), dec = sc.dec,
        ))
    }

    data class Scale(val mul: Long, val div: Long, val add: Long, val dec: Int)

    /**
     * value · 10^dec = (raw · step + offset) / divideby as raw · mul / div + add in int32; dec the
     * shown decimals (0..3). A number with an offset that is not whole at 3 decimals, or a ratio
     * past int32, is null. An enum, a hex or a binary item is its raw value.
     */
    fun scale(d: Ddt.Data): Scale? {
        if (d.kind != Ddt.Kind.Number) return Scale(1, 1, 0, 0)
        val first = DdtDecode.decimals(d).coerceIn(0, 3)
        for (dec in first..3) {
            val p = BigDecimal.TEN.pow(dec)
            val dv = BigDecimal(d.div.toString())
            val m = BigDecimal(d.step.toString()).multiply(p)
            val a = BigDecimal(d.offset.toString()).multiply(p)
            // mul/div = m/dv as a reduced fraction of integers
            val (num, den) = fraction(m, dv) ?: continue
            val (an, ad) = fraction(a, dv) ?: continue
            if (ad != BigInteger.ONE) continue
            if (!fits(num) || !fits(den) || !fits(an) || den.signum() == 0) continue
            return Scale(num.toLong(), den.toLong(), an.toLong(), dec)
        }
        return null
    }

    private fun fits(x: BigInteger) = x.bitLength() < 32

    private fun fraction(n: BigDecimal, d: BigDecimal): Pair<BigInteger, BigInteger>? {
        if (d.signum() == 0) return null
        val scale = maxOf(n.scale(), d.scale(), 0)
        var a = n.movePointRight(scale).toBigIntegerExact()
        var b = d.movePointRight(scale).toBigIntegerExact()
        if (b.signum() < 0) { a = a.negate(); b = b.negate() }
        val g = a.gcd(b).takeIf { it.signum() != 0 } ?: BigInteger.ONE
        return a.divide(g) to b.divide(g)
    }

    /** DDT's unit in the board's 7 bytes (UTF-8, never a character cut in half). */
    fun unit(d: Ddt.Data): String {
        if (d.kind != Ddt.Kind.Number) return ""
        val out = StringBuilder()
        var bytes = 0
        for (cp in d.unit.codePoints()) {
            val n = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (bytes + n > UNIT_LEN) break
            out.appendCodePoint(cp); bytes += n
        }
        return out.toString()
    }

    /**
     * A board signal's name from a DDT item's: `ddt_` and the item's words, accents folded,
     * lower case, anything else `_`, at most [NAME_LEN]; a number added when [taken] has it. Null:
     * no free name.
     */
    fun name(item: String, taken: Collection<String> = emptyList()): String? {
        val folded = Normalizer.normalize(item.replace("°", " deg ").replace("œ", "oe"), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        val base = ("ddt_" + folded).take(NAME_LEN).trimEnd('_')
        if (base !in taken) return base
        for (n in 2..99) {
            val tail = "_$n"
            val c = base.take(NAME_LEN - tail.length).trimEnd('_') + tail
            if (c !in taken) return c
        }
        return null
    }

    /**
     * The rows of a `{"rows":[...]}` object, each with only the row's own keys (any live ones,
     * `state`, `value`, `agoMs`, dropped).
     */
    fun rowsOf(watch: JSONObject): List<JSONObject> {
        val a = watch.optJSONArray("rows") ?: return emptyList()
        val keys = listOf("tx", "req", "ms", "byte", "bit", "len", "signed", "mul", "div", "add", "name", "unit", "dec")
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            JSONObject().also { r -> for (k in keys) if (o.has(k)) r.put(k, o.get(k)) }
        }
    }

    /**
     * The POST body: [current] and [row] after them; [Why.Already] when a row cuts the same bits
     * of the same reply, [Why.Full] past [MAX_ROWS].
     */
    fun append(current: List<JSONObject>, row: Row): Pair<JSONObject?, Why?> {
        if (current.any { same(it, row) }) return null to Why.Already
        if (current.size >= MAX_ROWS) return null to Why.Full
        val a = JSONArray()
        current.forEach { a.put(it) }
        a.put(row.json())
        return JSONObject().put("rows", a) to null
    }

    /** A stored row (the app's watch file, [Row.json]); null when a key is missing or wrong. */
    fun row(o: JSONObject): Row? = runCatching {
        Row(
            tx = o.getString("tx"), req = o.getString("req"), ms = o.optInt("ms", INTERVAL_MS),
            byte = o.getInt("byte"), bit = o.getInt("bit"), len = o.getInt("len"), signed = o.optBoolean("signed"),
            mul = o.getLong("mul"), div = o.getLong("div"), add = o.optLong("add"),
            name = o.getString("name"), unit = o.optString("unit"), dec = o.optInt("dec"),
        )
    }.getOrNull()

    /**
     * [row]'s value in [reply] (byte 1 = the positive SID; bit 0 = the MSB; big-endian across
     * bytes; up to 32 bits), scaled as raw · mul / div + add in 64 bits and cut to int32: the
     * board's DdtWatch::cut before 2.0. Null: the reply is too short or the row cannot cut.
     */
    fun cut(reply: ByteArray, row: Row): Int? {
        if (row.byte < 1 || row.bit !in 0..7 || row.len !in 1..32 || row.div == 0L) return null
        val first = (row.byte - 1) * 8 + row.bit
        if (first + row.len > reply.size * 8) return null
        var raw = 0L
        for (k in 0 until row.len) {
            val b = first + k
            raw = raw shl 1 or ((reply[b shr 3].toInt() shr (7 - (b and 7))) and 1).toLong()
        }
        if (row.signed && raw shr (row.len - 1) and 1L != 0L) raw -= 1L shl row.len
        return (raw * row.mul / row.div + row.add).toInt()
    }

    private fun same(o: JSONObject, r: Row) =
        o.optString("tx").equals(r.tx, true) && o.optString("req").equals(r.req, true) &&
            o.optInt("byte") == r.byte && o.optInt("bit") == r.bit && o.optInt("len") == r.len
}
