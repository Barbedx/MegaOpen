package ua.megaopen.companion.ddt

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * The DDT2000 database's X84 subset (docs/design/can-architecture.md §2.5 "Diagnostics by the
 * database"), as `tools/gen_ddt_subset.py` writes it to `assets/ddt/x84.json.gzip`: per ECU file its
 * ids, its read requests and their data items. Data only; the board never sees it.
 */
object Ddt {
    /**
     * The asset, gzipped. `.gzip`, never `.gz`: the build unpacks a `.gz` asset and stores it
     * without the extension, and this name would not be in the APK (DdtPackagedTest).
     */
    const val ASSET = "ddt/x84.json.gzip"

    /** How a data item is shown: DDT's kinds. */
    enum class Kind { Number, Enum, Ascii, Hex, Binary }

    data class Data(
        val bits: Int,
        val kind: Kind,
        val signed: Boolean = false,
        val step: Double = 1.0,
        val offset: Double = 0.0,
        val div: Double = 1.0,
        /** DDT's format's decimals, null when the file gives none. */
        val dec: Int? = null,
        val unit: String = "",
        val enum: Map<Long, String> = emptyMap(),
    )

    /** One item of a reply: DDT's [byte] (1 = the positive SID) and [bit] (MSB-first; LSB-first when [little]). */
    data class Item(val name: String, val byte: Int, val bit: Int, val little: Boolean, val data: Data)

    data class Request(val name: String, val bytes: String, val session: Boolean, val items: List<Item>) {
        val isDtc get() = bytes.startsWith("17")
    }

    /** DDT's autoident: what `21 80` answers for this file. */
    data class Ident(val diag: String, val supplier: String, val soft: String, val version: String)

    data class Head(val file: String, val name: String, val fn: String, val tx: String, val rx: String, val ids: List<Ident>)

    data class Ecu(val head: Head, val requests: List<Request>) {
        /** `17 FF 00`, the file's own (its items name the codes), or null. */
        val dtcRequest get() = requests.firstOrNull { it.bytes == "17FF00" }
        val reads get() = requests.filter { !it.isDtc }
    }

    fun root(stream: InputStream): JSONObject =
        GZIPInputStream(stream).use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }

    fun heads(root: JSONObject): List<Head> {
        val a = root.optJSONArray("ecus") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::head) }
    }

    fun ecu(root: JSONObject, file: String): Ecu? {
        val a = root.optJSONArray("ecus") ?: return null
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (o.optString("f") == file) return ecu(o)
        }
        return null
    }

    private fun head(o: JSONObject): Head {
        val ids = o.optJSONArray("ids") ?: JSONArray()
        return Head(
            file = o.optString("f"), name = o.optString("name"), fn = o.optString("fn"),
            tx = o.optString("tx").uppercase(), rx = o.optString("rx").uppercase(),
            ids = (0 until ids.length()).mapNotNull { k ->
                val x = ids.optJSONArray(k) ?: return@mapNotNull null
                Ident(x.optString(0), x.optString(1), x.optString(2).uppercase(), x.optString(3).uppercase())
            },
        )
    }

    fun ecu(o: JSONObject): Ecu {
        val dataJ = o.optJSONObject("data") ?: JSONObject()
        val data = HashMap<String, Data>()
        for (k in dataJ.keys()) data[k] = data(dataJ.getJSONObject(k))
        val rq = o.optJSONArray("req") ?: JSONArray()
        val reqs = (0 until rq.length()).mapNotNull { i ->
            val r = rq.optJSONObject(i) ?: return@mapNotNull null
            val it = r.optJSONArray("it") ?: JSONArray()
            Request(
                name = r.optString("n"), bytes = r.optString("b").uppercase(), session = r.optInt("ses", 0) == 1,
                items = (0 until it.length()).mapNotNull item@{ k ->
                    val x = it.optJSONArray(k) ?: return@item null
                    val d = data[x.optString(0)] ?: return@item null
                    Item(x.optString(0), x.optInt(1), x.optInt(2), x.optInt(3) == 1, d)
                },
            )
        }
        return Ecu(head(o), reqs)
    }

    private fun data(o: JSONObject): Data {
        val e = o.optJSONObject("e")
        val enum = HashMap<Long, String>()
        if (e != null) for (k in e.keys()) k.toLongOrNull()?.let { enum[it] = e.getString(k) }
        return Data(
            bits = o.optInt("bits", 8),
            kind = when (o.optString("k")) {
                "n" -> Kind.Number
                "e" -> Kind.Enum
                "a" -> Kind.Ascii
                "B" -> Kind.Binary
                else -> Kind.Hex
            },
            signed = o.optInt("sg", 0) == 1,
            step = o.optDouble("st", 1.0),
            offset = o.optDouble("of", 0.0),
            div = o.optDouble("dv", 1.0).takeIf { it != 0.0 } ?: 1.0,
            dec = if (o.has("dec")) o.optInt("dec") else null,
            unit = o.optString("u"),
            enum = enum,
        )
    }
}
