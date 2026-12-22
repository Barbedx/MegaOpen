package ua.megaopen.companion.ddt

import org.json.JSONObject
import java.util.Locale

/**
 * «Читати постійно» (the «Діагностика» tab, a parameter's or a state's row): one value of an
 * ECU's reply read by the poller at its own pace (diag/poll/DdtWatchClient), shown in «Фонове
 * читання»; the reply itself is in the board's CAN ring, so in the logs. The tab says where the
 * value is and how it scales (RenScan's `diag/watch.ts`, from pyren's base); this checks it and
 * keeps it ([WatchStore]). Reads only: `21 xx` and `22 xx xx`. Bits are cut big-endian (byte 1 =
 * the positive SID, bit 0 = the MSB, up to 32 bits), the value kept as a scaled integer:
 * value · 10^dec = raw · mul / div + add, all int32. Pure: WatchRowTest.
 */
object WatchRow {
    const val MAX_ROWS = 6
    const val MAX_REQ = 7
    const val NAME_LEN = 23
    const val INTERVAL_MS = 1000
    const val UNIT_LEN = 7
    const val LABEL_LEN = 80
    const val TEXTS_MAX = 16
    /** The paces «Фонове читання» offers for a row, ms (the poller's floor is 500). */
    val INTERVALS = listOf(500, 1000, 2000, 5000, 10_000, 30_000, 60_000)

    data class Row(
        val tx: String, val req: String, val ms: Int,
        val byte: Int, val bit: Int, val len: Int, val signed: Boolean,
        val mul: Long, val div: Long, val add: Long,
        /** The board signal's name (`rs_7e0_pr035`); the row's key. */
        val name: String, val unit: String, val dec: Int,
        /** The value's name as the tab showed it, in its language; "" for a row of before it. */
        val label: String = "",
        /** A state: the cut value -> its text in the tab's language (at most [TEXTS_MAX]); empty for a number. */
        val texts: Map<Int, String> = emptyMap(),
    ) {
        fun json(): JSONObject = JSONObject()
            .put("tx", tx).put("req", req).put("ms", ms)
            .put("byte", byte).put("bit", bit).put("len", len).put("signed", signed)
            .put("mul", mul).put("div", div).put("add", add)
            .put("name", name).put("unit", unit).put("dec", dec).put("label", label)
            .also { o -> if (texts.isNotEmpty()) o.put("texts", JSONObject().also { t -> texts.forEach { (k, v) -> t.put(k.toString(), v) } }) }

        /** The same bits of the same reply. */
        fun same(o: Row) = tx.equals(o.tx, true) && req.equals(o.req, true) && byte == o.byte && bit == o.bit && len == o.len
    }

    /** Why a value is not taken. */
    enum class Why {
        /** The description is not a row: an address, a place or a scale out of range. */
        Bad,
        /** The request is not a read (`21`, `22`): nothing else is ever sent in the background. */
        NotRead,
        Full, Already,
    }

    sealed interface Built {
        data class Ok(val row: Row) : Built
        data class No(val why: Why) : Built
    }

    /**
     * The row the tab asks for: `{"tx","req","byte","bit","len","signed","mul","div","add","dec",
     * "code","label","unit"}` ([code]: the dealer's number of the value, `PR035`), named unique
     * among [taken].
     */
    fun from(o: JSONObject, taken: Collection<String> = emptyList()): Built {
        val tx = o.optString("tx").uppercase()
        if (!Regex("[0-9A-F]{3}").matches(tx)) return Built.No(Why.Bad)
        val req = o.optString("req").filter { !it.isWhitespace() }.uppercase()
        if (!Regex("([0-9A-F]{2}){2,$MAX_REQ}").matches(req)) return Built.No(Why.Bad)
        if (!req.startsWith("21") && !req.startsWith("22")) return Built.No(Why.NotRead)
        val byte = o.optInt("byte", -1); val bit = o.optInt("bit", -1); val len = o.optInt("len", -1)
        val dec = o.optInt("dec", -1)
        if (byte < 2 || byte > 255 || bit !in 0..7 || len !in 1..32 || dec !in 0..3) return Built.No(Why.Bad)
        val mul = o.optLong("mul", 0); val div = o.optLong("div", 0); val add = o.optLong("add", 0)
        if (mul == 0L || div == 0L || !int32(mul) || !int32(div) || !int32(add)) return Built.No(Why.Bad)
        val name = name(tx, o.optString("code"), taken) ?: return Built.No(Why.Bad)
        return Built.Ok(Row(
            tx = tx, req = req, ms = INTERVAL_MS, byte = byte, bit = bit, len = len, signed = o.optBoolean("signed"),
            mul = mul, div = div, add = add, name = name, unit = unit(o.optString("unit")), dec = dec,
            label = o.optString("label").trim().take(LABEL_LEN), texts = if (dec == 0) texts(o) else emptyMap(),
        ))
    }

    private fun texts(o: JSONObject): Map<Int, String> {
        val t = o.optJSONObject("texts") ?: return emptyMap()
        return t.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { it to t.optString(k).trim().take(LABEL_LEN) } }.take(TEXTS_MAX).toMap()
    }

    private fun int32(x: Long) = x in Int.MIN_VALUE..Int.MAX_VALUE

    /** A unit in the board's 7 bytes (UTF-8, never a character cut in half). */
    fun unit(u: String): String {
        val out = StringBuilder()
        var bytes = 0
        for (cp in u.trim().codePoints()) {
            val n = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (bytes + n > UNIT_LEN) break
            out.appendCodePoint(cp); bytes += n
        }
        return out.toString()
    }

    /**
     * The row's signal name: `rs_<tx>_<code>` in lower case, anything but a-z0-9 as `_`, at most
     * [NAME_LEN]; a number added when [taken] has it. Null: no code, or no free name.
     */
    fun name(tx: String, code: String, taken: Collection<String> = emptyList()): String? {
        val c = code.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
        if (c.isEmpty()) return null
        val base = ("rs_" + tx.lowercase() + "_" + c).take(NAME_LEN).trimEnd('_')
        if (base !in taken) return base
        for (n in 2..99) {
            val tail = "_$n"
            val x = base.take(NAME_LEN - tail.length).trimEnd('_') + tail
            if (x !in taken) return x
        }
        return null
    }

    /** [row] after [current]: [Why.Already] when a row cuts the same bits of the same reply, [Why.Full] past [MAX_ROWS]. */
    fun append(current: List<Row>, row: Row): Pair<List<Row>?, Why?> {
        if (current.any { it.same(row) }) return null to Why.Already
        if (current.size >= MAX_ROWS) return null to Why.Full
        return (current + row) to null
    }

    /** A stored row (the app's watch file, [Row.json]); null when a key is missing or wrong. */
    fun row(o: JSONObject): Row? = runCatching {
        Row(
            tx = o.getString("tx"), req = o.getString("req"), ms = o.optInt("ms", INTERVAL_MS),
            byte = o.getInt("byte"), bit = o.getInt("bit"), len = o.getInt("len"), signed = o.optBoolean("signed"),
            mul = o.getLong("mul"), div = o.getLong("div"), add = o.optLong("add"),
            name = o.getString("name"), unit = o.optString("unit"), dec = o.optInt("dec"),
            label = o.optString("label"), texts = texts(o),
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

    /** A cut value as a person reads it: "21.5 °C", a state's text. */
    fun text(v: Int, row: Row): String {
        row.texts[v]?.let { return it }
        val n = if (row.dec == 0) v.toString() else String.format(Locale.ROOT, "%.${row.dec}f", v / Math.pow(10.0, row.dec.toDouble()))
        return if (row.unit.isEmpty()) n else "$n ${row.unit}"
    }
}
